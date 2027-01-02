New service: payment-service (port 8084), built in 5 parts. Follow CLAUDE.md. For each part: show me a plan first (including any new dependencies), build, verify live through port 8080, then stop for my approval before committing and moving on. Use Paystack test mode only: the secret key comes from PAYSTACK_SECRET_KEY and is never logged or committed. All money is whole kobo (long). All events go through the outbox, and all consumers are envelope-aware and idempotent with processed_events, as in the other services. Same JWT, tracing, ApiError/X-Trace-Id and .anonymous(disable) setup as the other services. Own database payment_db. Gateway routes for /api/v1/payments/** and /api/v1/payouts/**, each with a circuit breaker whose fallback returns 503, never 200.

Prerequisites (do these first, as their own small commit):

auth-server adds an email claim to access tokens.
New role FINANCE in auth-server (migration). Only SUPERADMIN can grant or revoke it; ADMIN cannot. Make sure user-role-changed is published for every role grant and revoke (including bootstrap), and extend the republish backfill to include roles.
notification-service tracks roles from user-role-changed events, and notification-requested accepts either a userId or an audienceRoles list (e.g. ["SUPERADMIN","FINANCE"]), fanning out to everyone holding those roles.

Part 1: the payment flow (P3)

POST /api/v1/payments/orders/{orderId}/initialize (customer). Fetch the order from order-service with the caller's token. It must belong to the caller and be AWAITING_PAYMENT. Take the total from order-service, never from the client. If less than 2 minutes remain before the order's 20-minute timeout, return 409 PAYMENT_WINDOW_CLOSING ("Please place your order again").
payment_attempts table: id, order_id, reference (unique, MM-<orderId>-<attemptNo>), amount_kobo, status, paystack_fee_kobo, created_at, and so on. Reuse a PENDING attempt less than 5 minutes old instead of creating a new one.
Call Paystack initialize with the amount, the customer's email (from the JWT), the reference, channels ["card","bank","bank_transfer","ussd"] and metadata.orderId. Return authorization_url/access_code.
POST /api/v1/payments/webhooks/paystack: public at the gateway; verify x-paystack-signature (HMAC-SHA512 of the raw body with the secret key) and reject anything wrong with 401; dedupe; then re-verify with Paystack (GET /transaction/verify/{reference}): status success, amount equals the attempt's amount, currency NGN. Record the actual fee. Write payment-succeeded (or payment-failed) to the outbox. Respond 200 quickly.
GET /api/v1/payments/attempts/{reference}/status: the customer's fallback after returning from checkout. It verifies with Paystack on the spot, using the same code path as the webhook.

Paystack status handling. Treat only `success`, `failed` and `reversed` as terminal; `abandoned`, `ongoing`, `pending`, `processing` and `queued` are non-terminal while the checkout window is still open. A Paystack 4xx becomes a 422 PAYMENT_REJECTED to the caller (never a 503, so one bad request can't trip the gateway circuit breaker); only 5xx and I/O failures become 503 PAYMENT_PROVIDER_UNAVAILABLE. Log Paystack's code/type/message, never the email or request body.

Two-phase scheduled re-verify. Phase A runs about 2 minutes after initialize, inside the order's 20-minute window: it only applies `success` (lost-webhook catch-up). Non-success leaves the attempt PENDING so a slow customer isn't knocked into FAILED. Phase B (one-shot) runs once after the window closed + a short grace: PENDING becomes SUCCESS or ABANDONED in that tick, with no `payment-failed` event (order-service has already cancelled). Phase B (recovery) back-off re-verifies ABANDONED and FAILED-ABANDONED attempts at 10m, 1h, 6h and 24h after `finalized_at`, then stops; this is how a late `charge.success` from Paystack still wins.

Late success always wins. Amount and currency are re-checked on every success path. A mismatched success flips the attempt to FAILED with failure_code=VERIFICATION_MISMATCH and needs_refund=true, and never becomes SUCCESS later. A terminal success on a FAILED/ABANDONED attempt reopens it to SUCCESS and triggers the late-refund path downstream.

Double-charge. One SUCCESS per order is enforced by a partial unique index. The webhook pre-checks for a sibling SUCCESS and, if present, records PAID_NEEDS_REFUND up front (same tx, no index violation). On a race the flush still fails and a REQUIRES_NEW helper records PAID_NEEDS_REFUND outside the aborted tx; needs_refund=true in either case.
Part 1 uses no split yet. Verify: a full test-mode payment moves the order to PLACED, a webhook with a bad signature gets 401, a duplicate webhook does nothing, and a missed webhook is picked up by the scheduled job.

Part 2: restaurant payout accounts and the split (P1, P2, P4)

Payout accounts live in payment-service (`payment_db`); vendor-service never gains a Paystack dependency or holds the secret. Payment-service checks ownership by calling vendor-service's `GET /api/v1/restaurants/{id}/staff/me/role` with the caller's own bearer, outside any transaction - the endpoint returns the caller's `OWNER` / `MANAGER` / `STAFF` role or 404. The owner's name for the match comes from the JWT `full_name` claim, never the request body - the invariant is that auth-server has no endpoint to edit `full_name`. Match as an order-independent word set (strip diacritics, lowercase, collapse whitespace), since banks often return the surname first.

Submission always creates a Paystack subaccount, matched or not, and stores only `bank_code`, `account_last4`, `account_name`, `subaccount_code` and status - never the full account number. The account row starts life in `PENDING_OWNER_CONFIRMATION`: unusable, counts toward the cap. On rejection (admin reject, 5 wrong codes, confirmation expired, 24-hour stale) the Paystack subaccount is deactivated (`PUT /subaccount/{code}` with `active:false`) outside the transaction; a failure is logged and retried by Part 5's reconciliation.

Owner self-confirms by SMS. Every new, replacement and removal payout account needs the owner to type back a 6-digit code sent to their verified phone, and only there - IN_APP and EMAIL are deliberately excluded for `PAYOUT_CONFIRM_CODE` (channels = `{SMS}`) so a stolen login can't read the code. The phone comes from notification-service's directory (populated from auth-server registration); it is never taken from the request. Code is hashed (SHA-256), 30-minute TTL, 5 attempts. Resend-code (`POST /api/v1/payouts/accounts/{id}/resend-code`) rotates the hash, resets attempts, bumps a `resends_used` counter; max 3 resends, allowed while the confirmation is OPEN or within 24h of its expiry. Confirmation outcomes are returned from the transaction as an enum (`CONFIRMED`, `WRONG_CODE`, `EXPIRED`, `LOCKED_OUT`) and translated to HTTP in the caller, so unexpected failures roll back normally and intentional "commit then throw" never leaves the DB inconsistent. Add `PAYOUT_CONFIRM_CODE` to `CODE_CARRYING_TEMPLATES` in notification-service's renderer and in payment-service's outbox relay, so a successful publish deletes the row instead of stamping it.

Name match + confirmed → ACTIVE (subject to the 24-hour hold below). Name mismatch: the owner provides a short reason (≤500 chars) at submission; after SMS confirmation the account moves to `PENDING_ADMIN_REVIEW` and admins (SUPERADMIN or ADMIN) approve or reject without a code. A phone call to the owner is optional and recorded in the review's `call_note` if made. Self-review is forbidden: both approve and reject return 403 `SELF_REVIEW_FORBIDDEN` when the admin's user id equals the account's `owner_user_id`, so an admin who happens to own a restaurant cannot adjudicate their own mismatch.

24-hour hold. If the restaurant already has an `ACTIVE` account, a newly confirmed account (second account or replacement, matched or admin-approved) becomes usable only 24 hours after confirmation: it sits in `PENDING_ACTIVATION` with `hold_until = confirmed_at + 24h`. The first account for a restaurant has no hold. During the hold the owner is alerted on all channels (IN_APP + EMAIL + SMS) via `PAYOUT_HOLD_STARTED`, with a "This wasn't me" cancel link. Removal mirrors this: owner SMS-confirms the removal, the account moves to `PENDING_REMOVAL` with the same 24-hour hold and alert. `PayoutHoldScheduler` runs every 60s: promotes `PENDING_ACTIVATION` → `ACTIVE`, finalises `PENDING_REMOVAL` → `REMOVED` (and promotes the sibling if the removed one was primary), and auto-rejects `PENDING_OWNER_CONFIRMATION` older than 24h. Each row is a separate `@Transactional` via the `@Autowired @Lazy self` proxy, and each takes the restaurant lock then re-checks the row's status INSIDE the lock, so a cancel-hold and a scheduler promotion for the same account can never both apply.

"This wasn't me" cancel. Available two ways:
- `POST /api/v1/payouts/accounts/{id}/cancel-hold` — logged-in OWNER; vendor-service ownership check.
- `POST /api/v1/payouts/cancel-hold/{token}` — unauthenticated; the URL carries a 256-bit single-use token whose SHA-256 hash is stored in `payout_hold_cancel_tokens(account_id, token_hash, expires_at, consumed_at)`. Token expires when the hold ends. SecurityConfig permits this path; a wrong, expired or consumed token returns 404 so the URL never reveals account state. Both paths follow the service-wide lock order (restaurant row first, then account FOR UPDATE) and re-check status under both locks before flipping `PENDING_ACTIVATION` → `CANCELLED` (Paystack subaccount deactivated outside the tx) or `PENDING_REMOVAL` → `ACTIVE` (hold cleared).

Lock order. Every path that holds both locks takes the restaurant_payout_locks row FOR UPDATE first (resolved by a peek when only the account id is in hand), then the account row(s) FOR UPDATE, and re-checks the row's status after both locks. This applies to confirm, resend, cancel-by-owner, cancel-by-token, admin approve, admin reject, and all three scheduler steps (promoteActivation, finaliseRemoval, rejectStaleUnconfirmed), as well as replacement promotion where the sibling row is locked under the already-held restaurant lock. Consistent ordering prevents restaurant/account deadlocks.

Replacement. The owner marks a replacement explicitly by passing `replacesAccountId`; the service validates that it points at an ACTIVE row in the SAME restaurant (`REPLACES_ACCOUNT_NOT_FOUND` / `REPLACES_ACCOUNT_WRONG_RESTAURANT` / `REPLACES_ACCOUNT_NOT_ACTIVE`). A replacement is excluded from the cap count via the `excludedIds` parameter of the live-count query, so the owner can propose a replacement even when the restaurant already has two accounts. On promotion the scheduler demotes the sibling to `REPLACED` and moves the primary slot in the same tx; the restaurant stays ready, so no `payout-ready-changed` event.

Two-account cap. `countLiveAccounts` counts `PENDING_OWNER_CONFIRMATION`, `PENDING_ADMIN_REVIEW`, `PENDING_ACTIVATION`, `PENDING_REMOVAL` and `ACTIVE` (declared replacement excluded). Terminal rows (`REMOVED`, `REPLACED`, `REJECTED`, `CANCELLED`) never count. The submit tx locks the restaurant row (`restaurant_payout_locks`) at preflight time, before any Paystack call, for both the cap and the 5-per-rolling-24h rate limit (`PAYOUT_SUBMISSION_LIMIT` 429). The insert tx locks and recounts for the cap-race belt-and-braces; a race cap-breach returns 409 `PAYOUT_ACCOUNTS_LIMIT` and deactivates the Paystack subaccount we just created, outside the rolled-back tx.

Phone-change invariant. Payout confirmation trusts the verified phone, so any future phone-change feature must either (a) OTP to both numbers + 72h payout freeze, or (b) OTP to the new number + OTP to the verified email + admin identity check + 7-day payout freeze. Existing ACTIVE accounts keep working throughout. Support should first try to recover the same number from the network provider with the owner's NIN.

Fee settings table lives in `payment_db`. PATCH is SUPERADMIN-only. FINANCE can read settings and history.

Payout ready: payment-service emits `payout-ready-changed (restaurantId, ready, occurredAt)` to its own outbox, with `restaurantId` as the Kafka key so each restaurant's events stay in order on one partition. order-service consumes it and rejects orders with 409 `RESTAURANT_PAYOUT_NOT_READY`. A restaurant with no cache row counts as not ready. Events with an `occurredAt` older than the one already cached are ignored.

Split on initialize: pass the restaurant's active primary subaccount, bearer: "account", and transaction_charge = delivery fee − delivery discount + service fee + half the estimated Paystack fee + outstanding vendor debts (capped so the vendor's share never goes below zero; any remainder carries over). Estimated Paystack fee = 1.5% + ₦100 (no ₦100 under ₦2,500), capped at ₦2,000, stored as admin-editable settings. After verification, record the actual fee. Meal Move absorbs any difference from the estimate; the vendor always loses exactly half the estimate.

Settlement: Paystack confirmed that subaccount balances settle on the next business day, so a vendor's payment on Monday is available in their bank on Tuesday.

Part 3: refunds and the vendor ledger

Consume order-service's refund-requested. Call Paystack's refund API, store refunds (REFUND_PENDING → REFUNDED/FAILED), retry with backoff, and after 5 failures alert SUPERADMIN + FINANCE. Publish refund-completed.
Vendor ledger entries. With `bearer: "account"` the vendor's subaccount receives `X - T` on the split and Meal Move pays the Paystack fee `F` out of its `T` share. On a refund the customer gets the full `X` back from the main balance, so the vendor-owed share on the split is always `X - T`; the fee `F` is a Meal Move cost either way. Reason-by-reason: rejection → vendor owes `X - T + F` (their share plus the fee, since the vendor is at fault and repays both); customer cancel in PLACED and late payments → vendor owes `X - T` (just their share; Meal Move absorbs the fee); forfeited payments → no refund, recorded only. Paystack does not return the transaction fee on refund, so whoever bore the fee loses it whether or not the payment is later refunded.
Refunds are paid from our main Paystack balance, which Paystack confirmed covers the full refund even after the subaccount's share has settled. mealmove.payments.refund-debits defaults to MAIN_ACCOUNT. On a split refund the vendor share goes into the vendor ledger as debt and is recovered through transaction_charge on later orders, subject to the per-order cap in the next paragraph. (The SUBACCOUNT branch is kept only in case Paystack later adds a way to refund straight from the subaccount; nothing in the code expects it.)

Decide a per-order cap on vendor-debt recovery (e.g. at most half the vendor's share) so a vendor never cooks for free. The cap lives in the fee-settings table (same PATCH flow) and is applied in SplitCalculator: any debt above the cap-of-the-current-order carries over to the next order rather than draining the vendor's whole share. Current Part 2 behaviour is "recover as much debt as fits" (capped only by the order total, with everything else as carry_over) because Part 3 hasn't landed; make the behaviour match this rule when the ledger ships.

Backup scan responsibilities (the step g scheduler, picking up where webhooks failed):
- Refunds queued for retry (REFUND_PENDING with next_retry_at due) → re-run through RefundExecutor.
- ON_HOLD refunds older than 24h since last_alerted_at → re-alert SUPERADMIN + FINANCE.
- Refunds stuck in REFUND_PROCESSING for more than 30 minutes → call Paystack GET /refund/{id} and apply the current status (markRefunded or markFailed) so a missed refund.processed/failed webhook never leaves a refund hanging. Needs an amount-match check on the Paystack response, same as the webhook path.
- Dangling debt reservations on attempts that are no longer live → release or reverse per step e's rules.

Step i live checks (test-mode run, once the service is running):
- Confirm Paystack's behaviour on a zero-share split: if a split with subaccount share = 0 is rejected, MIN_VENDOR_SHARE_KOBO in PaymentService stays at 100; if accepted, the cushion can be dropped and the comment updated.
- Fire two initializes in parallel for the same order, then two initializes in parallel for two orders at the same restaurant. Check that there's one attempt per order (no attempt_no gaps for the same order) and that reserved_kobo never goes above outstanding_kobo on any vendor debt.

Part 4: riders (P5)

Rider payout accounts follow the same rules as restaurants (up to 2, name match or admin review with the code), using Paystack transfer recipients instead of subaccounts.
Rider ledger: credit the full delivery_fee when an order reaches DELIVERED. The rider id will come from Dispatch, so build and test the ledger with a test event for now.
Schedules: WEEKLY (default, Sunday 00:05 Lagos, Meal Move pays the fee), MONTHLY (last day of the month 00:05, Meal Move pays), DAILY (00:05, the rider pays), ON_REQUEST (minimum ₦1,000; the rider pays unless it's on or after the start of the 7th day since their last payout, then Meal Move pays). Scheduled payouts have no minimum, but are skipped (with the balance carried over) when the balance doesn't cover a rider-paid fee.
GET /api/v1/payouts/withdrawal-preview: balance, estimated fee, who pays it, the amount the rider will receive, and the date from which it becomes free. The fee estimate comes from an admin-editable transfer_fee_bands table; the rider never pays more than the estimate shown.
Transfers with unique references, confirmed by webhook (transfer.success/failed/reversed). A failure goes back to the ledger and the rider is notified.

Part 5: reconciliation and alerts (P6)

Daily at 06:00 Lagos: compare Paystack's transactions, refunds and transfers with our records, and email a report to SUPERADMIN + FINANCE (template DAILY_RECONCILIATION_REPORT), listing mismatches clearly.
GET /api/v1/payments/admin/reports/...: SUPERADMIN or FINANCE only.
Alerts (ADMIN_ALERT) to SUPERADMIN + FINANCE for: refund failed 5 times, transfer failed, a payment amount mismatch, a webhook signature failure spike.
Paystack down at initialize → 503 PAYMENT_PROVIDER_UNAVAILABLE, no automatic retry. The 20-minute order window stays as it is.

New notification templates: REFUND_ISSUED, RIDER_PAYOUT_SENT, RIDER_PAYOUT_FAILED, ADMIN_ALERT, DAILY_RECONCILIATION_REPORT.

Go-live checklist (Paystack dashboard + Integration API, do these before enabling live keys)

- Enable manual settlement on our main account, so the Paystack balance stays available to fund refunds and rider transfers instead of auto-sweeping to the bank.
- Set the account-wide Session Timeout to 20 minutes via the Integration API (https://paystack.com/docs/v2/api/integration), matching the order window's length. A link created late in the window can still be paid after the order is cancelled; the automatic late-payment refund covers that. Possible later improvement: wait for an in-flight payment to resolve before cancelling the order, so a customer who pays in the last few seconds isn't refunded moments later.
- Disable the transfer OTP for rider payouts only together with: IP whitelisting of the payment-service host in the Paystack dashboard, a modest balance float so one misdirected transfer can't drain the account, and transfer email alerts to SUPERADMIN + FINANCE. Never any one of those on its own.
- Complete Paystack compliance (business profile, BVN, settlement bank) so live keys are issued; keep the live `PAYSTACK_SECRET_KEY` out of git and out of logs (same rule as test mode).

Add to CLAUDE.md

Frontend TODO: show a bold "Key terms" box before vendors accept the agreement, listing every item the vendor is signing up to: next-business-day settlement; 50% of Paystack's transaction fee; the rejection fee (vendor bears the full Paystack fee when they reject an order); forfeited payments (customer cancels an ACCEPTED order, no refund); and that the vendor share of refunded orders is deducted from future payouts (recovered through transaction_charge on later orders, up to the per-order cap). Vendor dashboard: "Earned today: ₦X, paid out tomorrow." Rider withdrawal confirmation screen using the preview. A "refunds can take a few business days" message.
Known open items: per-order cap on vendor-debt recovery (land with Part 3). Rider earnings wait for Dispatch. Saved cards for one-tap payment come later.
Start with the prerequisites, then Part 1. Plan first.

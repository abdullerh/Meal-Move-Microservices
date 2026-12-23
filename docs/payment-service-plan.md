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

Payout accounts exactly per P4: up to two per restaurant, OWNER only, the account name resolved through Paystack. Payout accounts and every Paystack call live in payment-service (`payment_db`); vendor-service never gains a Paystack dependency or holds the secret. Payment-service checks ownership by calling vendor-service with the caller's own bearer, outside any transaction. The owner's name for the match comes from the JWT `full_name` claim, never the request body - the invariant is that auth-server has no endpoint to edit `full_name`. Normalise both sides and match as an order-independent word set (strip diacritics, lowercase, collapse whitespace), since banks often return the surname first.

Submission always creates a Paystack subaccount, matched or not. Store only `bank_code`, `account_last4`, `account_name`, `subaccount_code` and status - never the full account number. On a name match the row is `ACTIVE`; on a mismatch it is `PENDING_ADMIN_REVIEW`. Unapproved subaccounts are never used in a split. Admin approval only flips the status - the Paystack subaccount already exists. On rejection, deactivate the subaccount on Paystack (PUT /subaccount/{code} with `active:false`) outside the transaction; a failure is logged and retried by Part 5's reconciliation.

Replacing an account also needs admin review. A `PENDING_ADMIN_REVIEW` row of kind `REPLACEMENT` does NOT count toward the two-account cap. The 6-digit code (hashed, 30-minute expiry, max 5 tries) is sent to the owner through notification-service (PAYOUT_CHANGE_REQUESTED); the admin calls the owner's verified Meal Move phone number, and POST .../approve takes the code plus a call note. Instant switching between the two verified accounts, applying to new payments only. Owner notified by in-app, email and SMS on every change. Add PayoutChangeRequestedEvent to the outbox delete-after-send list.

Two-account cap. The insert transaction locks the restaurant's row (SELECT … FOR UPDATE on a `restaurant_payout_locks` table) then recounts (ACTIVE | PENDING_ADMIN_REVIEW, excluding REPLACEMENT-kind requests). If the cap would be exceeded at that moment, reject with 409 PAYOUT_ACCOUNTS_LIMIT and deactivate the subaccount that was already created on Paystack - outside the transaction.

Removal rules. Removal needs admin review; the account stays ACTIVE until approved. Removing the primary promotes the other ACTIVE account. Removing the only account is allowed after review and sets `payout_ready=false`. Removed rows keep their history row with status `REMOVED` - no hard delete.

Fee settings table lives in `payment_db`. PATCH is SUPERADMIN-only. FINANCE can read settings and history.

Payout ready: payment-service emits `payout-ready-changed (restaurantId, ready, occurredAt)` to its own outbox, with `restaurantId` as the Kafka key so each restaurant's events stay in order on one partition. order-service consumes it and rejects orders with 409 `RESTAURANT_PAYOUT_NOT_READY`. A restaurant with no cache row counts as not ready. Events with an `occurredAt` older than the one already cached are ignored (out-of-order delivery is possible).

Split on initialize: pass the restaurant's active primary subaccount, bearer: "account", and transaction_charge = delivery fee − delivery discount + service fee + half the estimated Paystack fee + outstanding vendor debts (capped so the vendor's share never goes below zero; any remainder carries over). Estimated Paystack fee = 1.5% + ₦100 (no ₦100 under ₦2,500), capped at ₦2,000, stored as admin-editable settings. After verification, record the actual fee. Meal Move absorbs any difference from the estimate; the vendor always loses exactly half the estimate.

Part 3: refunds and the vendor ledger

Consume order-service's refund-requested. Call Paystack's refund API, store refunds (REFUND_PENDING → REFUNDED/FAILED), retry with backoff, and after 5 failures alert SUPERADMIN + FINANCE. Publish refund-completed.
Vendor ledger entries: rejection → vendor owes the full Paystack fee; customer cancel in PLACED and late payments → Meal Move pays the fee; forfeited payments → no refund, recorded only.
Pending Paystack's answer: whose balance a split refund comes from. Put this behind a config flag mealmove.payments.refund-debits = MAIN_ACCOUNT (default) | SUBACCOUNT. With MAIN_ACCOUNT, record the refunded vendor share as vendor debt, recovered through transaction_charge on later orders.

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

Add to CLAUDE.md

Frontend TODO: show a bold "Key terms" box before vendors accept the agreement (next-business-day settlement, 50% of Paystack's fee, rejection fee, forfeited payments). Vendor dashboard: "Earned today: ₦X, paid out tomorrow." Rider withdrawal confirmation screen using the preview. A "refunds can take a few business days" message.
Known open items: waiting on Paystack's answers (whose balance a split refund comes from; whether the fee is returned on refund; subaccount settlement schedule; checkout link expiry; keeping a balance for transfers, and disabling the transfer OTP for API transfers). Rider earnings wait for Dispatch. Saved cards for one-tap payment come later.
Start with the prerequisites, then Part 1. Plan first.

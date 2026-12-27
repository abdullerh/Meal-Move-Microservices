# Meal Move — project briefing for Claude Code

Meal Move is a food-delivery platform (Nigeria) built as Spring Boot microservices in one Maven multi-module repo.
I'm learning as I build: explain what code does and how it connects to other classes, briefly.

## How I want you to work
- Give exact code, not vague advice. For small changes, show only the changed class/method (fewest tokens). For big multi-file changes, write the files.
- Answer one-word questions in one word.
- Be honest about uncertainty — say "I'm not sure" and verify against official docs instead of guessing. Several past bugs came from confidently wrong config syntax.
- Review for real bugs (security, correctness) before calling something done. Flag cross-service gaps explicitly.
- Keep the 8 fallacies of distributed computing in mind (network unreliable, latency non-zero, etc.).
- Get it working first; performance tuning later.

## The 10 Dos — always
1. **Plan before writing code.** For any non-trivial task, explore the relevant code and present a short written plan before touching files.
2. **Prove every claim with fresh output.** Before saying something is fixed or passes, run the build/tests now (`mvn -pl <module> verify` or the relevant test) and read the actual exit code and failure count.
3. **State assumptions; ask when uncertain.** If requirements are ambiguous, stop and present options instead of guessing.
4. **Make surgical, minimal changes.** Edit only the lines the current request needs.
5. **Test first.** Write or update a failing test before the implementation, so the test suite is the objective check.
6. **Push back on bad ideas.** Disagree when my request is flawed, and suggest a simpler alternative.
7. **Fix root causes, not symptoms.** Find why it broke; no temporary patches or workarounds.
8. **Match existing conventions.** Follow this repo's architecture, package layout, naming and style (Lombok builders, records for DTOs, `GlobalExceptionHandler` + `ApiError`, etc.), even if you'd normally write it differently.
9. **Hypothesis before debugging.** State what you think is broken and why before editing anything.
10. **Small, sequential steps.** Break big tasks into small verifiable steps and pause for my review before committing or moving to the next stage.
11. **Smoke-boot after schema or entity changes.** Whenever a Flyway migration or JPA entity changes, start that service once against the local Postgres (`ddl-auto: validate`) and confirm `/actuator/health` is UP before committing. Unit tests with mocks don't catch schema mismatches.

## The 10 Don'ts — never
1. **Don't claim "done" without verification.** No "tests should pass now", and no relying on results from earlier in the session.
2. **Don't make silent decisions.** Never change API contracts, endpoint paths, file paths, DB schemas/migrations, Kafka topics/event shapes or architectural patterns without telling me first.
3. **Don't touch unrelated code.** No cleanup, reformatting or refactoring of code that isn't part of the task.
4. **Don't thrash in loops.** If a fix fails twice, stop, explain what you tried, and ask me.
5. **Don't silence errors.** No `@SuppressWarnings` to hide real problems, no `@Disabled` or deleted tests, no `-DskipTests`, no swallowed exceptions to make the build green.
6. **Don't add unrequested features.** No extra helpers, abstractions or bonus endpoints beyond what I asked.
7. **Don't add dependencies without approval.** Ask before adding anything to a `pom.xml`.
8. **Don't expose or hardcode secrets.** No plaintext credentials, keys or tokens in code or logs; use `${ENV_VAR:dev-default}` references. Never log JWTs or passwords.
9. **Don't run destructive commands or auto-commit.** No deleting files, `git reset --hard`, force-pushes, dropping databases or committing without my explicit approval. Never edit an already-applied Flyway migration — add a new one.
10. **Don't guess business logic.** Never invent domain rules, compliance requirements or edge-case behaviour that isn't documented here or in the code — ask me.

## Stack
- Java 23 (not 25 — my environment), Spring Boot 4.1.0, Spring Cloud 2025.1.2, Maven, Lombok
- Spring MVC everywhere (blocking), incl. Spring Cloud Gateway Server **MVC** (not reactive)
- PostgreSQL 17, one DB per service: auth_db, vendor_db, order_db, payment_db, customer_db, dispatch_db. Dev creds: `mealmove` / `mealmove_dev`
- Flyway migrations, `ddl-auto: validate`
- Kafka 4 in KRaft mode (no Zookeeper), Kafka UI on :8090. Spring Kafka 4 uses `JacksonJsonSerializer`/`JacksonJsonDeserializer` (Jackson 3) — keep this consistent across services
- MinIO (S3-compatible, AWS SDK v2) for documents via presigned URLs
- Infra: `infra/docker-compose.yml`

## Services and ports
| Service | Port | Status |
|---|---|---|
| gateway | 8080 | done |
| auth-server | 8081 | done |
| vendor-service | 8082 | done |
| order-service | 8083 | done (with known gaps below) |
| payment-service (Paystack) | 8084 | next / not built |
| notification-service | 8085 | done (with known gaps below) |
| dispatch-service | — | not built |
| customer-experience-service | — | not built |

## Dev inbox
- Mailpit runs via `infra/docker-compose.yml`: SMTP on `localhost:1025`, web inbox + REST API at http://localhost:8025. In dev, both email and SMS notifications go here (SMS arrives as an email with subject `[SMS] +234…`).

Service URLs come from env vars with localhost defaults, e.g. `${VENDOR_SERVICE_URL:http://localhost:8082}`. No Eureka/Consul — one instance per service, Docker Compose DNS later. Don't add service discovery unless I ask.

## Design decisions (don't undo without asking)
- **Auth**: JWT signed with RSA, JWKS at `/.well-known/jwks.json`. Every service is a resource server; `roles` claim → `ROLE_*` authorities.
- **Roles**: CUSTOMER, VENDOR, RIDER, ADMIN, SUPERADMIN. Tables: users, users_role (join), roles, role_audit_log (append-only, trigger-enforced).
- SUPERADMIN is widened explicitly (`hasAnyRole('ADMIN','SUPERADMIN')`), NOT via RoleHierarchy.
- Refresh tokens: hashed, rotated every use, token families with reuse detection. Vendor/admin refresh lifetime = 1 day. Failed logins: lock after 4.
- Role/suspension changes take effect on next token refresh.
- Vendors and riders apply for their role and wait for admin approval (verification_requests). Levels: BASIC (small vendors, e.g. students without CAC/health certificate) and STANDARD (registered businesses).
- Riders: no vehicle registration needed. MOTORCYCLE riders need only NIN; CAR riders also need a driver's licence.
- Agreements: vendors are liable for food spoilage not caused by the rider; riders liable when at fault. Applicants must read current terms (public `GET /api/v1/agreements/current/{type}`).
- Restaurant staff: owners add staff without extra checks. Ownership checks use `@PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")` / `isOwner`.
- Every SecurityConfig uses `.anonymous(AbstractHttpConfigurer::disable)` (stateless; prevents anonymous tokens passing `.authenticated()`).
- Gateway: Resilience4j circuit breakers per route (nested YAML form: `- name: CircuitBreaker` / `args: {name, fallbackUri: forward:/fallback/...}`), `/fallback/**` is `permitAll`, FallbackController returns 503 JSON.
- Service-to-service HTTP: `RestClient`, forwarding the caller's own Bearer token (no service credentials yet).
- Kafka for async events; REST for synchronous queries.
- Each service has a `GlobalExceptionHandler` returning `ApiError`; include a handler for `MethodArgumentTypeMismatchException` (→ 400).
- **Zones**: All zones deliver 07:00–22:30 by default; admins can still change a single zone's hours.
- **Payouts**: payout accounts and every Paystack call live in payment-service (`payment_db`). Only payment-service holds the Paystack secret. Ownership is verified by calling vendor-service with the caller's own bearer, outside any transaction. No service credentials. Owner's name for Paystack-name-match comes from the `full_name` JWT claim, never the request body — relies on the invariant that **auth-server has no endpoint to edit `full_name`**; if one is ever added it must stop an owner changing their name to match someone else's bank account before merging.
- **Paystack test mode**: Paystack support advised that test-mode subaccount creation needs their test account **1000000001** at bank code **057**, and the retry on 2026-12-27 confirmed it — HTTP 201, subaccount created with resolved account name **"QA TEST"**. Real-number attempts return 403 "cannot add subaccount". Use the fake Paystack profile (`paystack-local`) for broader flows; real test mode is useful only for verifying the subaccount call itself (its resolved name will never match a real owner, so expect the admin-review path).
- **Payout confirmation** gates every new, replacement and removal payout account on a 6-digit code sent **only by SMS** to the owner's verified phone (notification-service's directory, populated from auth-server registration — never from the request body). Email and in-app are deliberately excluded for this one template so a stolen login can't read the code. Other payout notifications (hold started, cancelled, approved, rejected, removed) still go on all channels. Confirmed accounts beyond the restaurant's first serve a 24-hour hold before becoming usable.
- **Phone-change invariant**: auth-server has no endpoint to edit `phone`. Any future phone-change feature must work in one of two ways. (a) Old number works: OTP to both old and new numbers, then block payout-account changes for 72h. (b) Old number lost: OTP to the new number + OTP to the verified email + admin identity check (in person or video call), then block payout-account changes for 7 days, alerting the email and both numbers. Existing ACTIVE payout accounts keep working throughout. Support should first suggest recovering the same number from the network provider with the owner's NIN.

## Known open items
1. order-service: RIDER status updates have no per-order check yet — needs Dispatch's rider-assignment data.
2. auth-server generates a new RSA signing key on every restart, which logs everyone out. Before deployment, load the key from a secret (env var or file) so it survives restarts.
3. vendor-service: a VENDOR REVOKED event is currently skipped; revoking the role should remove or downgrade the vendor profile and badge.
4. Kafka consumers drop malformed messages with a WARN; add a dead-letter topic before launch.
5. auth-server doesn't publish a contact-changed event; if a user changes their email or phone, notification-service's directory goes stale.
6. Part 3 must scan for unrefunded late payments, not rely only on `refund-requested` messages (Kafka retention). The source of truth is `payment_attempts.needs_refund=true` plus order-service's `payment_status=REFUND_PENDING`; a scheduled reconciler should pick up rows whose Kafka event was lost or arrived before the consumer was ready.
7. After stopping a service on Windows, check its port is free and kill the leftover `java.exe` if needed. The harness's `TaskStop` on Git Bash does not reliably reap native `java.exe` children; always verify with `Get-NetTCPConnection -LocalPort <port>` (or `netstat -ano | findstr :<port>`) and `Stop-Process -Id <pid> -Force` the owner when it's still bound.
8. A real SMS provider is required before launch: payout confirmation depends on it. Mailpit catches dev SMS, but the 6-digit codes that gate every new, replacement and removal payout account must reach a real handset in production.

## Frontend TODO
- Show a 20-minute payment countdown on checkout, using `OrderResponse.paymentExpiresAt` (server-side source of truth; frontend only displays it).
- Before cancelling an `ACCEPTED` order, show a clear warning that the customer won't get their money back. Also explain the cancellation policy at checkout. The cancel endpoint requires `?confirmForfeit=true` once the order is `ACCEPTED`; without it the server returns 409 `FORFEIT_CONFIRMATION_REQUIRED` so a mistaken tap can never cost money.
- Notify vendors and staff when an order is rejected, and who rejected it. Use `GET /api/v1/orders/restaurants/{restaurantId}/history` (any staff member) — it includes `changedBy`, `changedByRole`, and `reason`.
- Give vendors a pause button with 15/30/60-minute options and a visible "Paused until 8:40pm" banner. Backing endpoints: `PATCH /api/v1/restaurants/{id}/pause?minutes=15|30|60` and `PATCH /api/v1/restaurants/{id}/resume`. Gate "take new order" UI on `RestaurantResponse.acceptingOrders`, not `open`.
- The "This wasn't me" link in payout-hold SMS/email opens a page with a Cancel button that sends the `POST /api/v1/payouts/cancel-hold/{token}`. **Never cancel on page load:** link previews in WhatsApp and email would trigger it and burn the single-use token.
- Restaurant listings must show "Not taking orders yet" for restaurants that aren't payout-ready. vendor-service should consume `payout-ready-changed` for this before launch.

## Build order
infra → auth-server → gateway → vendor-service → order-service → notification-service → **payment-service (next)** → dispatch-service → customer-experience-service

## Payment-service plan
The full multi-part plan for payment-service (prerequisites + 5 parts, Paystack test mode, port 8084) lives at [`docs/payment-service-plan.md`](docs/payment-service-plan.md). Read it before touching payment-service code.

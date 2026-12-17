# Gateway / NGINX implementation report

Date: 2026-12-17
Scope: staging ingress for the Bus Booking backend.

## Architecture

```text
Client / Postman
  -> HTTPS :8443 (published host port)
  -> NGINX gateway (TLS termination, request limits, request ID)
  -> backend:8085 on the private ingress network
  -> PostgreSQL and Redis on the internal data network
```

The staging Compose file publishes the NGINX gateway on loopback HTTPS and Mailpit's HTTP API on loopback for the synthetic business probe. Mailpit joins the internal data network for SMTP plus a dedicated `probe_access` bridge network for the host-only probe API; it does not join the NGINX ingress network. The backend has no host port and joins the ingress and internal data networks. PostgreSQL and Redis join only the internal data network. Redis serves the short-lived catalog read cache; the staging profile shares authentication rate-limit state through PostgreSQL (`AUTH_RATE_LIMIT_SHARED=true`). Neither data service is published on a host port.

NGINX owns edge concerns: TLS 1.2/1.3, a 64 KiB request body cap, a 10 second client body timeout, per-client-IP request limiting (30 requests/second, burst 60), upstream connect/send/read timeouts, and overwrite of forwarded client/protocol headers. Spring remains responsible for JWT, role, ownership, and application CORS policy. The gateway clears untrusted `Forwarded` and forwarded host/port headers and replaces `X-Forwarded-For` with the immediate peer address. The backend trusts forwarded headers only from the gateway's fixed staging address.

## Changes in this work

Updated `deploy/nginx/staging.conf` to:

- Generate `X-Request-ID` at the gateway, return it to the caller, and pass the same value to the backend.
- Add `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, and HSTS on TLS responses.
- Keep those security headers on the custom rate-limit response, which uses a named location with its own `add_header` directives.
- Hide the backend's copies of those headers on proxied responses so callers receive one authoritative value rather than duplicates.
- Disable the NGINX version token and set an explicit upstream send timeout of 30 seconds.

Updated `.github/workflows/security.yml` staging smoke checks to run `nginx -t` inside the gateway container; assert exactly one copy of each gateway security header on a normal API response; check allowed and rejected CORS origins through the gateway; check headers on the proxied authentication-quota 429; and send a parallel safe catalog burst to verify NGINX itself returns 429 with `Retry-After` and security headers.

Added the missing Redis service to `compose.staging.yaml` and pointed both backend replicas at it. The initial `/api/trips` probe returned 500 because the staging stack lacked the Redis instance required by `TripSearchReadCache`; after adding Redis with a health check and making the backends wait for it, the probe returned 200.

Added `scripts/business_probe.py` for a repeatable synthetic registration, Mailpit OTP, email verification, login, and authenticated profile flow through the HTTPS gateway. The script validates response status/body and gateway headers, keeps OTP/JWT out of output, and restricts both service URLs to localhost. `compose.staging.yaml` publishes only Mailpit's HTTP API on `127.0.0.1:8027` for OTP retrieval; SMTP stays on the internal network. A dedicated bridge network lets Docker Desktop publish the loopback port without attaching Mailpit to the NGINX ingress network. CI configures SMTP to use Mailpit and runs the same probe against its ephemeral staging stack.

HSTS is appropriate here because this server listens only on HTTPS. The API does not set a Content-Security-Policy at the proxy because it serves API responses rather than a browser-rendered application; CORS allowlisting remains in Spring and is configured with `CORS_ALLOWED_ORIGINS`.

## Verification matrix

| Check | Expected result | Status |
|---|---|---|
| Compose config resolves | No missing variables or invalid Compose configuration | Passed with local-only placeholder variables (`docker compose ... config --quiet`) |
| Local TLS certificate | SAN includes `localhost` and `127.0.0.1`; private key parses | Passed with OpenSSL 3.2.4 |
| Staging services | PostgreSQL and Redis healthy; two backends and gateway running | Passed; rechecked 2026-12-17: two backends, gateway, PostgreSQL, Redis, and Mailpit Up/healthy |
| NGINX config test (`nginx -t`) | Syntax valid with mounted certificate/key | Passed locally; rechecked 2026-12-17; also added to CI smoke job |
| `GET /api/trips` through HTTPS | Backend response through gateway; request ID and security headers present | Passed; rechecked 2026-12-17: HTTP 200 through local HTTPS gateway |
| Synthetic business probe | Register via NGINX, receive OTP in Mailpit, verify email, login, and read `/api/auth/me`; no credentials printed | Passed three times locally on 2026-12-17 with two backend replicas; latest rerun verified Flyway V22 and a verified synthetic USER in staging DB; also added to CI staging smoke |
| CORS through gateway | Allowlisted origin is echoed; non-allowlisted origin is rejected | Passed: allowed 200 with ACAO; rejected 403 without ACAO |
| Unknown public path and `/v3/api-docs` | 404 at gateway | Passed: `/v3/api-docs` returned 404 |
| Request larger than 64 KiB | 413 | Passed: 65,537-byte request returned 413 |
| Login burst beyond application quota | 429 with `Retry-After` and gateway security headers | Passed locally via IPv4: 10 requests returned 401, request 11 returned 429 with `Retry-After` and gateway headers; also covered in CI |
| NGINX per-IP edge quota | 429 from NGINX's `limit_req` with security headers and `Retry-After` | Added to CI using 120 parallel read-only catalog requests; local parallel curl attempt failed TLS before sending requests due Windows Schannel credential errors |
| Spoofed forwarding headers | Backend sees gateway-overwritten client address/protocol values | Not run |
| Backend/database/cache host port exposure | No published host ports for backend, PostgreSQL, or Redis; Mailpit API loopback-only | Passed in Compose configuration; only NGINX HTTPS and loopback Mailpit API publish host ports |

## Local execution notes

The Compose model check passed with a local-only env file. The rendered model keeps backend, PostgreSQL, and Redis off host ports, publishes NGINX on `8443`, and publishes only the Mailpit HTTP API on loopback `8027`; Mailpit uses the dedicated `probe_access` bridge for this probe port and the data network remains internal. A seven-day self-signed localhost certificate and private key were generated under ignored `dev-certs/`; `.env.staging.local` holds random local-only DB/JWT/OTP values and is ignored by Git. Staging SMTP defaults to local Mailpit (`mailpit:1025`, auth/STARTTLS disabled); no external mail provider is contacted. The business probe passed three times locally on 2026-12-17; the latest run again confirmed registration, OTP delivery, verification, login, authenticated profile, and safe output. Flyway is at V22, and the staging database contains three verified synthetic `example.invalid` users from these probe runs. To rerun staging:

```powershell
$env:SMTP_HOST = "mailpit"
$env:SMTP_PORT = "1025"
$env:SMTP_AUTH = "false"
$env:SMTP_STARTTLS = "false"
$env:SMTP_FROM = "no-reply@example.invalid"
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml config --quiet
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml up -d --build --scale backend=2
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml ps
py -3 scripts/business_probe.py --base-url https://localhost:8443 --mailpit-url http://127.0.0.1:8027 --ca-cert dev-certs/fullchain.pem
```

Use Postman with `https://localhost:8443/api/trips` (or `https://127.0.0.1:8443/api/trips`), trusting the local self-signed certificate for the test. Confirm the response has `X-Request-ID`, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`, and `Strict-Transport-Security`. Runtime checks passed for NGINX syntax, HTTPS catalog response, CORS allow/reject, docs denial, the 413 body limit, and the application login quota. On 2026-12-16 the running Compose stack was rechecked: both backends and gateway were Up, PostgreSQL and Redis were healthy, `nginx -t` passed, and the IPv4 HTTPS catalog request returned 200. The business probe is implemented and included in CI; local execution and a remote GitHub Actions result have not yet been recorded. The only existing gateway quota check still unverified locally is NGINX per-IP saturation; the Windows parallel curl client failed TLS before sending requests. CI includes a Linux saturation check, plus the shared auth limiter and replica-image assertions.

## Deployment boundary

The fixed ingress subnet and gateway IP must stay aligned with `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES`. If another load balancer is placed in front of NGINX, configure and restrict trusted real-client-IP sources before relying on per-IP quota; do not trust arbitrary client-supplied forwarding headers.

## Follow-up architecture and business recommendations

These are recommendations for the project backlog, not changes included in this gateway implementation. The source already has PostgreSQL-backed seat holds and idempotent booking creation (`BookingService`, `Booking`, migration V17), a hold-expiry scheduler, and a PostgreSQL outbox for confirmation email (migration V18). No payment adapter or payment state exists in the current source; booking states are `PENDING`, `CONFIRMED`, `CANCELLED`, and `EXPIRED`.

| Priority | Recommendation | Why it fits this bus-ticket system | First deliverable |
|---|---|---|---|
| 1 | Define and implement a payment lifecycle before integrating a real payment provider | A booking hold currently exists, but payment authorization, success/failure, refund, and provider callbacks are not modeled. This is the main missing business boundary for a sellable booking flow. | Document transitions and expiry/refund policy; add a `Payment` model/table and provider port; make callbacks idempotent and reconcile provider state. Keep provider secrets outside Compose files and logs. |
| 2 | Harden seat-hold and booking confirmation behavior under concurrent load | Seat allocation is the core invariant: two customers must never receive the same seat, expired holds must release capacity, and retries must not create duplicate bookings. Existing locks, unique seat rows, idempotency, and expiry scheduler provide a good base. | Add integration/load scenarios for same-seat races, duplicate idempotency keys, scheduler overlap across two replicas, and payment callback arriving at hold expiry. Verify database constraints are the final guard. |
| 3 | Make the confirmation outbox observable and bounded | The outbox uses `SKIP LOCKED` and a two-minute lease, but repeated SMTP failures keep becoming eligible; there is no visible terminal/dead-letter state or operator view in the current table. | Add capped exponential retry, last-error category, terminal failure state, metrics/alerting, and a safe resend operation. Never log OTPs, tokens, or full payment credentials. |
| 4 | Add operational health and graceful shutdown for the gateway stack | Current Compose readiness covers PostgreSQL and Redis; gateway health and backend application readiness should also be visible to operators. Two replicas are useful locally but do not provide production availability without an orchestrator and persistent external services. | Add NGINX health check and backend readiness/liveness probes; document startup, shutdown, backup/restore, and what happens when Redis is unavailable. Decide explicitly whether cache failure should fail reads or fall back to PostgreSQL. |
| 5 | Turn gateway guarantees into repeatable CI assertions | The workflow already has staging smoke checks. The local Windows client could not run the high-parallel TLS quota probe, and GitHub Actions has not yet been observed for this run. | Run the workflow on GitHub; ensure edge-quota, auth-quota, header, CORS, request-size, and forwarded-header tests pass on Linux. Keep assertions independent of unstable client IP/IPv6 behavior. |

For a student project, complete items 1 and 2 as the main business/architecture extension, then item 3 as a reliability extension. Treat production deployment, Kubernetes, a message broker, and microservices as later scale choices; the current modular Spring application with PostgreSQL is appropriate until measured load or team boundaries justify those costs.

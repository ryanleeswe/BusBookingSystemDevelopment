# Gateway / NGINX implementation report

Date: 2026-12-16
Scope: staging ingress for the Bus Booking backend.

## Architecture

```text
Client / Postman
  -> HTTPS :8443 (published host port)
  -> NGINX gateway (TLS termination, request limits, request ID)
  -> backend:8085 on the private ingress network
  -> PostgreSQL and Redis on the internal data network
```

The staging Compose file publishes only the gateway. The backend has no host port and joins the ingress and internal data networks. PostgreSQL and Redis join only the internal data network. Redis serves the short-lived catalog read cache; the staging profile shares authentication rate-limit state through PostgreSQL (`AUTH_RATE_LIMIT_SHARED=true`). Neither data service is published on a host port.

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

HSTS is appropriate here because this server listens only on HTTPS. The API does not set a Content-Security-Policy at the proxy because it serves API responses rather than a browser-rendered application; CORS allowlisting remains in Spring and is configured with `CORS_ALLOWED_ORIGINS`.

## Verification matrix

| Check | Expected result | Status |
|---|---|---|
| Compose config resolves | No missing variables or invalid Compose configuration | Passed with local-only placeholder variables (`docker compose ... config --quiet`) |
| Local TLS certificate | SAN includes `localhost` and `127.0.0.1`; private key parses | Passed with OpenSSL 3.2.4 |
| Staging services | PostgreSQL and Redis healthy; two backends and gateway running | Passed after adding Redis to staging |
| NGINX config test (`nginx -t`) | Syntax valid with mounted certificate/key | Passed locally and added to CI smoke job |
| `GET /api/trips` through HTTPS | Backend response through gateway; request ID and security headers present | Passed: HTTP 200; request ID and all configured headers present exactly once |
| CORS through gateway | Allowlisted origin is echoed; non-allowlisted origin is rejected | Passed: allowed 200 with ACAO; rejected 403 without ACAO |
| Unknown public path and `/v3/api-docs` | 404 at gateway | Passed: `/v3/api-docs` returned 404 |
| Request larger than 64 KiB | 413 | Passed: 65,537-byte request returned 413 |
| Login burst beyond application quota | 429 with `Retry-After` and gateway security headers | Added to CI; not run locally |
| NGINX per-IP edge quota | 429 from NGINX's `limit_req` with security headers and `Retry-After` | Added to CI using 120 parallel read-only catalog requests; local parallel curl attempt failed TLS before sending requests due Windows Schannel credential errors |
| Spoofed forwarding headers | Backend sees gateway-overwritten client address/protocol values | Not run |
| Backend/database/cache host port exposure | No published host ports for backend, PostgreSQL, or Redis | Passed in rendered Compose model; gateway alone publishes host port 8443 and the data network is internal |

## Local execution notes

The Compose model check passed with a local-only env file. Its rendered model confirms that only NGINX publishes host port 8443, backend and data services have no published ports, and the data network is internal. Windows reports approximately 79.5 GB free on D:, so disk capacity is not the blocker. Earlier Docker CLI calls hung, but the user's PowerShell confirmed the `desktop-linux` engine and staging was started from that shell. A seven-day self-signed localhost certificate and private key were generated under ignored `dev-certs/`; `.env.staging.local` holds random local-only DB/JWT/OTP values, a local CORS allowlist entry, and placeholder SMTP credentials and is ignored by Git. The placeholder SMTP host is intentionally invalid, so email delivery flows are outside this gateway smoke setup. To rerun staging:

```powershell
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml config --quiet
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml up -d --build --scale backend=2
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml ps
```

Use Postman with `https://localhost:8443/api/trips`, trusting the local self-signed certificate for the test. Confirm the response has `X-Request-ID`, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`, and `Strict-Transport-Security`. Local runtime checks passed for NGINX syntax, HTTPS catalog response, CORS allow/reject, docs denial, and the 413 body limit. The only check still unverified locally is NGINX per-IP saturation; the Windows parallel curl client failed TLS before sending requests. CI includes a Linux saturation check, plus the shared auth limiter and replica-image assertions.

## Deployment boundary

The fixed ingress subnet and gateway IP must stay aligned with `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES`. If another load balancer is placed in front of NGINX, configure and restrict trusted real-client-IP sources before relying on per-IP quota; do not trust arbitrary client-supplied forwarding headers.

# Gateway / NGINX implementation report

Date: 2026-12-16
Scope: staging ingress for the Bus Booking backend.

## Architecture

```text
Client / Postman
  -> HTTPS :8443 (published host port)
  -> NGINX gateway (TLS termination, request limits, request ID)
  -> backend:8085 on the private ingress network
  -> PostgreSQL on the internal data network
```

The staging Compose file publishes only the gateway. The backend has no host port and joins the ingress and internal data networks. PostgreSQL joins only the internal data network. The staging profile shares authentication rate-limit state through PostgreSQL (`AUTH_RATE_LIMIT_SHARED=true`); this stack does not define a Redis service. Redis is used by the development Compose stack instead.

NGINX owns edge concerns: TLS 1.2/1.3, a 64 KiB request body cap, a 10 second client body timeout, per-client-IP request limiting (30 requests/second, burst 60), upstream connect/send/read timeouts, and overwrite of forwarded client/protocol headers. Spring remains responsible for JWT, role, ownership, and application CORS policy. The gateway clears untrusted `Forwarded` and forwarded host/port headers and replaces `X-Forwarded-For` with the immediate peer address. The backend trusts forwarded headers only from the gateway's fixed staging address.

## Changes in this work

Updated `deploy/nginx/staging.conf` to:

- Generate `X-Request-ID` at the gateway, return it to the caller, and pass the same value to the backend.
- Add `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, and HSTS on TLS responses.
- Keep those security headers on the custom rate-limit response, which uses a named location with its own `add_header` directives.
- Hide the backend's copies of those headers on proxied responses so callers receive one authoritative value rather than duplicates.
- Disable the NGINX version token and set an explicit upstream send timeout of 30 seconds.

Updated `.github/workflows/security.yml` staging smoke checks to run `nginx -t` inside the gateway container; assert exactly one copy of each gateway security header on a normal API response; check allowed and rejected CORS origins through the gateway; check headers on the proxied authentication-quota 429; and send a parallel safe catalog burst to verify NGINX itself returns 429 with `Retry-After` and security headers.

HSTS is appropriate here because this server listens only on HTTPS. The API does not set a Content-Security-Policy at the proxy because it serves API responses rather than a browser-rendered application; CORS allowlisting remains in Spring and is configured with `CORS_ALLOWED_ORIGINS`.

## Verification matrix

| Check | Expected result | Status |
|---|---|---|
| Compose config resolves | No missing variables or invalid Compose configuration | Passed with local-only placeholder variables (`docker compose ... config --quiet`) |
| Local TLS certificate | SAN includes `localhost` and `127.0.0.1`; private key parses | Passed with OpenSSL 3.2.4 |
| NGINX config test (`nginx -t`) | Syntax valid with mounted certificate/key | Added to CI smoke job; not run locally because Docker daemon is unavailable |
| `GET /api/trips` through HTTPS | Backend response through gateway; request ID and security headers present | Not run: Docker daemon unavailable |
| CORS through gateway | Allowlisted origin is echoed; non-allowlisted origin is rejected | Added to CI smoke job; not run locally |
| Unknown public path and `/v3/api-docs` | 404 at gateway | Not run |
| Request larger than 64 KiB | 413 | Not run |
| Login burst beyond application quota | 429 with `Retry-After` and gateway security headers | Added to CI; not run locally |
| NGINX per-IP edge quota | 429 from NGINX's `limit_req` with security headers and `Retry-After` | Added to CI using 120 parallel read-only catalog requests; not run locally |
| Spoofed forwarding headers | Backend sees gateway-overwritten client address/protocol values | Not run |
| Backend/PostgreSQL host port exposure | No published host ports for either service | Passed in rendered Compose model; gateway alone publishes host port 8443 and the data network is internal |

## Local execution notes

The Compose model check passed with a local-only env file. Its rendered model confirms that only NGINX publishes host port 8443, backend and PostgreSQL have no published ports, and the data network is internal. Windows reports approximately 79.5 GB free on D:, so disk capacity is not the blocker. Docker Desktop processes are present, but the `com.docker.service` Windows service is stopped; Docker CLI requests to `desktop-linux` hung, and starting the service was denied. No claim of a successful NGINX syntax test or staging smoke test is made. A seven-day self-signed localhost certificate and private key were generated under ignored `dev-certs/`; `.env.staging.local` holds random local-only DB/JWT/OTP values plus placeholder SMTP credentials and is ignored by Git. The placeholder SMTP host is intentionally invalid, so email delivery flows are outside this gateway smoke setup. Once the Docker engine responds, run:

```powershell
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml config --quiet
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml up -d --build --scale backend=2
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml ps
```

Use Postman with `https://localhost:8443/api/trips`, temporarily trusting the local self-signed certificate for the test. Confirm the response has `X-Request-ID`, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`, and `Strict-Transport-Security`. Use the existing workflow smoke checks for the 404, 413, quota, shared limiter, and replica-image assertions.

## Deployment boundary

The fixed ingress subnet and gateway IP must stay aligned with `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES`. If another load balancer is placed in front of NGINX, configure and restrict trusted real-client-IP sources before relying on per-IP quota; do not trust arbitrary client-supplied forwarding headers.

# Simulated payment implementation report

Date: 2026-12-16  
Scope: demo payment lifecycle for bus bookings; no external payment provider.

## Architecture and patterns

The payment use case lives in `PaymentService`. It depends on the `PaymentProvider` port and `PaymentRepository` port; `SimulatedPaymentProvider` and `JdbcPaymentRepositoryAdapter` are the adapters. This follows the project's Ports and Adapters layout and uses Strategy so a real provider implementation can be added later without making `PaymentService` depend on its SDK.

Flyway V22 adds a payment-attempt table, unique provider references, per-booking idempotency keys, and a partial unique index that permits only one active/successful payment per booking. The booking row is locked before payment creation and callback processing. Successful callback handling, booking confirmation, payment status update, and confirmation-outbox append share the same database transaction.

Lifecycle implemented: `PENDING -> SUCCEEDED | FAILED`; a later cancellation of a successful booking records `PARTIALLY_REFUNDED` or `REFUNDED` according to the existing cancellation policy. A failed attempt releases the active-payment slot so a user can retry with a new idempotency key while the booking hold remains live.

## API added

| Method and path | Behavior |
|---|---|
| `POST /api/bookings/{bookingId}/payments` | Owner starts a simulated attempt; requires `Idempotency-Key` |
| `POST /api/payments/{paymentId}/simulate-callback` | Owner submits demo `SUCCESS` or `FAILURE`; same-result retries are idempotent |
| `GET /api/payments/{paymentId}` | Owner reads payment state and refund amount |

The legacy `POST /api/bookings/{bookingId}/confirm` is now restricted to ADMIN/SUPER_ADMIN as an explicit override. Normal users confirm a booking through successful payment.

Simulation is disabled by default in the normal application profile. Staging Compose sets `PAYMENTS_SIMULATION_ENABLED=true` by default; override it to `false` to disable the demo endpoints. The simulation callback trusts the authenticated demo outcome and is not a real provider webhook.

## Verification

Ran `TripBookingIntegrationTest`, `BookingServiceTest`, `BookingControllerTest`, and `AdminBookingServiceTest` against PostgreSQL 16 after applying all 22 Flyway migrations: **30 tests passed, 0 failures, 0 errors**. Then reran all 14 booking integration tests after making duplicate success callbacks concurrent; all 14 passed. Coverage includes success and failure, concurrent repeated callbacks, conflicting outcomes, payment-start idempotency, one-active-payment rule, owner checks, denial of the user confirmation bypass, one confirmation-outbox event, and full refund on cancellation.

Test execution used an isolated temporary database on localhost port 55433; it did not use the staging database. The temporary PostgreSQL container is removed after the test run.

The updated staging image was also built and deployed to both backend replicas. The existing staging database applied migration V22; `payments` exists, `PAYMENTS_SIMULATION_ENABLED=true`, PostgreSQL/Redis are healthy, and `/api/trips` still returns HTTP 200 through NGINX. A payment read without a JWT returned HTTP 401, confirming the API remains authenticated. End-to-end payment requests were verified by the PostgreSQL integration tests rather than written into the persistent staging data.

## Limitations

The simulator performs no bank communication or money movement. It has no signed webhook, settlement/reconciliation, chargeback, real refund transfer, or provider-specific error model. Keep the simulation endpoint unavailable in public production deployments. When integrating a real provider, preserve the idempotency key, booking-row serialization, payment state transitions, and atomic outbox behavior; add callback signature verification and reconciliation.

Postman steps: [`simulated-payment-guide.md`](simulated-payment-guide.md).

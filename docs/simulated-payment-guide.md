# Simulated payment flow

This is a local/staging demonstration. `SIMULATED` does not charge money, contact a payment company, or verify a bank transaction. The simulation is disabled by default in the normal application profile (`PAYMENTS_SIMULATION_ENABLED=false`); the staging Compose configuration enables it by default. Do not expose the simulation callback as a real payment webhook.

Flyway migration V22 creates `payments`. Each attempt records its provider, reference, amount, status, idempotency key, and refund total. The provider is behind `PaymentProvider`; `SimulatedPaymentProvider` supplies the demo reference and result.

## Flow

```text
USER creates booking -> PENDING (seats held)
USER starts payment -> payment PENDING
USER simulates callback:
  SUCCESS -> payment SUCCEEDED + booking CONFIRMED + confirmation outbox event
  FAILURE -> payment FAILED; booking remains PENDING and keeps its hold until expiry
USER cancels a paid booking -> booking CANCELLED + simulated full/partial refund status
```

The callback uses the booking transaction lock and checks the persisted payment state. Repeating the same result returns the existing payment and does not confirm the booking twice. Sending a different result after a terminal outcome returns `409 PAYMENT_CONFLICT`. A failed attempt can be retried with a new idempotency key while the booking hold is still live. Only one active payment attempt is allowed per booking.

## Postman requests

First create a booking as a `USER`, using `POST /api/bookings` with a booking `Idempotency-Key` and save its ID. Then start the simulated payment:

```http
POST /api/bookings/{bookingId}/payments
Authorization: Bearer <user JWT>
Idempotency-Key: payment-attempt-1
```

Response includes a payment `id`, `providerReference`, `amount`, and `status: PENDING`. The same start key returns the same payment. A different key while an active attempt exists returns `409`.

Simulate success:

```http
POST /api/payments/{paymentId}/simulate-callback
Authorization: Bearer <same user JWT>
Content-Type: application/json

{"outcome":"SUCCESS"}
```

Use `{"outcome":"FAILURE"}` to test a declined payment. Success confirms the booking and appends one booking-confirmation outbox row. Failure leaves the booking `PENDING` and allows another attempt with a new start key. Only the booking owner can start or simulate a payment.

Check the result with `GET /api/payments/{paymentId}`. Cancel a successful booking with the existing `DELETE /api/bookings/{bookingId}` endpoint. The simulated payment status becomes `REFUNDED` or `PARTIALLY_REFUNDED` according to the current cancellation policy, and the GET response includes the recorded refund amount.

## Scope boundary

The simulation trusts the authenticated demo request's `SUCCESS` or `FAILURE` value. It has no signatures, secrets, callback authentication, bank settlement, reconciliation job, or external money movement. Add those controls only when replacing the simulator with a real provider adapter. The existing admin `POST /api/bookings/{bookingId}/confirm` is an explicit override and does not represent payment.

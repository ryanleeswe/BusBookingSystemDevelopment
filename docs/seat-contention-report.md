# Seat contention protection report

Date: 2026-12-16  
Scope: concurrent seat reservation in the BusBooking backend.

## Existing protection in the source

The booking flow already protects seat allocation at two levels:

1. `BookingService.create` opens a database transaction and locks the trip row with `TripRepository.findByIdForUpdate` before it reads occupied seats or changes available capacity. Requests for the same trip therefore serialize while allocating seats.
2. PostgreSQL migration V17 creates `trip_seats` with primary key `(trip_id, seat_no)`. Even if an application bug bypassed the trip lock, PostgreSQL rejects duplicate reservations for the same seat on the same trip.
3. The booking, seat rows, and `available_seats` update commit or roll back together. Cancellation and hold expiry lock the booking and trip before releasing seats and restoring capacity.
4. The booking API supports idempotency keys so a retried request with the same key and payload reuses its original booking instead of reserving again.

The critical invariant is: one trip/seat pair may belong to at most one active booking, and `available_seats` must track the active reservations.

## Work completed

Added `concurrentRequestsForSameSeatAllowExactlyOneReservation` to `TripBookingIntegrationTest`. It starts two concurrent service calls that request seat 1 for the same trip and asserts:

- exactly one request succeeds and one receives `InsufficientSeatsException`;
- there is exactly one `trip_seats` row for that trip and seat 1;
- exactly one pending booking was created;
- the available seat count decreases by exactly one.

The code did not need a production logic change: row locking, the unique database key, and transactional writes already implement the required protection. The gap was direct integration coverage for two distinct requests choosing the identical seat.

## Verification

Ran `TripBookingIntegrationTest` against an isolated PostgreSQL 16 test database using the repository migrations. Result: **12 tests passed, 0 failures, 0 errors**, including the new identical-seat race test, existing last-seat oversell test, cancellation/retry race test, and idempotency retry test.

The first test attempt could not connect because no PostgreSQL listener was available at the test profile's `localhost:55433`. A temporary test-only PostgreSQL container was then started on that port; the test database was separate from the running staging database. The temporary test container was stopped after verification.

## Operational and design notes

- Keep the trip row lock and `trip_seats` primary key; they protect different layers and the constraint is the final data-integrity guard.
- Do not split seat selection and reservation into separate transactions.
- If allocation later moves to multiple independent services or a distributed lock, retain a database uniqueness constraint or equivalent atomic invariant.
- For higher throughput on one popular trip, consider targeted contention metrics and lock-wait alerts before changing the locking strategy. Correctness takes priority over parallel seat allocation.

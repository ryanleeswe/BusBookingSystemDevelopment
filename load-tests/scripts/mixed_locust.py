"""Single-worker load test for trip reads and the create/cancel booking flow."""

import json
import os
from collections import deque
from random import choice
from uuid import uuid4

from locust import HttpUser, between, task
from locust.exception import StopUser


def read_fixture(name, validate):
    values = json.loads(os.environ[name])
    if not isinstance(values, list) or not values or not all(map(validate, values)):
        raise ValueError(f"Invalid fixture array: {name}")
    if len(set(values)) != len(values):
        raise ValueError(f"Duplicate fixture values: {name}")
    return values


tokens = deque(read_fixture("BUSBOOKING_TEST_JWTS", lambda value: isinstance(value, str) and bool(value)))
trip_ids = read_fixture("BUSBOOKING_BOOKING_TRIP_IDS", lambda value: type(value) is int and value > 0)


class MixedBookingUser(HttpUser):
    wait_time = between(0.2, 0.6)

    def on_start(self):
        if not tokens:
            self.environment.process_exit_code = 1
            raise StopUser("Provide at least one distinct test token per virtual user")
        self.token = tokens.popleft()
        self.headers = {"Authorization": f"Bearer {self.token}"}

    def on_stop(self):
        if hasattr(self, "token"):
            tokens.append(self.token)

    @task(3)
    def search_trips(self):
        self.client.get("/api/trips", name="GET /api/trips", timeout=15)

    @task
    def trip_detail(self):
        self.client.get(f"/api/trips/{choice(trip_ids)}", name="GET /api/trips/{id}", timeout=15)

    @task
    def book_and_cancel(self):
        trip_id = choice(trip_ids)
        with self.client.post(
            "/api/bookings",
            name="POST /api/bookings",
            headers={**self.headers, "Idempotency-Key": str(uuid4())},
            json={"tripId": trip_id, "passengerName": "Mixed Load Test", "passengerPhone": "0901234567",
                  "quantity": 1},
            timeout=15,
            catch_response=True,
        ) as response:
            if response.status_code == 409:
                try:
                    error = response.json().get("error")
                except (ValueError, AttributeError):
                    error = None
                if error == "INSUFFICIENT_SEATS":
                    response.request_meta["name"] = "POST /api/bookings [409 INSUFFICIENT_SEATS]"
                    response.success()
                    return
            if response.status_code != 201:
                response.failure(f"Unexpected booking status: {response.status_code}")
                return
            try:
                booking_id = response.json()["id"]
            except (ValueError, TypeError, KeyError):
                response.failure("Booking response missing ID")
                return
            if type(booking_id) is not int or booking_id <= 0:
                response.failure("Invalid booking ID")
                return

        with self.client.delete(
            f"/api/bookings/{booking_id}",
            name="DELETE /api/bookings/{id}",
            headers=self.headers,
            timeout=15,
            catch_response=True,
        ) as response:
            if response.status_code != 200:
                response.failure(f"Unexpected cancellation status: {response.status_code}")

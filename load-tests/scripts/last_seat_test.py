"""Send one synchronized booking request per test account for a one-seat fixture."""

import argparse
import json
import os
import ssl
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, HTTPSHandler, Request, build_opener
from uuid import uuid4


class RejectRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request(opener, url, payload=None, token=None):
    headers = {"Accept": "application/json"}
    if token is not None:
        headers.update(Authorization=f"Bearer {token}", **{"Content-Type": "application/json"})
    if token is not None and payload is not None:
        headers["Idempotency-Key"] = str(uuid4())
    data = json.dumps(payload).encode() if payload is not None else None
    try:
        with opener.open(Request(url, data=data, headers=headers), timeout=15) as response:
            return response.status, json.load(response)
    except HTTPError as error:
        with error:
            try:
                return error.code, json.load(error)
            except ValueError:
                return error.code, {}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--trip-id", type=int, required=True)
    parser.add_argument("--ca-file", help="PEM certificate authority for staging HTTPS")
    args = parser.parse_args()
    base_url = args.base_url.rstrip("/")
    origin = urlsplit(base_url)
    local_http = origin.scheme == "http" and origin.hostname in {"localhost", "127.0.0.1", "::1"}
    if (not origin.hostname or origin.username is not None or origin.path or origin.query
            or origin.fragment or (origin.scheme != "https" and not local_http)):
        parser.error("--base-url must be an HTTPS origin or a loopback HTTP origin")
    if args.trip_id <= 0:
        parser.error("--trip-id must be positive")

    try:
        tokens = json.loads(os.environ.get("BUSBOOKING_TEST_JWTS", "[]"))
    except ValueError:
        parser.error("BUSBOOKING_TEST_JWTS must contain a JSON array of test JWTs")
    if (not isinstance(tokens, list) or not 2 <= len(tokens) <= 50
            or any(not isinstance(token, str) or not token or any(c.isspace() for c in token)
                   for token in tokens) or len(set(tokens)) != len(tokens)):
        parser.error("provide 2–50 distinct JWTs from separate USER test accounts")

    context = ssl.create_default_context(cafile=args.ca_file)
    opener = build_opener(HTTPSHandler(context=context), RejectRedirects())
    trip_url = f"{base_url}/api/trips/{args.trip_id}"
    def read_trip():
        try:
            status, body = request(opener, trip_url)
        except (URLError, TimeoutError, ValueError) as error:
            parser.exit(1, f"Could not read test trip: {type(error).__name__}.\n")
        return status, body if isinstance(body, dict) else {}

    status, trip = read_trip()
    if status != 200 or trip.get("status") != "SCHEDULED" or trip.get("availableSeats") != 1:
        parser.exit(1, "Use an isolated SCHEDULED trip with exactly one available seat.\n")

    barrier = Barrier(len(tokens), timeout=10)
    payload = {
        "tripId": args.trip_id,
        "passengerName": "Booking Load Test",
        "passengerPhone": "0901234567",
        "quantity": 1,
    }

    def book(token):
        barrier.wait()
        try:
            status, body = request(opener, f"{base_url}/api/bookings", payload, token)
        except (URLError, TimeoutError, ValueError) as error:
            return type(error).__name__
        if status == 409 and isinstance(body, dict) and body.get("error") == "INSUFFICIENT_SEATS":
            return "409 INSUFFICIENT_SEATS"
        return str(status)

    with ThreadPoolExecutor(max_workers=len(tokens)) as pool:
        results = Counter(pool.map(book, tokens))
    status, trip = read_trip()
    remaining = trip.get("availableSeats") if status == 200 else None
    print(json.dumps({"responses": results, "availableSeats": remaining}, sort_keys=True))
    expected = {"201": 1, "409 INSUFFICIENT_SEATS": len(tokens) - 1}
    return 0 if results == expected and remaining == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())

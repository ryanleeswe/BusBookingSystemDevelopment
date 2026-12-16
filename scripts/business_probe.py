"""Exercise the synthetic register -> Mailpit OTP -> verify -> login flow via local NGINX."""

import argparse
import json
import re
import secrets
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


LOCAL_HOSTS = {"localhost", "127.0.0.1", "::1"}
OTP_PATTERN = re.compile(r"Mã xác minh email của bạn:\s*([0-9]{6})")
REQUEST_ID_PATTERN = re.compile(r"^[0-9a-fA-F]{32}$")


def require_local_url(value, *, expected_scheme, label):
    parsed = urllib.parse.urlsplit(value)
    if (parsed.scheme != expected_scheme or parsed.hostname not in LOCAL_HOSTS
            or parsed.path not in ("", "/") or parsed.username or parsed.password
            or parsed.query or parsed.fragment):
        raise ValueError(f"{label} must use {expected_scheme} on localhost only")
    return parsed


def request(method, url, *, payload=None, headers=None, context=None, timeout=10):
    body = None if payload is None else json.dumps(payload).encode("utf-8")
    request_headers = {"Accept": "application/json"}
    if body is not None:
        request_headers["Content-Type"] = "application/json"
    if headers:
        request_headers.update(headers)
    outgoing = urllib.request.Request(url, data=body, headers=request_headers, method=method)
    options = {"timeout": timeout}
    if context is not None:
        options["context"] = context
    try:
        with urllib.request.urlopen(outgoing, **options) as response:
            return response.status, response.headers, response.read()
    except urllib.error.HTTPError as response:
        return response.code, response.headers, response.read()


def require_status(step, result, expected):
    status, headers, body = result
    if status != expected:
        raise RuntimeError(f"{step}: expected HTTP {expected}, received HTTP {status}")
    request_id = headers.get("X-Request-ID", "")
    if not REQUEST_ID_PATTERN.fullmatch(request_id):
        raise RuntimeError(f"{step}: missing or invalid NGINX X-Request-ID")
    if headers.get("X-Content-Type-Options", "").lower() != "nosniff":
        raise RuntimeError(f"{step}: missing NGINX X-Content-Type-Options header")
    if headers.get("X-Frame-Options", "").lower() != "deny":
        raise RuntimeError(f"{step}: missing NGINX X-Frame-Options header")
    if headers.get("Referrer-Policy", "").lower() != "no-referrer":
        raise RuntimeError(f"{step}: missing NGINX Referrer-Policy header")
    if headers.get("Strict-Transport-Security", "").lower() != "max-age=31536000":
        raise RuntimeError(f"{step}: missing NGINX Strict-Transport-Security header")
    if "no-store" not in headers.get("Cache-Control", "").lower():
        raise RuntimeError(f"{step}: response is missing Cache-Control: no-store")
    return headers, body


def read_json(step, body):
    try:
        return json.loads(body)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise RuntimeError(f"{step}: response body is not valid JSON") from error


def get_otp(mailpit_url, email):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        status, _, body = request("GET", mailpit_url + "/api/v1/messages", timeout=5)
        if status != 200:
            raise RuntimeError(f"Mailpit inbox: expected HTTP 200, received HTTP {status}")
        inbox = read_json("Mailpit inbox", body)
        matching_codes = []
        for message in inbox.get("messages", []):
            recipients = message.get("To", [])
            if any(item.get("Address", "").lower() == email.lower() for item in recipients):
                matching_codes.extend(OTP_PATTERN.findall(message.get("Snippet", "")))
        if len(matching_codes) == 1:
            return matching_codes[0]
        if len(matching_codes) > 1:
            raise RuntimeError("Mailpit returned multiple OTPs for this probe account")
        time.sleep(1)
    raise RuntimeError("Mailpit did not receive an OTP for this probe account within 45 seconds")


def wait_for_services(base_url, mailpit_url, context):
    deadline = time.monotonic() + 90
    last_gateway_status = None
    last_mailpit_status = None
    while time.monotonic() < deadline:
        try:
            last_gateway_status, _, _ = request("GET", base_url + "/api/trips", context=context, timeout=3)
            last_mailpit_status, _, _ = request("GET", mailpit_url + "/api/v1/messages", timeout=3)
            if last_gateway_status == 200 and last_mailpit_status == 200:
                return
        except OSError:
            pass
        time.sleep(2)
    raise RuntimeError("gateway/Mailpit readiness timed out "
                       f"(gateway HTTP {last_gateway_status}, Mailpit HTTP {last_mailpit_status})")


def run(args):
    require_local_url(args.base_url, expected_scheme="https", label="--base-url")
    require_local_url(args.mailpit_url, expected_scheme="http", label="--mailpit-url")
    if args.ca_cert:
        tls_context = ssl.create_default_context(cafile=args.ca_cert)
    else:
        tls_context = ssl.create_default_context()

    base_url = args.base_url.rstrip("/")
    mailpit_url = args.mailpit_url.rstrip("/")
    wait_for_services(base_url, mailpit_url, tls_context)
    print("PASS readiness: HTTPS NGINX and Mailpit API are ready")
    email = f"probe-{uuid.uuid4().hex}@example.invalid"
    password = "ProbeAa1!" + secrets.token_urlsafe(18)
    phone = "09" + "".join(secrets.choice("0123456789") for _ in range(8))

    _, register_body = require_status("register", request(
        "POST", base_url + "/api/auth/register",
        payload={"fullName": "Synthetic Business Probe", "email": email,
                 "password": password, "phone": phone},
        context=tls_context), 201)
    registered = read_json("register", register_body)
    if (not isinstance(registered.get("id"), int) or registered.get("email") != email
            or registered.get("role") != "USER" or registered.get("emailVerified") is not False):
        raise RuntimeError("register: response did not contain the expected pending USER account")
    forbidden_fields = {"password", "token", "accesstoken", "refreshtoken", "otp", "code", "passwordhash"}
    if forbidden_fields.intersection(key.lower() for key in registered):
        raise RuntimeError("register: response exposed a credential or verification code")
    print("PASS register: HTTP 201, synthetic USER pending verification; no OTP/JWT returned")

    require_status("login before verification", request(
        "POST", base_url + "/api/auth/login",
        payload={"email": email, "password": password}, context=tls_context), 401)
    print("PASS login gate: HTTP 401 before email verification")

    otp = get_otp(mailpit_url, email)
    print("PASS Mailpit: one OTP received for this run (value hidden)")

    _, verify_body = require_status("verify email", request(
        "POST", base_url + "/api/auth/verify-email",
        payload={"email": email, "code": otp}, context=tls_context), 204)
    if verify_body:
        raise RuntimeError("verify email: expected an empty HTTP 204 response")
    print("PASS verify email: HTTP 204")

    login_headers, login_body = require_status("login", request(
        "POST", base_url + "/api/auth/login",
        payload={"email": email, "password": password}, context=tls_context), 200)
    if login_headers.get("Set-Cookie"):
        raise RuntimeError("login: unexpected session cookie; API should return a stateless JWT")
    login = read_json("login", login_body)
    token = login.get("token")
    if (not isinstance(token, str) or not token or login.get("tokenType", "").lower() != "bearer"
            or login.get("user", {}).get("emailVerified") is not True):
        raise RuntimeError("login: response did not contain a verified USER and Bearer token")
    print("PASS login: HTTP 200, Bearer JWT received (value hidden)")

    _, profile_body = require_status("authenticated profile", request(
        "GET", base_url + "/api/auth/me", headers={"Authorization": f"Bearer {token}"},
        context=tls_context), 200)
    profile = read_json("authenticated profile", profile_body)
    if (profile.get("email") != email or profile.get("role") != "USER"
            or profile.get("emailVerified") is not True):
        raise RuntimeError("authenticated profile: account identity or verification state did not match")
    print("PASS authenticated profile: HTTP 200, matching verified USER")
    print("BUSINESS PROBE PASSED: register -> Mailpit OTP -> verify -> login -> /me")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="https://localhost:8443",
                        help="local HTTPS NGINX gateway (default: https://localhost:8443)")
    parser.add_argument("--mailpit-url", default="http://127.0.0.1:8027",
                        help="loopback Mailpit HTTP API (default: http://127.0.0.1:8027)")
    parser.add_argument("--ca-cert", help="CA/certificate file used by the local NGINX gateway")
    args = parser.parse_args()
    try:
        run(args)
    except (OSError, ValueError, RuntimeError) as error:
        print(f"BUSINESS PROBE FAILED: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

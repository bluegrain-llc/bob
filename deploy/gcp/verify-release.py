"""Verify the public production routes without logging OAuth headers or bodies."""
import http.client
import json
import sys
from urllib.parse import parse_qs, urlsplit


def request(origin, path, expected, method="GET"):
    conn = http.client.HTTPSConnection(urlsplit(origin).netloc, timeout=8)
    try:
        conn.request(method, path)
        response = conn.getresponse()
        if response.status != expected:
            raise RuntimeError(f"{path} returned HTTP {response.status}, expected {expected}")
        return response.headers, response.read(1_048_576)
    finally:
        conn.close()


def verify(origin):
    _, page = request(origin, "/onboarding", 200)
    if b"GarageAid Backoffice" not in page:
        raise RuntimeError("The onboarding page did not return the backoffice")
    _, config = request(origin, "/api/auth/config", 200)
    if json.loads(config) != {"local": False}:
        raise RuntimeError("Local sign-in must be disabled in production")
    request(origin, "/api/workspace", 401)
    request(origin, "/api/auth/local", 404, method="POST")
    request(origin, "/v1/vehicle-information/traverse", 401)
    request(origin, "/api/obd/scripts/v1/catalog?channel=stable&bridge_major=1", 401)
    headers, _ = request(origin, "/auth/google", 303)
    target = urlsplit(headers.get("Location", ""))
    callback = parse_qs(target.query).get("redirect_uri")
    if ((target.scheme, target.netloc, target.path)
            != ("https", "accounts.google.com", "/o/oauth2/v2/auth")
            or callback != [origin + "/auth/google/callback"]):
        raise RuntimeError("Google sign-in does not use the production callback")
    cookie = headers.get("Set-Cookie", "")
    if not (cookie.startswith("__Host-garageaid-login=")
            and "; HttpOnly" in cookie and "; Secure" in cookie):
        raise RuntimeError("Google sign-in did not set a secure login cookie")


if __name__ == "__main__":
    try:
        verify(sys.argv[1])
    except RuntimeError as exc:
        sys.exit(str(exc))
    except (OSError, ValueError, http.client.HTTPException):
        sys.exit("Could not verify production HTTPS and authentication")
    print("Verified onboarding, API access requirements and Google sign-in redirect.")

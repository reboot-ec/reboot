"""Black-box HTTP checks for the running REBOOT services."""

import argparse
import base64
import json
import os
import secrets
import sys
import time
import unittest
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import UUID, uuid4


IDENTITY = os.getenv("IDENTITY_BASE_URL", "http://127.0.0.1:8081").rstrip("/")
ORGANIZATION = os.getenv("ORGANIZATION_BASE_URL", "http://127.0.0.1:8082").rstrip("/")
AUTH = "/api/v1/identity"
ORGS = "/api/v1/organizations"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


HTTP = build_opener(NoRedirect())


class RebootE2E(unittest.TestCase):
    behind_alb = False
    oidc = False
    require_oidc_auth = False

    def request(self, base, method, path, expected, *, body=None, token=None):
        headers = {"Accept": "application/json"}
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        payload = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            payload = json.dumps(body).encode("utf-8")
        url = base + path
        request = Request(url, data=payload, headers=headers, method=method)
        try:
            response = HTTP.open(request, timeout=5)
        except HTTPError as error:
            response = error
        except OSError as error:
            self.fail(f"{method} {url} failed: {error}")
        with response:
            self.assertEqual(response.status, expected, f"{method} {url}")
            try:
                return json.load(response)
            except (UnicodeError, ValueError):
                self.fail(f"{method} {url} returned invalid JSON")

    def assert_error(self, base, method, path, status, code, **kwargs):
        error = self.request(base, method, path, status, **kwargs)["error"]
        self.assertEqual(error["code"], code)
        self.assertTrue(error["requestId"])

    def register_and_login(self):
        username = f"e2e-{uuid4().hex}"
        profile = {
            "username": username,
            "email": f"{username}@example.test",
            "fullName": "REBOOT E2E User",
        }
        password = secrets.token_urlsafe(24)
        registered = self.request(
            IDENTITY, "POST", f"{AUTH}/register", 201,
            body={**profile, "password": password},
        )["data"]
        UUID(registered["id"])
        for field, value in profile.items():
            self.assertEqual(registered[field], value)
        auth = self.request(
            IDENTITY, "POST", f"{AUTH}/login", 200,
            body={"usernameOrEmail": profile["email"], "password": password},
        )["data"]
        self.assertEqual(auth["user"]["id"], registered["id"])
        return registered, auth

    def test_01_services_healthy(self):
        if self.behind_alb:
            self.skipTest("ECS target health is checked before E2E against the QA ALB")
        timeout = float(os.getenv("E2E_READY_TIMEOUT_SECONDS", "120"))
        for base in (IDENTITY, ORGANIZATION):
            with self.subTest(service=base):
                deadline = time.monotonic() + timeout
                while True:
                    try:
                        health = self.request(base, "GET", "/actuator/health", 200)
                        self.assertEqual(health["status"], "UP", base)
                        break
                    except AssertionError:
                        if time.monotonic() >= deadline:
                            raise
                        time.sleep(1)

    def test_identity_registration_login_and_profile(self):
        if self.oidc:
            self.skipTest("Local registration/login are covered by the Compose run")
        registered, auth = self.register_and_login()
        token = auth["accessToken"]
        parts = token.split(".")
        self.assertTrue(len(parts) == 3 and all(parts), "Expected a compact JWT")
        payload = parts[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        self.assertEqual(claims["sub"], registered["id"])
        self.assertGreater(claims["exp"], claims["iat"])
        self.assertGreater(auth["expiresIn"], 0)
        self.assertTrue(auth["refreshToken"], "Expected a refresh token")
        profile = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
        for field in ("id", "email", "username", "fullName", "roles"):
            self.assertEqual(profile[field], registered[field])
        if not self.behind_alb:
            for base in (IDENTITY, ORGANIZATION):
                with self.subTest(readiness=base):
                    health = self.request(base, "GET", "/actuator/health/readiness", 200, token=token)
                    self.assertEqual(health["status"], "UP")
        self.assert_error(
            IDENTITY, "GET", f"{AUTH}/users/{registered['id']}", 403, "FORBIDDEN", token=token,
        )

    def test_missing_and_invalid_tokens(self):
        for base, path in ((IDENTITY, f"{AUTH}/me"), (ORGANIZATION, f"{ORGS}/mine")):
            for token in (None, "invalid-token"):
                with self.subTest(service=base, token_present=token is not None):
                    self.assert_error(base, "GET", path, 401, "UNAUTHORIZED", token=token)

    def test_organization_creation_retrieval_and_patch(self):
        if self.oidc:
            token = self.oidc_token("QA_OIDC_ACCESS_TOKEN")
            outsider_token = self.oidc_token("QA_OIDC_OUTSIDER_ACCESS_TOKEN")
            owner = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
            outsider = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=outsider_token)["data"]
            self.assertNotEqual(owner["id"], outsider["id"])
        else:
            owner, owner_auth = self.register_and_login()
            _, outsider_auth = self.register_and_login()
            token = owner_auth["accessToken"]
            outsider_token = outsider_auth["accessToken"]
        fields = {
            "name": f"REBOOT E2E {uuid4().hex}",
            "organizationType": "COMPANY",
            "description": "Original description",
            "contactEmail": "contact@example.test",
        }
        org = self.request(ORGANIZATION, "POST", ORGS, 201, body=fields, token=token)["data"]
        UUID(org["id"])
        self.assertEqual(org["createdByUserId"], owner["id"])
        for field, value in fields.items():
            self.assertEqual(org[field], value)
        page = 0
        while True:
            organizations = self.request(
                ORGANIZATION, "GET", f"{ORGS}/mine?page={page}&pageSize=100", 200, token=token,
            )["data"]
            if any(item["id"] == org["id"] for item in organizations["items"]):
                break
            page += 1
            self.assertLess(page, organizations["totalPages"], "Created organization missing from /mine")
        path = f"{ORGS}/{org['id']}"
        members = self.request(ORGANIZATION, "GET", f"{path}/members", 200, token=token)["data"]
        self.assertTrue(any(
            member["userId"] == owner["id"] and member["role"] == "OWNER"
            and member["status"] == "ACTIVE" for member in members
        ))
        original = self.request(ORGANIZATION, "GET", path, 200)["data"]
        self.assertEqual(original["id"], org["id"])
        self.assertEqual(original["createdByUserId"], owner["id"])
        for field, value in fields.items():
            self.assertEqual(original[field], value)

        change = {"description": "Updated by the owner"}
        self.assert_error(
            ORGANIZATION, "PATCH", path, 403, "FORBIDDEN",
            body=change, token=outsider_token,
        )
        self.assertEqual(self.request(ORGANIZATION, "GET", path, 200)["data"], original)
        updated = self.request(
            ORGANIZATION, "PATCH", path, 200, body=change, token=token,
        )["data"]
        persisted = self.request(ORGANIZATION, "GET", path, 200)["data"]
        for field, value in {**original, **change}.items():
            if field != "updatedAt":
                with self.subTest(field=field):
                    self.assertEqual(updated[field], value)
                    self.assertEqual(persisted[field], value)

        for body, code in (({}, "EMPTY_PATCH"), ({"contactEmail": "invalid"}, "VALIDATION_FAILED")):
            with self.subTest(validation=code):
                self.assert_error(
                    ORGANIZATION, "PATCH", path, 422, code, body=body, token=token,
                )
        self.assertEqual(self.request(ORGANIZATION, "GET", path, 200)["data"], persisted)

    def test_oidc_discovery_and_directory(self):
        if not self.oidc:
            self.skipTest("Keycloak is not enabled in the local JWT suite")
        issuer = os.environ.get("OIDC_ISSUER", "").rstrip("/")
        self.assertTrue(issuer.startswith("https://"), "Set OIDC_ISSUER to the QA HTTPS issuer")
        metadata = self.request(issuer, "GET", "/.well-known/openid-configuration", 200)
        self.assertEqual(metadata["issuer"], issuer)
        for name, path in (
            ("authorization_endpoint", "auth"),
            ("token_endpoint", "token"),
            ("jwks_uri", "certs"),
        ):
            self.assertEqual(metadata[name], f"{issuer}/protocol/openid-connect/{path}")
        directory = self.request(ORGANIZATION, "GET", f"{ORGS}?pageSize=1", 200)["data"]
        self.assertIsInstance(directory["items"], list)

    def test_oidc_authenticated_profile_and_memberships(self):
        if not self.oidc:
            self.skipTest("Keycloak is not enabled in the local JWT suite")
        token = self.oidc_token("QA_OIDC_ACCESS_TOKEN")
        profile = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
        UUID(profile["id"])
        self.assertEqual(profile["status"], "ACTIVE")
        memberships = self.request(ORGANIZATION, "GET", f"{ORGS}/mine", 200, token=token)["data"]
        self.assertIsInstance(memberships["items"], list)


    def oidc_token(self, variable):
        token = os.getenv(variable)
        if not token:
            message = f"Supply a fresh test access token in {variable}"
            if self.require_oidc_auth:
                self.fail(message)
            self.skipTest(message)
        return token


if __name__ == "__main__":
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument("--behind-alb", action="store_true")
    parser.add_argument("--oidc", action="store_true")
    parser.add_argument("--require-oidc-auth", action="store_true")
    options, unittest_args = parser.parse_known_args()
    RebootE2E.behind_alb = options.behind_alb
    if options.require_oidc_auth and not options.oidc:
        parser.error("--require-oidc-auth needs --oidc")
    RebootE2E.oidc = options.oidc
    RebootE2E.require_oidc_auth = options.require_oidc_auth
    unittest.main(argv=[sys.argv[0], *unittest_args], verbosity=2)

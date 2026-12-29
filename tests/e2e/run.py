"""Black-box HTTP checks for the running REBOOT services."""

import argparse
import base64
import json
import os
import secrets
import subprocess
import sys
import time
import unittest
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import UUID, uuid4

from publication_journey import PUBLICATION, PUBLICATIONS, PublicationJourneyMixin
from repair_journey import RepairJourneyMixin
from donation_journey import DonationJourneyMixin
from recycling_journey import RecyclingJourneyMixin

IDENTITY = os.getenv("IDENTITY_BASE_URL", "http://127.0.0.1:8081").rstrip("/")
ORGANIZATION = os.getenv("ORGANIZATION_BASE_URL", "http://127.0.0.1:8082").rstrip("/")
DEVICE = os.getenv("DEVICE_BASE_URL", "http://127.0.0.1:8083").rstrip("/")
AUTH = "/api/v1/identity"
ORGS = "/api/v1/organizations"
DEVICES = "/api/v1/devices"
DEVICE_KAFKA_VERIFY = os.getenv("DEVICE_KAFKA_VERIFY", "true").lower() not in {"0", "false", "no"}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


HTTP = build_opener(NoRedirect())


class RebootE2E(RecyclingJourneyMixin, DonationJourneyMixin, RepairJourneyMixin, PublicationJourneyMixin, unittest.TestCase):
    behind_alb = False
    oidc = False
    require_oidc_auth = False
    identity_base_url = IDENTITY
    organization_base_url = ORGANIZATION
    device_base_url = DEVICE

    def request(self, base, method, path, expected, *, body=None, token=None, extra_headers=None):
        headers = {"Accept": "application/json"}
        headers.update(extra_headers or {})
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
            if isinstance(expected, tuple):
                self.assertIn(response.status, expected, f"{method} {path.split('?')[0]}")
            else:
                self.assertEqual(response.status, expected, f"{method} {path.split('?')[0]}")
            try:
                return json.load(response)
            except (UnicodeError, ValueError):
                self.fail(f"{method} {url} returned invalid JSON")

    def assert_error(self, base, method, path, status, code, **kwargs):
        error = self.request(base, method, path, status, **kwargs)["error"]
        self.assertEqual(error["code"], code)
        self.assertTrue(error["requestId"])

    def register_and_login(self, category="INDIVIDUAL"):
        username = f"e2e-{uuid4().hex}"
        profile = {
            "username": username,
            "email": f"{username}@example.test",
            "fullName": "REBOOT E2E User",
        }
        password = secrets.token_urlsafe(24)
        registered = self.request(
            IDENTITY, "POST", f"{AUTH}/register", 201,
            body={**profile, "password": password, "accountCategory": category},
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

    def test_category_registration_and_self(self):
        if self.oidc or self.behind_alb:
            self.skipTest("Local registration only")
        for category in ("INDIVIDUAL", "ORGANIZATIONAL"):
            with self.subTest(category=category):
                user, auth = self.register_and_login(category)
                token = auth["accessToken"]
                profile = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
                self.assertEqual(profile["id"], user["id"])
                self.assertEqual(profile.get("classificationStatus"), "VERIFIED")
                self.assertEqual(profile.get("accountCategory"), category)
                self.assertEqual(profile["status"], "ACTIVE")

    def test_category_profile_tampering(self):
        if self.oidc or self.behind_alb:
            self.skipTest("Local registration only")
        _, auth = self.register_and_login()
        token = auth["accessToken"]
        self.request(IDENTITY, "PATCH", f"{AUTH}/me", 403, token=token,
                     body={"fullName": "Changed", "accountCategory": "ORGANIZATIONAL"})
        profile = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
        self.assertEqual(profile["accountCategory"], "INDIVIDUAL")
        self.assertEqual(profile["fullName"], "REBOOT E2E User")

    def test_category_oidc_first_selection(self):
        if not self.oidc:
            self.skipTest("Requires fresh OIDC subjects")
        for category, other in (("INDIVIDUAL", "ORGANIZATIONAL"), ("ORGANIZATIONAL", "INDIVIDUAL")):
            with self.subTest(category=category):
                token = self.oidc_token(f"QA_OIDC_NEW_{category}_ACCESS_TOKEN")
                before = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
                self.assertEqual(before.get("classificationStatus"), "PENDING")
                path = "/api/v1/me/account-category"
                chosen = self.request(IDENTITY, "POST", path, 200, token=token,
                                      body={"accountCategory": category})["data"]
                self.assertEqual(chosen["accountCategory"], category)
                self.request(IDENTITY, "POST", path, 403, token=token, body={"accountCategory": other})
                after = self.request(IDENTITY, "GET", f"{AUTH}/me", 200, token=token)["data"]
                self.assertEqual(after["id"], before["id"])
                self.assertEqual(after["classificationStatus"], "VERIFIED")
                self.assertEqual(after["accountCategory"], category)

    def test_category_business_scopes(self):
        if self.oidc or self.behind_alb:
            self.skipTest("Local four-service stack only")
        person, personal = self.register_and_login()
        _, company = self.register_and_login("ORGANIZATIONAL")
        individual = personal["accessToken"]
        representative = company["accessToken"]
        for base, path in ((DEVICE, DEVICES), (PUBLICATION, f"{PUBLICATIONS}/mine")):
            with self.subTest(personal_list=path):
                self.request(base, "GET", path, 200, token=individual)
                self.request(base, "GET", path, 403, token=representative)
        with self.subTest(action="individual creation"):
            self.request(ORGANIZATION, "POST", ORGS, 403, token=individual,
                         body={"name": f"Denied {uuid4().hex}", "organizationType": "NGO"})
        mine = self.request(ORGANIZATION, "GET", f"{ORGS}/mine", 200, token=representative)["data"]
        self.assertEqual(mine["totalElements"], 0)
        org = self.request(ORGANIZATION, "POST", ORGS, 201, token=representative,
                           body={"name": f"Onboarding {uuid4().hex}", "organizationType": "NGO"})["data"]
        members = f"{ORGS}/{org['id']}/members"
        workload = os.getenv("E2E_INVITATION_WORKLOAD") == "true"
        self.request(ORGANIZATION, "POST", members, 403 if workload else 503, token=representative,
                     body={"userId": person["id"], "role": "MEMBER"})
        rows = self.request(ORGANIZATION, "GET", members, 200, token=representative)["data"]
        self.assertEqual([(row["role"], row["status"]) for row in rows], [("OWNER", "ACTIVE")])

    def test_category_invitation_and_roles(self):
        if self.oidc or self.behind_alb or os.getenv("E2E_INVITATION_WORKLOAD") != "true":
            self.skipTest("Requires local registration and approved workload authentication")
        _, owner = self.register_and_login("ORGANIZATIONAL")
        target, recipient = self.register_and_login("ORGANIZATIONAL")
        token = owner["accessToken"]
        actor = recipient["accessToken"]
        org = self.request(ORGANIZATION, "POST", ORGS, 201, token=token,
                           body={"name": f"Roles {uuid4().hex}", "organizationType": "NGO"})["data"]
        members = f"{ORGS}/{org['id']}/members"
        devices = f"{DEVICES}?organizationId={org['id']}"
        invitation = self.request(ORGANIZATION, "POST", members, 201, token=token,
                                  body={"userId": target["id"], "role": "MEMBER"})["data"]
        self.assertEqual(invitation["status"], "PENDING")
        self.request(DEVICE, "GET", devices, 403, token=actor)
        membership = f"{members}/{invitation['id']}"
        self.request(ORGANIZATION, "PATCH", membership, 200, token=token, body={"status": "ACTIVE"})
        self.request(DEVICE, "GET", devices, 200, token=actor)
        body = {"deviceType": "Monitor", "condition": "WORKING"}
        self.request(DEVICE, "POST", devices, 403, token=actor, body=body)
        self.request(ORGANIZATION, "PATCH", membership, 200, token=token, body={"role": "ADMIN"})
        self.request(DEVICE, "POST", devices, 201, token=actor, body=body)

    def test_01_services_healthy(self):
        if self.behind_alb:
            self.skipTest("ECS target health is checked before E2E against the QA ALB")
        timeout = float(os.getenv("E2E_READY_TIMEOUT_SECONDS", "120"))
        for base in (IDENTITY, ORGANIZATION, DEVICE):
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
            owner, owner_auth = self.register_and_login("ORGANIZATIONAL")
            _, outsider_auth = self.register_and_login("ORGANIZATIONAL")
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

    def test_device_lifecycle_ownership_and_organization_scope(self):
        if self.oidc:
            self.skipTest("Device lifecycle writes are restricted to the local E2E stack")
        owner, owner_auth = self.register_and_login()
        outsider, outsider_auth = self.register_and_login()
        owner_token = owner_auth["accessToken"]
        outsider_token = outsider_auth["accessToken"]

        kafka_offset = self.device_kafka_offset() if DEVICE_KAFKA_VERIFY else None
        serial_number = f"private-{uuid4().hex}"
        personal = self.request(
            DEVICE, "POST", DEVICES, 201,
            body={
                "deviceType": "Laptop",
                "brand": "REBOOT",
                "model": "E2E",
                "serialNumber": serial_number,
                "description": "Original device",
                "condition": "WORKING",
            },
            token=owner_token,
        )["data"]
        device_id = personal["id"]
        UUID(device_id)
        self.assertEqual(personal["condition"], "WORKING")
        self.assertNotIn("serialNumber", personal)
        details = self.request(DEVICE, "GET", f"{DEVICES}/{device_id}", 200, token=owner_token)["data"]
        self.assertEqual(details["id"], device_id)
        self.assertNotIn("serialNumber", details)
        if DEVICE_KAFKA_VERIFY:
            self.assert_device_registered_event(device_id, kafka_offset)

        path = f"{DEVICES}/{device_id}"
        self.assert_error(DEVICE, "GET", path, 403, "FORBIDDEN", token=outsider_token)
        self.assert_error(
            DEVICE, "PATCH", path, 403, "FORBIDDEN",
            body={"description": "Unauthorized"}, token=outsider_token,
        )

        updated = self.request(
            DEVICE, "PATCH", path, 200,
            body={"description": "Updated by owner"}, token=owner_token,
        )["data"]
        self.assertEqual(updated["description"], "Updated by owner")
        self.assertNotIn("serialNumber", updated)
        listed = self.request(
            DEVICE, "GET", f"{DEVICES}?page=0&pageSize=10&condition=WORKING", 200,
            token=owner_token,
        )["data"]
        self.assertEqual((listed["page"], listed["pageSize"]), (0, 10))
        self.assertTrue(any(item["id"] == device_id for item in listed["items"]))
        self.assertTrue(all("serialNumber" not in item for item in listed["items"]))

        changed = self.request(
            DEVICE, "PATCH", f"{path}/condition", 200,
            body={"condition": "DAMAGED"}, token=owner_token,
        )["data"]
        self.assertEqual(changed["condition"], "DAMAGED")
        history = self.request(
            DEVICE, "GET", f"{path}/history?page=0&pageSize=10", 200, token=owner_token,
        )["data"]
        self.assertGreaterEqual(history["totalElements"], 3)
        versions = [entry["deviceVersion"] for entry in history["items"]]
        self.assertEqual(versions, [2, 1, 0])
        self.assertEqual(
            [entry["changeType"] for entry in history["items"]],
            ["CONDITION_CHANGED", "DETAILS_UPDATED", "CREATED"],
        )

        archived = self.request(
            DEVICE, "POST", f"{path}/archive", 200, token=owner_token,
        )["data"]
        self.assertEqual(archived["status"], "ARCHIVED")
        archived_devices = self.request(
            DEVICE, "GET", f"{DEVICES}?page=0&pageSize=10&status=ARCHIVED", 200,
            token=owner_token,
        )["data"]
        self.assertTrue(any(item["id"] == device_id for item in archived_devices["items"]))
        self.assert_error(
            DEVICE, "PATCH", f"{path}/condition", 409, "DEVICE_ARCHIVED",
            body={"condition": "WORKING"}, token=owner_token,
        )

        owner, organization_auth = self.register_and_login("ORGANIZATIONAL")
        owner_token = organization_auth["accessToken"]
        organization = self.request(
            ORGANIZATION, "POST", ORGS, 201,
            body={
                "name": f"REBOOT Device E2E {uuid4().hex}",
                "organizationType": "COMPANY",
                "description": "Device E2E organization",
                "contactEmail": owner["email"],
            },
            token=owner_token,
        )["data"]
        organization_device = self.request(
            DEVICE, "POST", f"{DEVICES}?organizationId={organization['id']}", 201,
            body={"deviceType": "Monitor", "condition": "PARTIALLY_WORKING"},
            token=owner_token,
        )["data"]
        organization_device_path = f"{DEVICES}/{organization_device['id']}"
        self.assertEqual(
            self.request(DEVICE, "GET", organization_device_path, 200, token=owner_token)["data"]["id"],
            organization_device["id"],
        )
        self.assert_error(
            DEVICE, "GET", organization_device_path, 403, "FORBIDDEN", token=outsider_token,
        )

    def device_kafka_offset(self):
        container = os.getenv("DEVICE_KAFKA_CONTAINER", "reboot-kafka")
        try:
            result = subprocess.run(
                [
                    "docker", "exec", container, "kafka-get-offsets",
                    "--bootstrap-server", "localhost:29092",
                    "--topic", "device.registered.v1", "--time", "-1",
                ],
                capture_output=True, text=True, timeout=10, check=False,
            )
        except (OSError, subprocess.TimeoutExpired) as error:
            self.fail(f"Could not read the local Kafka offset: {error}")
        self.assertEqual(result.returncode, 0, result.stderr.strip())
        offsets = [line for line in result.stdout.splitlines() if line.startswith("device.registered.v1:")]
        self.assertEqual(len(offsets), 1, f"Expected one Kafka partition, got: {result.stdout!r}")
        topic, partition, offset = offsets[0].rsplit(":", 2)
        self.assertEqual((topic, partition), ("device.registered.v1", "0"))
        return int(offset)

    def assert_device_registered_event(self, device_id, offset):
        container = os.getenv("DEVICE_KAFKA_CONTAINER", "reboot-kafka")
        try:
            result = subprocess.run(
                [
                    "docker", "exec", container, "kafka-console-consumer",
                    "--bootstrap-server", "localhost:29092",
                    "--topic", "device.registered.v1", "--partition", "0",
                    "--offset", str(offset), "--timeout-ms", "20000",
                    "--max-messages", "1", "--property", "print.key=true",
                ],
                capture_output=True, text=True, timeout=25, check=False,
            )
        except (OSError, subprocess.TimeoutExpired) as error:
            self.fail(f"Could not consume the device registration event: {error}")
        self.assertEqual(result.returncode, 0, result.stderr.strip())
        for line in result.stdout.splitlines():
            key, separator, payload = line.partition("\t")
            if not separator:
                continue
            try:
                event = json.loads(payload)
            except ValueError:
                continue
            if (
                event.get("eventType") == "device.registered.v1"
                and event.get("data", {}).get("deviceId") == device_id
            ):
                self.assertEqual(key, device_id)
                UUID(event["eventId"])
                return
        self.fail(f"No device.registered.v1 event found for device {device_id}")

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

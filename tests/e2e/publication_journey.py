"""Cross-service publication journey, reusable by the complete E2E runner."""

import json
import os
import subprocess
import time
import unittest
from urllib.parse import quote
from uuid import UUID, uuid4


PUBLICATION = os.getenv("PUBLICATION_BASE_URL", "http://127.0.0.1:8084").rstrip("/")
PUBLICATIONS = "/api/v1/publications"
PUBLICATION_EVENT_TIMEOUT_SECONDS = float(os.getenv("PUBLICATION_EVENT_TIMEOUT_SECONDS", "30"))
PUBLICATION_KAFKA_VERIFY = os.getenv("PUBLICATION_KAFKA_VERIFY", "true").lower() not in {
    "0", "false", "no",
}


class PublicationJourneyMixin:
    def test_publication_journey(self):
        if self.behind_alb:
            self.skipTest("Publication writes and local Kafka verification run only against the local stack")
        if self.oidc:
            self.skipTest("The cross-service publication journey requires local registration and writes")
        if not PUBLICATION.startswith(("http://127.0.0.1:", "http://localhost:")):
            self.fail("PUBLICATION_BASE_URL must point to a local loopback service")

        health = self.request(PUBLICATION, "GET", "/actuator/health", 200)
        self.assertEqual(health["status"], "UP")
        user, auth = self.register_and_login("ORGANIZATIONAL")
        token = auth["accessToken"]
        organization = self.request(
            self.organization_base_url, "POST", "/api/v1/organizations", 201,
            body={
                "name": f"REBOOT Publication E2E {uuid4().hex}",
                "organizationType": "COMPANY",
                "description": "Publication E2E organization",
                "contactEmail": user["email"],
            },
            token=token,
        )["data"]
        organization_id = str(UUID(organization["id"]))

        kafka_offset = self.kafka_offset("reboot.publication.events.v1") if PUBLICATION_KAFKA_VERIFY else None
        device = self.request(
            self.device_base_url, "POST", f"/api/v1/devices?organizationId={organization_id}", 201,
            body={
                "deviceType": "Laptop",
                "brand": "REBOOT",
                "model": "Publication E2E",
                "serialNumber": f"private-{uuid4().hex}",
                "description": "Synthetic publication journey device",
                "condition": "WORKING",
            },
            token=token,
        )["data"]
        device_id = str(UUID(device["id"]))
        self.assertNotIn("serialNumber", device)

        category = f"E2E-{uuid4().hex[:24]}"
        draft = self.request(
            PUBLICATION, "POST", PUBLICATIONS, 201,
            body={
                "deviceId": device_id,
                "organizationId": organization_id,
                "publicationType": "SALE",
                "title": "Synthetic E2E publication",
                "category": category,
                "deviceCondition": "WORKING",
            },
            token=token,
        )["data"]
        publication_id = str(UUID(draft["id"]))
        self.assertEqual(draft["status"], "DRAFT")
        self.assertEqual(draft["deviceId"], device_id)
        _, outsider_auth = self.register_and_login()
        self.assert_error(
            PUBLICATION, "GET", f"{PUBLICATIONS}/{publication_id}", 403, "FORBIDDEN",
            token=outsider_auth["accessToken"],
        )
        self.assertEqual(
            self.request(
                PUBLICATION, "GET", f"{PUBLICATIONS}/{publication_id}", 200, token=token,
            )["data"]["status"],
            "DRAFT",
        )

        published = self.request(
            PUBLICATION, "POST", f"{PUBLICATIONS}/{publication_id}/publish", 200, token=token,
        )["data"]
        self.assertEqual(published["status"], "PUBLISHED")
        results = self.request(
            PUBLICATION, "GET", f"{PUBLICATIONS}?category={quote(category)}", 200,
        )["data"]
        self.assertTrue(any(
            item["id"] == publication_id and item["status"] == "PUBLISHED"
            for item in results["items"]
        ))

        if PUBLICATION_KAFKA_VERIFY:
            self.assert_publication_event(publication_id, kafka_offset, "publication.published.v1")

        device_event_offset = self.kafka_offset("device.archived.v1") if PUBLICATION_KAFKA_VERIFY else None
        cancelled_event_offset = (
            self.kafka_offset("reboot.publication.events.v1") if PUBLICATION_KAFKA_VERIFY else None
        )
        archived = self.request(
            self.device_base_url, "POST", f"/api/v1/devices/{device_id}/archive", 200, token=token,
        )["data"]
        self.assertEqual(archived["status"], "ARCHIVED")
        if PUBLICATION_KAFKA_VERIFY:
            self.assert_kafka_event(
                "device.archived.v1", device_event_offset, device_id,
                "device.archived.v1", "deviceId", device_id,
            )

        deadline = time.monotonic() + PUBLICATION_EVENT_TIMEOUT_SECONDS
        cancelled = False
        while time.monotonic() < deadline:
            current = self.request(
                PUBLICATION, "GET", f"{PUBLICATIONS}/{publication_id}", 200, token=token,
            )["data"]
            if current["status"] == "CANCELLED":
                cancelled = True
                break
            time.sleep(min(0.5, max(0, deadline - time.monotonic())))
        if not cancelled:
            self.fail(
                f"Publication {publication_id} did not converge to CANCELLED "
                f"within {PUBLICATION_EVENT_TIMEOUT_SECONDS:g}s after device archive"
            )
        results_after_archive = self.request(
            PUBLICATION, "GET", f"{PUBLICATIONS}?category={quote(category)}", 200,
        )["data"]
        self.assertFalse(any(item["id"] == publication_id for item in results_after_archive["items"]))
        if PUBLICATION_KAFKA_VERIFY:
            self.assert_publication_event(publication_id, cancelled_event_offset, "publication.cancelled.v1")

    def kafka_offset(self, topic):
        container = os.getenv("PUBLICATION_KAFKA_CONTAINER", "reboot-kafka")
        try:
            result = subprocess.run(
                [
                    "docker", "exec", container, "kafka-get-offsets",
                    "--bootstrap-server", "localhost:29092",
                    "--topic", topic, "--time", "-1",
                ],
                capture_output=True, text=True, timeout=10, check=False,
            )
        except (OSError, subprocess.TimeoutExpired) as error:
            self.fail(f"Could not read the local Publication Kafka offset: {error}")
        self.assertEqual(result.returncode, 0, result.stderr.strip())
        offsets = [line for line in result.stdout.splitlines() if line.startswith(f"{topic}:")]
        self.assertEqual(len(offsets), 1, f"Expected one Kafka partition, got: {result.stdout!r}")
        actual_topic, partition, offset = offsets[0].rsplit(":", 2)
        self.assertEqual((actual_topic, partition), (topic, "0"))
        return int(offset)

    def assert_publication_event(self, publication_id, offset, event_type):
        self.assert_kafka_event(
            "reboot.publication.events.v1", offset, publication_id,
            event_type, "publicationId", publication_id,
        )

    def assert_kafka_event(self, topic, offset, expected_key, event_type, field, value):
        container = os.getenv("PUBLICATION_KAFKA_CONTAINER", "reboot-kafka")
        next_offset = offset
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            latest_offset = self.kafka_offset(topic)
            available = latest_offset - next_offset
            if available <= 0:
                time.sleep(min(0.5, max(0, deadline - time.monotonic())))
                continue
            try:
                result = subprocess.run(
                    [
                        "docker", "exec", container, "kafka-console-consumer",
                        "--bootstrap-server", "localhost:29092",
                        "--topic", topic, "--partition", "0",
                        "--offset", str(next_offset), "--timeout-ms", "5000",
                        "--max-messages", str(available), "--property", "print.key=true",
                    ],
                    capture_output=True, text=True, timeout=10, check=False,
                )
            except (OSError, subprocess.TimeoutExpired) as error:
                self.fail(f"Could not consume the Publication event: {error}")
            self.assertEqual(result.returncode, 0, result.stderr.strip())
            for line in result.stdout.splitlines():
                key, separator, payload = line.partition("\t")
                if not separator:
                    continue
                try:
                    event = json.loads(payload)
                except ValueError:
                    continue
                data = event.get("data") if isinstance(event, dict) else None
                if (
                    key == expected_key
                    and isinstance(event, dict)
                    and event.get("eventType") == event_type
                    and isinstance(data, dict)
                    and data.get(field) == value
                ):
                    UUID(event["eventId"])
                    return
            next_offset = latest_offset
            time.sleep(min(0.5, max(0, deadline - time.monotonic())))
        self.fail(
            f"No {event_type} Kafka event found for key {expected_key} within 20s from offset {offset}"
        )


if __name__ == "__main__":
    from run import RebootE2E

    suite = unittest.defaultTestLoader.loadTestsFromName("test_publication_journey", RebootE2E)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    raise SystemExit(not result.wasSuccessful())

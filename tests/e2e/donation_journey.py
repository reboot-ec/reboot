"""Donation on the isolated runner with signed workload credentials."""
import os
import signal
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from uuid import uuid4

from publication_journey import PUBLICATION, PUBLICATIONS
from repair_journey import DEVICES, ORGS

BASE = "http://127.0.0.1:8086"
ROOT = "/api/v1/donations"
TOPIC = "donation.status-changed.v1"


class DonationJourneyMixin:
    def institution(self):
        token = self.register_and_login("ORGANIZATIONAL")[1]["accessToken"]
        org = self.request(self.organization_base_url, "POST", ORGS, 201, token=token,
                           body={"name": "School " + uuid4().hex, "organizationType": "INSTITUTION"})["data"]
        return token, "?organizationId=" + org["id"]

    def donation_fixture(self):
        if os.getenv("E2E_DONATION") != "true":
            self.skipTest("Requires isolated Donation stack")
        self.assertFalse(self.oidc or self.behind_alb)
        self.assertEqual([self.identity_base_url, self.organization_base_url, self.device_base_url, PUBLICATION],
                         [f"http://127.0.0.1:{port}" for port in range(8081, 8085)])
        self.repair_actors()
        self.recipient = self.institution()
        self.asset = self.equipment()
        self.draft = dict(deviceId=self.asset, publicationType="DONATION", title="School laptop",
                          category="Computers", deviceCondition="WORKING")
        self.listing = self.request(PUBLICATION, "POST", PUBLICATIONS, 201,
                                    token=self.owner, body=self.draft)["data"]["id"]
        self.path = PUBLICATIONS + "/" + self.listing
        self.request(PUBLICATION, "POST", self.path + "/publish", 200, token=self.owner)
        return self.apply_for(self.recipient)

    def apply_for(self, party):
        token, scope = party
        return self.request(BASE, "POST", ROOT + scope, 201, token=token,
                            extra_headers={"Idempotency-Key": str(uuid4())},
                            body={"publicationId": self.listing, "purpose": "Lab"})["data"]["id"]

    def decide(self, case, action, version, party=None, expected=200, key=None):
        token, scope = party or (self.owner, "")
        return self.request(BASE, "POST", f"{ROOT}/{case}/{action}{scope}", expected, token=token,
                            extra_headers={"Idempotency-Key": str(key or uuid4())}, body={"expectedVersion": version})

    def donation_detail(self, case):
        return self.request(BASE, "GET", ROOT + "/" + case, 200, token=self.owner)["data"]

    def test_donation_transfer_and_permanent_closure(self):
        case = self.donation_fixture()
        paths = self.request(BASE, "GET", "/v3/api-docs", 200)["paths"]
        for suffix in ("accept", "reject", "cancel", "deliver", "confirm-receipt"):
            self.assertIn("post", paths[ROOT + "/{id}/" + suffix])
        self.assertIn("get", paths[ROOT + "/{id}"])
        self.assertTrue({"get", "post"} <= paths[ROOT].keys())
        offset = self.kafka_offset(TOPIC)
        pub_offset = self.kafka_offset("reboot.publication.events.v1")
        self.assertEqual(self.decide(case, "accept", 1)["data"]["status"], "ACCEPTED")
        self.request(PUBLICATION, "GET", self.path, 404, token=self.owner)
        self.assertEqual(self.decide(case, "deliver", 2)["data"]["status"], "DELIVERED")
        self.decide(case, "confirm-receipt", 3, expected=403)
        key = uuid4()
        result = self.decide(case, "confirm-receipt", 3, self.recipient, key=key)["data"]
        self.assertEqual((result["status"], result["version"]), ("COMPLETED", 4))
        self.assertEqual(self.decide(case, "confirm-receipt", 3, self.recipient, key=key)["data"], result)
        token, scope = self.recipient
        device = self.request(self.device_base_url, "GET", DEVICES + "/" + self.asset + scope, 200, token=token)["data"]
        self.assertEqual(device["ownershipRevision"], 2)
        self.archive(self.asset, 403)
        self.request(PUBLICATION, "POST", self.path + "/publish", 409, token=self.owner)
        self.request(PUBLICATION, "POST", PUBLICATIONS, (403, 409), token=self.owner, body=self.draft)
        self.assertEqual(self.request(PUBLICATION, "GET", self.path, 200, token=self.owner)["data"]["status"], "CLOSED")
        self.assertEqual(self.donation_detail(case)["status"], "COMPLETED")
        self.assert_kafka_event(TOPIC, offset, case, TOPIC, "toStatus", "COMPLETED")
        self.assert_publication_event(self.listing, pub_offset, "publication.closed.v1")

    def test_donation_competing_institutions_and_permissions(self):
        first = self.donation_fixture()
        second = self.apply_for(self.institution())
        self.decide(first, "accept", 1, self.recipient, 403)
        self.decide(first, "cancel", 1, expected=403)
        self.decide(second, "cancel", 1, self.recipient, 404)
        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(lambda case: self.decide(case, "accept", 1, expected=(200, 409)), (first, second)))
        self.assertEqual(sum("data" in row for row in results), 1)
        winner, loser = (first, second) if "data" in results[0] else (second, first)
        self.assertEqual(self.donation_detail(winner)["status"], "ACCEPTED")
        self.assertEqual(self.donation_detail(loser)["status"], "REJECTED")
        self.decide(loser, "accept", 2, expected=409)
        self.assertEqual(self.open_case(self.asset, 409)["error"]["code"], "DEVICE_RESERVED")
        self.decide(winner, "cancel", 2)
        self.await_cleanup(winner)

    def await_cleanup(self, case):
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            row = self.donation_detail(case)
            self.assertEqual((row["status"], row["version"]), ("CANCELLED", 3))
            if not row.get("pendingAction"):
                self.assertEqual(self.request(PUBLICATION, "GET", self.path, 200)["data"]["status"], "PUBLISHED")
                self.await_release(self.asset)
                return
            time.sleep(0.4)
        self.fail("Donation cleanup did not drain")

    def test_donation_interrupted_cancellation(self):
        case = self.donation_fixture()
        self.decide(case, "accept", 1)
        # Only suspend the local Publication process started by this isolated job.
        pid = int((Path(os.environ["RUNNER_TEMP"]) / "publication-service.pid").read_text())
        self.assertIn(b"e2e-jars/publication.jar", Path(f"/proc/{pid}/cmdline").read_bytes().split(b"\0"))
        os.kill(pid, signal.SIGSTOP)
        try:
            self.decide(case, "cancel", 2, self.recipient)
            time.sleep(3)
            self.assertEqual(self.donation_detail(case)["pendingAction"], "RELEASE")
        finally:
            os.kill(pid, signal.SIGCONT)
        self.await_cleanup(case)

    def test_donation_cannot_displace_repair(self):
        case = self.donation_fixture()
        repair = self.open_case(self.asset)["data"]
        self.decide(case, "accept", 1, expected=422)
        self.assertEqual(self.donation_detail(case)["status"], "REQUESTED")
        self.archive(self.asset, 409)
        self.request("http://127.0.0.1:8085", "POST", "/api/v1/repairs/" + repair["id"] + "/cancel",
                     200, token=self.owner, body={"version": 1})
        self.await_release(self.asset)

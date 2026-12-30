"""Integrated Recycling lifecycle journeys on the isolated local stack."""
import os
from uuid import uuid4

from publication_journey import PUBLICATION, PUBLICATIONS
from repair_journey import DEVICES, ORGS

BASE = "http://127.0.0.1:8087"
ROOT = "/api/v1/recycling"


class RecyclingJourneyMixin:
    def recycling_fixture(self):
        if os.getenv("E2E_RECYCLING") != "true":
            self.skipTest("Requires isolated Recycling stack")
        self.assertFalse(self.oidc or self.behind_alb)
        self.repair_actors()
        _, center_auth = self.register_and_login("ORGANIZATIONAL")
        self.provider = center_auth["accessToken"]
        center = self.request(self.organization_base_url, "POST", ORGS, 201, token=self.provider,
                              body={"name": "Recycling " + uuid4().hex,
                                    "organizationType": "RECYCLING_CENTER"})["data"]
        self.center = center["id"]
        self.asset = self.equipment()
        draft = {"deviceId": self.asset, "publicationType": "RECYCLING", "title": "Recycle laptop",
                 "category": "Computers", "deviceCondition": "WORKING"}
        listing = self.request(PUBLICATION, "POST", PUBLICATIONS, 201, token=self.owner,
                               body=draft)["data"]["id"]
        self.request(PUBLICATION, "POST", PUBLICATIONS + "/" + listing + "/publish", 200,
                     token=self.owner)
        return self.request(BASE, "POST", ROOT, 201, token=self.owner,
                            extra_headers={"Idempotency-Key": str(uuid4())},
                            body={"deviceId": self.asset, "providerOrganizationId": self.center,
                                  "publicationId": listing,
                                  "notes": "Recycle after inspection"})["data"]["id"]

    def recycling_change(self, case, action, version, token=None, organization=None, expected=200):
        scope = "?organizationId=" + organization if organization else ""
        return self.request(BASE, "POST", f"{ROOT}/{case}/{action}{scope}", expected,
                            token=token or self.owner,
                            extra_headers={"Idempotency-Key": str(uuid4())},
                            body={"expectedVersion": version})

    def test_recycling_lifecycle_history_and_authorization(self):
        case = self.recycling_fixture()
        self.assertEqual(self.request(BASE, "GET", ROOT + "/" + case, 200,
                                      token=self.owner)["data"]["status"], "REQUESTED")
        self.request(BASE, "GET", ROOT + "/" + case + "/history", 200, token=self.owner)
        self.request(BASE, "POST", ROOT + "/" + case + "/reject", 401,
                     extra_headers={"Idempotency-Key": str(uuid4())}, body={"expectedVersion": 1})
        self.recycling_change(case, "accept", 1, token=self.owner, expected=403)
        self.recycling_change(case, "accept", 1, token=self.provider, organization=self.center)
        self.recycling_change(case, "receive", 2, token=self.provider, organization=self.center)
        self.recycling_change(case, "process", 3, token=self.provider, organization=self.center)
        result = self.recycling_change(case, "complete", 4, token=self.provider,
                                       organization=self.center)["data"]
        self.assertEqual((result["status"], result["version"]), ("COMPLETED", 5))
        history = self.request(BASE, "GET", ROOT + "/" + case + "/history", 200,
                               token=self.owner)["data"]
        self.assertEqual([row["toStatus"] for row in history],
                         ["REQUESTED", "ACCEPTED", "RECEIVED", "PROCESSING", "COMPLETED"])

    def test_recycling_reject_and_cancel_before_receive(self):
        rejected = self.recycling_fixture()
        outsider = self.register_and_login()[1]["accessToken"]
        self.recycling_change(rejected, "reject", 1, token=outsider, expected=403)
        self.recycling_change(rejected, "reject", 1, token=self.provider, organization=self.center)
        cancelled = self.recycling_fixture()
        self.recycling_change(cancelled, "cancel", 1)
        self.assertEqual(self.request(BASE, "GET", ROOT + "/" + cancelled, 200,
                                      token=self.owner)["data"]["status"], "CANCELLED")

"""Local, isolated Repair journeys. No remote deployment targets."""
import json
import os
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from uuid import UUID, uuid4

from workload_issuer import sign

BASE = "http://127.0.0.1:8085"
ROOT = "/api/v1/repairs"
DEVICES = "/api/v1/devices"
ORGS = "/api/v1/organizations"
TOPIC = "repair.status-changed.v1"


class RepairJourneyMixin:
    def repair_actors(self):
        if self.oidc or self.behind_alb or os.getenv("E2E_REPAIR") != "true":
            self.skipTest("Requires isolated Repair stack and workload issuer")
        self.person, auth = self.register_and_login()
        self.owner = auth["accessToken"]
        _, provider = self.register_and_login("ORGANIZATIONAL")
        self.provider = provider["accessToken"]
        shop = self.request(self.organization_base_url, "POST", ORGS, 201, token=self.provider,
                            body={"name": f"Repair {uuid4().hex}", "organizationType": "REPAIR_SHOP"})["data"]
        self.assertEqual(shop["status"], "ACTIVE")
        self.shop = shop["id"]
        self.scope = "?organizationId=" + self.shop

    def equipment(self):
        return self.request(self.device_base_url, "POST", DEVICES, 201, token=self.owner,
                            body={"deviceType": "Laptop", "condition": "WORKING",
                                  "serialNumber": "private-" + uuid4().hex})["data"]["id"]

    def open_case(self, device, expected=201, key=None, actor=None):
        return self.request(BASE, "POST", ROOT, expected, token=actor or self.owner,
                            extra_headers={"Idempotency-Key": str(key or uuid4())},
                            body={"deviceId": device, "providerOrganizationId": self.shop, "problem": "Screen"})

    def archive(self, device, expected):
        return self.request(self.device_base_url, "POST", f"{DEVICES}/{device}/archive", expected, token=self.owner)

    def await_release(self, device):
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            result = self.archive(device, (200, 409))
            if "data" in result:
                self.assertEqual(result["data"]["status"], "ARCHIVED")
                return
            self.assertEqual(result["error"]["code"], "DEVICE_RESERVED")
            time.sleep(0.25)
        self.fail("Reservation did not drain before deadline")

    def kafka(self, tool, *args):
        return subprocess.run(["docker", "exec", os.getenv("DEVICE_KAFKA_CONTAINER", "reboot-kafka"),
                               tool, "--bootstrap-server", "localhost:29092", "--topic", TOPIC, *args],
                              check=True, capture_output=True, text=True, timeout=35).stdout

    def test_repair_01_lifecycle(self):
        self.repair_actors()
        offset = self.kafka("kafka-get-offsets", "--time", "-1").strip().rsplit(":", 1)[1]
        expected = {}
        for actions in (("quote", "accept", "start", "complete", "confirm"), ("quote", "reject"),
                        ("cancel",), ("quote", "cancel"), ("quote", "accept", "cancel")):
            with self.subTest(actions=actions):
                device, key = self.equipment(), uuid4()
                row = self.open_case(device, key=key)["data"]
                self.assertEqual(self.open_case(device, 200, key)["data"], row)
                path = ROOT + "/" + row["id"]
                states = expected[row["id"]] = ["REQUESTED"]
                self.assertEqual((row["status"], row["version"]), ("REQUESTED", 1))
                self.assertEqual(self.open_case(device, 409)["error"]["code"], "DEVICE_RESERVED")
                quote = None
                for action in actions:
                    self.assertEqual(self.archive(device, 409)["error"]["code"], "DEVICE_RESERVED")
                    provider = action in ("quote", "start", "complete")
                    body = {"version": row["version"]}
                    if action == "quote":
                        body.update(work="Cable", amount="12.00", currency="USD")
                    if action in ("accept", "reject"):
                        body["quoteId"] = quote["id"]
                    row = self.request(BASE, "POST", path + "/" + action + (self.scope if provider else ""),
                                       200, token=self.provider if provider else self.owner, body=body)["data"]
                    states.append(dict(quote="QUOTED", accept="ACCEPTED", start="IN_PROGRESS",
                                       complete="COMPLETED", confirm="CLOSED", reject="REJECTED",
                                       cancel="CANCELLED")[action])
                    self.assertEqual((row["status"], row["version"]), (states[-1], len(states)))
                    if action == "quote":
                        quote = row["quote"]
                        UUID(quote["id"])
                        self.assertEqual(quote["amount"], "12.00")
                    self.assertEqual(row.get("quote"), quote)
                history = self.request(BASE, "GET", path + "/history", 200, token=self.owner)["data"]["items"]
                self.assertEqual([h["toStatus"] for h in history], states)
                self.assertEqual([h["version"] for h in history], list(range(1, len(states)+1)))
                self.assertTrue(all(h["occurredAt"].endswith("Z") for h in history))
                first = self.request(BASE, "GET", path + "/history?limit=1", 200, token=self.owner)["data"]
                tail = self.request(BASE, "GET", path + "/history?cursor=" + first["nextCursor"],
                                    200, token=self.owner)["data"]
                self.assertEqual(first["items"] + tail["items"], history)
                self.await_release(device)
                self.assertEqual(self.open_case(device, 409)["error"]["code"], "DEVICE_ARCHIVED")
        count = sum(map(len, expected.values()))
        lines = self.kafka("kafka-console-consumer", "--partition", "0", "--offset", offset,
                           "--timeout-ms", "20000", "--max-messages", str(count), "--property", "print.key=true")
        seen, ids = {key: [] for key in expected}, set()
        for line in lines.splitlines():
            key, payload = line.split("\t", 1)
            event = json.loads(payload)
            self.assertEqual(event["eventType"], TOPIC)
            ids.add(UUID(event["eventId"]))
            data = event["data"]
            self.assertEqual(data["repairId"], key)
            seen[key].append(data["toStatus"])
            self.assertEqual(data["version"], len(seen[key]))
        self.assertEqual(seen, expected)
        self.assertEqual(len(ids), count)

    def test_repair_quote_errors_and_reuse(self):
        self.repair_actors()
        device = self.equipment()
        first = self.open_case(device)["data"]
        path = ROOT + "/" + first["id"]
        quote = path + "/quote" + self.scope
        offer = {"version": 1, "work": "Cable", "amount": "12.00", "currency": "USD"}
        for invalid in ({"work": " "}, {"amount": "0.00"}, {"amount": "0.999"},
                        {"amount": "10000000000.00"}, {"currency": "EUR"}):
            self.assert_error(BASE, "POST", quote, 422, "VALIDATION_FAILED", token=self.provider,
                              body={**offer, **invalid})
        quoted = self.request(BASE, "POST", quote, 200, token=self.provider, body=offer)["data"]
        self.assert_error(BASE, "POST", quote, 409, "VERSION_CONFLICT", token=self.provider, body=offer)
        self.assert_error(BASE, "POST", quote, 409, "INVALID_TRANSITION", token=self.provider,
                          body={**offer, "version": 2})
        self.assert_error(BASE, "POST", path + "/accept", 409, "QUOTE_MISMATCH", token=self.owner,
                          body={"version": 2, "quoteId": str(uuid4())})
        self.assertEqual(self.request(BASE, "GET", path, 200, token=self.owner)["data"], quoted)
        self.request(BASE, "POST", path + "/reject", 200, token=self.owner,
                     body={"version": 2, "quoteId": quoted["quote"]["id"]})
        self.assert_error(BASE, "POST", path + "/cancel", 409, "INVALID_TRANSITION",
                          token=self.owner, body={"version": 3})
        history = self.request(BASE, "GET", path + "/history", 200, token=self.owner)["data"]
        self.assertEqual([row["toStatus"] for row in history["items"]], ["REQUESTED", "QUOTED", "REJECTED"])
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            result = self.open_case(device, (201, 409))
            if "data" in result:
                new_id = result["data"]["id"]
                self.assertNotEqual(new_id, first["id"])
                self.request(BASE, "POST", ROOT + "/" + new_id + "/cancel", 200,
                             token=self.owner, body={"version": 1})
                self.await_release(device)
                return
            self.assertEqual(result["error"]["code"], "DEVICE_RESERVED")
            time.sleep(0.25)
        self.fail("No new case after rejection")

    def test_repair_member_and_privacy(self):
        self.repair_actors()
        target, auth = self.register_and_login("ORGANIZATIONAL")
        member = auth["accessToken"]
        members = ORGS + "/" + self.shop + "/members"
        invited = self.request(self.organization_base_url, "POST", members, 201, token=self.provider,
                               body={"userId": target["id"], "role": "MEMBER"})["data"]
        membership = members + "/" + invited["id"]
        self.request(self.organization_base_url, "PATCH", membership, 200, token=self.provider,
                     body={"status": "ACTIVE"})
        outsider = self.register_and_login()[1]["accessToken"]
        devices = [self.equipment(), self.equipment()]
        company_device = self.request(self.device_base_url, "POST", DEVICES + self.scope, 201,
                                      token=self.provider, body={"deviceType": "Monitor", "condition": "WORKING"})
        self.open_case(company_device["data"]["id"], 403)
        self.open_case(devices[0], 403, actor=self.provider)
        self.open_case(devices[0], 403, actor=outsider)
        rows = [self.open_case(device)["data"] for device in devices]
        path = ROOT + "/" + rows[0]["id"]
        self.request(BASE, "GET", path, 401)
        self.request(BASE, "GET", path, 401, token="invalid")
        self.request(BASE, "GET", path, 403, token=outsider)
        self.request(BASE, "GET", path, 403, token=self.provider)
        self.request(BASE, "GET", path + self.scope, 403, token=self.owner)
        self.request(BASE, "GET", path + self.scope, 200, token=member)
        self.request(BASE, "POST", path + "/quote" + self.scope, 403, token=member,
                     body={"work": "Cable", "version": 1, "amount": "1.00", "currency": "USD"})
        page = ROOT + self.scope + "&side=PROVIDER&limit=1"
        first = self.request(BASE, "GET", page, 200, token=member)["data"]
        self.assertFalse({"problem", "quote", "serialNumber"} & first["items"][0].keys())
        self.assertNotIn("total", first)
        next_page = page + "&cursor=" + first["nextCursor"]
        second = self.request(BASE, "GET", next_page, 200, token=member)["data"]
        self.assertEqual({first["items"][0]["id"], second["items"][0]["id"]}, {r["id"] for r in rows})
        self.request(BASE, "GET", next_page + "&status=REQUESTED", 400, token=member)
        self.request(self.organization_base_url, "PATCH", membership, 200, token=self.provider,
                     body={"status": "REVOKED"})
        self.request(BASE, "GET", next_page, 403, token=member)
        for row in rows:
            self.request(BASE, "POST", ROOT + "/" + row["id"] + "/cancel", 200, token=self.owner, body={"version": 1})
            self.await_release(row["deviceId"])

    def test_repair_reservation_fencing(self):
        self.repair_actors()
        device = self.equipment()
        now = int(time.time())
        claims = dict(iss="https://127.0.0.1:9443", sub="repair", azp="repair", aud=["reboot-device"],
                      scope="device:reserve:repair", iat=now, exp=now+120)
        workload = sign(claims)
        headers = {"X-Requester-Authorization": "Bearer " + self.owner}

        def binding():
            return (f"/api/v1/internal/devices/{device}/reservations/{uuid4()}"
                    f"?purpose=REPAIR&operationId={uuid4()}&requesterId={self.person['id']}")

        old, current = binding(), binding()
        for change, status in [({"sub": "other"}, 403), ({"azp": "other"}, 403), ({"scope": "other"}, 403),
                               ({"aud": ["other"]}, 401), ({"iat": now-200, "exp": now-100}, 401)]:
            self.request(self.device_base_url, "PUT", old, status, token=sign({**claims, **change}), extra_headers=headers)
        self.request(self.device_base_url, "PUT", old, 401, token=workload)
        self.request(self.device_base_url, "PUT", old, 403, token=workload,
                     extra_headers={"X-Requester-Authorization": "Bearer " + self.register_and_login()[1]["accessToken"]})
        self.request(self.device_base_url, "GET", old, 404, token=workload)
        self.request(self.device_base_url, "DELETE", old, 200, token=workload)
        self.assert_error(self.device_base_url, "PUT", old, 409, "RESERVATION_CLOSED",
                          token=workload, extra_headers=headers)
        self.request(self.device_base_url, "PUT", current, 201, token=workload, extra_headers=headers)
        self.request(self.device_base_url, "DELETE", old, 200, token=workload)
        active = self.request(self.device_base_url, "GET", current, 200, token=workload)["data"]
        self.assertEqual(active["state"], "ACTIVE")
        self.archive(device, 409)
        self.request(self.device_base_url, "DELETE", current, 200, token=workload)
        self.await_release(device)

    def test_repair_archive_race(self):
        self.repair_actors()
        device = self.equipment()
        with ThreadPoolExecutor(2) as pool:
            creation = pool.submit(self.open_case, device, (201, 409))
            archive = pool.submit(self.archive, device, (200, 409))
            case, archived = creation.result(), archive.result()
        self.assertNotEqual("data" in case, "data" in archived)
        if "data" in case:
            self.assertEqual(archived["error"]["code"], "DEVICE_RESERVED")
            self.request(BASE, "POST", ROOT + "/" + case["data"]["id"] + "/cancel", 200,
                         token=self.owner, body={"version": 1})
            self.await_release(device)
        else:
            self.assertEqual(case["error"]["code"], "DEVICE_ARCHIVED")

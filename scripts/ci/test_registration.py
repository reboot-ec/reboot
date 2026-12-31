"""Static checks for the literal registration blocks used by REBOOT."""
import json
import re
import unittest

from changes import CATALOG, ENVIRONMENTS, ROOT, consumers, reactor, shared_dependencies, unique_keys


def read(path):
    return (ROOT / path).read_text(encoding="utf8")


def attributes(source, name):
    # Only inspect literal assignments within an indented service block.
    block = re.search(rf"(?ms)^( +){name} = \{{\n(.*?)^\1\}}", source)
    if not block:
        raise ValueError(f"Missing registration for {name}")
    return dict(re.findall(r'(?m)^ +(\w+) += +"?([\w./-]+)"? *$', block[2]))


class Registration(unittest.TestCase):
    def test_inventory(self):
        with self.assertRaises(ValueError):
            json.loads('{"duplicate": {}, "duplicate": {}}', object_pairs_hook=unique_keys)
        modules, _ = reactor()
        self.assertTrue(CATALOG)
        self.assertCountEqual([v["module"] for v in CATALOG.values()],
                              [m for m in modules if m.startswith("backend/")])
        self.assertEqual({path.parent.relative_to(ROOT).as_posix()
                          for path in (ROOT / "backend").glob("*/pom.xml")},
                         {item["module"] for item in CATALOG.values()})
        jars = [item["coordinates"].split(":", 1)[1] for item in CATALOG.values()]
        self.assertEqual(len(jars), len(set(jars)), "Overlapping JAR names in artifact staging")
        for field in ("port", "postgresPort", "priority", "route", "coordinates"):
            values = [item[field] for item in CATALOG.values() if field in item]
            self.assertEqual(len(values), len(set(values)), field)
        graph = shared_dependencies()
        for name, item in CATALOG.items():
            self.assertRegex(name, r"^[a-z][a-z0-9]*$")
            self.assertIsInstance(item["requires"], list)
            self.assertTrue(set(item["requires"]) <= CATALOG.keys() - {name})
            self.assertEqual(len(item["requires"]), len(set(item["requires"])))
            self.assertIs(type(item.get("kafka", False)), bool)
            if item.get("kafka"):
                self.assertIn("postgresPort", item)
            if "postgresPort" in item:
                self.assertTrue(1 <= item["postgresPort"] <= 65535)
            self.assertIsInstance(item["integration"], list)
            self.assertTrue(item["integration"] and all(item["integration"]))
            self.assertTrue(all(isinstance(test, str) for test in item["integration"]))
            self.assertRegex(item["route"], r"^/api/v1/[a-z0-9-]+$")
            self.assertEqual(item["health"], "/actuator/health")
            self.assertTrue(1 <= item["priority"] <= 50000)
            port = item["port"]
            self.assertTrue(1 <= port <= 65535)
            module = item["module"]
            self.assertEqual(item["coordinates"], modules[module][1])
            _, artifact, version = item["coordinates"].split(":")
            docker = read(f"{module}/Dockerfile")
            self.assertIn(f"/workspace/{module}/target/{artifact}-{version}.jar", docker)
            self.assertRegex(docker, rf"(?m)^EXPOSE {port}$")
            for library in graph:
                if library.startswith("shared/") and name in consumers(graph, library):
                    self.assertIn(f"COPY {library}/src/main/", docker)
                    self.assertIn(f"--reactor {module}", docker)
            spring = read(f"{module}/src/main/resources/application.yml")
            self.assertIn("port: $" + "{SERVER_PORT:" + str(port) + "}", spring)
            self.assertIn(f"name: {name}-service", spring)
            self.assertIn("include: health", spring)
            self.assertTrue(any('RequestMapping("' + item["route"] + '")' in read(controller)
                                for controller in (ROOT / module / "src/main").rglob("*Controller.java")))
            compose = read(f"infrastructure/docker/compose.{name}.yml" if item.get("postgresPort")
                           else "tests/e2e/compose.yml")
            self.assertIn(f"  {name}-service:", compose)
            self.assertIn(f"context: ../..\n      dockerfile: {module}/Dockerfile", compose)
            self.assertIn(f':{port}"', compose)
            self.assertIn(f"jdbc:postgresql://{name}-db:5432/", compose)
            self.assertIn(f"{name.upper()}_DB_NAME={name}_db", read(".env.example"))
            if item.get("postgresPort"):
                self.assertIn(f":{port}{item['health']}", compose)
                self.assertIn(f"{name.upper()}_DB_HOST_PORT:-{item['postgresPort']}", compose)
            if item.get("kafka"):
                self.assertIn("KAFKA_BOOTSTRAP_SERVERS: kafka:29092", compose)

    def test_client_defaults(self):
        frontend = read("frontend/packages/api-client/src/index.ts")
        e2e = read("tests/e2e/run.py") + read("tests/e2e/publication_journey.py")
        load = "\n".join(read(path) for path in (ROOT / "tests/load").rglob("*.js"))
        for name, item in CATALOG.items():
            key = name.upper()
            if f"VITE_{key}_API_URL" in frontend:
                self.assertIn(f"VITE_{key}_API_URL?.trim() || 'http://localhost:{item['port']}'", frontend)
            if f"__ENV.{key}_BASE_URL" in load:
                self.assertRegex(load, rf"__ENV\.{key}_BASE_URL[^\n]*127\.0\.0\.1:{item['port']}\b")
            if f'"{key}_BASE_URL"' in e2e:
                self.assertIn(f'"{key}_BASE_URL", "http://127.0.0.1:{item["port"]}"', e2e)

    def test_environment_contracts(self):
        runtime = {}
        counts = {}
        for env in ENVIRONMENTS:
            folder = f"infrastructure/terraform/environments/{env}"
            definitions = read(folder + "/services.tf")
            example = read(folder + "/terraform.tfvars.example")
            counts[env] = int(re.search(r"(?m)^ecs_desired_count += +(\d+)", example)[1])
            for name, item in CATALOG.items():
                base = name in ("identity", "organization")
                service = attributes(definitions if base else example, name)
                database = attributes((definitions if base else example).split(
                    "default_database_configs =" if base else "additional_database_configs =")[1], name)
                self.assertEqual(database["database_name"], name + "_db")
                expected = dict(container_name=name + "-service", port=str(item["port"]),
                                path_prefix=item["route"], priority=str(item["priority"]),
                                health_check_path=item["health"])
                self.assertEqual({k: service[k] for k in expected}, expected)
                for key in ("cpu", "memory"):
                    self.assertNotIn(key, item)
                    self.assertGreater(int(service[key]), 0)
                if not base:
                    self.assertEqual(service["image_ready"], "false")
                    self.assertEqual(service["routes_enabled"], "false")
            runtime[env] = definitions.split("service_runtime_configs =")[1].replace(
                "local.kafka_enabled", "var.enable_kafka")
            for key in ("JWT_SECRET", "DEVICE_OIDC_AUDIENCE", "PUBLICATION_JWT_AUDIENCE",
                        "DEVICE_OUTBOX_ENABLED", "PUBLICATION_MESSAGING_ENABLED",
                        "KAFKA_BOOTSTRAP_SERVERS", "PUBLICATION_DEVICE_BASE_URL",
                        "_IDENTITY_BASE_URL", "_ORGANIZATION_BASE_URL"):
                self.assertIn(key, runtime[env])
        self.assertEqual(runtime["qa"], runtime["prod"])
        self.assertGreater(counts["prod"], counts["qa"])

    def test_topics(self):
        folder = "infrastructure/terraform/modules/kafka/"
        base = read(folder + "create-topics.sh")
        extra = read(folder + "extra-topics.txt").splitlines()
        self.assertEqual(len(set(extra)), len(extra))
        self.assertIn("device.registered.v1", base)
        self.assertIn("--if-not-exists", base)
        required = {"device.archived.v1", "device.condition-updated.v1",
                    "publication.device-events.dlt.v1", "reboot.publication.events.v1"}
        legacy = {"publication.published.v1", "publication.closed.v1", "publication.cancelled.v1"}
        self.assertTrue(required | legacy <= set(extra))
        for topic in extra:
            self.assertRegex(topic, r"^[a-z0-9][a-z0-9.-]+$")
        compose = read("infrastructure/docker/compose.yml")
        self.assertIn("extra-topics.txt:/opt/reboot/extra-topics.txt:ro", compose)
        self.assertIn("--if-not-exists", compose)
        self.assertIn('done < /opt/reboot/extra-topics.txt', compose)
        self.assertNotIn("  kafka-topics:", read("infrastructure/docker/compose.publication.yml"))
        self.assertIn("modules/kafka/extra-topics.txt", read("scripts/ci/backend.sh"))
        self.assertIn('KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"', compose)
        self.assertIn("KAFKA_AUTO_CREATE_TOPICS_ENABLE=false", read(folder + "bootstrap.sh.tftpl"))
        self.assertIn("bootstrap_extra_topics = true",
                      read("infrastructure/terraform/environments/prod/terraform.tfvars.example"))
        for env in ENVIRONMENTS:
            kafka = read(f"infrastructure/terraform/environments/{env}/kafka.tf")
            self.assertRegex(kafka, r"extra_topics += .*modules/kafka/extra-topics\.txt")

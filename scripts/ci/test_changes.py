import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from unittest.mock import patch

from changes import shared_dependencies, CATALOG, CLIENTS, ENVIRONMENTS, consumers, diff, outputs, select


class Selection(unittest.TestCase):
    def test_catalog(self):
        self.assertEqual(set(CATALOG), {"identity", "organization", "device", "publication",
                                        "repair", "donation", "recycling"})
        for name, item in CATALOG.items():
            module = Path(__file__).resolve().parents[2] / item["module"]
            self.assertTrue((module / "pom.xml").is_file())
            self.assertIn(f"EXPOSE {item['port']}", (module / "Dockerfile").read_text())
            self.assertEqual(select([item["module"]+"/src/main/java/Core.java"])["services"], [name])

    def test_shared_libraries(self):
        for module in ("security", "web", "events"):
            path = f"shared/reboot-common-{module}/"
            for file in ("src/main/java/Example.java", "src/test/java/ExampleTest.java"):
                result = select([path + file])
                expected = consumers(shared_dependencies(), path.rstrip("/"))
                self.assertTrue({"device", "publication"} <= expected)
                if module == "security":
                    self.assertIn("organization", expected)
                self.assertEqual(set(result["services"]), expected)
                self.assertEqual(result["frontend_clients"], [])
            self.assertEqual(select([path + "src/test/java/Test.java"], ci=False)["services"], [])
        self.assertEqual(select(["shared/unknown/pom.xml"])["services"], list(CATALOG))

    def test_transitive_consumers(self):
        graph = {"shared/b": {"shared/a"}, "backend/device-service": {"shared/b"},
                 "backend/publication-service": {"shared/a"}}
        self.assertEqual(consumers(graph, "shared/a"), {"device", "publication"})

    def test_reactor_changes_cover_previous_consumers(self):
        for path in ("backend/device-service/pom.xml", "shared/deleted/pom.xml",
                     "shared/reboot-common-events/pom.xml", "shared/reboot-common-web/build.xml",
                     "shared/deleted/src/main/java/Removed.java"):
            self.assertEqual(select([path])["services"], list(CATALOG))

    def test_coordinates_and_removed_dependency(self):
        parent = "<groupId>demo</groupId><artifactId>root</artifactId><version>1</version>"
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            paths = ["shared/first", "shared/second", "backend/example-service"]
            modules = "".join(f"<module>{path}</module>" for path in paths)
            (root / "pom.xml").write_text(f"<project>{parent}<modules>{modules}</modules></project>")

            def write(index, artifact, dependency=None):
                directory = root / paths[index]
                directory.mkdir(parents=True, exist_ok=True)
                dep = (f"<dependency><groupId>demo</groupId><artifactId>{dependency}</artifactId>"
                       "</dependency>") if dependency else ""
                (directory / "pom.xml").write_text(
                    f"<project><parent>{parent}</parent><artifactId>{artifact}</artifactId>"
                    f"<dependencies>{dep}</dependencies></project>")

            write(0, "core")
            write(1, "adapter", "core")
            write(2, "different-name", "adapter")
            with patch.dict(CATALOG, example={"module": paths[2], "requires": []}):
                for library in paths[:2]:
                    self.assertEqual(consumers(shared_dependencies(root), library), {"example"})
                self.assertEqual(select([paths[2] + "/src/main/App.java"])["services"], ["example"])
                write(1, "adapter")
                self.assertFalse(consumers(shared_dependencies(root), paths[0]))
                self.assertIn("example", select([paths[1] + "/pom.xml"])["services"])
                write(1, "adapter", "${unknown}")
                with patch("changes.shared_dependencies", side_effect=lambda: shared_dependencies(root)):
                    self.assertEqual(select([paths[0] + "/src/main/A.java"])["services"], list(CATALOG))

    def test_empty(self):
        self.assertEqual(select(["docs/diagram.svg", "backend/device-service/README.md"]),
                         dict(all=False, services=[], frontend_clients=[], terraform_envs=[],
                              observability=False, tests=[]))

    def test_single_service_is_selective(self):
        result = select(["backend/device-service/src/main/java/Core.java"])
        self.assertEqual(result["services"], ["device"])
        self.assertEqual(result["frontend_clients"], [])

    def test_shared_library_propagates_only_to_consumers(self):
        result = select(["shared/reboot-common-events/src/main/java/Event.java"])
        self.assertEqual(result["services"], ["device", "publication", "repair",
                                               "donation", "recycling"])
        self.assertNotIn("identity", result["services"])
        self.assertNotIn("organization", result["services"])

    def test_monitoring_changes_select_observability_only(self):
        for path in ("infrastructure/monitoring/prometheus.yml",
                     "infrastructure/docker/compose.prometheus.yml",
                     "infrastructure/docker/compose.grafana.yml"):
            result = select([path])
            self.assertTrue(result["observability"])
            self.assertEqual(result["services"], [])
            self.assertEqual(result["frontend_clients"], [])

    def test_contract(self):
        for service in CATALOG:
            expected = [k for k, v in CATALOG.items() if k == service or service in v["requires"]]
            paths = [CATALOG[service]["module"] + "/src/main/java/dto/Response.java"]
            self.assertEqual(select(paths)["services"], expected)
            self.assertEqual(select(paths, ci=False)["services"], [service])
            self.assertEqual(select(paths)["tests"], ["backend", "playwright"])

    def test_build(self):
        for path in ["pom.xml", ".mvn/wrapper/a", "mvnw.cmd", ".dockerignore",
                     "scripts/maven-package.sh", "infrastructure/docker/compose.yml", "shared/api.json"]:
            self.assertEqual(select([path])["services"], list(CATALOG))
        for path in ["frontend/package-lock.json", "frontend/packages/api-client/a", "frontend/web/src/a"]:
            self.assertEqual(select([path])["frontend_clients"], list(CLIENTS))
        for folder, client in [("mobile", "android"), ("desktop", "desktop")]:
            self.assertEqual(select([f"frontend/{folder}/a"])["frontend_clients"], [client])
        self.assertEqual(select(["infrastructure/docker/compose.device.yml"])["services"], ["device"])

    def test_suites(self):
        self.assertEqual(select(["frontend/e2e/a"])["tests"], ["playwright"])
        self.assertEqual(select(["tests/e2e/run.py"])["tests"], ["backend"])
        self.assertEqual(select(["backend/device-service/src/test/a"], ci=False)["services"], [])

    def test_terraform(self):
        topics = ["infrastructure/terraform/modules/kafka/create-topics.sh"]
        self.assertEqual(select(topics)["services"], [k for k, v in CATALOG.items() if v.get("kafka")])
        self.assertEqual(select(topics, ci=False)["services"], [])
        for target in ENVIRONMENTS:
            paths = [f"infrastructure/terraform/environments/{target}/main.tf"]
            self.assertEqual(select(paths)["terraform_envs"], [target])
        self.assertEqual(select(["infrastructure/terraform/modules/alb/main.tf"])["terraform_envs"],
                         list(ENVIRONMENTS))

    def test_full(self):
        for paths in [None, ["unknown"], [".github/workflows/ci.yml"], ["scripts/ci/services.json"]]:
            self.assertTrue(select(paths)["all"])
        self.assertTrue(outputs({"GITHUB_EVENT_NAME":"workflow_dispatch"})["all"])
        for base in ["", "0"*40, "--bad", "f"*40]:
            self.assertIsNone(diff(base, "a"*40))

    def test_git_history(self):
        with tempfile.TemporaryDirectory() as folder:
            previous = os.getcwd()
            try:
                os.chdir(folder)
                def git(*args):
                    return subprocess.check_output(["git", *args], text=True).strip()

                def commit():
                    git("add", ".")
                    git("-c", "user.name=CI", "-c", "user.email=ci@example.invalid",
                        "commit", "-qm", "fixture")
                    return git("rev-parse", "HEAD")

                git("init", "-q")
                old = Path("frontend/mobile/a b")
                new = Path("frontend/desktop/a b")
                old.parent.mkdir(parents=True)
                new.parent.mkdir()
                old.write_text("data")
                base = commit()
                old.rename(new)
                moved = commit()
                Path("README.md").write_text("docs")
                head = commit()
                result = outputs(dict(GITHUB_EVENT_NAME="push", BASE_SHA=moved, HEAD_SHA=head,
                                      LAST_SUCCESSFUL_QA_SHA=base, LAST_SUCCESSFUL_PROD_SHA=moved))
                self.assertEqual(result["frontend_clients"], [])
                self.assertEqual(result["cd_qa"]["clients"], ["desktop", "android"])
                self.assertEqual(result["cd_prod"]["clients"], [])
                self.assertIsNone(diff(head, base, deployed=True))
                new.unlink()
                self.assertEqual(diff(head, commit()), [new.as_posix()])
                git("checkout", "-qb", "other", base)
                Path("other.md").write_text("x")
                self.assertEqual(diff(head, commit(), pr=True), ["other.md"])
            finally:
                os.chdir(previous)

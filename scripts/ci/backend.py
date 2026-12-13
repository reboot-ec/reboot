"""Resolve catalog entries and check Maven evidence before packaging the runtime."""
import os
import json
from pathlib import Path
import shutil
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from changes import CATALOG


def check_reports(target, required):
    passed = set()
    for kind in ("surefire", "failsafe"):
        for report in (target / f"{kind}-reports").glob("TEST-*.xml"):
            suite = ET.parse(report).getroot()
            if int(suite.attrib["tests"]) <= 0 or any(
                int(suite.attrib[key]) for key in ("errors", "failures", "skipped")
            ):
                raise ValueError(f"Incomplete test suite: {report}")
            passed.add(suite.attrib["name"].split(".")[-1])
    expected = set(required)
    for src in (target.parent / "src/test/java").rglob("*.java"):
        if src.stem.endswith(("Test", "Tests", "IT")):
            expected.add(src.stem)
    if expected - passed or not passed.difference(required):
        raise ValueError(f"Missing integration or unit tests: {expected - passed}")
    coverage = ET.parse(target / "site/jacoco/jacoco.xml")
    if not any(int(c.get("covered")) > 0 for c in coverage.findall("./counter[@type='INSTRUCTION']")):
        raise ValueError("Missing JaCoCo instruction coverage")


def runtime(module, context):
    jar, = (module / "target").glob("*.jar")
    with ZipFile(jar) as archive:
        if not any(name.startswith("BOOT-INF/classes/") for name in archive.namelist()):
            raise ValueError("Expected an executable Spring Boot JAR")
    # Keep the local runtime stage verbatim. Only replace the Maven builder.
    source = (module / "Dockerfile").read_text(encoding="utf8")
    _, marker, runtime_stage = source.partition("\nFROM eclipse-temurin:")
    destination = f"/workspace/{jar.as_posix()}"
    if not marker or destination not in runtime_stage:
        raise ValueError("Dockerfile and packaged JAR disagree")
    context.mkdir()
    shutil.copyfile(jar, context / "app.jar")
    (context / "Dockerfile").write_text(
        f"FROM scratch AS build\nCOPY app.jar {destination}\n" + marker + runtime_stage,
        encoding="utf8")


if __name__ == "__main__":
    operation = sys.argv[1]
    if operation == "selected":
        selected = json.loads(os.environ["SERVICES"])
        if (not isinstance(selected, list) or not selected or
                any(not isinstance(name, str) for name in selected) or
                len(selected) != len(set(selected))):
            raise ValueError("SERVICES must be a non-empty list without duplicates")
        unknown = set(selected) - CATALOG.keys()
        if unknown:
            raise ValueError(f"Unknown services: {sorted(unknown)}")
        for name, item in CATALOG.items():
            if name in selected:
                print(name, item["module"], item.get("postgresPort", ""),
                      str(item.get("kafka", False)).lower(), sep="\t")
    elif operation in ("configure", "verify"):
        service = os.environ["SERVICE"]
        item = CATALOG[service]
        module = Path(item["module"])
        if operation == "configure":
            with open(os.environ["GITHUB_ENV"], "a", encoding="utf8") as env:
                print(f"MODULE={module}", f"POSTGRES_PORT={item.get('postgresPort', '')}",
                      f"KAFKA={str(item.get('kafka', False)).lower()}", sep="\n", file=env)
        else:
            check_reports(module / "target", item["integration"])
            runtime(module, Path("runtime"))
    else:
        raise ValueError("Unexpected backend operation")

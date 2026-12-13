"""Resolve catalog entries and check Maven evidence before packaging the runtime."""
import os
import json
from pathlib import Path
import shutil
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from changes import CATALOG


def read_xml(path, description):
    try:
        return ET.parse(path).getroot()
    except (OSError, ET.ParseError) as error:
        raise ValueError(f"Missing or invalid {description}: {path}") from error


def report_count(suite, report, key):
    try:
        return int(suite.attrib.get(key, 0))
    except ValueError as error:
        raise ValueError(f"Invalid {key} count in Maven test report {report}") from error


def check_test_reports(target):
    reports = [
        report
        for kind in ("surefire", "failsafe")
        for report in (target / f"{kind}-reports").glob("TEST-*.xml")
    ]
    if not reports:
        raise ValueError(f"Missing Maven test reports under {target}")

    totals = {"tests": 0, "errors": 0, "failures": 0, "skipped": 0}
    for report in reports:
        suite = read_xml(report, "Maven test report")
        for key in totals:
            totals[key] += report_count(suite, report, key)

    if totals["tests"] <= 0:
        raise ValueError(f"No tests were recorded in Maven reports under {target}")
    if totals["errors"] or totals["failures"]:
        raise ValueError(
            f"Maven tests failed under {target}: "
            f"{totals['failures']} failures, {totals['errors']} errors"
        )
    print(
        f"Validated {len(reports)} Maven test reports: "
        f"{totals['tests']} tests, {totals['failures']} failures, "
        f"{totals['errors']} errors, {totals['skipped']} skipped"
    )


def check_reports(target, required):
    executed = set()
    for kind in ("surefire", "failsafe"):
        for report in (target / f"{kind}-reports").glob("TEST-*.xml"):
            suite = read_xml(report, "Maven test report")
            name = suite.get("name")
            if not name:
                raise ValueError(f"Missing test suite name in Maven test report {report}")
            tests = report_count(suite, report, "tests")
            skipped = report_count(suite, report, "skipped")
            if tests > skipped:
                executed.add(name.split(".")[-1])
    check_test_reports(target)
    expected = set(required)
    for src in (target.parent / "src/test/java").rglob("*.java"):
        if src.stem.endswith(("Test", "Tests", "IT")):
            expected.add(src.stem)
    if expected - executed or not executed.difference(required):
        raise ValueError(f"Missing integration or unit tests: {expected - executed}")
    coverage = read_xml(target / "site/jacoco/jacoco.xml", "JaCoCo coverage report")
    try:
        covered = [
            int(counter.attrib["covered"])
            for counter in coverage.findall("./counter[@type='INSTRUCTION']")
        ]
    except (KeyError, ValueError) as error:
        raise ValueError("Invalid JaCoCo instruction coverage counter") from error
    if not any(count > 0 for count in covered):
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
    elif operation == "test-reports":
        check_test_reports(Path(sys.argv[2]))
    else:
        raise ValueError("Unexpected backend operation")

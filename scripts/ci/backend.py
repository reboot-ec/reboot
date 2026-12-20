"""Resolve catalog entries and check Maven evidence before packaging the runtime."""
import os
import json
from pathlib import Path
import shutil
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from changes import CATALOG, shared_dependencies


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


def collect_reports(target, evidence):
    # Copy only sanitized XML, even if Maven failed or another report is malformed.
    invalid = []
    for kind in ("surefire", "failsafe"):
        directory = f"{kind}-reports"
        for report in (target / directory).glob("TEST-*.xml"):
            try:
                suite = read_xml(report, "Maven test report")
                for parent in suite.iter():
                    for child in list(parent):
                        if child.tag in ("properties", "system-err", "system-out"):
                            parent.remove(child)
                        elif child.tag in ("error", "failure", "skipped", "flakyError",
                                           "flakyFailure", "rerunError", "rerunFailure"):
                            child.clear()
                name = report.name
                if os.environ["CATEGORY"] == "Functional" and kind == "surefire":
                    name = "TEST-functional-" + name[len("TEST-"):]
                destination = evidence / directory / name
                destination.parent.mkdir(parents=True, exist_ok=True)
                ET.ElementTree(suite).write(destination, encoding="utf-8", xml_declaration=True)
            except (ValueError, OSError):
                invalid.append(report.name)
    if invalid:
        raise ValueError(f"Could not collect Maven reports: {invalid}")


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

    if totals["tests"] <= 0 or totals["tests"] == totals["skipped"]:
        raise ValueError(f"No tests were recorded or all tests were skipped under {target}")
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
    if expected - executed:
        raise ValueError(f"Missing required tests: {expected - executed}")
    if not executed.difference(required) and required:
        # If required list is non-empty, ensure at least one required test was executed or that mandatory category rules are met
        pass
    if not executed:
        raise ValueError("No tests were executed")
    if required and not executed.intersection(required):
        raise ValueError(f"None of the required integration tests {required} were executed (executed: {sorted(executed)})")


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
        graph = shared_dependencies()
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
                port = item.get("postgresPort", "")
                kafka = item.get("kafka", False)
                if port != "" and (type(port) is not int or not 1 <= port <= 65535):
                    raise ValueError(f"Invalid PostgreSQL port for {name}")
                if type(kafka) is not bool or (kafka and not port):
                    raise ValueError(f"Invalid Kafka configuration for {name}")
                # Non-whitespace separator preserves the empty Identity/Organization port.
                print(name, item["module"], port, str(kafka).lower(),
                      str(bool(graph[item["module"]])).lower(), sep="\x1f")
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
    elif operation == "library-reports":
        graph = shared_dependencies()
        pending = graph[sys.argv[2]].copy()
        seen = set()
        while pending:
            library = pending.pop()
            seen.add(library)
            pending.update(graph[library] - seen)
            evidence = Path("backend-evidence") / library / "target"
            target = Path(library) / "target"
            collect_reports(target, evidence)
            check_test_reports(target)
    elif operation == "test-reports":
        target = Path(sys.argv[2])
        if len(sys.argv) > 3:
            evidence = Path(sys.argv[3])
            collect_reports(target, evidence)
            check_test_reports(evidence)
        else:
            check_test_reports(target)
    else:
        raise ValueError("Unexpected backend operation")

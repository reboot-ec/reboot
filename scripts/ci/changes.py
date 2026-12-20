"""REBOOT-60. Compute validation and advisory deployment scopes without network access."""
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

CATALOG = json.loads(Path(__file__).with_name("services.json").read_text())
CLIENTS = ("web", "desktop", "android")
ENVIRONMENTS = ("qa", "prod")
SUITES = ("backend", "playwright")


def diff(base, head, *, pr=False, deployed=False):
    """None denotes uncertainty. Disable rename detection to retain both paths."""
    if not all(re.fullmatch(r"[0-9a-fA-F]{40}", ref) and ref != "0"*40
               for ref in (base, head)):
        return None

    def git(*args):
        return subprocess.check_output(["git", *args], stderr=subprocess.PIPE)

    try:
        if pr:
            base = git("merge-base", base, head).decode().strip()
        elif deployed:
            git("merge-base", "--is-ancestor", base, head)
        data = git("diff", "--no-renames", "--name-only", "-z", base, head, "--")
        return [p for p in data.decode().split("\0") if p]
    except (subprocess.CalledProcessError, UnicodeError, OSError):
        return None


def shared_dependencies():
    """Read literal reactor dependencies only. Unknown models must widen selection."""
    root = Path(__file__).resolve().parents[2]
    parent = ET.parse(root / "pom.xml")
    modules = {node.text.strip() for node in parent.findall("./{*}modules/{*}module")}
    libraries = {Path(m).name: m for m in modules if m.startswith("shared/")}
    graph = {}
    for module in modules:
        pom = ET.parse(root / module / "pom.xml")
        if pom.findtext("./{*}artifactId") != Path(module).name:
            raise ValueError("Unexpected reactor artifact name")
        graph[module] = set()
        for dep in pom.findall(".//{*}dependency"):
            artifact = dep.findtext("{*}artifactId", "").strip()
            if not artifact or "$" in artifact:
                raise ValueError("Unresolved dependency")
            if artifact in libraries:
                graph[module].add(libraries[artifact])
    return graph


def consumers(graph, library):
    affected = {library}
    while True:
        more = {module for module, deps in graph.items() if deps & affected} - affected
        if not more:
            return {name for name, item in CATALOG.items() if item["module"] in affected}
        affected.update(more)


def select(paths, *, ci=True):
    services, clients, environments, suites = set(), set(), set(), set()
    full = paths is None
    graph = None
    for path in paths or ():
        if path.lower().endswith((".md", ".rst")) or path.startswith("docs/"):
            continue
        owner = next((key for key, item in CATALOG.items()
                      if path.startswith(item["module"] + "/")), None)
        if owner:
            if "/src/test/" in path and not ci:
                continue
            services.add(owner)
            if ci and re.search(r"/(controller|dto|event|contract|api|security|config)/|openapi|\.proto$", path, re.I):
                services.update(k for k, v in CATALOG.items() if owner in v["requires"])
                clients.update(CLIENTS)
        elif path in ("pom.xml", "scripts/maven-package.sh", ".dockerignore"):
            services.update(CATALOG)
        elif path.startswith((".mvn/", "mvnw")):
            if ci:
                services.update(CATALOG)
        elif path.startswith("shared/"):
            library = "/".join(path.split("/")[:2])
            try:
                if graph is None:
                    graph = shared_dependencies()
                affected = consumers(graph, library)
            except (OSError, ET.ParseError, ValueError, AttributeError):
                affected = set()
            if affected:
                if ci or "/src/test/" not in path:
                    services.update(affected)
            else:
                services.update(CATALOG)
                clients.update(CLIENTS)
        elif path.startswith(("infrastructure/docker/", ".env.example")):
            if ci:
                local = next((k for k in CATALOG if path.startswith((
                    f"infrastructure/docker/{k}-db/", f"infrastructure/docker/compose.{k}."))), None)
                services.update([local] if local else CATALOG)
        elif path.startswith("infrastructure/terraform/"):
            if ci and path == "infrastructure/terraform/modules/kafka/create-topics.sh":
                services.update(k for k, v in CATALOG.items() if v.get("kafka"))
            target = next((e for e in ENVIRONMENTS if path.startswith(
                f"infrastructure/terraform/environments/{e}/")), None)
            environments.update([target] if target else ENVIRONMENTS)
        elif path.startswith(("frontend/e2e/", "frontend/playwright.")):
            suites.add("playwright")
        elif path.startswith("frontend/desktop/"):
            clients.add("desktop")
        elif path.startswith("frontend/mobile/"):
            clients.add("android")
        elif path.startswith(("frontend/", ".npmrc", "package.json", "package-lock.json")):
            if ci or not path.startswith(("frontend/eslint.", "frontend/web/test/")):
                clients.update(CLIENTS)
        elif path.startswith("tests/"):
            suites.add("backend")
        elif path.startswith((".github/workflows/", "scripts/ci/", ".github/actions/")):
            full |= ci
        else:
            full = True

    if full:
        services.update(CATALOG)
        clients.update(CLIENTS)
        environments.update(ENVIRONMENTS)
    if services:
        suites.update(SUITES)
    if "web" in clients:
        suites.add("playwright")
    return dict(all=full, services=[s for s in CATALOG if s in services],
                frontend_clients=[c for c in CLIENTS if c in clients],
                terraform_envs=[e for e in ENVIRONMENTS if e in environments],
                tests=[t for t in SUITES if ci and t in suites])


def local_jobs(result, paths, profile):
    jobs = [{"suite": suite} for suite in result["tests"]]
    services = set(result["services"])
    for path in paths or ():
        if path.startswith("tests/load/") and path.endswith(".js"):
            services.add("device" if path.startswith("tests/load/device-") else
                         "publication" if path.startswith("tests/load/publication-") else "identity")
    for flow, owners, profiles in (
        ("identity-organization", {"identity", "organization"}, ("smoke", "load", "stress")),
        ("device", {"device"}, ("smoke", "baseline", "load", "stress", "spike")),
        ("publication", {"publication"}, ("smoke", "baseline", "load", "stress", "spike")),
    ):
        if owners & services:
            for name in profiles:
                if profile in (name, "all"):
                    jobs.append(dict(suite="k6", flow=flow, profile=name))
    return jobs


def outputs(env):
    head = env.get("HEAD_SHA", "")
    event = env.get("GITHUB_EVENT_NAME")
    paths = diff(env.get("BASE_SHA", ""), head, pr=event == "pull_request") if event in (
        "pull_request", "push") else None
    result = select(paths)
    result["local_jobs"] = local_jobs(result, paths, env.get("LOCAL_PROFILE") or "smoke")
    result.update({s: s in result["services"] for s in CATALOG})
    result.update(terraform=bool(result["terraform_envs"]), e2e="backend" in result["tests"],
                  playwright="playwright" in result["tests"])
    for target in ENVIRONMENTS:
        base = env.get(f"LAST_SUCCESSFUL_{target.upper()}_SHA", "")
        changes = diff(base, head, deployed=True)
        scope = select(changes, ci=False)
        result[f"cd_{target}"] = dict(baseline_valid=changes is not None,
            services=scope["services"], clients=scope["frontend_clients"],
            terraform=target in scope["terraform_envs"])
    return result


if __name__ == "__main__":
    values = outputs(os.environ)
    lines = [f"{key}={json.dumps(value, separators=(',', ':'))}" for key, value in values.items()]
    print(*lines, sep="\n")
    for key in ("GITHUB_OUTPUT", "GITHUB_STEP_SUMMARY"):
        if key in os.environ:
            with open(os.environ[key], "a", encoding="utf8") as stream:
                if key == "GITHUB_STEP_SUMMARY":
                    print("### REBOOT-60 (CD advisory only)", file=stream)
                    print(*(f"- `{line}`" for line in lines), sep="\n", file=stream)
                else:
                    print(*lines, sep="\n", file=stream)

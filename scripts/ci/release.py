"""QA release journal, CI image transfer and read-only ECS verification."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile

from changes import CATALOG, diff, select

env = os.environ
sha = env["GITHUB_SHA"]
run = env["GITHUB_RUN_ID"]
attempt = env["GITHUB_RUN_ATTEMPT"]
account = env["ACCOUNT"]
bucket = env["BUCKET"]
target = env.get("TARGET", "qa")
key = f"releases/{target}/current.json"
registry = f"{account}.dkr.ecr.us-east-1.amazonaws.com"
services = set(CATALOG)
deployment = json.loads(env.get("DEPLOYMENT") or "{}")


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def output(name, value):
    with open(env["GITHUB_OUTPUT"], "a") as stream:
        print(name, json.dumps(value, separators=(",", ":")), sep="=", file=stream)


def aws(*args):
    raw = subprocess.check_output(["aws", *args, "--output", "json", "--no-cli-pager"])
    return json.loads(raw or b"{}")


def s3(action, *args):
    return aws("s3api", action, "--bucket", bucket, "--expected-bucket-owner", account, *args)


def journal():
    require(env["STATE_MODE"] == "remote" and env["STATE_KEY"] and
            not env["STATE_KEY"].startswith("releases/") and
            s3("get-bucket-versioning").get("Status") == "Enabled", "Check remote state settings.")
    block = s3("get-public-access-block")["PublicAccessBlockConfiguration"]
    require(len(block) == 4 and all(block.values()), "Private journal required.")
    history = s3("list-object-versions", "--prefix", key, "--max-keys", "5")
    require(not any(x["Key"] == key and x["IsLatest"] for x in history.get("DeleteMarkers", [])),
            "Restore deleted release journal.")
    if not any(x["Key"] == key for x in history.get("Versions", [])):
        return {}, ["--if-none-match", "*"]
    path = Path(env["RUNNER_TEMP"]) / "current.json"
    meta = s3("get-object", "--key", key, str(path))
    return json.loads(path.read_text()), ["--if-match", meta["ETag"]]


def save(data, condition):
    path = Path(env["RUNNER_TEMP"]) / "journal.json"
    path.write_text(json.dumps(data))
    s3("put-object", "--key", key, "--body", str(path), *condition)


def repo(name):
    return f"reboot-{target}-{name}-service"


def prepare():
    require(json.loads(Path(env["GITHUB_EVENT_PATH"]).read_text())["inputs"]["deploy_to_aws"] == "true"
            and target == "qa" and env["GITHUB_EVENT_NAME"] == "workflow_dispatch"
            and (env["GITHUB_REF"] == "refs/heads/qa" or
                 (env["GITHUB_REF"] == "refs/heads/dev" and env.get("QA_ALLOW_DEV_DEPLOY") == "true"))
            and set(json.loads(env["VALIDATED"])) == services, "Full manual QA validation required.")
    previous, condition = journal()
    last = previous.get("success", {})
    base = last.get("commit", "")
    paths = diff(base, sha, deployed=True)
    require(not base or paths is not None, "Stale or divergent QA commit.")
    scope = select(paths, ci=False)
    pending = previous.get("pending", {})
    selected = set(scope["services"]) | set(pending.get("services", []))
    web = "web" in scope["frontend_clients"] or pending.get("web", False)
    if not base:
        selected.update(services)
        web = True
    repos = {x["repositoryName"] for x in aws("ecr", "describe-repositories")["repositories"]}
    missing = {s for s in services if repo(s) not in repos}
    selected.update(missing)
    if paths and any(p.startswith((".mvn/", "mvnw")) for p in paths):
        selected.update(services)
    require(selected <= services, "Unexpected service.")
    record = dict(run=run, attempt=attempt, commit=sha, services=sorted(selected), web=web)
    save(dict(success=last, pending=record), condition)
    output("services", sorted(selected))
    output("web", web)
    output("bootstrap", bool(missing))
    output("pins", last.get("digests", {}))


PLATFORM = "linux/amd64"
MANIFEST_TYPES = {
    "application/vnd.docker.distribution.manifest.v2+json": "application/vnd.docker.container.image.v1+json",
    "application/vnd.oci.image.manifest.v1+json": "application/vnd.oci.image.config.v1+json",
}


def sha256(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def archive_config(path, tag):
    # Docker save's compatibility manifest points to the original config bytes.
    with tarfile.open(path, "r:gz") as archive:
        entries = json.load(archive.extractfile("manifest.json"))
        require(len(entries) == 1 and {tag, "docker.io/library/" + tag}.intersection(entries[0]["RepoTags"]),
                "Expected one tagged CI image.")
        entry = entries[0]
        raw = archive.extractfile(entry["Config"]).read()
    digest = sha256(raw)
    require(entry["Config"] in (digest[7:] + ".json", "blobs/sha256/" + digest[7:]),
            f"Archive config mismatch: expected={entry['Config']} actual={digest}")
    config = json.loads(raw)
    platform = f"{config['os']}/{config['architecture']}"
    require(platform == PLATFORM, f"Expected {PLATFORM}, got {platform}")
    layers = config["rootfs"]["diff_ids"]
    require(layers and len(layers) == len(entry["Layers"]), "Invalid CI layer count.")
    return digest, layers


def lookup_tag(repository, version):
    result = aws("ecr", "batch-get-image", "--repository-name", repository,
                 "--image-ids", "imageTag=" + version)
    if not result["images"]:
        require([x["failureCode"] for x in result["failures"]] == ["ImageNotFound"], "ECR lookup failed.")
        return None
    require(len(result["images"]) == 1 and not result.get("failures"), "Ambiguous ECR lookup.")
    identifier = result["images"][0]["imageId"]
    digest = identifier["imageDigest"]
    require(identifier["imageTag"] == version and re.fullmatch("sha256:[a-f0-9]{64}", digest),
            "Invalid ECR tag resolution.")
    return digest


def verify_manifest(repository, digest, expected, layer_count):
    # Fetch by digest to avoid tag-based manifest format conversion.
    response = aws("ecr", "batch-get-image", "--repository-name", repository,
                   "--image-ids", "imageDigest=" + digest)
    require(len(response["images"]) == 1 and not response.get("failures"), "Missing ECR manifest.")
    result = response["images"][0]
    raw = result["imageManifest"]
    actual = sha256(raw.encode())
    manifest = json.loads(raw)
    media = manifest.get("mediaType") or result.get("imageManifestMediaType")
    config = manifest.get("config", {})
    print(f"ECR expected_platform={PLATFORM} media={media} manifest expected={digest} actual={actual} "
          f"config expected={expected} actual={config.get('digest')}", flush=True)
    require(result["imageId"]["imageDigest"] == actual == digest, "ECR manifest digest mismatch.")
    require(manifest.get("schemaVersion") == 2 and media in MANIFEST_TYPES and
            result.get("imageManifestMediaType", media) == media and "manifests" not in manifest and
            config.get("mediaType") == MANIFEST_TYPES[media], "Expected a single Docker v2 or OCI image.")
    require(config.get("digest") == expected, "ECR configuration differs from CI.")
    layers = manifest.get("layers")
    require(isinstance(layers, list) and len(layers) == layer_count and
            all(re.fullmatch("sha256:[a-f0-9]{64}", layer["digest"]) for layer in layers),
            "Invalid ECR layers.")


def publish(repository, version, tag, expected, layer_count):
    digest = lookup_tag(repository, version)
    if digest is None:
        ref = f"{registry}/{repository}:{version}"
        subprocess.run(["docker", "tag", tag, ref], check=True)
        # An immutable-tag race can fail the push. Only a verified winner counts.
        pushed = subprocess.run(["docker", "push", "--platform", PLATFORM, ref])
        digest = lookup_tag(repository, version)
        require(digest, f"ECR tag missing after push (exit {pushed.returncode}).")
    verify_manifest(repository, digest, expected, layer_count)
    return digest


def image(name):
    require(name in services, "Unknown service.")
    current_release()
    folder = Path("bundle")
    tag = f"reboot-{name}:{sha}"
    checks = ""
    for filename in ("image.tar.gz", "image-id", "tag"):
        with (folder / filename).open("rb") as stream:
            checks += f"{hashlib.file_digest(stream, 'sha256').hexdigest()}  {filename}\n"
    require(checks == (folder / "SHA256SUMS").read_text() and
            (folder / "tag").read_text().strip() == tag, "Bad CI image archive.")
    identity = (folder / "image-id").read_text().strip()
    require(re.fullmatch("sha256:[a-f0-9]{64}", identity), "Invalid image ID.")
    expected, layers = archive_config(folder / "image.tar.gz", tag)
    subprocess.run(["docker", "load", "-i", folder / "image.tar.gz"], check=True)
    info = json.loads(subprocess.check_output(["docker", "image", "inspect", tag]))[0]
    labels = info["Config"]["Labels"]
    print(f"Docker ID expected={identity} actual={info['Id']} archive config={expected} "
          f"platform={info['Os']}/{info['Architecture']}", flush=True)
    require(f"{info['Os']}/{info['Architecture']}" == PLATFORM and info["RootFS"]["Layers"] == layers,
            "Loaded platform or layers differ from CI.")
    require(info["Id"] == identity and labels["org.opencontainers.image.revision"] == sha
            and labels["org.opencontainers.image.source"] == "https://github.com/" + env["GITHUB_REPOSITORY"]
            and labels["org.opencontainers.image.title"] == name, "Unexpected CI image provenance.")
    repository = repo(name)
    spec = aws("ecr", "describe-repositories", "--repository-names", repository)["repositories"][0]
    require(spec["repositoryUri"] == f"{registry}/{repository}" and
            (spec["imageTagMutability"] == "IMMUTABLE" or
             (spec["imageTagMutability"] == "MUTABLE_WITH_EXCLUSION" and
              any(x["filter"] == "qa-*" for x in spec["imageTagMutabilityExclusionFilters"]))),
            "Expected immutable QA tags.")
    version = f"qa-{sha}-{identity[7:]}"
    digest = publish(repository, version, tag, expected, len(layers))
    Path(name + ".json").write_text(json.dumps(dict(service=name, commit=sha, digest=digest,
        image_id=expected, docker_id=identity, artifact=f"backend-image-{name}-{sha}", archive_sha256=checks[:64])))


def resolve():
    pins = json.loads(env["PINS"])
    evidence = {}
    for name in json.loads(env["SELECTED"]):
        item = json.loads(Path("receipts", name + ".json").read_text())
        require(item["service"] == name and item["commit"] == sha, "Wrong publication receipt.")
        evidence[name] = item
        pins[name] = item["digest"]
    require(pins.keys() == services, "Missing image pins.")
    for name, digest in pins.items():
        require(re.fullmatch("sha256:[a-f0-9]{64}", digest), "Invalid digest.")
        response = aws("ecr", "describe-images", "--repository-name", repo(name),
                       "--image-ids", "imageDigest=" + digest)
        require(response["imageDetails"][0]["imageDigest"] == digest, "Missing ECR digest.")
    output("digests", pins)
    output("evidence", evidence)


def stable():
    pins = json.loads(env["PINS"])
    cluster = deployment["ecs_cluster_name"]
    names = deployment["service_names"]
    require(deployment["environment"] == target and names.keys() == services and
            deployment["service_image_digests"] == pins, "Unexpected Terraform outputs.")
    args = ["--cluster", cluster, "--services", *names.values()]
    aws("ecs", "wait", "services-stable", *args)
    actual = {x["serviceName"]: x for x in aws("ecs", "describe-services", *args)["services"]}
    for name, service in names.items():
        live = actual[service]
        arn = deployment["service_task_definition_arns"][name]
        count = live["desiredCount"]
        require(live["taskDefinition"] == arn and count == live["runningCount"] > 0
                and count == deployment["service_target_desired_counts"][name]
                and len(live["deployments"]) == 1 and live["deployments"][0]["rolloutState"] == "COMPLETED",
                f"Unexpected ECS revision or count for {name}.")
        tasks = aws("ecs", "list-tasks", "--cluster", cluster, "--service-name", service)["taskArns"]
        running = aws("ecs", "describe-tasks", "--cluster", cluster, "--tasks", *tasks)["tasks"]
        expected = f"{registry}/{repo(name)}@{pins[name]}"
        require(len(running) == count and all(t["taskDefinitionArn"] == arn and t["lastStatus"] == "RUNNING"
                and any(c["image"] == expected and c["imageDigest"] == pins[name]
                        for c in t["containers"]) for t in running), f"Wrong running image for {name}.")


def health():
    origin = deployment["api_base_url"].rstrip("/")
    require(re.fullmatch(r"https://[A-Za-z0-9.-]+", origin), "Invalid API Gateway origin.")
    routes = deployment["release_routes"]
    if target == "prod":
        require(routes.keys() == services and len(set(routes.values())) == len(services),
                "Four distinct PROD routes required.")
    require({"identity", "organization"} <= routes.keys(), "Missing API routes.")
    for name in services:
        group = deployment["service_target_group_arns"][name]
        targets = aws("elbv2", "describe-target-health", "--target-group-arn", group)["TargetHealthDescriptions"]
        require(sum(t["TargetHealth"]["State"] == "healthy" for t in targets)
                >= deployment["service_target_desired_counts"][name], f"Unhealthy ALB group for {name}.")
        if name in routes:
            path = routes[name] + ("/me" if name == "identity" else "")
            code = subprocess.check_output(["curl", "-sS", "-o", "/dev/null", "-w", "%{http_code}",
                "--retry", "4", "--max-time", "15", origin + path]).decode()
            require(code in {"200", "401", "403"}, f"Gateway probe failed for {name}: {code}")


def current_release():
    current, condition = journal()
    pending = current["pending"]
    require((pending["run"], pending["commit"]) == (run, sha)
            and (target == "qa" or pending["attempt"] == attempt),
            "Superseded attempt. Start a new manual release.")
    return condition


def finish():
    release = json.loads(Path("release.json").read_text())
    condition = current_release()
    save({"success": release}, condition)


if __name__ == "__main__":
    if target == "qa":
        require(account == "553205503252" and env["STATE_KEY"] == "qa/terraform.tfstate"
                and bucket.startswith("reboot-terraform-state-"), "Unexpected QA backend.")
    require(env["AWS_REGION"] == "us-east-1" and re.fullmatch(r"\d{12}", account)
            and all(env[x] for x in ("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN"))
            and aws("sts", "get-caller-identity")["Account"] == account, "Check Academy credentials.")
    {"current": current_release, "prepare": prepare, "publish": lambda: image(env["SERVICE"]), "resolve": resolve,
     "stable": stable, "health": health, "finish": finish}[sys.argv[1]]()

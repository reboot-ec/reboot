"""Manual promotion. QA and PROD credentials never share a runner."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

from changes import CLIENTS, diff, select
import release as r
from release import account, attempt, aws, deployment, env, output, require, run, services, sha

repository = env["GITHUB_REPOSITORY"]
source = json.loads(env.get("SOURCE") or "{}")
pins = source.get("digests", {})


def github(path):
    return json.loads(subprocess.check_output(["gh", "api", f"repos/{repository}/{path}"]))


def checksum(data):
    canonical = subprocess.check_output(["jq", "-cS", "."], input=json.dumps(data).encode())
    return hashlib.sha256(canonical).hexdigest()


def verify_qa():
    require(not env["STATE_KEY"].startswith("prod/"), "Expected isolated QA state.")
    record, _ = r.journal()
    qa = record["success"]
    number = env["QA_RUN"]
    require(not record.get("pending") and re.fullmatch("[1-9][0-9]*", number)
            and qa["run"] == number and qa["environment"] == "qa",
            "Select the latest completed QA checkpoint.")
    info = github("actions/runs/" + number)
    commit = qa["commit"]
    require(info["repository"]["full_name"] == info["head_repository"]["full_name"] == repository
            and info["path"] == ".github/workflows/ci.yml" and info["event"] == "workflow_dispatch"
            and info["head_branch"] == "qa" and info["head_sha"] == commit
            and info["conclusion"] == "success" and info["status"] == "completed"
            and str(info["run_attempt"]) == qa["attempt"], "Untrusted QA run.")
    digest = checksum(qa)
    jobs = json.loads(subprocess.check_output(["gh", "api", "--paginate", "--slurp",
        f"repos/{repository}/actions/runs/{number}/attempts/{qa['attempt']}/jobs?per_page=100"]))
    passed = {j["name"] for page in jobs for j in page["jobs"] if j["conclusion"] == "success"}
    require("Required Validation" in passed and
            any(name.endswith("QA manifest SHA256 " + digest) for name in passed),
            "Missing independent QA evidence. Run a fresh QA release.")
    required = "scope resolve apply stable health qa required_ci backend_e2e playwright".split()
    results = qa["validations"]
    require(all(results.get(k) == "success" for k in required)
            and all(results[k] in ("success", "skipped") for k in ("web", "bootstrap", "publish"))
            and (results["publish"] == "success") == bool(qa["publications"])
            and qa["revisions"].keys() == qa["digests"].keys() == services, "Incomplete QA results.")
    tree = github("git/commits/" + commit)["tree"]["sha"]
    require(tree == subprocess.check_output(["git", "rev-parse", "HEAD^{tree}"]).decode().strip(),
            "Main and QA trees differ.")
    for name, pin in qa["digests"].items():
        require(re.fullmatch("sha256:[a-f0-9]{64}", pin), "Malformed digest.")
        image = lookup(name, pin)
        require(image and image["imageId"]["imageDigest"] == pin, "QA image missing.")
        if name in qa["publications"]:
            receipt = qa["publications"][name]
            require(receipt["commit"] == commit and receipt["service"] == name
                    and receipt["digest"] == pin and receipt["image_id"] ==
                    json.loads(image["imageManifest"])["config"]["digest"], "Bad QA receipt.")
    output("source", dict(run=number, attempt=qa["attempt"], commit=commit, tree=tree,
                          checksum=digest, digests=qa["digests"], account=account,
                          state=[r.bucket, env["STATE_KEY"]]))


def lookup(name, pin):
    result = aws("ecr", "batch-get-image", "--repository-name", r.repo(name),
                 "--image-ids", "imageDigest=" + pin)
    if not result["images"]:
        require([f["failureCode"] for f in result["failures"]] == ["ImageNotFound"], "ECR lookup failed.")
        return None
    return result["images"][0]


def scope():
    history = r.s3("list-object-versions", "--prefix", env["STATE_KEY"], "--max-keys", "5")
    require(any(v["Key"] == env["STATE_KEY"] and v["IsLatest"] and v["Size"] > 0
                for v in history.get("Versions", [])), "Missing PROD state. Check initialization.")
    record, condition = r.journal()
    last = record.get("success", {})
    pending = record.get("pending", {})
    base = last.get("commit", "")
    paths = diff(base, sha, deployed=True)
    require(not last or (paths is not None and int(source["run"]) > int(last["source"]["run"])),
            "Divergent or obsolete promotion.")
    require(not pending or (diff(pending["commit"], sha, deployed=True) is not None
            and int(pending["source"]["run"]) <= int(source["run"])), "Newer pending release.")
    changes = select(paths, ci=False)
    selected = set(pending.get("services", []))
    repos = {item["repositoryName"] for item in aws("ecr", "describe-repositories")["repositories"]}
    missing = {s for s in services if r.repo(s) not in repos}
    transfer = set()
    for name, pin in pins.items():
        if last.get("digests", {}).get(name) != pin:
            selected.add(name)
        if name in missing or not lookup(name, pin):
            transfer.add(name)
    clients = set(changes["frontend_clients"]) | set(pending.get("clients", []))
    require(selected <= services and clients <= set(CLIENTS), "Invalid pending scope.")
    plan = dict(environment="prod", run=run, attempt=attempt, commit=sha, source=source,
                digests=pins, services=sorted(selected), clients=sorted(clients),
                transfer=sorted(transfer), bootstrap=bool(missing),
                infrastructure="prod" in changes["terraform_envs"])
    r.save(dict(success=last, pending=plan), condition)
    for key in ("services", "transfer", "bootstrap"):
        output(key, plan[key])


def transfer():
    name = env["SERVICE"]
    pin = pins[name]
    require(name in services and re.fullmatch("sha256:[a-f0-9]{64}", pin), "Invalid image.")
    address = f"docker://{r.registry}/{r.repo(name)}"
    local = "dir:bundle"
    if r.target == "qa":
        require(account == source["account"] and checksum(r.journal()[0]["success"]) == source["checksum"],
                "QA checkpoint changed.")
        src, dest = address + "@" + pin, local
    else:
        spec = aws("ecr", "describe-repositories", "--repository-names", r.repo(name))["repositories"][0]
        require(spec["repositoryUri"] == address.removeprefix("docker://") and
                (spec["imageTagMutability"] == "IMMUTABLE" or
                 (spec["imageTagMutability"] == "MUTABLE_WITH_EXCLUSION" and
                  any(x["filter"] == "prod-*" for x in spec["imageTagMutabilityExclusionFilters"]))),
                "Immutable PROD tags required.")
        require("sha256:" + hashlib.sha256(Path("bundle/manifest.json").read_bytes()).hexdigest() == pin,
                "Transferred manifest mismatch.")
        src, dest = local, address + ":prod-" + pin[7:]
    password = subprocess.check_output(["aws", "ecr", "get-login-password"])
    subprocess.run(["skopeo", "login", "-u", "AWS", "--password-stdin", r.registry], input=password, check=True)
    subprocess.run(["skopeo", "copy", "--preserve-digests", src, dest], check=True)


def resolve():
    for name, pin in pins.items():
        require(lookup(name, pin)["imageId"]["imageDigest"] == pin, "Missing PROD digest.")


def clients():
    record, condition = r.journal()
    plan = record["pending"]
    config = {k: deployment.get(k) or "" for k in ("api_base_url", "keycloak_issuer", "web_https_url")}
    config["client"] = env.get("WEB_CLIENT") or "reboot-web"
    require(deployment["web_bucket_name"] == "reboot-prod-web-" + account
            and config["web_https_url"] == f"https://reboot-prod-web-{account}.s3.us-east-1.amazonaws.com/index.html"
            and config["keycloak_issuer"] in ("", config["api_base_url"] + "/realms/reboot"),
            "Unexpected production endpoints.")
    previous = record["success"].get("config", {})
    selected = set(plan["clients"])
    for field, value in config.items():
        if previous.get(field) != value:
            selected.update(["web"] if field in ("client", "web_https_url") else CLIENTS)
    plan.update(config=config, clients=sorted(selected))
    r.save(record, condition)
    output("clients", plan["clients"])
    output("config", config)


def smoke():
    api = deployment["api_base_url"]
    web = deployment["web_https_url"]
    code = subprocess.check_output(["curl", "-sS", "--max-time", "15", "-o", "/dev/null",
        "-w", "%{http_code}", api + deployment["release_routes"]["identity"] + "/me"])
    require(code in (b"401", b"403"), "Unexpected anonymous profile access.")
    index = subprocess.check_output(["curl", "-fsS", "--max-time", "20", "--retry", "3", web])
    require(b"<script" in index and b"assets/" in index, "Invalid production HTML.")
    return hashlib.sha256(index).hexdigest()


def manifest():
    record, _ = r.journal()
    plan = record["pending"]
    jobs = json.loads(env["JOBS"])
    for job, expected in dict(package=bool(plan["clients"]), web="web" in plan["clients"],
                              export=bool(plan["transfer"]), publish=bool(plan["transfer"]),
                              bootstrap=plan["bootstrap"]).items():
        require(jobs[job]["result"] == ("success" if expected else "skipped"), "Unexpected job status.")
    for job in "verify scope resolve apply stable health clients smoke".split():
        require(jobs[job]["result"] == "success", "Required job missing.")
    old = record["success"]
    artifacts = old.get("artifacts", {}).copy()
    files = github(f"actions/runs/{run}/artifacts?per_page=100")["artifacts"]
    for client in plan["clients"]:
        names = {"web": ["web-prod-" + sha], "desktop": ["desktop-linux-appimage", "desktop-windows-nsis"],
                 "android": ["android-debug-apk"]}[client]
        artifacts[client] = []
        for name in names:
            item, = [f for f in files if f["name"] == name and not f["expired"]]
            require(re.fullmatch("sha256:[a-f0-9]{64}", item["digest"]), "Missing artifact checksum.")
            artifacts[client].append(dict(run=run, name=name, id=item["id"], digest=item["digest"]))
    index = smoke()
    if "web" not in plan["clients"]:
        require(index == old["index_sha256"], "Unexpected website drift.")
    revisions = deployment["service_task_definition_arns"]
    plan.update(artifacts=artifacts, index_sha256=index, revisions=revisions,
                revised=sorted(s for s in services if old.get("revisions", {}).get(s) != revisions[s]),
                capacity=deployment["service_target_desired_counts"],
                validations={k: v["result"] for k, v in jobs.items()})
    Path("release.json").write_text(json.dumps(plan, indent=2))


if __name__ == "__main__":
    action = sys.argv[1]
    require(env["GITHUB_REF"] == "refs/heads/main" and env["GITHUB_EVENT_NAME"] == "workflow_dispatch"
            and attempt == "1" and env["AWS_REGION"] == "us-east-1"
            and all(env[k] for k in ("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN"))
            and aws("sts", "get-caller-identity")["Account"] == account
            and github("commits/main")["sha"] == sha, "Check dispatch, main and AWS session.")
    if r.target == "prod":
        if env["STATE_MODE"] == "new":
            require(env["INITIALIZED"] == "true", "Switch the initialized backend to remote mode.")
            env["STATE_MODE"] = "remote"
        require(env["STATE_KEY"] == "prod/terraform.tfstate" and pins.keys() == services
                and source["state"] != [r.bucket, env["STATE_KEY"]], "Wrong production state.")
        if action != "scope":
            r.current_release()
            require(r.journal()[0]["pending"]["source"] == source, "Source changed.")
        if action == "finish":
            r.stable()
            r.health()
            require(smoke() == json.loads(Path("release.json").read_text())["index_sha256"],
                    "Website changed before checkpoint.")
    {"verify": verify_qa, "scope": scope, "transfer": transfer, "resolve": resolve,
     "stable": r.stable, "health": r.health, "clients": clients, "smoke": smoke,
     "manifest": manifest, "finish": r.finish, "current": r.current_release}[action]()

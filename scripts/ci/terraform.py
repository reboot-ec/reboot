"""Remote infrastructure jobs. Never stream Terraform state, plans or variables to CI."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

os.umask(0o077)
env = os.environ
stage = sys.argv[1]
target = env["TARGET"]
region = env["AWS_REGION"]
account = env["ACCOUNT"]
bucket = env["BUCKET"]
key = env["STATE_KEY"]
mode = env["STATE_MODE"]
initial = env["OPERATION"] == "initialize"
if target == "prod" and env["OPERATION"] in ("ecr", "release") and mode == "new":
    # The promotion initialized the backend earlier in this dispatch.
    mode = "remote"
root = Path("infrastructure/terraform/environments") / target
tmp = Path(env["RUNNER_TEMP"])
plan = tmp / "review.tfplan"
lock = root / ".terraform.lock.hcl"
archive = tmp / "review.zip"
encrypted = tmp / "review.gpg"
variables = tmp / "inputs.tfvars.json"
prefix = f"reboot-{target}-"
services = set(json.loads(Path(__file__).with_name("services.json").read_text()))
operation = env["OPERATION"]
release = operation == "release"


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def emit(name, value):
    with open(env["GITHUB_OUTPUT"], "a") as stream:
        print(f"{name}={value}", file=stream)


def aws(service, action, *args):
    result = subprocess.run(["aws", service, action, *args, "--output", "json",
                             "--no-cli-pager"], capture_output=True)
    if result.returncode:
        reasons = {
            b"expiredtoken": "renew the three Academy session secrets",
            b"nosuchentity": "check the existing IAM profile name and account",
            b"explicit deny": "ask the lab administrator to review the explicit deny",
            b"accessdenied": "check permissions for this operation",
            b"throttl": "request throttled, retry later",
        }
        reason = next((v for k, v in reasons.items() if k in result.stderr.lower()),
                      "check session, permissions and resource availability")
        raise SystemExit(f"AWS {service} {action} failed. {reason}.")
    return json.loads(result.stdout or b"{}")


def s3(action, *args):
    return aws("s3api", action, "--bucket", bucket, "--expected-bucket-owner", account, *args)


def terraform(action, *args):
    result = subprocess.run(["terraform", action, *args], cwd=root, capture_output=True)
    if result.returncode not in ((0, 2) if action == "plan" else (0,)):
        # Match privately. Only fixed labels may cross the CI log boundary.
        diagnostic = (result.stdout + result.stderr).lower()
        categories = {
            b"instance profile": "EC2 profile",
            b"iam:passrole": "IAM role delegation",
            b"invalidamiid": "AMI unavailable in this region",
            b"addresslimitexceeded": "Elastic IP quota",
            b"vcpulimitexceeded": "EC2 vCPU quota",
            b"unauthorizedoperation": "EC2 authorization",
            b"invalidparametervalue": "invalid AWS parameter",
            b"createlogstream": "CloudWatch stream",
            b"getbucketobjectlockconfiguration": "S3 Object Lock read",
            b"putbucketpolicy": "S3 bucket policy",
            b"accessdenied": "authorization",
            b"explicit deny": "explicit deny",
            b"expiredtoken": "expired session",
            b"acquiring the state lock": "state lock",
            b"saved plan is stale": "stale plan",
            b"prevent_destroy": "protected resource",
            b"quota": "quota",
        }
        labels = [label for marker, label in categories.items() if marker in diagnostic]
        if target == "qa":
            for action_name in (b"create-bucket", b"list-buckets", b"get-bucket-location",
                                b"get-bucket-encryption", b"get-public-access-block", b"get-bucket-policy"):
                if action_name + b" failed" in diagnostic:
                    labels.append(action_name.decode())
            for marker in (b"getpublicaccessblock", b"putpublicaccessblock", b"getbucketpolicy",
                           b"putbucketwebsite", b"getbucketwebsite", b"createbucket",
                           b"getbucketencryption", b"qa_web.py"):
                if marker in diagnostic:
                    labels.append(marker.decode())
            if b"qa_web.py" in diagnostic or b"s3" in diagnostic:
                labels.append("check Academy S3 permissions and QA web protections per REBOOT-61")
        raise SystemExit(f"Terraform {action} failed. " + (", ".join(labels) or "Review privately."))
    return result


def _ecs_cluster_is_empty_inactive(cluster_arn):
    response = aws("ecs", "describe-clusters", "--clusters", cluster_arn)
    clusters = response.get("clusters")
    if not isinstance(clusters, list) or response.get("failures") != [] or len(clusters) != 1:
        return False
    cluster = clusters[0]
    counters = ("activeServicesCount", "pendingTasksCount", "runningTasksCount",
                "registeredContainerInstancesCount")
    return (isinstance(cluster, dict) and cluster.get("clusterArn") == cluster_arn
            and cluster.get("status") == "INACTIVE"
            and all(type(cluster.get(counter)) is int and cluster[counter] == 0
                    for counter in counters))


def inventory_guard(managed=None):
    verified_residuals = []
    if managed is None:
        tags = aws("resourcegroupstaggingapi", "get-resources", "--tag-filters",
                   f"Key=Environment,Values={target}", "Key=Project,Values=REBOOT")
        blockers = []
        for mapping in tags["ResourceTagMappingList"]:
            resource = mapping.get("ResourceARN", "<missing ResourceARN>")
            if (isinstance(resource, str) and
                    re.fullmatch(r"arn:[^:]+:ecs:[^:]+:\d{12}:cluster/.+", resource)):
                if _ecs_cluster_is_empty_inactive(resource):
                    verified_residuals.append(resource)
                    continue
                blockers.append(f"{resource} (not verified inactive and empty)")
            else:
                blockers.append(resource)
        require(not blockers, "Tagged infrastructure without state. Reconcile privately.")
    tracked = {(r["type"], i["attributes"].get(field))
               for r in managed or [] for i in r["instances"]
               for field in ("id", "name", "identifier", "arn")
               if isinstance(i["attributes"].get(field), str)}
    vpcs = aws("ec2", "describe-vpcs", "--filters", f"Name=tag:Name,Values={prefix}vpc")
    repos = aws("ecr", "describe-repositories")["repositories"]
    clusters = aws("ecs", "list-clusters")["clusterArns"]
    databases = aws("rds", "describe-db-instances")["DBInstances"]
    found = {("aws_vpc", v["VpcId"]) for v in vpcs["Vpcs"]}
    found.update(("aws_ecr_repository", r["repositoryName"]) for r in repos
                 if r["repositoryName"].startswith(prefix))
    for cluster_arn in clusters:
        if not cluster_arn.split("/")[-1].startswith(prefix):
            continue
        if _ecs_cluster_is_empty_inactive(cluster_arn):
            verified_residuals.append(cluster_arn)
        else:
            found.add(("aws_ecs_cluster", cluster_arn))
    for database in databases:
        name = database["DBInstanceIdentifier"]
        if name.startswith(prefix) or (name.startswith("reboot-") and name.endswith(f"-{target}")):
            found.add(("aws_db_instance", name))
    if verified_residuals:
        print("Verified inactive, empty ECS cluster references.")
    missing = sorted({kind for kind, _ in found - tracked})
    require(not missing, "Existing infrastructure missing from state: "
            + ", ".join(missing) + ". Reconcile manually.")


def bootstrap():
    owned = [item["Name"] for item in aws("s3api", "list-buckets")["Buckets"]]
    if initial:
        inventory_guard()
        if target == "qa":
            from qa_web import check_account_access
            check_account_access()
        require(not any(b.startswith(prefix) for b in owned if b != bucket),
                "Existing application bucket without state.")
    if bucket not in owned:
        require(initial and not any(b.startswith("reboot-terraform-state-") for b in owned),
                "Expected bucket missing or another backend exists.")
        aws("s3api", "create-bucket", "--bucket", bucket, "--region", region)
    location = s3("get-bucket-location").get("LocationConstraint") or "us-east-1"
    require(location == region, "Wrong backend region.")
    # Preserve existing KMS settings. Only set explicit AES256 on a new bucket.
    if bucket not in owned:
        s3("put-bucket-encryption", "--server-side-encryption-configuration",
           json.dumps({"Rules": [{"ApplyServerSideEncryptionByDefault": {"SSEAlgorithm": "AES256"}}]}))
    rules = s3("get-bucket-encryption")["ServerSideEncryptionConfiguration"]["Rules"]
    require(any(r["ApplyServerSideEncryptionByDefault"]["SSEAlgorithm"]
                in {"AES256", "aws:kms", "aws:kms:dsse"} for r in rules), "Encryption required.")
    if initial and bucket in owned:
        state_guard()
    if initial:
        s3("put-public-access-block", "--public-access-block-configuration",
           "BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true")
        if s3("get-bucket-versioning").get("Status") != "Enabled":
            s3("put-bucket-versioning", "--versioning-configuration", "Status=Enabled")
    block = s3("get-public-access-block")["PublicAccessBlockConfiguration"]
    require(len(block) == 4 and all(block.values()) and
            s3("get-bucket-versioning").get("Status") == "Enabled",
            "Restore backend protections before continuing.")


def state_guard():
    history = s3("list-object-versions", "--prefix", key)
    versions = [v for v in history.get("Versions", []) if v["Key"] == key]
    deleted = [v for v in history.get("DeleteMarkers", []) if v["Key"] == key]
    if initial:
        require(not versions and not deleted, "State history exists. Initialization refused.")
        objects = s3("list-object-versions")
        allowed = {"bootstrap/terraform.tfstate", ("prod" if target == "qa" else "qa") + "/terraform.tfstate"}
        for item in objects.get("Versions", []) + objects.get("DeleteMarkers", []):
            name = item["Key"]
            require(not name.endswith(".tfstate") or name in allowed,
                    "Unexpected state key. Check pending migrations.")
        inventory_guard()
    else:
        require(any(v["IsLatest"] and v["Size"] > 0 for v in versions),
                "Missing, deleted or empty state. Manual recovery required.")


def init():
    terraform("init", "-input=false", "-no-color",
              f"-backend-config=bucket={bucket}", f"-backend-config=key={key}",
              f"-backend-config=region={region}", "-backend-config=encrypt=true",
              "-backend-config=use_lockfile=true",
              *(["-lockfile=readonly"] if stage == "apply" else []))


def existing_pins(config=None):
    state = json.loads(terraform("state", "pull").stdout)
    outputs = state["outputs"]
    require(state.get("lineage") and outputs.get("environment", {}).get("value") == target,
            "Wrong state lineage or environment.")
    managed = [r for r in state["resources"] if r["mode"] == "managed" and r["instances"]]
    inventory_guard(managed)
    require(any(r["type"] == "aws_vpc" and r.get("module") == "module.networking"
                and r["instances"][0]["attributes"]["id"] == outputs.get("vpc_id", {}).get("value")
                for r in managed), "Incomplete state. Reconcile manually.")
    vpc = aws("ec2", "describe-vpcs", "--vpc-ids", outputs["vpc_id"]["value"])["Vpcs"]
    require(len(vpc) == 1 and vpc[0]["OwnerId"] == account and
            any(t["Key"] == "Environment" and t["Value"] == target for t in vpc[0]["Tags"]),
            "VPC ownership mismatch.")
    if target == "qa":
        # Keep the tracked broker on its original AMI when the public SSM alias advances.
        for resource in managed:
            if (resource.get("module") == "module.kafka[0]" and resource["type"] == "aws_instance"
                    and resource["name"] == "broker"):
                for instance in resource["instances"]:
                    attrs = instance["attributes"]
                    reservations = aws("ec2", "describe-instances", "--instance-ids", attrs["id"])["Reservations"]
                    brokers = [i for r in reservations for i in r["Instances"]]
                    require(len(brokers) == 1 and brokers[0]["VpcId"] == vpc[0]["VpcId"]
                            and brokers[0]["ImageId"] == attrs["ami"] and brokers[0]["Architecture"] == "x86_64"
                            and brokers[0]["State"]["Name"] not in {"terminated", "shutting-down"},
                            "QA Kafka instance or AMI mismatch. Reconcile privately.")
                    if config is not None:
                        require(config.get("kafka_ami_id") in (None, attrs["ami"]),
                                "Kafka AMI pin differs from the existing broker.")
                        config["kafka_ami_id"] = attrs["ami"]
        from qa_web import WEB, inspect
        require(not any(r["type"] == "aws_s3_bucket" for r in managed),
                "Managed S3 bucket in QA state. Stop for manual REBOOT-61 ownership review.")
        markers = [i for r in managed if not r.get("module") and r["type"] == "terraform_data"
                   and r["name"] == "qa_web" for i in r["instances"]]
        if markers:
            recorded = markers[0]["attributes"]["input"]
            if isinstance(recorded, dict):
                recorded = recorded.get("value")
            require(len(markers) == 1 and recorded == WEB, "Unexpected QA web ownership marker.")
        else:
            require(env.get("QA_WEB_MIGRATION_LINEAGE") == state["lineage"],
                    "Missing QA web marker. Complete the approved REBOOT-61 migration first.")
        require(outputs.get("web_bucket_name", {}).get("value", WEB) == WEB,
                "QA web output mismatch.")
        for r in managed:
            if r["type"] in {"aws_s3_bucket_policy", "aws_s3_bucket_public_access_block",
                             "aws_s3_bucket_website_configuration"}:
                require(r.get("module", "") in ("", "module.web") and r["name"] == "web"
                        and all(i["attributes"].get("bucket") == WEB for i in r["instances"]),
                        "Unexpected S3 configuration ownership. Reconcile privately.")
        inspect()
        print(f"Verified {WEB} owner, region, encryption and access controls. "
              + ("Recorded QA marker." if markers else "Approved migration lineage."))
    pins = outputs.get("service_image_digests", {}).get("value", {}).copy()
    live_services = set()
    for resource in managed:
        if resource["type"] != "aws_ecs_service" or resource.get("module") != "module.ecs_services":
            continue
        for instance in resource["instances"]:
            attrs = instance["attributes"]
            live = aws("ecs", "describe-services", "--cluster", attrs["cluster"],
                       "--services", attrs["name"])["services"]
            require(len(live) == 1 and live[0]["status"] == "ACTIVE", "Missing ECS service.")
            task = aws("ecs", "describe-task-definition",
                       "--task-definition", live[0]["taskDefinition"])["taskDefinition"]
            matched = False
            for container in task["containerDefinitions"]:
                repo, _, digest = container["image"].partition("@")
                name = repo.split("/")[-1].removeprefix(prefix).removesuffix("-service")
                if name in services:
                    if target == "qa":
                        require(name == instance.get("index_key")
                                and repo == f"{account}.dkr.ecr.{region}.amazonaws.com/{prefix}{name}-service"
                                and pins.get(name, digest) == digest,
                                "QA live image differs from the expected repository or state pin.")
                        live_services.add(name)
                    matched = True
                    require(re.fullmatch(r"sha256:[0-9a-f]{64}", digest),
                            "Resolve mutable ECS images manually before continuing.")
                    pins[name] = digest
            require(target != "qa" or matched, "Unrecognized QA service image. Reconcile manually.")
    if target == "qa":
        require(pins.keys() == live_services and (not pins or pins.keys() == services),
                "Partial QA deployment or stale image pins. Reconcile manually.")
    return pins


def crypt(decrypt=False):
    secret = env.pop("PLAN_KEY")
    require(len(secret) >= 32 and "\n" not in secret, "Configure a high entropy plan key.")
    args = (["--output", encrypted, "--cipher-algo", "AES256", "--symmetric", archive]
            if not decrypt else ["--output", archive, "--decrypt", encrypted])
    subprocess.run(["gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase-fd", "0",
                    *args], input=secret.encode(), check=True)


def prepare():
    config = json.loads(env.pop("VARIABLES"))
    require(config["environment"] == target and config.get("project_name", "reboot") == "reboot"
            and config.get("aws_region", region) == region, "Wrong Terraform inputs.")
    pins = {} if initial else existing_pins(config)
    if initial:
        require({"device", "publication"} <= config.get("service_overrides", {}).keys(),
                "Configure Device and Publication before initialization.")
        config["deploy_ecs"] = False
        if target == "qa":
            config.update(deploy_keycloak=False, enable_organization_oidc=False, image_digests={})
    config["prepare_cluster"] = True
    if target == "qa":
        from qa_bootstrap import configure
        configure(config, operation, pins, terraform, aws)
    incoming = {} if initial and target == "qa" else json.loads(env["DIGESTS"])
    selected = set(json.loads(env["SELECTED"]))
    config["image_digests"] = {**config.get("image_digests", {}), **incoming, **pins}
    if target == "qa" and not release:
        # An idle cluster must not acquire deployment pins from stale CI variables.
        config["image_digests"] = pins
    if release or (target == "qa" and pins.keys() == services):
        require({"device", "publication"} <= config.get("service_overrides", {}).keys(),
                "Configure all services.")
        config["deploy_ecs"] = True
        for name in services:
            config["service_overrides"].setdefault(name, {}).update(
                enabled=True, image_ready=True, start_stopped=False, routes_enabled=True)
    if release:
        require(incoming.keys() == services and selected <= services,
                "Incomplete release.")
        if target == "qa" and not pins:
            require(selected == services, "The first QA release requires all four validated images.")
        require(all(pins.get(s) == incoming[s] for s in services - selected),
                "Unselected digest changed since release preparation.")
        config["image_digests"] = incoming
        for name in services:
            require(config["service_overrides"][name].get("desired_count", config.get("ecs_desired_count", 2)) > 0,
                    "Set positive deployment capacity.")
    if initial:
        for override in config["service_overrides"].values():
            override["routes_enabled"] = False
    targets = ["-target=module.ecs_services.aws_ecr_repository.service",
               "-target=module.ecs_services.aws_ecr_lifecycle_policy.service"] if operation == "ecr" else []
    variables.write_text(json.dumps(config))
    result = terraform("plan", "-input=false", "-lock-timeout=120s", "-detailed-exitcode",
                       f"-var-file={variables}", f"-out={plan}", *targets)
    changed = result.returncode == 2
    emit("changed", str(changed).lower())
    report = json.loads(terraform("show", "-json", plan).stdout)
    if target == "qa" and not initial:
        require(not any(item["mode"] == "managed" and "delete" in item["change"]["actions"]
                        for item in report.get("resource_drift", [])),
                "Tracked QA resource disappeared during refresh. Reconcile before recreating it.")
    revised = {item.get("index") for item in report.get("resource_changes", [])
               if item.get("module_address") == "module.ecs_services"
               and item["type"] == "aws_ecs_task_definition" and "create" in item["change"]["actions"]}
    destructive = rollout = False
    with open(env["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"### {target} - {env['GITHUB_SHA']}\n", file=summary)
        for item in report.get("resource_changes", []):
            actions = item["change"]["actions"]
            if actions == ["no-op"]:
                continue
            # Never include arbitrary resource indices, diagnostics or plan values.
            kind = item["type"]
            label = kind if re.fullmatch(r"(?:aws|random|terraform)_[a-z0-9_]+", kind) else "resource"
            verbs = [a if a in {"create", "update", "read", "delete", "forget"} else "other"
                     for a in actions]
            module = item.get("module_address", "").removeprefix("module.").removesuffix("[0]")
            scope = module if module in {"networking", "kafka", "bastion", "web", "n8n", "alb",
                                         "api_gateway", "ecs_services", "keycloak"} else "infrastructure"
            index = item.get("index")
            if index in services:
                scope += "/" + index
            print(f"- {scope} / {label} - {', '.join(verbs)}", file=summary)
            if item["mode"] == "managed":
                if operation == "ecr":
                    require(kind in {"aws_ecr_repository", "aws_ecr_lifecycle_policy"}
                            and actions == ["create"], "Only missing ECR resources may be created.")
                if release and kind in {"aws_ecs_service", "aws_ecs_task_definition"}:
                    name = item.get("index")
                    require(item.get("module_address") == "module.ecs_services"
                            and name in services, "Unexpected ECS resource.")
                    if name not in selected:
                        # A reviewed PROD configuration change can require a revision
                        # even when its previously verified image is unchanged.
                        before, after = item["change"]["before"], item["change"]["after"]
                        require(target == "prod" and before and after and pins.get(name) == incoming[name],
                                "Unexpected ECS change.")
                        if kind == "aws_ecs_service":
                            require(actions == ["update"] and (before["desired_count"] != after["desired_count"]
                                    or name in revised), "Unexpected service update.")
                        else:
                            require(any(before.get(k) != after.get(k) for k in
                                    ("container_definitions", "cpu", "memory", "execution_role_arn", "task_role_arn")),
                                    "Unnecessary task replacement.")
                    if kind == "aws_ecs_task_definition":
                        containers = json.loads(item["change"]["after"]["container_definitions"])
                        name = item["index"]
                        expected = f"{account}.dkr.ecr.{region}.amazonaws.com/{prefix}{name}-service@{incoming[name]}"
                        require(len(containers) == 1 and containers[0]["image"] == expected,
                                "Wrong planned image.")
                        require(actions in (["create"], ["create", "delete"], ["delete", "create"]),
                                "Unexpected task revision operation.")
                        continue
                destructive |= bool({"delete", "forget"} & set(actions))
            if (target == "qa" and operation == "keycloak" and not pins
                    and item.get("module_address") == "module.keycloak[0]"
                    and item["type"] in {"aws_ecs_service", "aws_ecs_task_definition"}
                    and actions == ["create"]):
                # Reviewed first Keycloak startup before the four-service release.
                continue
            rollout |= item["type"] in {"aws_ecs_service", "aws_ecs_task_definition"}
        if any(c["actions"] != ["no-op"] for c in report.get("output_changes", {}).values()):
            print("- Outputs changed", file=summary)
        if not changed:
            print("No changes.", file=summary)
    if release:
        with open(env["GITHUB_STEP_SUMMARY"], "a") as summary:
            for name in sorted(services):
                require(re.fullmatch(r"sha256:[0-9a-f]{64}", incoming[name]), "Invalid image digest.")
                print(f"- {name} `{incoming[name]}`", file=summary)
    if not changed or env["OPERATION"] == "plan":
        return
    require(not destructive or env["ALLOW_DESTROY"] == "true", "Deletion or replacement denied.")
    require(not rollout or release, "ECS revisions require the release workflow.")
    with zipfile.ZipFile(archive, "w") as bundle:
        for path in (plan, lock):
            bundle.write(path, path.name)
    checksum = hashlib.sha256(archive.read_bytes()).hexdigest()
    crypt()
    emit("checksum", checksum)
    emit("artifact", f"terraform-{target}-{operation}-{env['GITHUB_RUN_ID']}-{env['GITHUB_RUN_ATTEMPT']}")
    with open(env["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"\nSHA-256 `{checksum}`", file=summary)


def main():
    require(operation != "keycloak" or (target == "qa" and env["GITHUB_EVENT_NAME"] == "workflow_dispatch"),
            "Only a manual QA release can start Keycloak.")
    if target == "qa":
        require(account == "553205503252" and key == "qa/terraform.tfstate"
                and bucket.startswith("reboot-terraform-state-"), "Unexpected QA backend.")
    require(target in {"qa", "prod"} and region == "us-east-1" and
            not list(root.glob("*.tfstate*")) and not (root / ".terraform").exists() and
            re.fullmatch(r"\d{12}", account) and bucket and key and
            key != "bootstrap/terraform.tfstate" and not key.startswith("releases/") and
            (target != "prod" or key == "prod/terraform.tfstate") and
            not key.startswith(("prod/" if target == "qa" else "qa/")) and
            mode == ("new" if initial else "remote"), "Check backend settings and migration status.")
    require(all(env[k] for k in ("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN"))
            and aws("sts", "get-caller-identity")["Account"] == account, "Invalid Academy session.")
    backend = hashlib.sha256(json.dumps([account, bucket, key, region]).encode()).hexdigest()
    if stage == "credentials":
        return
    if stage == "bootstrap":
        bootstrap()
        state_guard()
        emit("backend", backend)
        return
    require(env["BACKEND"] == backend, "Backend changed during review.")
    if stage != "outputs":
        state_guard()
    if stage == "apply":
        crypt(True)
        require(hashlib.sha256(archive.read_bytes()).hexdigest() == env["CHECKSUM"],
                "Reviewed plan mismatch.")
        with zipfile.ZipFile(archive) as bundle:
            for path in (plan, lock):
                path.write_bytes(bundle.read(path.name))
    init()
    if stage == "plan":
        prepare()
    elif stage == "apply":
        if not initial:
            existing_pins()
        terraform("apply", "-input=false", "-lock-timeout=120s", plan)
        if target == "qa" and operation != "ecr":
            from qa_web import inspect
            inspect(published=True)
    elif stage == "outputs":
        values = json.loads(terraform("output", "-json").stdout)
        fields = {"environment", "ecs_cluster_name", "service_names", "ecs_service_names",
                  "service_task_definition_arns", "service_task_definition_families",
                  "service_ecr_repository_urls", "service_target_group_arns", "service_image_digests",
                  "web_https_url", "release_routes", "keycloak_issuer", "service_target_desired_counts", "api_base_url", "web_bucket_name", "web_url"}
        require(values["environment"]["value"] == target, "Unexpected state.")
        if target == "qa":
            with open(env["GITHUB_STEP_SUMMARY"], "a") as summary:
                for field in ("api_base_url", "web_https_url", "keycloak_issuer"):
                    if (field in values and not values[field]["sensitive"] and
                            re.fullmatch(r"https://(?:[a-z0-9]+\.execute-api\.us-east-1\.amazonaws\.com(?:/realms/reboot)?|reboot-qa-web-553205503252\.s3\.us-east-1\.amazonaws\.com/index\.html)",
                                         values[field]["value"] or "")):
                        print(f"- {field} `{values[field]['value']}`", file=summary)
        emit("deployment", json.dumps({k: v["value"] for k, v in values.items()
                                       if k in fields and not v["sensitive"]}, separators=(",", ":")))


try:
    main()
except Exception:
    raise SystemExit("Infrastructure job failed. Check input format, state completeness and dependencies privately.") from None
finally:
    for temporary in (variables, plan, archive):
        temporary.unlink(missing_ok=True)

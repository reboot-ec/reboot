"""First QA deployment. Never print credentials, SSM payloads or database diagnostics."""
import json
import os
from pathlib import Path
import re
import signal
import socket
import subprocess
import time


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def publish_keycloak(aws, outputs, tag):
    source = os.environ["QA_KEYCLOAK_SOURCE"]
    require(re.fullmatch(r"quay\.io/keycloak/keycloak@sha256:[0-9a-f]{64}", source),
            "Set QA_KEYCLOAK_SOURCE to an approved official Keycloak digest.")
    repo = "reboot-qa-keycloak"
    url = outputs["keycloak_ecr_repository_url"]
    registry = "553205503252.dkr.ecr.us-east-1.amazonaws.com"
    require(url == registry + "/" + repo and tag == "qa", "Unexpected QA Keycloak repository or tag.")
    spec = aws("ecr", "describe-repositories", "--repository-names", repo)["repositories"][0]
    require(spec["imageTagMutability"] == "IMMUTABLE", "Keycloak requires immutable tags.")
    ref = url + ":" + tag
    result = aws("ecr", "batch-get-image", "--repository-name", repo, "--image-ids", "imageTag=" + tag)
    if not result["images"]:
        require([item["failureCode"] for item in result["failures"]] == ["ImageNotFound"],
                "Keycloak ECR lookup failed.")
        subprocess.run(["docker", "build", "--platform", "linux/amd64", "--build-arg",
                        "KEYCLOAK_SOURCE=" + source, "--build-arg", "REALM_FILE=qa-realm.json",
                        "-t", ref, "infrastructure/docker/keycloak"], check=True)
        password = subprocess.check_output(["aws", "ecr", "get-login-password"])
        subprocess.run(["docker", "login", "-u", "AWS", "--password-stdin", registry],
                       input=password, check=True)
        try:
            subprocess.run(["docker", "push", ref], check=True)
        finally:
            subprocess.run(["docker", "logout", registry], check=False)


def databases(config, outputs):
    bastion = outputs.get("bastion_instance_id")
    require(bastion, "A managed SSM bastion is required for database provisioning.")
    bundle = Path(os.environ["RUNNER_TEMP"]) / "rds.pem"
    subprocess.run(["curl", "-fsS", "--retry", "3",
                    "https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem",
                    "-o", bundle], check=True)
    for name, admin in (("device", "device_admin"), ("publication", "pub_admin")):
        host = outputs["database_endpoints"][name]
        db = name + "_db"
        user = name + "_user"
        settings = config["additional_database_configs"][name]
        require(settings["master_username"] == admin and settings["application_username"] == user
                and settings["database_name"] == db and outputs["database_names"][name] == db
                and host.endswith(".us-east-1.rds.amazonaws.com"), "Unexpected QA database settings.")
        password = config["additional_database_application_passwords"][name]
        require(not any(c in password for c in "\r\n\0"), "Invalid database credential.")
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = str(sock.getsockname()[1])
        params = json.dumps(dict(host=[host], portNumber=["5432"], localPortNumber=[port]))
        tunnel = subprocess.Popen(["aws", "ssm", "start-session", "--target", bastion,
                                   "--document-name", "AWS-StartPortForwardingSessionToRemoteHost",
                                   "--parameters", params], start_new_session=True,
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            pg = dict(PATH=os.environ["PATH"], PGHOST=host, PGHOSTADDR="127.0.0.1", PGPORT=port,
                      PGDATABASE=db, PGCONNECT_TIMEOUT="5", PGSSLMODE="verify-full",
                      PGSSLROOTCERT=str(bundle), PGUSER=admin,
                      PGPASSWORD=config["additional_database_passwords"][name])
            def sql(*args, data=b""):
                return subprocess.run(["psql", "-X", "-w", "-v", "ON_ERROR_STOP=1", *args],
                                      env=pg, input=data, capture_output=True, timeout=60)

            for _ in range(30):
                require(tunnel.poll() is None, "SSM tunnel failed. Check the bastion and permissions.")
                if sql("-c", "SELECT 1").returncode == 0:
                    break
                time.sleep(2)
            else:
                raise SystemExit("Private RDS connection failed for " + name)
            script = Path("infrastructure/terraform/modules/database/scripts") / (name + "-application-role.sql")
            # -f keeps stdin available for the two interactive \password prompts on a headless runner.
            result = sql("-f", script, data=((password + "\n") * 2).encode())
            require(result.returncode == 0, "Database role preparation failed for " + name)
            pg.update(PGUSER=user, PGPASSWORD=password)
            result = sql("-c", "BEGIN; CREATE TABLE public.reboot_readiness(id integer); ROLLBACK;")
            require(result.returncode == 0, "Application login or migration privileges failed for " + name)
        finally:
            try:
                os.killpg(tunnel.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            tunnel.wait(timeout=15)


def profile_name(value):
    if value is None:
        return None
    require(isinstance(value, str), "Expected an EC2 instance profile name.")
    value = value.strip()
    require(re.fullmatch(r"[A-Za-z0-9_+=,.@-]{1,128}", value),
            "Invalid EC2 instance profile name. Check QA inputs for whitespace, paths or ARNs.")
    return value


def configure(config, operation, pins, terraform, aws):
    profile = (profile_name(config.get("bastion_instance_profile_name"))
               or profile_name(os.environ.get("QA_PROFILE") or None))
    config["n8n_instance_profile_name"] = profile_name(config.get("n8n_instance_profile_name"))
    require(profile and config.get("enable_keycloak") is True and config.get("enable_kafka") is True
            and config.get("oidc_audience") == "reboot-api", "Set the QA SSM profile, Keycloak, audience and Kafka.")
    config["bastion_instance_profile_name"] = profile
    profiles = {profile}
    if config.get("enable_n8n") and config["n8n_instance_profile_name"]:
        profiles.add(config["n8n_instance_profile_name"])
    for name in profiles:
        spec = aws("iam", "get-instance-profile", "--instance-profile-name", name)["InstanceProfile"]
        require(spec["InstanceProfileName"] == name and len(spec["Roles"]) == 1,
                "Expected an existing EC2 instance profile with one attached role.")
    if not pins:
        require(config.get("enable_n8n_login_notifications", False) is False,
                "Keep login notifications disabled during QA bootstrap.")
    if not pins and operation != "release":
        overrides = config.get("service_overrides", {})
        catalog = json.loads(Path(__file__).with_name("services.json").read_text())
        require(set(catalog) - {"identity", "organization"} <= overrides.keys(), "Configure all QA services.")
        for name in ("identity", "organization"):
            overrides.setdefault(name, {})
        for service in overrides.values():
            service["routes_enabled"] = False
        config.update(deploy_ecs=False, deploy_keycloak=False, enable_organization_oidc=False)
    if operation == "initialize":
        return
    outputs = {k: v["value"] for k, v in json.loads(terraform("output", "-json").stdout).items()
               if not v["sensitive"]}
    if operation == "keycloak" and not pins:
        require(not config["deploy_ecs"], "Keycloak bootstrap requires an idle cluster.")
        publish_keycloak(aws, outputs, config.get("keycloak_image_tag", "qa"))
        databases(config, outputs)
        config["deploy_keycloak"] = True
        return
    issuer = outputs.get("keycloak_issuer")
    if not issuer and not pins and operation != "release":
        return
    require(issuer and issuer == outputs["api_base_url"] + "/realms/reboot"
            and re.fullmatch(r"https://[a-z0-9]+\.execute-api\.us-east-1\.amazonaws\.com/realms/reboot", issuer),
            "Missing or invalid QA realm. Complete Keycloak activation.")
    config["deploy_keycloak"] = True
    if not pins and operation != "release":
        return
    if operation == "release":
        aws("ecs", "wait", "services-stable", "--cluster", outputs["ecs_cluster_name"],
            "--services", outputs["keycloak_service_name"])
    raw = subprocess.check_output(["curl", "-fsS", "--retry", "8", "--retry-delay", "5",
                                   "--max-time", "15", issuer])
    realm = json.loads(raw)
    key = realm.get("public_key", "")
    require(realm.get("realm") == "reboot" and re.fullmatch(r"[A-Za-z0-9+/]{300,}={0,2}", key),
            "Keycloak signing key unavailable.")
    require(not config.get("identity_oidc_public_key") or config["identity_oidc_public_key"] == key,
            "Keycloak key differs from the configured pin.")
    config.update(identity_oidc_public_key=key, enable_organization_oidc=True)

"""QA frontend only. No bucket deletion, ACL changes or backend operations."""
import json
import os
import subprocess

ACCOUNT = "553205503252"
WEB = "reboot-qa-web-" + ACCOUNT
REGION = "us-east-1"


def check(ok, message):
    if not ok:
        raise SystemExit("QA web: " + message)


def call(service, action, *args, missing=None):
    result = subprocess.run(["aws", service, action, *args, "--region", REGION,
                             "--output", "json", "--no-cli-pager"], capture_output=True)
    if result.returncode:
        if missing and f"({missing})".encode() in result.stderr:
            return None
        check(False, f"{action} failed. Check session, owner, Academy permissions and SCP.")
    return json.loads(result.stdout or b"{}")


def read(action, missing=None):
    return call("s3api", action, "--bucket", WEB, "--expected-bucket-owner", ACCOUNT,
                missing=missing)


def check_account_access():
    account = call("s3control", "get-public-access-block", "--account-id", ACCOUNT,
                   missing="NoSuchPublicAccessBlockConfiguration")
    if account is not None:
        settings = account["PublicAccessBlockConfiguration"]
        check(not settings["BlockPublicPolicy"] and not settings["RestrictPublicBuckets"],
              "account blocks public policies. Stop and request approved HTTPS hosting.")


def inspect(published=False):
    check_account_access()
    location = read("get-bucket-location")["LocationConstraint"]
    check(location in (None, REGION), "wrong bucket region.")
    rules = read("get-bucket-encryption")["ServerSideEncryptionConfiguration"]["Rules"]
    check(len(rules) == 1 and rules[0]["ApplyServerSideEncryptionByDefault"]["SSEAlgorithm"]
          == "AES256", "HTTPS anonymous reads require SSE-S3. Review encryption privately.")
    block = read("get-public-access-block")["PublicAccessBlockConfiguration"]
    check(block["BlockPublicAcls"] and block["IgnorePublicAcls"],
          "restore both bucket ACL protections before continuing.")
    policy = read("get-bucket-policy", "NoSuchBucketPolicy")
    if policy is not None:
        document = json.loads(policy["Policy"])
        statements = document["Statement"]
        check(isinstance(statements, list) and len(statements) == 1,
              "unexpected policy statements. Reconcile privately.")
        statement = statements[0]
        resources = statement.pop("Resource", [])
        check(sorted(resources) == [f"arn:aws:s3:::{WEB}/assets/*", f"arn:aws:s3:::{WEB}/index.html"]
              and statement == {"Effect": "Allow", "Principal": "*", "Action": "s3:GetObject",
                                "Condition": {"Bool": {"aws:SecureTransport": "true"}}},
              "unexpected policy. Review before relaxing bucket protections.")
    if published:
        check(policy is not None and not block["BlockPublicPolicy"]
              and not block["RestrictPublicBuckets"], "check HTTPS policy and bucket blocks.")


def provision():
    env = os.environ
    check(env.get("TARGET") == "qa" and env.get("WEB_BUCKET") == WEB
          and env.get("ACCOUNT") == ACCOUNT and env.get("AWS_REGION") == REGION
          and call("sts", "get-caller-identity")["Account"] == ACCOUNT, "wrong deployment context.")
    if env.get("OPERATION") == "initialize" and env.get("STATE_MODE") == "new":
        # In us-east-1 CreateBucket on an owned bucket can reset its ACL.
        owned = call("s3api", "list-buckets")["Buckets"]
        check(all(b["Name"] != WEB for b in owned), "bucket already exists. Stop initialization.")
        call("s3api", "create-bucket", "--bucket", WEB)
    else:
        check(env.get("STATE_MODE") == "remote", "invalid state mode.")
    inspect()


if __name__ == "__main__":
    provision()

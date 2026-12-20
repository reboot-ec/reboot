import hashlib
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

with patch.dict(os.environ, GITHUB_SHA="a" * 40, GITHUB_RUN_ID="1", GITHUB_RUN_ATTEMPT="1",
                ACCOUNT="123456789012", BUCKET="test", DEPLOYMENT="{}"):
    import release


CONFIG = "sha256:" + "b" * 64
LAYER = "sha256:" + "c" * 64
TAG = "qa-test"
OCI = "application/vnd.oci.image.manifest.v1+json"
DOCKER = "application/vnd.docker.distribution.manifest.v2+json"
MISSING = {"images": [], "failures": [{"failureCode": "ImageNotFound"}]}


def response(media=OCI, config=CONFIG):
    kind = ("application/vnd.oci.image.config.v1+json" if media == OCI
            else "application/vnd.docker.container.image.v1+json")
    manifest = {"schemaVersion": 2, "mediaType": media, "layers": [{"digest": LAYER}],
                "config": {"mediaType": kind, "digest": config}}
    if media not in (OCI, DOCKER):
        manifest = {"schemaVersion": 2, "mediaType": media, "manifests": []}
    raw = json.dumps(manifest)
    digest = "sha256:" + hashlib.sha256(raw.encode()).hexdigest()
    return {"images": [{"imageId": {"imageTag": TAG, "imageDigest": digest},
                        "imageManifest": raw, "imageManifestMediaType": media}]}


class ReleaseImage(unittest.TestCase):
    def test_local_id_distinct_from_config_and_deployment_pin(self):
        name = "identity"
        local = "sha256:" + "d" * 64
        tag = f"reboot-{name}:{release.sha}"
        labels = {"org.opencontainers.image.revision": release.sha,
                  "org.opencontainers.image.source": "https://github.com/test/reboot",
                  "org.opencontainers.image.title": name}
        info = {"Id": local, "Config": {"Labels": labels}, "Os": "linux", "Architecture": "amd64",
                "RootFS": {"Layers": [LAYER]}}
        uri = release.registry + "/" + release.repo(name)
        spec = {"repositories": [{"repositoryUri": uri, "imageTagMutability": "IMMUTABLE"}]}
        data = response()
        data["images"][0]["imageId"]["imageTag"] = f"qa-{release.sha}-{local[7:]}"
        with (tempfile.TemporaryDirectory() as folder,
              patch.object(release, "Path", side_effect=lambda p: Path(folder) / p),
              patch.dict(os.environ, GITHUB_REPOSITORY="test/reboot"),
              patch.object(release, "current_release"),
              patch.object(release, "archive_config", return_value=(CONFIG, [LAYER])),
              patch.object(release, "aws", side_effect=[spec, data, data]),
              patch("subprocess.run"), patch("subprocess.check_output", return_value=json.dumps([info]))):
            bundle = Path(folder) / "bundle"
            bundle.mkdir()
            checks = ""
            for filename, value in (("image.tar.gz", "archive"), ("image-id", local), ("tag", tag)):
                (bundle / filename).write_bytes(value.encode())
                checks += f"{hashlib.sha256(value.encode()).hexdigest()}  {filename}\n"
            (bundle / "SHA256SUMS").write_text(checks)
            release.image(name)
            receipt = json.loads((Path(folder) / "identity.json").read_text())
            self.assertEqual(receipt["docker_id"], local)
            self.assertEqual(receipt["image_id"], CONFIG)
            self.assertEqual(receipt["digest"], data["images"][0]["imageId"]["imageDigest"])

    def test_config_uses_original_bytes_in_both_save_layouts(self):
        raw = json.dumps({"os": "linux", "architecture": "amd64",
                          "rootfs": {"diff_ids": [LAYER]}}, indent=2).encode()
        hex_digest = hashlib.sha256(raw).hexdigest()
        for path in (hex_digest + ".json", "blobs/sha256/" + hex_digest):
            with self.subTest(path=path), tempfile.TemporaryDirectory() as folder:
                archive = os.path.join(folder, "image.tar.gz")
                entries = [{"RepoTags": ["local:ci"], "Config": path, "Layers": ["layer.tar"]}]
                with tarfile.open(archive, "w:gz") as bundle:
                    for name, data in (("manifest.json", json.dumps(entries).encode()), (path, raw)):
                        member = tarfile.TarInfo(name)
                        member.size = len(data)
                        bundle.addfile(member, io.BytesIO(data))
                self.assertEqual(release.archive_config(archive, "local:ci"), ("sha256:" + hex_digest, [LAYER]))
                with self.assertRaises(SystemExit):
                    release.archive_config(archive, "wrong:ci")

    def test_existing_tag_uses_native_manifest_and_returns_ecs_pin(self):
        for media in (OCI, DOCKER):
            data = response(media)
            pin = data["images"][0]["imageId"]["imageDigest"]
            with patch.object(release, "aws", return_value=data) as aws, patch("subprocess.run") as run:
                self.assertEqual(release.publish("repo", TAG, "local:ci", CONFIG, 1), pin)
                self.assertEqual(aws.call_args.args[-1], "imageDigest=" + pin)
                run.assert_not_called()

    def test_existing_mismatch_indexes_and_lookup_errors_never_push(self):
        tampered = response()
        tampered["images"][0]["imageManifest"] += " "
        for data in (tampered, response(config=LAYER), response("application/vnd.oci.image.index.v1+json"),
                     response("application/vnd.docker.distribution.manifest.list.v2+json"),
                     {"images": [], "failures": [{"failureCode": "AccessDenied"}]}):
            with patch.object(release, "aws", return_value=data), patch("subprocess.run") as run:
                with self.assertRaises(SystemExit):
                    release.publish("repo", TAG, "local:ci", CONFIG, 1)
                run.assert_not_called()

    def test_push_and_immutable_race_require_matching_config(self):
        for code, config in ((0, CONFIG), (1, CONFIG), (1, LAYER), (0, LAYER)):
            data = response(config=config)
            with patch.object(release, "aws", side_effect=[MISSING, data, data]), patch("subprocess.run") as run:
                run.return_value.returncode = code
                if config == CONFIG:
                    self.assertEqual(release.publish("repo", TAG, "local:ci", CONFIG, 1),
                                     data["images"][0]["imageId"]["imageDigest"])
                else:
                    with self.assertRaises(SystemExit):
                        release.publish("repo", TAG, "local:ci", CONFIG, 1)
                self.assertEqual(run.call_args.args[0][:4], ["docker", "push", "--platform", "linux/amd64"])

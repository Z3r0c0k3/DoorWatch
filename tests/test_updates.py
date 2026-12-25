import io
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import Mock, patch

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from doorwatch import updates
from scripts.release import INSTALLER, TARGETS, sign


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        key = Ed25519PrivateKey.generate()
        pub = key.public_key().public_bytes_raw()
        for target in TARGETS:
            file = (
                "DoorWatch/DoorWatch.exe"
                if target == "windows-x64"
                else "DoorWatch.app/Contents/MacOS/DoorWatch"
            )
            with zipfile.ZipFile(
                self.folder / f"DoorWatch-{target}.zip", "w"
            ) as bundle:
                bundle.writestr(file, target.encode())
        (self.folder / INSTALLER).write_bytes(b"MZ-test")
        sign(self.folder, "0.2.19", key, pub)
        self.files = {i: p for i, p in enumerate(sorted(self.folder.iterdir()), 1)}
        self.assets = {
            p.name: {"id": i, "size": p.stat().st_size, "name": p.name}
            for i, p in self.files.items()
        }
        self.raw = (self.folder / "update.json").read_bytes()
        self.signature = (self.folder / "update.json.sig").read_bytes()
        self.enterContext(patch.object(updates, "PUBLIC_KEY", pub))
        self.enterContext(patch.object(updates, "VERSION", "0.2.3"))

    def parse(self, target="windows-x64"):
        return updates._manifest(
            self.raw, self.signature, "v0.2.19", self.assets, target
        )

    def test_native_selection_and_rollback_rejection(self):
        self.assertEqual(
            set(json.loads(self.raw)["targets"]), {"windows-x64", "macos-arm64"}
        )
        installer = json.loads(self.raw)["installers"]["windows-x64"]
        self.assertEqual(installer["name"], INSTALLER)
        self.assertEqual(installer["size"], 7)
        self.assertEqual(len(installer["sha256"]), 64)
        for name in TARGETS:
            release = self.parse(name)
            self.assertEqual(release.version, "0.2.19")
            self.assertEqual(self.files[release.asset_id].name, f"DoorWatch-{name}.zip")
        for version in ["0.2.19", "0.2.20", "0.3.0"]:
            with patch.object(updates, "VERSION", version):
                self.assertIsNone(self.parse())

    def test_macos_only_targets_apple_silicon(self):
        with patch.object(sys, "platform", "darwin"):
            with patch("platform.machine", return_value="arm64"):
                self.assertEqual(updates.platform_id(), "macos-arm64")
            with (
                patch("platform.machine", return_value="x86_64"),
                self.assertRaises(ValueError),
            ):
                updates.platform_id()

    def test_wrong_key_altered_manifest_and_asset_mismatch(self):
        with self.assertRaises(ValueError):
            sign(
                self.folder, "0.2.20", Ed25519PrivateKey.generate(), updates.PUBLIC_KEY
            )
        with patch.object(self, "raw", self.raw + b" "), self.assertRaises(ValueError):
            self.parse()
        self.assets["DoorWatch-windows-x64.zip"]["size"] += 1
        with self.assertRaises(ValueError):
            self.parse()

    def test_check_and_stage_only_exact_download(self):
        latest = json.dumps(
            {
                "tag_name": "v0.2.19",
                "assets": list(self.assets.values()),
                "draft": False,
                "prerelease": False,
            }
        ).encode()

        def fetch(url, token, out, limit, binary=False):
            content = (
                latest
                if not binary
                else self.files[int(url.split("/")[-1])].read_bytes()
            )
            return out.write(content)

        seen = []
        with (
            patch.object(updates, "_token", return_value="not-a-secret"),
            patch.object(updates, "_get", side_effect=fetch),
            patch.object(updates, "platform_id", return_value="macos-arm64"),
            patch.object(sys, "frozen", True, create=True),
            patch(
                "doorwatch.replacement.prepare_install",
                side_effect=lambda p: seen.append(p.read_bytes()),
            ),
        ):
            release = updates.check_update()
            package = self.files[release.asset_id]
            updates.install_update(release)
            self.assertEqual(seen, [package.read_bytes()])
            package.write_bytes(b"x" * release.size)
            with self.assertRaises(ValueError):
                updates.install_update(release)
            self.assertEqual(len(seen), 1)

    def test_redirect_never_forwards_token_or_accepts_unrelated_hosts(self):
        first = Mock(status=302)
        first.getheader.return_value = (
            "https://release-assets.githubusercontent.com/file"
        )
        second = Mock(status=200)
        second.read.side_effect = [b"app", b""]
        requests = []
        connection = Mock()
        connection.request.side_effect = lambda *args, headers: requests.append(
            dict(headers)
        )
        connection.getresponse.side_effect = [first, second, first]
        with patch.object(
            updates.http.client, "HTTPSConnection", return_value=connection
        ):
            updates._get(
                updates.API + "/assets/1", "test-token", io.BytesIO(), 10, binary=True
            )
            self.assertIn("Authorization", requests[0])
            self.assertNotIn("Authorization", requests[1])
            first.getheader.return_value = "https://other.invalid/file"
            with self.assertRaises(ValueError):
                updates._get(
                    updates.API + "/assets/1",
                    "test-token",
                    io.BytesIO(),
                    10,
                    binary=True,
                )
            self.assertEqual(len(requests), 3)

    def test_os_keyring_only(self):
        vault = Mock()
        with patch.object(updates, "credential_store", return_value=vault):
            with self.assertRaises(ValueError):
                updates.save_token("bad\nsecret")
            updates.save_token("a" * 32)
            vault.set_password.assert_called_once_with(
                updates.SERVICE, updates.REPOSITORY, "a" * 32
            )
            updates.save_token("")
            vault.delete_password.assert_called_once()


if __name__ == "__main__":
    unittest.main()

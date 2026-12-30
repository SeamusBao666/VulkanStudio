"""Offline distribution checks. All package data and hashes are synthetic."""
from contextlib import nullcontext, redirect_stdout
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import call, patch
import uuid
from zipfile import ZipFile

if __package__:
    from . import distribution as dist
else:
    import distribution as dist


class DistributionTests(unittest.TestCase):
    def setUp(self):
        # Inherit the Windows temporary folder's ACL, including in an app sandbox.
        self.root = Path(tempfile.gettempdir()) / ("codex-test-" + uuid.uuid4().hex)
        self.root.mkdir(mode=0o777 if os.name == "nt" else 0o700)
        self.addCleanup(shutil.rmtree, self.root)
        self.out = self.root / "output with spaces"
        # The dry-run launcher messages must not look like a native build in CI.
        self.enterContext(redirect_stdout(io.StringIO()))
        self.run_cmd = self.enterContext(patch.object(subprocess, "run"))
        self.convert = self.enterContext(patch.object(subprocess, "check_output"))
        self.files = {}
        lock = {"version": "rust-v0.180.0", "libraries": {}, "materials": {}}
        for abi in ("arm64-v8a", "x86_64"):
            lock["materials"][abi] = {}
            for name in ("libcodex_app_server.so", "LICENSE", "NOTICE", "Cargo.lock",
                         "elf.txt", "dependencies.txt", "notices.zip"):
                data = f"{abi}/{name}".encode()
                self.files[abi, name] = data
                digest = hashlib.sha256(data).hexdigest()
                if name.endswith(".so"):
                    lock["libraries"][abi] = digest
                else:
                    lock["materials"][abi][name] = digest
        self.lock = self.root / "distribution-lock.json"
        self.lock.write_text(json.dumps(lock), encoding="utf8")
        self.enterContext(patch.object(dist, "LOCK", self.lock))

    def populate(self, directory):
        for (abi, name), data in self.files.items():
            path = directory / abi / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)

    def verify_cli(self, output):
        # Exercise the actual argument parser with the fixture's adjacent lock.
        script = shutil.copyfile(dist.__file__, self.root / "distribution.py")
        with patch.object(sys, "argv", [str(script), "--verify-only", "--output", str(output)]):
            runpy.run_path(str(script), run_name="__main__")

    def test_verify_only_never_builds(self):
        with self.assertRaisesRegex(ValueError, "Missing or unsafe"):
            self.verify_cli(self.out)
        self.assertFalse(self.out.exists())
        self.populate(self.out)
        self.verify_cli(self.out)
        self.run_cmd.assert_not_called()
        self.convert.assert_not_called()

    def test_existing_cache_rejects_missing_or_modified_files_without_rebuilding(self):
        self.populate(self.out)
        dist.ensure(self.out, offline=True, verify_only=False)
        for (abi, name), data in self.files.items():
            with self.subTest(abi=abi, name=name):
                path = self.out / abi / name
                path.unlink()
                with self.assertRaisesRegex(ValueError, "Missing or unsafe"):
                    dist.ensure(self.out, offline=False, verify_only=False)
                path.write_bytes(b"!" + data[1:])
                with self.assertRaisesRegex(ValueError, "Unrecognized"):
                    dist.ensure(self.out, offline=False, verify_only=False)
                path.write_bytes(data)
        self.run_cmd.assert_not_called()
        self.convert.assert_not_called()

    def test_bad_candidate_never_becomes_cache(self):
        def build(candidate, offline):
            self.assertTrue(offline)
            self.populate(candidate)
            (candidate / "x86_64" / "notices.zip").write_bytes(b"bad")

        with patch.object(tempfile, "TemporaryDirectory", return_value=nullcontext(self.root)), \
                patch.object(dist, "build", side_effect=build) as launch:
            with self.assertRaisesRegex(ValueError, "Unrecognized"):
                dist.ensure(self.out, offline=True, verify_only=False)
            launch.assert_called_once()
        self.assertFalse(self.out.exists())

    def test_incomplete_lock(self):
        lock = json.loads(self.lock.read_bytes())
        notice = lock["materials"]["arm64-v8a"].pop("NOTICE")
        self.lock.write_text(json.dumps(lock), encoding="utf8")
        with self.assertRaisesRegex(ValueError, "license materials"):
            list(dist.pins())
        lock["materials"]["arm64-v8a"]["NOTICE"] = notice
        del lock["libraries"]["x86_64"]
        self.lock.write_text(json.dumps(lock), encoding="utf8")
        with self.assertRaisesRegex(ValueError, "ABI set"):
            list(dist.pins())

    def test_linked_output_or_abi_directory(self):
        self.populate(self.out)
        linked = self.root / "linked"
        partial = self.root / "linked-abi"
        partial.mkdir()
        try:
            linked.symlink_to(self.out, target_is_directory=True)
            (partial / "arm64-v8a").symlink_to(self.out / "arm64-v8a", target_is_directory=True)
        except OSError as exc:
            if os.name == "nt" and exc.winerror in (5, 1314):
                self.skipTest("No permission to create Windows symlinks")
            raise
        for directory in (linked, partial):
            with self.subTest(path=directory.name), self.assertRaisesRegex(ValueError, "without links"):
                self.verify_cli(directory)

    def test_directory_junction(self):
        self.populate(self.out)
        for path in (self.out, self.out / "x86_64"):
            with self.subTest(path=path.name), patch.object(
                    Path, "is_junction", autospec=True, side_effect=lambda p: p == path):
                with self.assertRaisesRegex(ValueError, "without links"):
                    dist.verify(self.out)

    def test_apk_contents(self):
        def verify(entries, *, phone=False):
            buf = io.BytesIO()
            with ZipFile(buf, "w") as archive:
                archive.writestr("classes.dex", b"unrelated")
                for name, data in entries:
                    archive.writestr(name, data)
            with ZipFile(buf) as archive:
                dist.verify_apk(archive, phone=phone)

        valid = [(("lib" if name.endswith(".so") else "assets/codex-licenses") + f"/{abi}/{name}", data)
                 for (abi, name), data in self.files.items()]
        verify(valid)
        phone = [row for row in valid if not row[0].startswith("lib/x86_64/")]
        verify(phone, phone=True)
        with self.assertRaisesRegex(ValueError, "APK entries"):
            verify(phone)
        with self.assertRaisesRegex(ValueError, "APK entries"):
            verify(valid, phone=True)
        for i in range(len(phone)):
            with self.subTest(missing=phone[i][0]), self.assertRaisesRegex(ValueError, "APK entries"):
                verify(phone[:i] + phone[i+1:], phone=True)
        for i in (0, -1):
            name, data = valid[i]
            with self.subTest(entry=name):
                bad = valid.copy()
                bad[i] = name, data + b"!"
                with self.assertRaisesRegex(ValueError, "Unrecognized"):
                    verify(bad)
                del bad[i]
                with self.assertRaisesRegex(ValueError, "APK entries"):
                    verify(bad)
                with self.assertWarnsRegex(UserWarning, "Duplicate"), self.assertRaisesRegex(ValueError, "APK entries"):
                    verify(valid + [valid[i]])
        for name in ("lib/armeabi-v7a/libcodex_app_server.so", "assets/codex-licenses/x86_64/extra.zip"):
            with self.subTest(extra=name), self.assertRaisesRegex(ValueError, "APK entries"):
                verify(valid + [(name, b"extra")])

    def test_windows_wsl_command(self):
        for env, distro in (({}, "Ubuntu-24.04"), ({"VICOFUN_WSL_DISTRO": "Custom Linux"}, "Custom Linux")):
            with self.subTest(distro=distro), patch.object(sys, "platform", "win32"), patch.object(dist, "os") as host:
                host.environ = env
                self.run_cmd.reset_mock()
                self.convert.reset_mock()
                self.convert.side_effect = ["/mnt/c/work tree/build_linux.py\n", "/mnt/c/output with spaces\n"]
                dist.build(self.out, offline=True)
                wsl = ["wsl.exe", "--distribution", distro, "--exec"]
                self.assertEqual(self.convert.call_args_list, [
                    call([*wsl, "wslpath", "-a", "-u", str(path)], encoding="utf8")
                    for path in (dist.HERE / "build_linux.py", self.out)])
                self.run_cmd.assert_called_once_with(
                    [*wsl, "python3", "-B", "/mnt/c/work tree/build_linux.py", "/mnt/c/output with spaces",
                     "--offline"], check=True)

    def test_linux_entry(self):
        with patch.object(sys, "platform", "linux"), patch.object(dist.platform, "machine", return_value="x86_64"):
            dist.build(self.out, offline=False)
            dist.build(self.out, offline=True)
        cmd = [sys.executable, "-B", dist.HERE / "build_linux.py", self.out]
        self.assertEqual(self.run_cmd.call_args_list, [call(cmd, check=True), call(cmd + ["--offline"], check=True)])
        self.convert.assert_not_called()


if __name__ == "__main__":
    unittest.main()

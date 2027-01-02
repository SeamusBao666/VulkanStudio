"""Offline negative tests. Run python -B test_package_sdk.py -v. No actual SDK writes."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from cryptography.exceptions import InvalidSignature

import package_sdk as sdk


class SdkChecks(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.scratch = Path(tmp.name)
        self.root = self.scratch / "sdk"
        self.modules = self.root / "node_modules"
        self.modules.mkdir(parents=True)
        self.entry = self.modules / "index.js"
        self.entry.write_bytes(b"one!")
        (self.root / "package.json").write_bytes(sdk.ROOT_JSON)
        self.lock = dict(files=1, bytes=4, tree=sdk.tree_sha({"node_modules/index.js": b"one!"}))

    def reject(self, reason):
        with self.assertRaisesRegex(ValueError, reason):
            sdk.collect(self.root, self.lock)

    def test_canonical_order(self):
        files = sdk.collect(self.root, self.lock)
        self.assertEqual(sdk.archive(files), sdk.archive(dict(reversed(files.items()))))

    def test_same_size_tamper(self):
        self.entry.write_bytes(b"two!")
        self.reject("tree mismatch")

    def test_changed_root(self):
        (self.root / "package.json").write_bytes(sdk.ROOT_JSON.replace(b"true", b"null"))
        self.reject("Root manifest")

    def test_unexpected_file(self):
        (self.modules / "extra.js").write_bytes(b"")
        self.reject("size or count")

    def test_empty_directory(self):
        (self.modules / "empty").mkdir()
        self.reject("Empty directory")

    def test_disallowed_path(self):
        self.entry.rename(self.modules / "name with spaces.js")
        self.reject("Invalid path")

    def test_too_deep(self):
        (self.modules / ("x/" * sdk.MAX_DEPTH)).mkdir(parents=True)
        self.reject("Invalid path")

    def test_hardlink(self):
        (self.scratch / "outside").hardlink_to(self.entry)
        self.reject("single regular file")

    def test_large_file(self):
        self.entry.write_bytes(b"x" * (sdk.MAX_FILE + 1))
        self.lock["bytes"] = sdk.MAX_FILE + 1
        self.reject("size or count")

    def test_elf_disguised_as_js(self):
        self.entry.write_bytes(b"\x7fELF")
        self.reject("Executable payload")

    def test_native_addon(self):
        self.entry.rename(self.modules / "index.node")
        self.reject("Executable payload")

    def test_changed_lock(self):
        with patch.object(sdk.package_lock, "MANIFEST", self.entry), self.assertRaisesRegex(ValueError, "Changed"):
            sdk.signed_lock(self.scratch)

    def test_bad_registry_signature(self):
        # Use a synthetic registry row with the correct URL but an invalid ECDSA signature.
        registry = sdk.package_lock
        url = "https://registry.npmjs.org/example"
        key = "make-fetch-happen:request-cache:" + url
        pin = hashlib.sha256(key.encode()).hexdigest()
        index = self.scratch / "index-v5" / pin[:2] / pin[2:4] / pin[4:]
        index.parent.mkdir(parents=True)
        index.write_text(json.dumps(dict(key=key, integrity="fixture")), encoding="utf-8")
        entry = dict(version="1.0.0", integrity="sha512-ZmFrZQ==", resolved=url + "/-/example-1.0.0.tgz")
        dist = dict(integrity=entry["integrity"], tarball=entry["resolved"],
                    signatures=[dict(keyid=next(iter(registry.KEYS)), sig="AA==")])
        self.entry.write_text(json.dumps({"versions": {"1.0.0": {"dist": dist}}}), encoding="utf-8")
        with patch.object(registry, "content", return_value=self.entry), self.assertRaises(InvalidSignature):
            registry.check_registry(self.scratch, "example", entry)

    def test_refuse_unverified_zip(self):
        output = self.scratch / "bad.zip"
        with self.assertRaisesRegex(ValueError, "ZIP mismatch"):
            sdk.publish(output, b"tamper")
        self.assertFalse(output.exists())

    def test_refuse_overwrite(self):
        with patch.object(sdk, "ZIP_SHA", hashlib.sha256(b"test").hexdigest()):
            with self.assertRaisesRegex(ValueError, "Refusing"):
                sdk.publish(self.entry, b"test")
        self.assertEqual(self.entry.read_bytes(), b"one!")


if __name__ == "__main__":
    unittest.main()

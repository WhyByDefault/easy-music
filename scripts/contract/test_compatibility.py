"""在隔离副本中验证 v1 的兼容性，绝不覆盖仓库生成物。"""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from generate import SPEC


class Compatibility(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.doc = json.loads(SPEC.read_text())
        self.schemas = self.doc["components"]["schemas"]
        for directory in ["server/cmd/p0", "admin/contract", "android/contract"]:
            (self.root / directory).mkdir(parents=True)

    def generate(self, write=True):
        (self.root / "schema.json").write_text(json.dumps(self.doc))
        args = [sys.executable, Path("scripts/contract/generate.py").resolve(),
                "--spec", "schema.json"]
        if write:
            args.append("--write")
        return subprocess.run(args, cwd=self.root, capture_output=True, text=True, timeout=10)

    def test_remove_required(self):
        info = self.schemas["ServiceInfo"]
        info["required"].remove("version")
        del info["properties"]["version"]
        result = self.generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ServiceInfo.version", result.stderr)

    def test_response_cannot_override_required(self):
        responses = self.doc["paths"]["/v1/info"]["get"]["responses"]
        responses["200"]["content"]["application/json"]["schema"]["required"] = ["transcode"]
        result = self.generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("响应契约", result.stderr)

    def test_added_status(self):
        responses = self.doc["paths"]["/v1/info"]["get"]["responses"]
        responses["202"] = responses["200"]
        result = self.generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("状态码", result.stderr)

    def test_unsupported_identifiers(self):
        fields = self.schemas["ServiceInfo"]["properties"]
        for key in ("toString", "when"):
            with self.subTest(key=key):
                fields[key] = {"type": "boolean"}
                result = self.generate()
                del fields[key]
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(key, result.stderr)

    def test_type_change(self):
        self.schemas["Problem"]["properties"]["status"]["type"] = "string"
        result = self.generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Problem.status", result.stderr)

    def test_optional_addition_and_drift(self):
        self.schemas["ServiceInfo"]["properties"]["future"] = {"type": "boolean"}
        self.assertEqual(self.generate().returncode, 0)
        self.assertEqual(self.generate(write=False).returncode, 0)
        (self.root / "android/contract/Wire.kt").write_text("")
        drift = self.generate(write=False)
        self.assertNotEqual(drift.returncode, 0)
        self.assertIn("Wire.kt", drift.stderr)

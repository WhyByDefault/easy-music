"""在隔离副本中验证 v1 正式契约与复杂夹具的生成、结构校验与兼容性规则，绝不覆盖仓库生成物。"""
import copy
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

from generate import SPEC

BASELINE = Path("api/openapi/v1.baseline.json")
FIXTURE = Path("scripts/contract/fixtures/complex_v1.json")
FIXTURE_GO_TEST = Path("scripts/contract/fixtures/wire_test.go").resolve()
GENERATOR = Path("scripts/contract/generate.py").resolve()


class Compatibility(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.doc = json.loads(SPEC.read_text(encoding="utf-8"))
        self.baseline = json.loads(BASELINE.read_text(encoding="utf-8"))
        self.schemas = self.doc["components"]["schemas"]
        for directory in [
            "server/internal/contract",
            "server/cmd/p0",
            "admin/contract",
            "android/contract",
        ]:
            (self.root / directory).mkdir(parents=True)

    def run_generate(self, doc=None, baseline=None, write=True, extra=()):
        spec_path = self.root / "schema.json"
        spec_path.write_text(json.dumps(doc if doc is not None else self.doc), encoding="utf-8")
        base_path = self.root / "baseline.json"
        base_path.write_text(json.dumps(baseline if baseline is not None else self.baseline), encoding="utf-8")
        args = [
            sys.executable,
            str(GENERATOR),
            "--spec",
            str(spec_path),
            "--baseline",
            str(base_path),
            *extra,
        ]
        if write:
            args.append("--write")
        return subprocess.run(args, cwd=self.root, capture_output=True, text=True, timeout=15)

    def test_formal_spec_generates_all_targets_and_detects_drift(self):
        result = self.run_generate(write=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.run_generate(write=False).returncode, 0)
        targets = [
            "server/internal/contract/wire.go",
            "server/cmd/p0/wire.go",
            "admin/contract/wire.ts",
            "android/contract/Wire.kt",
        ]
        for rel in targets:
            with self.subTest(target=rel):
                path = self.root / rel
                original = path.read_text(encoding="utf-8")
                path.write_text(original + "\n// drift\n", encoding="utf-8")
                drift = self.run_generate(write=False)
                path.write_text(original, encoding="utf-8")
                self.assertNotEqual(drift.returncode, 0)
                self.assertIn(Path(rel).name, drift.stderr)

    def test_remove_required_field(self):
        info = self.schemas["ServiceInfo"]
        info["required"].remove("version")
        del info["properties"]["version"]
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ServiceInfo.version", result.stderr)

    def test_remove_optional_field(self):
        del self.schemas["ServiceInfo"]["properties"]["relay"]
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ServiceInfo.relay", result.stderr)

    def test_add_required_field_rejected(self):
        info = self.schemas["ServiceInfo"]
        info["properties"]["region"] = {"type": "string"}
        info["required"].append("region")
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ServiceInfo", result.stderr)

    def test_make_optional_field_required_rejected(self):
        self.schemas["ServiceInfo"]["required"].append("transcode")
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ServiceInfo.transcode", result.stderr)

    def test_response_cannot_override_required(self):
        responses = self.doc["paths"]["/v1/info"]["get"]["responses"]
        responses["200"]["content"]["application/json"]["schema"]["required"] = ["transcode"]
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("响应契约", result.stderr)

    def test_added_status_rejected_on_existing_operation(self):
        responses = self.doc["paths"]["/v1/info"]["get"]["responses"]
        responses["202"] = responses["200"]
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("状态码", result.stderr)

    def test_unsupported_identifiers(self):
        fields = self.schemas["ServiceInfo"]["properties"]
        for key in ("toString", "when", "func", "BadName"):
            with self.subTest(key=key):
                fields[key] = {"type": "boolean"}
                result = self.run_generate()
                del fields[key]
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(key, result.stderr)

    def test_type_change_rejected(self):
        self.schemas["Problem"]["properties"]["status"]["type"] = "string"
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Problem.status", result.stderr)

    def test_missing_required_response_headers_rejected(self):
        del self.doc["paths"]["/v1/info"]["get"]["responses"]["200"]["headers"]["X-Request-Id"]
        result = self.run_generate()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("X-Request-Id", result.stderr)

    def test_optional_addition_allowed(self):
        self.schemas["ServiceInfo"]["properties"]["future"] = {"type": "boolean"}
        self.schemas["ServiceInfo"]["properties"]["tags"] = {
            "type": "array",
            "items": {"type": "string"},
        }
        self.assertEqual(self.run_generate(write=True).returncode, 0)
        self.assertEqual(self.run_generate(write=False).returncode, 0)


class ComplexFixtureCompatibility(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.fixture = json.loads(FIXTURE.read_text(encoding="utf-8"))
        self.out = self.root / "gen"
        self.out.mkdir()

    def run_fixture(self, doc=None, baseline=None, write=True):
        spec_path = self.root / "complex.json"
        spec_path.write_text(json.dumps(doc if doc is not None else self.fixture), encoding="utf-8")
        base_path = self.root / "complex.base.json"
        base_path.write_text(json.dumps(baseline if baseline is not None else self.fixture), encoding="utf-8")
        args = [
            sys.executable,
            str(GENERATOR),
            "--spec",
            str(spec_path),
            "--baseline",
            str(base_path),
            "--out-dir",
            str(self.out),
            "--go-package",
            "fixture",
            "--fixture-layout",
        ]
        if write:
            args.append("--write")
        return subprocess.run(args, cwd=self.root, capture_output=True, text=True, timeout=15)

    def test_complex_fixture_generates_nested_arrays_auth_cursor_batch_binary(self):
        result = self.run_fixture(write=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        go_code = (self.out / "wire.go").read_text(encoding="utf-8")
        ts_code = (self.out / "wire.ts").read_text(encoding="utf-8")
        kt_code = (self.out / "Wire.kt").read_text(encoding="utf-8")

        # 确认嵌套对象、二维嵌套数组、int64、enum、可选项均准确生成
        self.assertRegex(go_code, r"TagGroups\s+\[\]\[\]string")
        self.assertRegex(go_code, r"DurationMs\s+int64")
        self.assertRegex(go_code, r"Album\s+\*AlbumRef")
        self.assertRegex(go_code, r"NextCursor\s+\*string")
        self.assertIn("tagGroups: string[][]", ts_code)
        self.assertIn('"active" | "missing" | "manual"', ts_code)
        self.assertIn("val tagGroups: List<List<String>>", kt_code)
        self.assertIn("val durationMs: Long", kt_code)
        self.assertIn("val album: AlbumRef?", kt_code)

        # 再次只读校验无漂移
        self.assertEqual(self.run_fixture(write=False).returncode, 0)

    def test_complex_fixture_go_compile_and_roundtrip(self):
        result = self.run_fixture(write=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        go_bin = shutil.which("go")
        if not go_bin:
            local_go = Path("tmp/tools/go/bin/go").resolve()
            if local_go.is_file():
                go_bin = str(local_go)
        self.assertTrue(go_bin, "未找到 go 工具链")
        (self.out / "go.mod").write_text("module easymusic.test/fixture\n\ngo 1.26.0\n", encoding="utf-8")
        shutil.copy2(FIXTURE_GO_TEST, self.out / "wire_test.go")
        go_test = subprocess.run(
            [go_bin, "test", "-v", "."],
            cwd=self.out,
            capture_output=True,
            text=True,
            timeout=30,
        )
        self.assertEqual(go_test.returncode, 0, go_test.stdout + go_test.stderr)
        self.assertIn("TestComplexFixtureWireRoundTripAndForwardCompatibility", go_test.stdout)

    def test_complex_breaking_changes_rejected(self):
        cases = []

        # 1. 删除路径
        d = copy.deepcopy(self.fixture)
        del d["paths"]["/v1/fixture/tracks"]
        cases.append(("删除路径", d, "/v1/fixture/tracks"))

        # 2. 收紧鉴权（公开端点变为需鉴权）
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/info"]["get"]["security"] = [{"bearerAuth": []}]
        cases.append(("收紧公开端点鉴权", d, "鉴权"))

        # 3. 移除已支持的认证方式
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/tracks"]["get"]["security"] = [{"sessionCookie": []}]
        cases.append(("移除已接受认证方式", d, "鉴权"))

        # 4. 修改嵌套数组维度
        d = copy.deepcopy(self.fixture)
        d["components"]["schemas"]["TrackSummary"]["properties"]["tagGroups"]["items"] = {"type": "string"}
        cases.append(("改变嵌套数组维度", d, "TrackSummary.tagGroups"))

        # 5. 修改字段格式（int64 -> 无格式 int32）
        d = copy.deepcopy(self.fixture)
        del d["components"]["schemas"]["TrackSummary"]["properties"]["durationMs"]["format"]
        cases.append(("改变整数字段格式", d, "TrackSummary.durationMs"))

        # 6. 收紧枚举值
        d = copy.deepcopy(self.fixture)
        d["components"]["schemas"]["TrackSummary"]["properties"]["status"]["enum"] = ["active", "missing"]
        cases.append(("删除枚举值", d, "TrackSummary.status"))

        # 7. 新增必填查询参数
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/tracks"]["get"]["parameters"].append({
            "name": "tenant",
            "in": "query",
            "required": True,
            "schema": {"type": "string"},
        })
        cases.append(("新增必填参数", d, "tenant"))

        # 8. 删除二进制媒体响应头
        d = copy.deepcopy(self.fixture)
        del d["paths"]["/v1/fixture/audio/{id}"]["get"]["responses"]["206"]["headers"]["Content-Range"]
        cases.append(("删除响应头", d, "Content-Range"))

        # 9. 修改请求体引用的 schema
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/events"]["post"]["requestBody"]["content"]["application/json"]["schema"] = {
            "$ref": "#/components/schemas/TrackPage"
        }
        cases.append(("更改请求体契约", d, "PlayEventBatchRequest"))

        for label, mutated, expected_err in cases:
            with self.subTest(case=label):
                result = self.run_fixture(doc=mutated, baseline=self.fixture)
                self.assertNotEqual(result.returncode, 0, f"{label} 应被拒绝")
                self.assertIn(expected_err, result.stderr)

    def test_structural_invalid_specs_rejected(self):
        cases = []

        # 1. 引用未知鉴权方案
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/tracks"]["get"]["security"] = [{"unknownAuth": []}]
        cases.append(("未知鉴权方案", d, "unknownAuth"))

        # 2. HEAD 或 204 携带响应正文
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/cache"]["delete"]["responses"]["204"]["content"] = {
            "application/json": {"schema": {"$ref": "#/components/schemas/ServiceInfo"}}
        }
        cases.append(("204不得包含正文", d, "204"))

        # 3. 路径参数未声明
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/audio/{id}"]["head"]["parameters"] = []
        cases.append(("路径参数缺失", d, "id"))

        # 4. 不支持的 OpenAPI 组合关键字
        d = copy.deepcopy(self.fixture)
        d["components"]["schemas"]["ServiceInfo"]["oneOf"] = []
        cases.append(("不支持 oneOf", d, "ServiceInfo"))

        # 5. 非值类型可表示的直接循环引用
        d = copy.deepcopy(self.fixture)
        d["components"]["schemas"]["LoopNode"] = {
            "type": "object",
            "required": ["self"],
            "properties": {"self": {"$ref": "#/components/schemas/LoopNode"}},
        }
        cases.append(("直接必填循环引用", d, "循环引用"))

        # 6. 4xx/5xx 错误响应不满足 Problem 必填字段
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/tracks"]["get"]["responses"]["400"]["content"]["application/json"]["schema"] = {
            "$ref": "#/components/schemas/ArtistRef"
        }
        cases.append(("错误响应缺少Problem字段", d, "Problem"))

        # 7. 不支持的二进制以外媒体类型
        d = copy.deepcopy(self.fixture)
        d["paths"]["/v1/fixture/audio/{id}"]["get"]["responses"]["200"]["content"] = {
            "text/xml": {"schema": {"type": "string"}}
        }
        cases.append(("不支持的媒体类型", d, "text/xml"))

        for label, invalid, expected_err in cases:
            with self.subTest(case=label):
                result = self.run_fixture(doc=invalid, baseline=invalid)
                self.assertNotEqual(result.returncode, 0, f"{label} 应被结构校验拒绝")
                self.assertIn(expected_err, result.stderr)

    def test_complex_additive_changes_allowed(self):
        d = copy.deepcopy(self.fixture)
        d["components"]["schemas"]["TrackSummary"]["properties"]["lyrics"] = {
            "type": "array",
            "items": {"type": "string"},
        }
        d["paths"]["/v1/fixture/tracks"]["get"]["parameters"].append({
            "name": "genre",
            "in": "query",
            "required": False,
            "schema": {"type": "string"},
        })
        result = self.run_fixture(doc=d, baseline=self.fixture, write=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.run_fixture(doc=d, baseline=self.fixture, write=False).returncode, 0)

"""从公开命令验证基准失败不会生成可采信的成绩。"""
import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("benchmark.py")


class Benchmark(unittest.TestCase):
    def test_report_rejects_missing_rounds_and_short_load(self):
        with tempfile.TemporaryDirectory() as root:
            source = Path(root, "results.jsonl")
            source.write_text(json.dumps({"phase": "stream", "round": 1, "seconds": 1}) + "\n")
            result = subprocess.run([sys.executable, SCRIPT, "validate", str(source)], capture_output=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("需要三轮".encode(), result.stderr)

    @unittest.skipUnless(sys.platform == "linux", "持续采样读取 Linux /proc 和 cgroup")
    def test_short_run_is_reproducible_but_not_accepted_as_full_evidence(self):
        with tempfile.TemporaryDirectory() as root:
            sentinel = Path(root, "keep")
            sentinel.write_text("保留已有文件")
            outputs = []
            for _ in range(2):
                result = subprocess.run([sys.executable, SCRIPT, "run", "--seconds", "1",
                                         "--idle-seconds", "1", "--rounds", "1", "--rows", "1000"],
                                        capture_output=True, timeout=30, env=dict(os.environ, TMPDIR=root))
                self.assertEqual(result.returncode, 0, result.stderr.decode())
                records = [json.loads(line) for line in result.stdout.splitlines()]
                self.assertEqual([r["phase"] for r in records], ["idle", "regular", "stream"])
                self.assertTrue(all(r["errors"] == 0 for r in records))
                self.assertTrue(all(r["rows"] == 1000 for r in records))
                self.assertEqual(records[2]["clients"], 20)
                self.assertGreaterEqual(records[2]["minClientSeconds"], 1)
                outputs.append(records[0]["inputSha256"])
                report = Path(root, "report.jsonl")
                report.write_bytes(result.stdout)
                checked = subprocess.run([sys.executable, SCRIPT, "validate", report], capture_output=True)
                self.assertNotEqual(checked.returncode, 0)
            self.assertEqual(outputs[0], outputs[1])
            self.assertEqual(sentinel.read_text(), "保留已有文件")
            self.assertEqual(sorted(p.name for p in Path(root).iterdir()), ["keep", "report.jsonl"])

    def test_report_checks_correctness_samples_and_environment(self):
        sample = dict(rssBytes=10000000, containerBytes=20000000, cpuSeconds=0,
                      readBytes=0, writeBytes=0)
        rows = []
        for i in (1, 2, 3):
            for phase, seconds, clients in [("idle", 60, 0), ("regular", 300, 1), ("stream", 300, 20)]:
                rows.append(dict(round=i, phase=phase, seconds=seconds, clients=clients,
                                 rows=100000, errors=0, queryErrors=0, seed=20261218, arch="aarch64",
                                 inputSha256="a"*64, binarySha256="b"*64, audioSha256="c"*64,
                                 cpuLimit="200000 100000", memoryLimit="2147483648",
                                 rssBytes=dict(n=seconds, median=10000000, p95=10000000, peak=10000000),
                                 containerBytes=dict(n=seconds, median=20000000, p95=20000000, peak=20000000),
                                 resourceSamples=[sample]*seconds, readyMs=20,
                                 minClientSeconds=300 if clients else 0, minClientBytes=57600000 if clients else 0,
                                 firstByteMs=[1]*clients, seeks=clients, stalls=0,
                                 queryMs=[1]*300 if phase == "regular" else []))
        with tempfile.TemporaryDirectory() as root:
            report = Path(root, "report.jsonl")

            def check(data):
                report.write_text("".join(json.dumps(r)+"\n" for r in data))
                return subprocess.run([sys.executable, SCRIPT, "validate", report], capture_output=True)

            self.assertEqual(check(rows).returncode, 0)
            for change in [dict(errors=1), dict(seconds=299), dict(clients=19),
                           dict(firstByteMs=[]), dict(minClientBytes=0), dict(resourceSamples=[]),
                           dict(inputSha256=""), dict(memoryLimit="max"), dict(readyMs=float("nan")),
                           dict(rssBytes=dict(n=300, median=1, p95=1, peak=1))]:
                damaged = copy.deepcopy(rows)
                damaged[2].update(change)
                self.assertNotEqual(check(damaged).returncode, 0, change)

    def test_failed_binary_exits_without_accepted_evidence(self):
        result = subprocess.run([sys.executable, SCRIPT, "run", "--seconds", "1", "--idle-seconds", "1"],
                                env=dict(os.environ, P0_BINARY="/nonexistent-benchmark-binary"),
                                capture_output=True, timeout=10)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, b"")

    def test_four_metadata_sizes_have_distinct_reproducible_manifests(self):
        result = subprocess.run([sys.executable, SCRIPT, "inputs"], capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr.decode())
        rows = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertEqual([r["rows"] for r in rows], [1000, 10000, 100000, 300000])
        self.assertEqual(len({r["sha256"] for r in rows}), 4)
        self.assertTrue(all(r["physicalFiles"] == 0 and r["seed"] == 20261218 for r in rows))

    @unittest.skipUnless(sys.platform == "linux", "资源采样需要 Linux")
    def test_slow_resource_reads_do_not_accumulate_sampling_drift(self):
        # 在系统采样边界注入读取延迟，仍通过公开命令观察完整采样结果。
        code = """
import benchmark, time
read_resource = benchmark.resource
def slow_resource(pid):
    time.sleep(.6)
    return read_resource(pid)
benchmark.resource = slow_resource
raise SystemExit(benchmark.main())
"""
        result = subprocess.run([sys.executable, "-c", code, "run", "--seconds", "3",
                                 "--idle-seconds", "3", "--rounds", "1", "--rows", "1000"],
                                env=dict(os.environ, PYTHONPATH=str(SCRIPT.parent)),
                                capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr.decode())
        records = [json.loads(line) for line in result.stdout.splitlines()]
        for record in records:
            self.assertGreaterEqual(len(record["resourceSamples"]), 3, record["phase"])


if __name__ == "__main__":
    unittest.main()

"""在独立 TMPDIR 中注入构建失败、基准失败和终止信号。"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


class BenchmarkCleanup(unittest.TestCase):
    def test_exit_paths(self):
        with tempfile.TemporaryDirectory() as root:
            tools = Path(root)
            temp = tools / "scratch"
            temp.mkdir()
            saved = temp / "existing"
            saved.write_text("keep")
            gcc = tools / "gcc"
            gcc.write_text("#!/bin/sh\nexit 0\n")
            gcc.chmod(0o700)
            go = tools / "go"
            go.write_text("""#!/bin/sh
if [ "$1" = build ] && [ "$SCENARIO" = build ]; then exit 2; fi
""")
            python = tools / "python3"
            python.write_text("""#!/bin/sh
case "$*" in
    */bench_*.py)
        echo measured
        case "$SCENARIO" in
            fail) exit 1 ;;
            signal) kill -TERM "$PPID" ;;
        esac ;;
esac
""")
            go.chmod(0o700)
            python.chmod(0o700)
            for suite in ("drivers", "search"):
                for scenario, code in (("ok", 0), ("build", 2), ("fail", 1), ("signal", 143)):
                    with self.subTest(suite=suite, scenario=scenario):
                        result = subprocess.run(["sh", f"scripts/p0/linux-{suite}.sh"],
                                                env=dict(os.environ, TMPDIR=str(temp), SCENARIO=scenario,
                                                         PATH=f"{tools}:/usr/bin:/bin"),
                                                text=True, capture_output=True, timeout=10)
                        self.assertEqual(result.returncode, code, result.stderr)
                        if scenario != "build":
                            self.assertIn("measured", result.stdout)
                        self.assertEqual(list(temp.iterdir()), [saved])
                        self.assertEqual(saved.read_text(), "keep")

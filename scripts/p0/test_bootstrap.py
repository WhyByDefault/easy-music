import os
import subprocess
from pathlib import Path
import tempfile
import unittest

from service import BINARY, Service


class Bootstrap(unittest.TestCase):
    def fails(self, root, reason, *args):
        result = subprocess.run([BINARY, *args], capture_output=True, text=True, timeout=5)
        self.assertEqual(result.returncode, 1)
        self.assertIn(reason, result.stderr)
        self.assertNotIn(root, result.stderr)
        self.assertNotIn("private-value", result.stderr)

    def test_restart_and_readiness(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            data.mkdir()
            port = 0
            for _ in range(3):
                with Service(data, port) as server:
                    print(f"port={server.port} ready_ms={server.start_ms:.3f}")
                    if port:
                        self.assertEqual(port, server.port)
                    port = server.port
                    offline = data.rename(Path(root, "offline"))
                    response = server.call("GET", "health", status=503)
                    self.assertEqual(response["code"], "not_ready")
                    self.assertIs(response["ready"], False)
                    self.assertEqual(response["detail"], "数据目录不可写")
                    self.assertNotIn(root, str(response))
                    offline.rename(data)
                    self.assertEqual(server.call("GET", "health"), {"ready": True})

    def test_invalid_startup(self):
        with tempfile.TemporaryDirectory() as root:
            self.fails(root, "必须指定")
            self.fails(root, "-data 缺少值", "-data")
            self.fails(root, "未知参数", "-porrt", "private-value")
            self.fails(root, "十进制", "-data", root, "-port", "private-value")
            self.fails(root, "超出范围", "-data", root, "-port", "65536")
            self.fails(root, "不可写", "-data", Path(root, "missing"))
            with Service(root) as server:
                self.fails(root, "占用", "-data", root, "-port", str(server.port))

    @unittest.skipIf(os.geteuid() == 0, "root 可绕过目录权限")
    def test_read_only(self):
        with tempfile.TemporaryDirectory() as root:
            os.chmod(root, 0o500)
            try:
                self.fails(root, "不可写", "-data", root)
            finally:
                os.chmod(root, 0o700)

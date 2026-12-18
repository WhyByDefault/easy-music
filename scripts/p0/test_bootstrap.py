import os
import subprocess
from pathlib import Path
import tempfile
import unittest

from service import BINARY, Service
from test_audio import sample, stream


class Bootstrap(unittest.TestCase):
    def fails(self, root, reason, *args):
        result = subprocess.run([BINARY, *args], capture_output=True, text=True, timeout=5)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(result.stdout, "")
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

    def test_required_values(self):
        with tempfile.TemporaryDirectory() as root:
            for name in ("data", "port", "store", "relay-port", "legacy", "source",
                         "jobs", "cache-bytes", "ffmpeg", "ffprobe"):
                flag = "-" + name
                for args in [(flag,), (flag + "=",), (flag, "--port", "private-value")]:
                    with self.subTest(args=args):
                        self.fails(root, flag + " 缺少值", *args)

    def test_audio_limits_without_sample(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            data.mkdir()
            with Service(root) as other:
                for flag, value in [("-jobs", "-1"), ("-jobs", "4"), ("-cache-bytes", "-1")]:
                    with self.subTest(flag=flag, value=value):
                        self.fails(root, flag, "-data", data, "-store", "new",
                                   "-port", str(other.port), flag, value)
                        self.assertEqual(list(data.iterdir()), [])
            with Service(data, 0, "-jobs", "3", "-cache-bytes=0") as server:
                self.assertNotIn("transcode", server.call("GET", "info"))

    def test_audio_failure_preserves_empty_store(self):
        with tempfile.TemporaryDirectory() as root:
            source = Path(root, "music")
            source.mkdir()
            sample(source / "original.wav")
            missing = Path(root, "private-value")
            for reason, args in [
                ("原音样本", []),
                ("FFmpeg", ["-source", source, "-jobs", "1", "-ffmpeg", missing]),
                ("音频工具 ffprobe", ["-source", source, "-jobs", "1", "-ffmpeg", BINARY, "-ffprobe", missing]),
            ]:
                with self.subTest(reason=reason), tempfile.TemporaryDirectory(dir=root) as data:
                    self.fails(root, reason, "-data", data, "-store", "new", "-sample", *args)
                    self.assertEqual(list(Path(data).iterdir()), [])

    def test_invalid_fingerprint_tool_without_sample(self):
        with tempfile.TemporaryDirectory() as root, Service(root) as other:
            music = Path(root, "music")
            music.mkdir()
            for args in [("-legacy", music), ("-relay-port", "8090")]:
                with self.subTest(args=args), tempfile.TemporaryDirectory(dir=root) as data:
                    self.fails(root, "-ffmpeg", "-data", data, "-port", str(other.port),
                               "-store", "new", "-ffmpeg", Path(root, "private-value"), *args)
                    self.assertEqual(list(Path(data).iterdir()), [])

    def test_explicit_source_isolation(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            child = data / "child"
            child.mkdir(parents=True)
            alias = Path(root, "alias")
            alias.symlink_to(child)
            file = Path(root, "file")
            file.touch()
            for directory, source in [(data, data), (data, child), (child, data),
                                      (data, alias), (alias, data), (data, file),
                                      (data, Path(root, "private-value"))]:
                with self.subTest(directory=directory, source=source):
                    self.fails(root, "-source", "-data", directory, "-sample", "-source", source)
            source = Path(root, "data-music")
            source.mkdir()
            original = sample(source / "original.wav")
            with Service(child, 0, "-sample", "-source", source, "-store", "new") as server:
                with stream(server) as response:
                    self.assertEqual(response.read(), original)

    @unittest.skipIf(os.geteuid() == 0, "root 可绕过目录权限")
    def test_read_only(self):
        with tempfile.TemporaryDirectory() as root:
            os.chmod(root, 0o500)
            try:
                self.fails(root, "不可写", "-data", root)
            finally:
                os.chmod(root, 0o700)

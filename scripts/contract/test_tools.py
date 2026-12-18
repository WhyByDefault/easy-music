"""用独立工具目录核对入口选择、版本拒绝和离线归档校验。"""
from pathlib import Path
import subprocess
import tempfile
import unittest


class Tools(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.env = dict(HOME=str(self.root), PATH=f"{self.root}:/usr/bin:/bin:/sbin", JAVA_HOME=str(self.root))
        (self.root / "bin").mkdir()
        (self.root / "scripts").symlink_to(Path("scripts").resolve())
        self.tool("uname", "echo Linux")
        self.tool("node", "exit 0")
        self.tool("tsc", 'if [ "$1" = --version ]; then echo "Version 5.9.3"; else touch strict; fi')
        self.tool("bin/java", """echo 'openjdk version "21.0.5"' >&2""")
        self.tool("bin/javac", "echo 'javac 21.0.5'")
        self.tool("kotlinc", """if [ "$1" = -version ]; then echo 'info: kotlinc-jvm 2.0.20 (JRE 21)' >&2; exit; fi
for last do :; done
echo compiled > "$last"
touch kotlin""")

    def tool(self, name, body):
        path = self.root / name
        path.write_text("#!/bin/sh\n" + body + "\n")
        path.chmod(0o700)

    def sdk(self, name):
        sdk = self.root / name
        jar = sdk / "platforms/android-35/android.jar"
        jar.parent.mkdir(parents=True)
        jar.touch()
        return str(sdk)

    def check(self, error=None, **env):
        for name in ("strict", "kotlin"):
            (self.root / name).unlink(missing_ok=True)
        result = subprocess.run(["sh", "scripts/contract/check.sh"],
                                cwd=self.root, env=dict(self.env, **env), capture_output=True, text=True)
        if error:
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(error, result.stderr)
            self.assertFalse((self.root / "kotlin").exists())
        else:
            self.assertEqual(result.returncode, 0, result.stderr)
            for name in ("strict", "kotlin"):
                self.assertTrue((self.root / name).exists())

    def test_sdk(self):
        self.check("Platform 35", ANDROID_HOME=str(self.root))
        self.check(ANDROID_SDK_ROOT=self.sdk("fallback"))
        self.check(ANDROID_HOME=self.sdk("explicit"), ANDROID_SDK_ROOT=str(self.root / "missing"))
        self.sdk("Android/Sdk")
        self.check()
        self.check("Platform 35", ANDROID_HOME=str(self.root / "missing"))
        self.tool("uname", "echo Darwin")
        self.sdk("Library/Android/sdk")
        self.check()

    def test_versions(self):
        self.sdk("Android/Sdk")
        for version in ("1.9.25", "2.0.19", "2.1.0-RC", "3.0.0"):
            with self.subTest(version=version):
                self.tool("kotlinc", f"echo 'info: kotlinc-jvm {version} (JRE 21)' >&2")
                self.check("Kotlin 2")
        self.check("KOTLIN_LIB", KOTLIN_LIB=str(self.root / "missing"))
        self.tool("bin/javac", "echo 'javac 17'")
        self.check("JDK 21")
        self.tool("tsc", "echo 'Version 5.8.3'")
        self.check("TypeScript 5.9.3")

    def test_archive_rejections(self):
        archive = self.root / "typescript-5.9.3.tgz"
        archive.write_bytes(b"bad cache")
        for command, error in (("exit 1", "下载失败"), ('echo wrong > typescript-5.9.3.tgz.part', "摘要不符")):
            self.tool("curl", command)
            result = subprocess.run(["sh", "scripts/contract/ci-typescript.sh"],
                                    env=dict(self.env, RUNNER_TEMP=str(self.root)),
                                    capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(error, result.stderr)
            self.assertFalse((self.root / "typescript").exists())

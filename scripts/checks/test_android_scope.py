"""本地入口按变更范围选择检查，不联系远端。"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from android_scope import scopes


class AndroidScope(unittest.TestCase):
    def test_selection(self):
        self.assertEqual(scopes(["server/go.mod", "docs/tasks/p2/README.md"]), [])
        self.assertEqual(scopes(["android/app/build.gradle.kts"]), ["android"])
        self.assertEqual(scopes(["prototypes/m0-h/checks/QueueCheck.kt"]), ["prototype"])
        for paths in (["android/gradle/wrapper/gradle-wrapper.jar"],
                      ["scripts/local.sh"], ["scripts/checks/android.sh"],
                      ["android/app/a.kt", "prototypes/m0-h/app/a.kt"]):
            self.assertEqual(scopes(paths), ["android", "prototype"])

    def test_empty_cache(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            sdk = root / "platforms/android-35/android.jar"
            sdk.parent.mkdir(parents=True)
            sdk.touch()
            script = Path(__file__).resolve().with_name("android.sh")
            result = subprocess.run(["sh", str(script), "--prototype"], cwd=root,
                                    env=dict(os.environ, ANDROID_HOME=folder, GRADLE_USER_HOME=folder),
                                    capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("离线缓存", result.stderr)

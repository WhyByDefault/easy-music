"""核对 M0-H 的本地交付清单，不要求远端或全局工作流。"""
import hashlib
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = "prototypes/m0-h"
PLAN = json.loads((ROOT / BASE / "archive.json").read_text(encoding="utf-8"))


class PrototypeArchive(unittest.TestCase):
    def test_identity_and_build(self):
        files = PLAN["files"]
        self.assertEqual(PLAN["version"], "M0-H")
        self.assertEqual(PLAN["revision"], "1d8c851a28c8fdcbbeecbff0bc4629b42e1e95b9")
        self.assertEqual(len(files), len(set(files)))
        for name in files:
            self.assertTrue((ROOT / name).is_file(), name)
            self.assertFalse(name.startswith("android/app/"), name)
        for name in ("android/gradlew", "android/gradle/wrapper/gradle-wrapper.properties",
                     "android/DESIGN.md", "docs/specs/p2.md", "THIRD_PARTY.md",
                     BASE + "/ICON-LICENSE", BASE + "/icons.sha256",
                     BASE + "/checks/QueueCheck.kt", BASE + "/app/build.gradle.kts"):
            self.assertIn(name, files)
        jar = "android/gradle/wrapper/gradle-wrapper.jar"
        self.assertIn(jar, files)
        self.assertEqual(hashlib.sha256((ROOT / jar).read_bytes()).hexdigest(), PLAN["tools"][jar])
        build = (ROOT / BASE / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('applicationId = "app.easymusic.android.prototype.h"', build)
        self.assertNotIn('applicationId = "app.easymusic.android.prototype.h"',
                         (ROOT / "android/app/build.gradle.kts").read_text(encoding="utf-8"))

    def test_evidence(self):
        for doc, folder in ((BASE + "/README.md", "evidence"), ("android/DESIGN.md", "design-ref")):
            path = ROOT / doc
            links = re.findall(r"\]\((" + folder + r"/[^)]+)\)", path.read_text(encoding="utf-8"))
            self.assertTrue(any(n.endswith(".png") for n in links))
            if folder == "evidence":
                self.assertTrue(any(n.endswith(".mp4") for n in links))
            for link in links:
                self.assertIn(str(Path(doc).parent / link), PLAN["files"])

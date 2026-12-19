"""只读本地 Git，选择受影响的 Android 工程。"""
import os
import subprocess


def scopes(paths):
    result = set()
    for path in paths:
        if path in {"scripts/local.sh", "scripts/checks/android.sh",
                    "scripts/checks/android_scope.py", "scripts/checks/test_android_scope.py"} or path.startswith("android/gradle"):
            result.update(("android", "prototype"))
        elif path.startswith("android/"):
            result.add("android")
        elif path.startswith("prototypes/m0-h/"):
            result.add("prototype")
    return sorted(result)


def changed():
    def git(*args):
        return subprocess.check_output(["git", *args])

    base = "HEAD"
    if subprocess.run(["git", "rev-parse", "--verify", "--quiet", "origin/main"],
                      stdout=subprocess.DEVNULL).returncode == 0:
        base = git("merge-base", "HEAD", "origin/main").decode().strip()
    paths = git("diff", "--no-renames", "--name-only", "-z", base, "--")
    paths += git("ls-files", "--others", "--exclude-standard", "-z")
    return [os.fsdecode(p) for p in paths.split(b"\0") if p]


if __name__ == "__main__":
    print(" ".join(scopes(changed())))

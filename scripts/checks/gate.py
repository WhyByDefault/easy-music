"""关票前只读检查当前提交的主干 CI。"""
import json
import subprocess
import time

REPO = "yongchangsong/easy-music"


def run(*args):
    return subprocess.check_output(args, text=True, timeout=45).strip()


def wait(sha):
    for _ in range(90):
        runs = json.loads(run("gh", "run", "list", "--repo", REPO, "--workflow", "check.yml",
                              "--event", "push", "--branch", "main", "--commit", sha,
                              "--json", "headSha,status,conclusion,url", "--limit", "1"))
        if runs and runs[0]["headSha"] == sha and runs[0]["status"] == "completed":
            print(runs[0]["url"])
            if runs[0]["conclusion"] != "success":
                raise SystemExit("检查未通过，保留开放状态")
            return
        time.sleep(10)
    raise SystemExit("等待超时，保留开放状态")


if __name__ == "__main__":
    revision = run("git", "rev-parse", "HEAD")
    wait(revision)
    if (run("git", "rev-parse", "HEAD") != revision or
            run("git", "ls-remote", "https://github.com/" + REPO + ".git",
                "refs/heads/main").split()[0] != revision or run("git", "status", "--porcelain")):
        raise SystemExit("主干或工作区已变化，重新核对")
    print("检查通过", revision)

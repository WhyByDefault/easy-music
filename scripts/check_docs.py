"""校验仓库文档、立项索引与阶段任务的可追溯性。"""

from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
ERRORS = []


def check(condition, message):
    if not condition:
        ERRORS.append(message)


def read_documents():
    names = subprocess.check_output(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=ROOT,
    ).decode().split("\0")
    return {
        name: (ROOT / name).read_text(encoding="utf-8")
        for name in names
        if name.endswith(".md") and (ROOT / name).is_file()
    }


def check_links(docs):
    for name, content in docs.items():
        fenced = False
        for lineno, line in enumerate(content.splitlines(), 1):
            if line.strip().startswith(("```", "~~~")):
                fenced = not fenced
                continue
            if fenced:
                continue
            for link in re.findall(r"\]\(([^()\s]+)\)", line):
                target = link.split("#", 1)[0]
                if not target or re.match(r"(https?://|mailto:)", target):
                    continue
                dest = (ROOT / name).parent / target
                ok = dest.resolve().is_relative_to(ROOT) and dest.exists()
                if ok and target.endswith(".md"):
                    ok = dest.resolve().relative_to(ROOT).as_posix() in docs
                check(ok, f"{name}:{lineno} 无效或被忽略的链接 {link}")
        check(not fenced, f"{name} 代码围栏未闭合")


def check_index(docs, path, prefix, count):
    ids = re.findall(rf"^\| {prefix}(\d+) \|", docs.get(path, ""), re.M)
    expected = list(range(1, count + 1))
    check(list(map(int, ids[:count])) == expected and len(set(ids)) == len(ids),
          f"{path} 缺少或重复了 {prefix} 编号，请核对初始 {count} 项及新增记录")


def check_tickets(docs):
    spec = docs.get("docs/specs/p0.md", "")
    index = docs.get("docs/tasks/p0/README.md", "")
    rows = re.findall(
        r"^\| \[P0-(\d+)\]\(([^)]+)\) \| (.+?) \| (.+?) \| V(\d+) \|$", index, re.M
    )
    numbers = [f"{i:02}" for i in range(1, 13)]
    check([row[0] for row in rows] == numbers, "P0 索引应按顺序列出 12 项")
    expected_files = set()
    for number, link, title, blockers, scenario in rows:
        path = (ROOT / "docs/tasks/p0" / link).resolve()
        if path.parent != ROOT / ".scratch/p0/issues":
            ERRORS.append(f"P0-{number} 的任务路径错误")
            continue
        name = path.relative_to(ROOT).as_posix()
        expected_files.add(name)
        card = docs.get(name, "")
        check(card.startswith(f"# {number}: {title}\n"), f"{name} 标题与索引不符")
        check("**What to build:** " in card and "**Status:** " in card
              and re.search(r"^- \[[ xX]\] .+", card, re.M), f"{name} 缺少交付、状态或验收项")
        deps = [] if blockers == "无" else blockers.split("、")
        check(len(set(deps)) == len(deps) and all(x in numbers and x < number for x in deps),
              f"{name} 前置任务重复、不存在或形成逆序依赖")
        expected = blockers if deps else "None (can start immediately)"
        check(f"**Blocked by:** {expected}" in card.splitlines(), f"{name} 与索引依赖不一致")
        check(scenario == number and len(re.findall(
            rf"^\| V{number} \| .+ \| P0-{number} \|$", spec, re.M)) == 1,
            f"P0-{number} 需对应唯一的规格验收场景")
    actual = {name for name in docs if name.startswith(".scratch/p0/issues/")}
    check(expected_files == actual, "P0 目录存在未登记或缺失的任务卡")


def check_p2_tickets(docs):
    index = docs.get("docs/tasks/p2/README.md", "")
    spec = docs.get("docs/specs/p2.md", "")
    rows = re.findall(
        r"^\| \[P2-(\d+)\]\(([^)]+)\) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \|$",
        index, re.M,
    )
    numbers = [row[0] for row in rows]
    declared_rows = re.findall(r"^\| \[?P2-\d+", index, re.M)
    check(bool(rows) and len(rows) == len(declared_rows)
          and numbers == [f"{i:02}" for i in range(1, len(rows) + 1)],
          "P2 索引任务编号缺失、重复、格式错误或无序")
    scenarios = re.findall(r"^\| (A\d+) \|", spec, re.M)
    check(bool(scenarios) and len(scenarios) == len(set(scenarios)),
          "P2 规格验收编号缺失或重复")
    covered = set()
    expected_files = set()
    for number, link, title, blockers, _, acceptance, _ in rows:
        path = (ROOT / "docs/tasks/p2" / link).resolve()
        if path.parent != ROOT / ".scratch/p2/issues":
            ERRORS.append(f"P2-{number} 的任务路径错误")
            continue
        name = path.relative_to(ROOT).as_posix()
        check(name not in expected_files, f"{name} 被多个任务引用")
        expected_files.add(name)
        card = docs.get(name, "")
        check(card.startswith(f"# {number}: {title}\n")
              and f"**任务编号** P2-{number}" in card.splitlines(),
              f"{name} 标题或任务编号与索引不符")
        deps = [] if blockers == "无" else blockers.split("、")
        check(len(set(deps)) == len(deps)
              and all(dep in numbers and dep < number for dep in deps),
              f"{name} 前置任务重复、不存在或形成逆序依赖（含环）")
        expected = "、".join(f"P2-{dep}" for dep in deps) if deps else "无"
        check(f"**前置任务** {expected}" in card.splitlines(),
              f"{name} 与索引依赖不一致")
        refs = set(re.findall(r"\bA\d+\b", acceptance))
        check(bool(refs) and refs <= set(scenarios),
              f"{name} 索引引用不存在的规格验收编号或缺少编号")
        covered.update(refs)
        card_refs = re.findall(r"^\*\*规格与验收\*\* (.+)$", card, re.M)
        check(len(card_refs) == 1 and set(re.findall(r"\bA\d+\b", card_refs[0])) == refs,
              f"{name} 与索引验收编号不一致")
        check(bool(re.search(r"^- \[[ xX]\] .+", card, re.M)),
              f"{name} 缺少验收条件")
    actual = {name for name in docs if name.startswith(".scratch/p2/issues/")}
    check(expected_files == actual, "P2 目录存在未登记或缺失的任务卡")
    check(covered == set(scenarios), "P2 规格验收编号未全部分配到任务")



def main():
    docs = read_documents()
    check_links(docs)
    check_index(docs, "docs/product/decisions.md", "Q", 77)
    check_index(docs, "docs/product/feature-matrix.md", "M", 50)
    check_tickets(docs)
    check_p2_tickets(docs)
    if ERRORS:
        print("\n".join(ERRORS), file=sys.stderr)
        return 1
    print(f"项目检查通过，共 {len(docs)} 份 Markdown 文档，立项与迁移索引、P0、P2 任务和前置依赖一致。")
    return 0


if __name__ == "__main__":
    sys.exit(main())

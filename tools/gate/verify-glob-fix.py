#!/usr/bin/env python3
"""PROJECT-001L / B2：rel_files() 修复前后逐 pattern 等价性验证。

对被 rules 实际使用的每一个 `files:` / `glob:` pattern，
分别用「修复前」「修复后」的逻辑展开，逐个比对结果集合。
宿主（Python ≥3.13）上必须**零差异**；旧 Python 上修复后必须与宿主一致。

用法:
    python3 tools/gate/verify-glob-fix.py --mode before --out /tmp/before.json
    python3 tools/gate/verify-glob-fix.py --mode after  --out /tmp/after.json
    python3 tools/gate/verify-glob-fix.py --compare before.json after.json
"""
from __future__ import annotations

import argparse
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]


def rel_files_before(pattern: str) -> list[pathlib.Path]:
    """修复前的实现（PROJECT-000..001K 一直在用）。"""
    if pattern.startswith("!"):
        return []
    if any(ch in pattern for ch in "*?["):
        return [p for p in ROOT.glob(pattern) if p.is_file()]
    p = ROOT / pattern
    return [p] if p.is_file() else []


def rel_files_after(pattern: str) -> list[pathlib.Path]:
    """修复后的实现。"""
    if pattern.startswith("!"):
        return []
    if any(ch in pattern for ch in "*?["):
        files = {p for p in ROOT.glob(pattern) if p.is_file()}
        # Python 3.13 起末位 `**` 才包含文件；之前只返回目录。
        # 追加一次 `/**/*` 查询，使两个版本得到**完全相同**的集合。
        if pattern.endswith("/**"):
            files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
        return sorted(files)
    p = ROOT / pattern
    return [p] if p.is_file() else []


def all_patterns() -> list[str]:
    import re

    pats: set[str] = set()
    rules = pathlib.Path(__file__).resolve().parent / "rules"
    for f in sorted(rules.glob("GATE-*.yaml")):
        txt = f.read_text(encoding="utf-8")
        for m in re.finditer(r"^\s*files:\s*\[([^\]]*)\]", txt, re.M):
            for p in m.group(1).split(","):
                p = p.strip().strip("'\"")
                if p:
                    pats.add(p)
        for m in re.finditer(r"^\s*(?:files|glob):\s*$\n((?:\s*-\s*.*\n)+)", txt, re.M):
            for line in m.group(1).splitlines():
                p = line.strip().lstrip("-").strip().strip("'\"")
                if p:
                    pats.add(p)
    return sorted(pats)


def capture(fn) -> dict[str, list[str]]:
    out: dict[str, list[str]] = {}
    for pat in all_patterns():
        rels = [str(p.relative_to(ROOT)) for p in fn(pat)]
        out[pat] = sorted(rels)
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["before", "after"])
    ap.add_argument("--out")
    ap.add_argument("--compare", nargs=2)
    ap.add_argument(
        "--pattern",
        help="对单个 pattern 分别用 before/after 逻辑展开并比对（负向验证用）",
    )
    ap.add_argument(
        "--assert-no-empty",
        action="store_true",
        help="负向守卫：任何以 /** 结尾的 pattern 若命中 0 个文件即判失败。"
        "这正是 Python<3.13 上的静默失效形态",
    )
    a = ap.parse_args()

    if a.pattern:
        b = sorted(str(p.relative_to(ROOT)) for p in rel_files_before(a.pattern))
        af = sorted(str(p.relative_to(ROOT)) for p in rel_files_after(a.pattern))
        print(f"pattern: {a.pattern}")
        print(f"  修复前（本 Python: {sys.version.split()[0]}）: {len(b)} 个文件")
        print(f"  修复后                             : {len(af)} 个文件")
        if len(b) != len(af):
            added = sorted(set(af) - set(b))
            print(f"  修复后多出 {len(added)} 个：")
            for f in added[:10]:
                print(f"    + {f}")
            if len(added) > 10:
                print(f"    … 其余 {len(added) - 10} 个")
        return 0

    if a.assert_no_empty:
        pats = all_patterns()
        globby = [p for p in pats if p.endswith("/**")]
        empty = [p for p in globby if not rel_files_after(p)]
        print(f"以 /** 结尾的 pattern: {len(globby)} 个，其中命中 0 个的: {len(empty)}")
        if empty:
            print("!! 负向守卫命中 —— 谓词 glob 在本 Python 上静默失效：")
            for p in empty:
                print(f"   {p}")
            return 1
        print("通过：所有 /** pattern 都命中非空文件集")
        return 0

    if a.compare:
        before = json.loads(pathlib.Path(a.compare[0]).read_text(encoding="utf-8"))
        after = json.loads(pathlib.Path(a.compare[1]).read_text(encoding="utf-8"))
        keys = sorted(set(before) | set(after))
        diffs = []
        for k in keys:
            b, af = before.get(k), after.get(k)
            if b != af:
                diffs.append((k, len(b or []), len(af or [])))
        total_before = sum(len(v) for v in before.values())
        total_after = sum(len(v) for v in after.values())
        print(f"pattern 数: {len(keys)}")
        print(f"修复前命中文件总数: {total_before}")
        print(f"修复后命中文件总数: {total_after}")
        if diffs:
            print(f"\n!! 存在 {len(diffs)} 个 pattern 的差异：")
            for k, b, af in diffs:
                print(f"   {k}: {b} -> {af}")
            return 1
        print("\n零差异 ✅（修复在本 Python 版本上是严格 no-op）")
        return 0

    data = capture(rel_files_before if a.mode == "before" else rel_files_after)
    total = sum(len(v) for v in data.values())
    empty = [k for k, v in data.items() if not v]
    print(f"Python {sys.version.split()[0]}  mode={a.mode}")
    print(f"pattern 数: {len(data)}   命中文件总数: {total}   空匹配 pattern: {len(empty)}")
    if empty:
        for k in empty:
            print(f"   [空] {k}")
    if a.out:
        pathlib.Path(a.out).write_text(
            json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8"
        )
        print(f"已写入 {a.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

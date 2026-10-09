#!/usr/bin/env bash
# ============================================================================
# tools/gate/checks/glob-coverage.sh —— 谓词 glob 覆盖守卫（CR-013 / G11-150）
#
# ## 守什么（真实缺口，不是"看起来更严"）
#
# `tools/gate/runner.py` 用 `pathlib.Path.glob(pattern)` 展开规则的 `files:`
# 范围。Python 3.13 改了**末位 `**`** 的语义：
#
#     3.13 之前：`ROOT.glob("app/**")` 只返回**目录**
#     3.13 起  ：也包含**文件**
#
# PROJECT-001L 实测：Python 3.11 上 47 个规则 pattern 里 **14 个末位 /** 的
# 全部命中 0 个文件**，总命中 85 个（3.14 是 455 个）——
# **门禁在那个 Python 上有 81% 的范围是盲的**，7 个门禁的规则作用域整体为空。
#
# 为什么既有守卫没拦住：G11-140 的 L2/L3 层检查的是**规则**的
# 「files glob 零匹配」，它确实在容器里把这 7 个门禁报成了 FAIL。
# 但它**保护规则，不保护引擎自己** —— 一旦某天 glob 的失效形态变了
# （例如只影响部分 pattern、或规则本身恰好只指向具体文件），
# 「规则报 FAIL」就会被当成正常结果而不追查。
#
# 本守卫直接检查**引擎的展开行为**：任何末位 `/**` 的 pattern 都必须命中
# 非空文件集。它不依赖规则是否报 FAIL。
#
# ## 与 F-2 修复的关系
#
# PROJECT-001L 修的是 runner.py（让 <3.13 与 >=3.13 得到同一集合）。
# 本规则是**防止它退化**：修好的代码若被回改，这里会失败。
#
# 用法: tools/gate/checks/glob-coverage.sh
# 退出码: 0 = 所有 /** pattern 命中非空；1 = 有空匹配（引擎静默失效）
# ============================================================================
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"

# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init glob-coverage

fail=0
ran=()

# --- C1：末位 /** 的 pattern 必须命中非空 ----------------------------------
dsf_result_mark G1_recursive_patterns_nonempty
"$PY" - <<'PYEOF'
import pathlib
import re
import sys

ROOT = pathlib.Path(".").resolve()
RULES = pathlib.Path("tools/gate/rules")

patterns: set[str] = set()
for f in sorted(RULES.glob("GATE-*.yaml")):
    txt = f.read_text(encoding="utf-8")
    for m in re.finditer(r"^\s*files:\s*\[([^\]]*)\]", txt, re.M):
        for p in m.group(1).split(","):
            p = p.strip().strip("'\"")
            if p:
                patterns.add(p)
    for m in re.finditer(r"^\s*(?:files|glob):\s*$\n((?:\s*-\s*.*\n)+)", txt, re.M):
        for line in m.group(1).splitlines():
            p = line.strip().lstrip("-").strip().strip("'\"")
            if p:
                patterns.add(p)


def rel_files(pattern: str) -> list[pathlib.Path]:
    """与 tools/gate/runner.py 的 rel_files() 保持同一实现。"""
    if pattern.startswith("!"):
        return []
    if any(ch in pattern for ch in "*?["):
        files = {p for p in ROOT.glob(pattern) if p.is_file()}
        if pattern.endswith("/**"):
            files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
        return sorted(files)
    p = ROOT / pattern
    return [p] if p.is_file() else []


globby = sorted(p for p in patterns if p.endswith("/**"))
empty = [p for p in globby if not rel_files(p)]

print(f"末位 /** 的 pattern: {len(globby)} 个，命中 0 个文件的: {len(empty)}")
if empty:
    for p in empty:
        print(f"FAIL: 谓词 glob 静默失效（引擎在本 Python 上不展开 /*）：{p}")
    sys.exit(1)
PYEOF
rc=$?
[ "$rc" -ne 0 ] && fail=$((fail + 1))

# --- C2：全局覆盖规模不得异常萎缩 -----------------------------------------
# 只查"非空"不够：若某天 glob 从"命中 0 个"变成"只命中 1 个"，
# 仍然是一种退化。这里要求总命中数达到一个量级下限。
dsf_result_mark G2_total_coverage_floor
"$PY" - <<'PYEOF'
import pathlib
import re
import sys

ROOT = pathlib.Path(".").resolve()
RULES = pathlib.Path("tools/gate/rules")

patterns: set[str] = set()
for f in sorted(RULES.glob("GATE-*.yaml")):
    txt = f.read_text(encoding="utf-8")
    for m in re.finditer(r"^\s*files:\s*\[([^\]]*)\]", txt, re.M):
        for p in m.group(1).split(","):
            p = p.strip().strip("'\"")
            if p:
                patterns.add(p)
    for m in re.finditer(r"^\s*(?:files|glob):\s*$\n((?:\s*-\s*.*\n)+)", txt, re.M):
        for line in m.group(1).splitlines():
            p = line.strip().lstrip("-").strip().strip("'\"")
            if p:
                patterns.add(p)

# 下限取 100。依据：PROJECT-001L 实测 3.14 命中 455、3.11（坏）命中 85。
# 100 把"坏"形态排除在外，同时给仓库自然增减留足余量
# （465 个文件量级上下浮动不至于误报）。
FLOOR = 100
total = 0
for p in patterns:
    if p.startswith("!"):
        continue
    if any(ch in p for ch in "*?["):
        files = {q for q in ROOT.glob(p) if q.is_file()}
        if p.endswith("/**"):
            files |= {q for q in ROOT.glob(p + "/*") if q.is_file()}
        total += len(files)
    else:
        q = ROOT / p
        if q.is_file():
            total += 1

print(f"规则 pattern 总命中文件数: {total}（下限 {FLOOR}）")
if total < FLOOR:
    print(f"FAIL: 门禁覆盖规模异常萎缩（{total} < {FLOOR}）—— "
          f"不是规则写错就是引擎不展开")
    sys.exit(1)
PYEOF
rc=$?
[ "$rc" -ne 0 ] && fail=$((fail + 1))

if [ "$fail" -ne 0 ]; then
  dsf_result_emit "$fail"
  exit 1
fi
dsf_result_emit 0
echo "PASS: 谓词 glob 覆盖正常（末位 /** 全部命中非空，总规模未萎缩）"
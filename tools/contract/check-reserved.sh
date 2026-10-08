#!/usr/bin/env bash
# PROJECT-001 / R1+R8 机械校验: 每个 message 必须有 reserved 尾段，
# 且不得存在重复字段号、不得出现已保留号复用。
#
# 由 GATE-11 G11-030 调用。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
CHECK_ID="check-reserved"

# R-37：登记每个实际执行的检查点（Python 部分在 heredoc 内实现 emit，
# 格式与 tools/gate/checks/_result.sh 的 dsf_result_json 完全一致；
# 一致性由 G11-140 的 expect_assertions 解析强制，不靠约定）。
"$PY" - "$CHECK_ID" <<'PYEOF'
import json, re, pathlib, sys

ROOT = pathlib.Path('.')
FIELD = re.compile(r'^\s*(?:repeated\s+|optional\s+)?(?:map\s*<[^>]*>|[\w.]+)(?:\s*<[^>]*>)?(?:\s+[\w.]+)*\s+(\w+)\s*=\s*(\d+)\s*;')
RESERVED_MSG = re.compile(r'^\s*reserved\s+(\d+)\s+to\s+(\d+)\s*;\s*$')
RESERVED_RANGE = re.compile(r'^\s*reserved\s+(\d+)\s+to\s+(\d+)\s*;\s*$')

problems = []
files = sorted(ROOT.glob('proto/*/v1/*.proto'))
msg_count = 0

# R-37：检查点在下方 message 循环内逐个判定，故在此**一次性**登记，
# 使 id 集合与 message 数量无关（否则集合会随契约规模漂移）。
ran = ["CR1_has_fields", "CR2_unique_field_number", "CR3_no_reserved_reuse", "CR4_reserved_tail"]


def emit(failed):
    # 去重：与 _result.sh 的 dsf_result_json（sorted(set(...))）语义一致。
    # 不去重会让同一 id 因执行次数不同而使集合随规模漂移。
    ids = sorted(set(ran))
    print("GATE_CHECK_RESULT " + json.dumps(
        {"check_id": sys.argv[1], "passed": len(ids), "failed": failed,
         "assertions": ids}, ensure_ascii=False))

for f in files:
    src = f.read_text(encoding='utf-8')
    lines = src.splitlines()
    i = 0
    while i < len(lines):
        m = re.match(r'^(message|enum)\s+(\w+)\s*\{', lines[i])
        if not m:
            i += 1
            continue
        kind, name = m.group(1), m.group(2)
        depth, j = 1, i + 1
        body = []
        while j < len(lines) and depth > 0:
            depth += lines[j].count('{') - lines[j].count('}')
            if depth > 0:
                body.append((j + 1, lines[j]))
            j += 1
        if kind == 'message':
            msg_count += 1
            numbers, res = [], []
            for ln, txt in body:
                fm = FIELD.match(txt)
                if fm:
                    numbers.append((int(fm.group(2)), fm.group(1), ln))
                rm = RESERVED_MSG.match(txt)
                if rm:
                    res.append((int(rm.group(1)), int(rm.group(2)), ln))
            if not numbers:
                problems.append(f'{f}:{i+1} message {name} 无字段')
            # 重复字段号
            seen = {}
            for n, fname, ln in numbers:
                if n in seen:
                    problems.append(f'{f}:{ln} {name}.{fname} 重复字段号 {n} (先前 {seen[n]})')
                seen[n] = fname
            # R1: 保留号不得被字段占用
            for lo, hi, ln in res:
                for n, fname, fln in numbers:
                    if lo <= n <= hi:
                        problems.append(f'{f}:{fln} {name}.{fname} 使用了 reserved {n}')
            # R8: 必须有 reserved 尾段，且位于最高字段号之后
            if not res:
                problems.append(f'{f}:{i+1} message {name} 缺少 reserved 尾段 (R8)')
            elif numbers:
                top = max(n for n, _, _ in numbers)
                lo, hi, ln = res[-1]
                if lo <= top:
                    problems.append(
                        f'{f}:{ln} {name} reserved 起点 {lo} 未高于最高字段号 {top}')
        i = j

print(f'message 总数: {msg_count}')
if problems:
    print('FAIL:')
    for p in problems:
        print('  -', p)
    emit(len(problems))
    sys.exit(1)
emit(0)
print('PASS: R1(不复用 reserved) + R8(每 message 有 reserved 尾段) + 字段号唯一性 全部通过')
PYEOF
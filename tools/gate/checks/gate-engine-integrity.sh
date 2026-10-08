#!/usr/bin/env bash
# PROJECT-001H E / 门禁执行引擎自身的完整性守卫
#
# 规则来源（唯一权威）: GATE-11 (G11-140)
# 依据: R-21（门禁自身失效），PROJECT-001H 第 6 类「静默通过」
#
# ## 本脚本检查的是「门禁会不会假通过」，不是业务规则
#
# PROJECT-001H 在 GATE-07 发现 17 条规则指向 `proto/dialog.proto`
# 这类**不存在的路径**，于是自 PROJECT-001 起一直静默 PASS。
# 根因不是有人写坏了规则，而是**执行器对「作用范围为空」不判失败**。
#
# 因此守卫分两层：
#
#   层 1（本脚本）—— 对**全部 12 个规则文件**做静态扫描：
#     W1 零条目门禁（pass=0 fail=0 却退出 0）
#     W2 重复规则 id（后者静默覆盖前者）
#     W3 files glob 零匹配（absence 类规则在空集合上永远 PASS）
#     W4 message/enum 作用域不存在（规则作用范围为空却判 PASS）
#     W5 未实现的 check 类型
#
#   层 2（构造临时规则文件实跑）—— 证明执行器**真的会**判失败，
#     而不是只做静态扫描（静态扫描可能与实际行为不一致）。
#
# ## 为什么层 2 不能省
#
# 「代码里写了 if ... raise」不等于「真的会 raise」。
# 层 2 直接构造反例喂给执行器，断言退出码非 0。
# 这是 R-10 的同一条教训：没有第二实现的「已做」只是「声称已做」。
#
# 用法: tools/gate/checks/gate-engine-integrity.sh
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
RUNNER="tools/gate/runner.py"
RULES_DIR="tools/gate/rules"

fail=0
note() { printf '  %s\n' "$*"; }
bad()  { printf 'FAIL: %s\n' "$*"; fail=$((fail+1)); }

echo "== 层 1：静态扫描全部规则文件 =="

"$PY" - <<'PY'
import pathlib
import sys

sys.path.insert(0, "tools/gate")
import runner  # noqa: E402

RULES = pathlib.Path("tools/gate/rules")
problems = []

for f in sorted(RULES.glob("GATE-*.yaml")):
    meta, rules = runner.load_rules(f)   # 零条目 / 重复 id 守卫在此触发
    if not rules:
        problems.append(f"{f.name}: 规则条目为空")
        continue
    seen = {}
    for r in rules:
        rid = r.get("id", "<no-id>")
        seen[rid] = seen.get(rid, 0) + 1
        if seen[rid] > 1:
            problems.append(f"{f.name}: 重复规则 id {rid}")
        if r.get("check") not in runner.CHECKS:
            problems.append(f"{f.name}: {rid} 使用未实现的 check 类型 {r.get('check')!r}")
        files = r.get("files")
        if files is None or r.get("check") in runner.CHECKS_WITHOUT_FILES:
            continue
        if not runner.expand(files):
            problems.append(
                f"{f.name}: {rid} files glob 未匹配任何文件 {files}（作用范围为空）")
            continue
        # 作用域存在性：message / enum 名写错是契约演进时最常见的情形
        scope_kind = None
        name = None
        if r.get("check") in ("field_absent", "proto_field_present"):
            scope_kind, name = "message", r.get("message")
        elif r.get("check") == "proto_enum_present":
            scope_kind, name = "enum", r.get("enum")
        if scope_kind and name:
            if not any(name in runner.read(p) for p in runner.expand(files)):
                problems.append(
                    f"{f.name}: {rid} 作用域 {scope_kind} {name} 在目标文件中不存在")

total = 0
for f in sorted(RULES.glob("GATE-*.yaml")):
    total += len(runner.load_rules(f)[1])

if problems:
    for p in problems:
        print(f"FAIL: {p}")
    sys.exit(1)
print(f"  ok: {len(list(RULES.glob('GATE-*.yaml')))} 个规则文件 / {total} 条规则，"
      "零条目 0 / 重复 id 0 / 零匹配 glob 0 / 空作用域 0 / 未实现 check 0")
PY
if [[ $? -ne 0 ]]; then fail=$((fail+1)); fi

echo "== 层 2：构造反例实跑，断言执行器判失败 =="

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
PROBE="$TMP/probe.txt"
printf 'placeholder\n' > "$PROBE"

# expect_fail <标签> <规则文件内容>
expect_fail() {
  local label="$1" content="$2"
  local rf="$TMP/$(echo "$label" | tr -c 'A-Za-z0-9' '_').yaml"
  printf '%s' "$content" > "$rf"
  if "$PY" "$RUNNER" --gate "$rf" >/dev/null 2>&1; then
    bad "$label: 执行器对反例判了通过（应为失败）"
  else
    note "ok: $label -> 已被判失败"
  fi
}

expect_fail "W1 零条目门禁" "gate: PROBE-W1
title: 零条目
rules:
"
expect_fail "W1b 只有 rules: 键无条目" "gate: PROBE-W1B
title: 空 rules
rules: []
"

expect_fail "W2 重复规则 id" "gate: PROBE-W2
title: 重复 id
rules:
  - id: X-001
    check: regex_present
    files: [$PROBE]
    pattern: placeholder
    severity: block
  - id: X-001
    check: regex_present
    files: [$PROBE]
    pattern: placeholder
    severity: block
"

expect_fail "W3 files glob 零匹配" "gate: PROBE-W3
title: 零匹配
rules:
  - id: X-001
    check: regex_absent
    files: [$TMP/definitely-missing/**]
    pattern: zzzz
    severity: block
"

expect_fail "W4 message 作用域不存在" "gate: PROBE-W4
title: 空作用域
rules:
  - id: X-001
    check: proto_field_present
    files: [$PROBE]
    message: NoSuchMessage
    field: nope
    severity: block
"

expect_fail "W4b enum 作用域不存在" "gate: PROBE-W4B
title: 空枚举作用域
rules:
  - id: X-001
    check: proto_enum_present
    files: [$PROBE]
    enum: NoSuchEnum
    value: NOPE
    severity: block
"

expect_fail "W4c field_absent 空作用域" "gate: PROBE-W4C
title: field_absent 空作用域
rules:
  - id: X-001
    check: field_absent
    files: [$PROBE]
    message: NoSuchMessage
    field: nope
    severity: block
"

expect_fail "W5 未实现的 check 类型" "gate: PROBE-W5
title: 未实现 check
rules:
  - id: X-001
    check: definitely_not_a_check
    files: [$PROBE]
    severity: block
"

# 对照组：合法规则必须 PASS，否则说明守卫过宽（把真规则也判失败）
rf_ok="$TMP/ok.yaml"
cat > "$rf_ok" <<EOF
gate: PROBE-OK
title: 合法规则
rules:
  - id: X-001
    check: regex_present
    files: [$PROBE]
    pattern: placeholder
    severity: block
EOF
if "$PY" "$RUNNER" --gate "$rf_ok" >/dev/null 2>&1; then
  note "ok: 对照组 —— 合法规则仍然通过（守卫未过宽）"
else
  bad "对照组: 合法规则被判失败（守卫过宽，会把真规则一起打死）"
fi

echo
if [[ $fail -eq 0 ]]; then
  echo "PASS: 门禁执行引擎完整性检查通过"
  exit 0
fi
echo "FAIL: 引擎完整性检查未通过（$fail 项）"
exit 1
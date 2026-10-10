#!/usr/bin/env bash
# PROJECT-001H E / PROJECT-001I C / 门禁执行引擎与工具自身的完整性守卫
#
# 规则来源（唯一权威）: GATE-11 (G11-140)
# 依据: R-21（门禁自身失效），PROJECT-001H 第 6/7 类 + PROJECT-001I R-37
#
# ## 本脚本检查的是「门禁会不会假通过」，不是业务规则
#
# PROJECT-001H 在 GATE-07 发现 17 条规则指向 `proto/dialog.proto`
# 这类**不存在的路径**，于是自 PROJECT-001 起一直静默 PASS。
# 根因不是有人写坏了规则，而是**执行器对「作用范围为空」不判失败**。
#
# ## 三层结构（PROJECT-001I 扩展）
#
# | 层 | 扫描对象 | 方法 |
# |---|---|---|
# | 层 1a | `tools/gate/rules/*.yaml` | 需要 runner：W1 零条目 / W2 重复 id / W3 零匹配 glob / W4 空作用域 / W5 未实现 check |
# | 层 1b | `tools/gate/checks/*.sh`、`runner.py`、`injection-matrix.py` | 纯文本+语法：W6 结构化输出 / W7 非零 exit / W8 无吞错 / W9 语法 / W10 fail-closed |
# | 层 2 | runner 执行器 | 构造 9 个反例实跑，断言退出码非 0 |
# | 层 3 | 层 1b 的守卫自身 | 把真实脚本复制到临时目录改坏，断言 `_engine_scan.py` **必须报出问题** |
#
# 层 1b 之所以单独成文件（`_engine_scan.py`）而不用 bash：
# 只有当扫描器**可以被指向任意目录**时，层 3 才可能构造反例。
# 内嵌 bash 且硬编码真实路径的检查，无法被证伪 —— 那与没有守卫区别不大。
#
# ## 对照组：每层都必须有
#
# 一个「所有输入都失败」的守卫会让人养成忽略红色输出的习惯，
# 无法区分「检查有效」与「检查总是报错」。因此每层末尾都有对照组。
#
# 用法: tools/gate/checks/gate-engine-integrity.sh
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
RUNNER="tools/gate/runner.py"
RULES_DIR="tools/gate/rules"
SCAN="tools/gate/checks/_engine_scan.py"

# R-37：登记每个实际执行的检查点，使「掏空检查」可被门禁发现。
# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init gate-engine-integrity

fail=0
note() { printf '  %s\n' "$*"; }
bad()  { printf 'FAIL: %s\n' "$*"; fail=$((fail+1)); }

echo "== 层 1a：静态扫描全部规则文件 =="

dsf_result_mark L1a_rules
"$PY" - <<'PYEOF'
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
PYEOF
if [[ $? -ne 0 ]]; then fail=$((fail+1)); fi

echo "== 层 1b：静态扫描门禁工具自身（checks/*.sh + runner.py 等）==="

dsf_result_mark L1b_scripts
if ! "$PY" "$SCAN" "$repo"; then
  fail=$((fail+1))
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
PROBE="$TMP/probe.txt"
printf 'placeholder\n' > "$PROBE"

echo "== 层 2：构造反例实跑执行器，断言其判失败 =="

# expect_fail <断言id> <标签> <规则文件内容>
expect_fail() {
  local aid="$1" label="$2" content="$3"
  local rf="$TMP/$(printf '%s' "$label" | tr -c 'A-Za-z0-9' '_').yaml"
  dsf_result_mark "$aid"
  printf '%s' "$content" > "$rf"
  if "$PY" "$RUNNER" --gate "$rf" >/dev/null 2>&1; then
    bad "$label: 执行器对反例判了通过（应为失败）"
  else
    note "ok: $label -> 已被判失败"
  fi
}

expect_fail "L2_W1" "W1 零条目门禁" "gate: PROBE-W1
title: 零条目
rules:
"
expect_fail "L2_W1b" "W1b 只有 rules: 键无条目" "gate: PROBE-W1B
title: 空 rules
rules: []
"

expect_fail "L2_W2" "W2 重复规则 id" "gate: PROBE-W2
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

expect_fail "L2_W3" "W3 files glob 零匹配" "gate: PROBE-W3
title: 零匹配
rules:
  - id: X-001
    check: regex_absent
    files: [$TMP/definitely-missing/**]
    pattern: zzzz
    severity: block
"

expect_fail "L2_W4" "W4 message 作用域不存在" "gate: PROBE-W4
title: 空作用域
rules:
  - id: X-001
    check: proto_field_present
    files: [$PROBE]
    message: NoSuchMessage
    field: nope
    severity: block
"

expect_fail "L2_W4b" "W4b enum 作用域不存在" "gate: PROBE-W4B
title: 空枚举作用域
rules:
  - id: X-001
    check: proto_enum_present
    files: [$PROBE]
    enum: NoSuchEnum
    value: NOPE
    severity: block
"

expect_fail "L2_W4c" "W4c field_absent 空作用域" "gate: PROBE-W4C
title: field_absent 空作用域
rules:
  - id: X-001
    check: field_absent
    files: [$PROBE]
    message: NoSuchMessage
    field: nope
    severity: block
"

expect_fail "L2_W5" "W5 未实现的 check 类型" "gate: PROBE-W5
title: 未实现 check
rules:
  - id: X-001
    check: definitely_not_a_check
    files: [$PROBE]
    severity: block
"

# 层 2 对照组：合法规则必须 PASS，否则守卫过宽（会把真规则一起打死）
dsf_result_mark L2_control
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
  note "ok: 层 2 对照组 —— 合法规则仍然通过（守卫未过宽）"
else
  bad "层 2 对照组: 合法规则被判失败（守卫过宽）"
fi

echo "== 层 3：改坏工具副本，断言层 1b 的守卫报出问题 =="

# 把真实门禁工具复制到临时根，再逐项改坏。
# 只复制 tools/gate/{checks,runner.py,injection-matrix.py,...} —— 层 1b 只读这三处。
SROOT="$TMP/root"
mkdir -p "$SROOT/tools/gate"
cp -a tools/gate/checks "$SROOT/tools/gate/checks"
for f in runner.py injection-matrix.py script-equivalence.py pairwise-matrix.py; do
  [[ -f "tools/gate/$f" ]] && cp "tools/gate/$f" "$SROOT/tools/gate/$f"
done

# 基线：未改坏的副本必须通过层 1b（否则下面的反例无意义 —— 守卫本来就一直在报）
dsf_result_mark L3_control
if ! "$PY" "$SCAN" "$SROOT" >/dev/null 2>&1; then
  bad "层 3 对照组: 未改坏的副本竟然通不过层 1b（下面的反例无法证明任何事）"
fi

# expect_scan_fail <断言id> <标签> <相对路径> <python 变异>
expect_scan_fail() {
  local aid="$1" label="$2" rel="$3" mutation="$4"
  local target="$SROOT/$rel"
  local backup; backup="$(mktemp)"
  cp "$target" "$backup"
  dsf_result_mark "$aid"
  if ! "$PY" -c "
import pathlib
p = pathlib.Path(r'''$target''')
s = p.read_text(encoding='utf-8')
$mutation
p.write_text(s, encoding='utf-8')
"; then
    bad "$label: 变异脚本执行失败"
    cp "$backup" "$target"; rm -f "$backup"; return
  fi
  if "$PY" "$SCAN" "$SROOT" >/dev/null 2>&1; then
    bad "$label: 层 1b 守卫对被改坏的副本**没有报出问题**（守卫本身可能已失效）"
  else
    note "ok: $label -> 层 1b 已报出问题"
  fi
  cp "$backup" "$target"; rm -f "$backup"
}

# 注意：必须替换**全部**出现。第一版只替换了第一处，文本里仍留有
# `dsf_result_emit`，反例因此无效 —— 层 3 把这个无效抓了出来。
expect_scan_fail "L3_W6" "W6 掏空结构化输出（R-37 反例）" \
  "tools/gate/checks/repo-hygiene.sh" \
  "s = s.replace('dsf_result_emit', 'disabled').replace('GATE_CHECK_RESULT', 'disabled')"

# 按行截断无效：knowledge-corpus.sh 的 `GATE_CHECK_RESULT` 字面量位于
# `emit()` 定义处（前部），按半截断会保留它。
# 改为从 emit 定义处截断 —— 移除输出定义与全部调用点，等价于「脚本失去了输出」。
expect_scan_fail "L3_W6b" "W6 结构化输出定义与调用点被移除" \
  "tools/gate/checks/knowledge-corpus.sh" \
  "s = s[:s.index('def emit(')]"

# W8 的反例**不能**把字面量 `|| true` 直接写进本脚本：
# W8 扫的就是本文件，写进去会自己把自己报成问题（守卫误报自己的反例）。
# 故用拼接装配该字面量，并在下面用 assert 验证装配结果正确。
# 期望值也用拼接装配，否则自检行本身含该字面量 -> W8 会把自己报成问题。
SWALLOW_LITERAL='||'' true'

# 自检：拼出的字面量必须是 7 个字符「竖线 竖线 空格 t r u e」，且第 3 字符为空格。
# 用长度 + 位置断言，避免把该字面量本身写进源码（否则 W8 会扫到自己）。
if [[ "${#SWALLOW_LITERAL}" -ne 7 || "${SWALLOW_LITERAL:2:1}" != " " ]]; then
  bad "内部错误: W8 反例字面量装配失败（W8 守卫会因此漏掉真正的反例）"
fi
expect_scan_fail "L3_W8" "W8 引入吞错误模式" \
  "tools/gate/checks/l0-offline-whitelist.sh" \
  "s = s + chr(10) + 'git ls-files >/dev/null 2>&1 ' + '$SWALLOW_LITERAL' + chr(10)"

# 第一版按半截断：截断点可能落在合法语法边界上，ast.parse 仍然通过，
# 反例失效。改为截断 + 追加必然非法的残缺语句。
expect_scan_fail "L3_W9" "W9 Python 工具被截断为非法语法" \
  "tools/gate/runner.py" \
  "s = s[:len(s)//3] + chr(10) + 'def ('"

expect_scan_fail "L3_W10" "W10 删掉 fail-closed 判失败分支" \
  "tools/gate/injection-matrix.py" \
  "s = s.replace('MUTATION_INEFFECTIVE', 'MUTATION_DISABLED')"

# W11（F-2 的 rel_files 补齐行，PROJECT-001P / CR-016）
#
# 为什么这个反例**必须**存在：删掉补齐行在 Python >= 3.13 上
# 对任何行为检查都**不可见**（3.13 起 `**` 本身含文件），
# 而 CI 镜像正是 3.13。所以 W11 是唯一的守门人 ——
# 若它自己也失效，就再没有任何东西能发现 F-2 被回退。
#
# 反例用的是「降级为注释」而不是「整行删除」：
# `runner.py` 的 rel_files **docstring 里原文写着**那行 glob，
# 整行删除后裸 grep 仍会命中注释 —— 那会验证成「另一种假守卫」。
# 注释化则是 W11 必须抓住、而 naive grep 会漏掉的真实退化。
expect_scan_fail "L3_W11" "W11 rel_files 补齐行被删（F-2 回退）" \
  "tools/gate/runner.py" \
  "s = s.replace(chr(10).join(['        if pattern.endswith(\"/**\"):','            files |= {p for p in ROOT.glob(pattern + \"/*\") if p.is_file()}','']), chr(10))"

echo
if [[ $fail -eq 0 ]]; then
  dsf_result_emit 0
  echo "PASS: 门禁执行引擎完整性检查通过"
  exit 0
fi
dsf_result_emit "$fail"
echo "FAIL: 引擎完整性检查未通过（$fail 项）"
exit 1
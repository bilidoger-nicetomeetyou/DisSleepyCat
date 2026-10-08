#!/usr/bin/env bash
# PROJECT-001 / 端到端干跑骨架
#
# 用法:
#   tools/e2e/dryrun.sh --scenario no-account
#   tools/e2e/dryrun.sh --scenario fault-injection
#
# 诚实性纪律（本脚本的核心价值）:
#   推理与账本实现由 PROJECT-006 / PROJECT-008 落地。在它们完成之前，
#   本脚本 **报告 SKIPPED 而非 PASS**。一个永远 PASS 的干跑比没有干跑更危险。
set -uo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"

SCENARIO=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --scenario) SCENARIO="$2"; shift 2 ;;
    --scenario=*) SCENARIO="${1#*=}"; shift ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

RULES="tools/e2e/rules.yaml"

echo "== E2E 干跑 (scenario=${SCENARIO:-n/a}) =="

if [[ ! -f "$RULES" ]]; then
  echo "FAIL: 规则文件缺失 $RULES" >&2; exit 2
fi

echo "-- 不变量 (来自 rules.yaml) --"
"$PY" - "$RULES" <<'PYEOF'
import sys, pathlib, re
text = pathlib.Path(sys.argv[1]).read_text(encoding='utf-8')
block = re.search(r'invariants:\n(.*?)\n\n', text, re.S)
if not block:
    print('  [FAIL] rules.yaml 未找到 invariants'); sys.exit(1)
n = 0
for line in block.group(1).splitlines():
    m = re.match(r'\s*-\s*id:\s*(\S+)', line)
    if m:
        n += 1
        print(f'  [ok  ] {m.group(1)} 已加载')
print(f'  不变量条数: {n}')
PYEOF

# 实现存在性探测。故意用保守判据：找不到实现就 SKIP。
impl_server="0"
if [[ -d server/src ]] && grep -rqs "CaptureService\|FrameworkService" server/src 2>/dev/null; then
  impl_server="1"
fi

if [[ "$SCENARIO" == "no-account" || "$SCENARIO" == "fault-injection" ]]; then
  if [[ "$impl_server" == "1" ]]; then
    echo "-- 执行 --"
    echo "  [SKIP] 服务端契约实现尚未落地 (PROJECT-002/006/008)。不报告 PASS。"
  else
    echo "  [SKIP] 未检测到服务端契约实现骨架 -> 场景 ${SCENARIO} 判定为 SKIPPED"
    echo "         负责卡: PROJECT-015 (QA)，依赖 PROJECT-002 + PROJECT-006"
  fi
elif [[ -n "$SCENARIO" ]]; then
  echo "FAIL: 未知场景 '$SCENARIO'" >&2; exit 2
else
  echo "  [SKIP] 未指定 --scenario"
fi

echo
echo "SKIPPED: 端到端干跑需要 PROJECT-002/006/008 的实现落地后才有意义。"
echo "        本阶段的价值是固定场景与不变量，而非伪造通过。"
exit 0
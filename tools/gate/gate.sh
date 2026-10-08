#!/usr/bin/env bash
# PROJECT-001 / GATE 聚合入口
#
# 用法:
#   tools/gate/gate.sh                 # 全部门禁
#   tools/gate/gate.sh GATE-02         # 单个门禁
#   tools/gate/gate.sh --list          # 列出规则文件
#   tools/gate/gate.sh --self-test     # 门禁自检（验证规则确实会 fail）
#
# 无豁免: 不接受 --skip / --allow / --force。
# 任一门禁 fail 即整体失败，阻断合入。
set -uo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
RUNNER="tools/gate/runner.py"
RULES="tools/gate/rules"

# 冻结工具链版本（若本机有）
if [[ -n "${DSC_PROTOC:-}" ]]; then export PROTOC="$DSC_PROTOC"; fi
if [[ -n "${DSC_BUF:-}" ]]; then export BUF="$DSC_BUF"; fi

case "${1:-all}" in
  --list)
    ls -1 "$RULES"/GATE-*.yaml
    exit 0
    ;;
  --self-test)
    exec tools/gate/self-test.sh
    ;;
esac

if [[ "${1:-all}" != "all" ]]; then
  exec "$PY" "$RUNNER" --gate "${1:-}"
fi

total_fail=0
declare -a summary=()

for f in "$RULES"/GATE-*.yaml; do
  id="$(basename "$f" .yaml)"
  if out="$("$PY" "$RUNNER" --gate "$f" 2>&1)"; then
    rc=0
  else
    rc=$?
  fi
  echo "$out"
  summary+=("$id:rc=$rc")
  if [[ $rc -ne 0 ]]; then total_fail=$((total_fail + 1)); fi
done

echo
echo "================ 门禁汇总 ================"
printf '%s\n' "${summary[@]}"
echo "失败门禁数: $total_fail"
[[ $total_fail -eq 0 ]] || exit 1
echo "ALL GATES PASS"
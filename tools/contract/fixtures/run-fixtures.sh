#!/usr/bin/env bash
# PROJECT-001 / R-10 一致性 fixture 执行入口
#
# 由 GATE-02 G02-060 调用，也可单独执行:
#   tools/contract/fixtures/run-fixtures.sh
#
# 退出码: 0 = 全部断言通过; 非 0 = 有断言失败或 fixture 缺失。
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
cd "$repo"

PY="${PYTHON:-python3}"

required=(
  tools/contract/fixtures/derivation-spec.md
  tools/contract/fixtures/verify-vectors.py
  tools/contract/fixtures/account-id-vectors.json
  tools/contract/fixtures/same-person.json
  tools/contract/fixtures/different-person.json
  tools/contract/fixtures/collision-boundary.json
)

fail=0
echo "== R-10 fixture 存在性 =="
for f in "${required[@]}"; do
  if [[ -f "$f" ]]; then
    echo "  [ok  ] $f"
  else
    echo "  [FAIL] 缺失 $f"; fail=1
  fi
done
[[ $fail -eq 0 ]] || exit 1

echo "== R-10 fixture 一致性断言 =="
"$PY" tools/contract/fixtures/verify-vectors.py --check || fail=1

# D4 硬性红线: 生产密钥不得出现在仓库
echo "== 非生产密钥标注 =="
if grep -q 'NON_PRODUCTION' tools/contract/fixtures/verify-vectors.py; then
  echo "  [ok  ] 测试密钥带 NON_PRODUCTION 标注"
else
  echo "  [FAIL] 测试密钥缺少 NON_PRODUCTION 标注"; fail=1
fi

exit $fail
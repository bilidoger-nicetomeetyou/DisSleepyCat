#!/usr/bin/env bash
# PROJECT-001 / freeze.lock 刷新器
#
# **唯一**允许重写 freeze.lock 的脚本。
# 它强制按 tools/freeze/rules.yaml 的 coverage 清单收集文件，
# 因此不能通过手工编辑哈希来"让门禁通过"。
#
# 使用:
#   tools/freeze/refresh-lock.sh              # 按 coverage 刷新
#   tools/freeze/refresh-lock.sh --dry-run    # 只打印将发生的变化
#
# 刷新后必须: 人工审阅 CHANGELOG-frozen.md、跑 ./tools/gate/gate.sh。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"

LOCK="framework/freeze/freeze.lock"
DRY=0
[[ "${1:-}" == "--dry-run" ]] && DRY=1

mapfile -t FILES < <(
  {
    ls -1 proto/*/v1/*.proto
    ls -1 framework/docs/adr/ADR-*.md
    ls -1 tools/gate/rules/GATE-*.yaml
    ls -1 tools/contract/rules/*.yaml
    ls -1 tools/contract/fixtures/*.json
    # PROJECT-001F 新增冻结资产（ADR-015 白名单 / ADR-017 文案库）
    echo framework/policy/l0-offline-whitelist.yaml
    ls -1 framework/text/dialog/*/knowledge-factors.yaml
    echo framework/freeze/FROZEN-FRAMEWORK.yaml
    echo framework/freeze/R-10-STATUS.yaml
    echo framework/freeze/R-07-STATUS.yaml
    echo framework/freeze/CHANGELOG-frozen.md
    echo network/easytier/easytier.frozen.params.yaml
    echo tools/contract/fixtures/derivation-spec.md
    echo tools/contract/buf.gen.yaml
    echo buf.yaml
  } | sort -u
)

echo "待冻结文件: ${#FILES[@]} 个"
missing=0
for f in "${FILES[@]}"; do
  [[ -f "$f" ]] || { echo "  缺失: $f"; missing=1; }
done
[[ $missing -eq 0 ]] || { echo "FAIL: 存在缺失文件，拒绝刷新（fail-closed）" >&2; exit 2; }

if [[ $DRY -eq 1 ]]; then
  echo "DRY-RUN: 将刷新以下条目"
  printf '  %s\n' "${FILES[@]}"
  exit 0
fi

TMP="$(mktemp)"
{
  cat <<'HDR'
# PROJECT-001 / freeze.lock
#
# 冻结文件的 sha256 锁定。由 tools/freeze/verify-freeze.sh 校验 (GATE-12)。
# 改动下列任一文件都会导致 GATE-12 失败。
#
# 合法变更路径（唯一）:
#   1. framework/freeze/CHANGELOG-frozen.md 追加 FROZEN-CHANGE 记录
#   2. ARCH + SEC 双签（涉及 F-01..F-19）
#   3. tools/freeze/refresh-lock.sh
#   4. tools/gate/gate.sh 全通过
#
# 禁止: 手工编辑本文件中的哈希值。
#
# 格式: <sha256>  <相对路径>
#
# 覆盖范围由 tools/freeze/rules.yaml 的 coverage 定义。
HDR
  sha256sum "${FILES[@]}"
} > "$TMP"

mv "$TMP" "$LOCK"
echo "已刷新 $LOCK (${#FILES[@]} 条目)"
#!/usr/bin/env bash
# PROJECT-001 / proto 代码生成（双闸门）
#
# PROJECT-001 **不执行** 代码生成。本脚本默认 dry-run。
#
# 双闸门（两者都必须满足才真正写入）:
#   1. 环境变量 DSF_ALLOW_CODEGEN=1
#   2. 显式传入 --out <dir>，且该目录不在冻结区内
#
# 目标语言与路径见 tools/contract/buf.gen.yaml (B3)。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"

BUF="${BUF:-buf}"
FROZEN_BUF="1.73.0"
OUT=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --out) OUT="$2"; shift 2 ;;
    --out=*) OUT="${1#*=}"; shift ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

echo "== proto 代码生成 =="
echo "配置: tools/contract/buf.gen.yaml"
echo "工具: $BUF (冻结版本 $FROZEN_BUF)"

if ! command -v "$BUF" >/dev/null 2>&1; then
  echo "FAIL: buf 不可用 ($BUF)" >&2; exit 2
fi
actual="$("$BUF" --version)"
if [[ "$actual" != "$FROZEN_BUF" ]]; then
  echo "FAIL: buf 版本不符。实际='$actual' 冻结='$FROZEN_BUF'" >&2; exit 2
fi

if [[ "${DSF_ALLOW_CODEGEN:-0}" != "1" ]]; then
  cat <<'EOF'
DRY-RUN: 未设置 DSF_ALLOW_CODEGEN=1，不生成任何代码。
PROJECT-001 阶段不生成 proto 代码（见指令约束）。

实际生成方式（需双闸门）:
  DSF_ALLOW_CODEGEN=1 tools/contract/generate.sh --out .build/gen

前置条件:
  - protoc-gen-kotlin 与 protoc-gen-grpc-kotlin 必须在 PATH 中
  - --out 不得指向冻结区 (proto/ 或 framework/freeze/)
EOF
  exit 0
fi

if [[ -z "$OUT" ]]; then
  echo "FAIL: 已开启 COGEN 但未提供 --out <dir>" >&2; exit 2
fi
case "$OUT" in
  proto|proto/*|framework/freeze|framework/freeze/*)
    echo "FAIL: 拒绝把生成产物写入冻结区: $OUT" >&2; exit 2 ;;
esac

mkdir -p "$OUT"
echo "生成到: $OUT"
"$BUF" generate --template tools/contract/buf.gen.yaml --output "$OUT" proto
echo "PASS: 代码生成完成"
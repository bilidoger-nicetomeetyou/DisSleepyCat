#!/usr/bin/env bash
# PROJECT-001 / 契约编译校验 (protoc)
#
# 用途: 验证全部契约可编译且无警告。
#   - --fatal_warnings : 警告升级为错误（unused import 等一律 fail）
#   - --include_imports: 描述符集包含被 import 的契约，便于兼容性 diff
# 输出写入 .build/（非冻结区，禁止提交）。
#
# 版本校验: 实际 protoc 版本必须与冻结版本一致 (B1)。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"

PROTOC="${PROTOC:-protoc}"
FROZEN_PROTOC="libprotoc 36.2"

if ! command -v "$PROTOC" >/dev/null 2>&1; then
  echo "FAIL: protoc 不可用 ($PROTOC)。请安装冻结版本或设置 PROTOC=/path/to/protoc" >&2
  exit 2
fi

actual="$("$PROTOC" --version)"
if [[ "$actual" != "$FROZEN_PROTOC" ]]; then
  echo "FAIL: protoc 版本不符。实际='$actual' 冻结='$FROZEN_PROTOC'" >&2
  exit 2
fi
echo "protoc 版本: $actual (与冻结版本一致)"

mapfile -t files < <(find proto -name '*.proto' | sort)
if [[ ${#files[@]} -eq 0 ]]; then
  echo "FAIL: 未找到契约文件" >&2; exit 2
fi
echo "契约文件数: ${#files[@]}"

mkdir -p .build
out=".build/contract-check.binpb"
echo "编译 -> $out"
"$PROTOC" -I proto --descriptor_set_out="$out" --include_imports --fatal_warnings "${files[@]}"
echo "PASS: 全部契约编译通过 (--fatal_warnings)"
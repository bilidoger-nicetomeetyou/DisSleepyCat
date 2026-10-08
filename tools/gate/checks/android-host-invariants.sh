#!/usr/bin/env bash
# PROJECT-001J B/D：Android 宿主结构与权限不变量
#
# 规则来源（唯一权威）: GATE-05 (G05-072)
# 依据: R-38 + PROJECT-001I 事故（见下）
#
# ## 为什么需要这个检查：一次未被发现的函数删除
#
# PROJECT-001I 修改 `ForegroundHostService.kt` 时，用「从 `fun preflightApi34`
# 之后第一个 `}`」当作替换区间边界。由于改写后的函数**没有**闭合大括号，
# 该边界一路吞到了下一个函数的结尾 —— 结果：
#
#   - `declaredRuntimePermissions()` 定义被删
#   - `ensureStartedIfNeeded()` **整个函数**被删（它在 onStartCommand 里被调用 4 次）
#
# 文件因此**无法编译**。而它没被发现，原因是三重巧合：
#
#   1. R-31：androidApp 无法编译验证（唯一能抓到的防线本来就不可用）
#   2. 无任何门禁断言该文件的结构
#   3. 改动被提交后 `git diff` 为空 —— 「看起来什么都没变」
#
# 第 3 点最危险：**破坏已成为基线**，审阅 diff 的人什么都看不到。
# 因此 AH1 把「必需入口点必须存在」变成常设机械断言。
#
# 用法: tools/gate/checks/android-host-invariants.sh
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"

# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init android-host-invariants

fail=0
ran=()
bad() { printf 'FAIL: %s\n' "$*"; fail=$((fail+1)); }

SRC="app/androidApp/src/ForegroundHostService.kt"
MANIFEST="app/androidApp/src/AndroidManifest.xml"

# --- AH1：宿主服务必需入口点必须存在（PROJECT-001I 事故的直接形态）--------
dsf_result_mark AH1_entry_points
for fn in onStartCommand preflightApi34 declaredRuntimePermissions \
          ensureStartedIfNeeded ensureNotificationChannel stopForegroundAndSelf onDestroy; do
  if ! grep -qE "fun ${fn}\(" "$SRC"; then
    bad "AH1 $SRC: 缺少函数 ${fn}()（文件将无法编译；PROJECT-001I 曾删掉 2 个函数而无人发现）"
  fi
done

# --- AH3/AH4：Manifest 必须声明全部前台服务精确类型权限，且不重复 ---------
dsf_result_mark AH3_manifest_permissions
dsf_result_mark AH4_no_duplicate_permission
"$PY" - "$MANIFEST" <<'PYEOF'
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
manifest = pathlib.Path(sys.argv[1])

# 契约/代码侧要求的精确类型权限：与 frontend-core 的
# HostServiceKind.permissions 一一对应（PROJECT-017 S4）。
REQUIRED = [
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_CAMERA",
    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
    "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
]

problems = 0
try:
    root = ET.parse(manifest).getroot()
except Exception as exc:  # noqa: BLE001
    print(f"FAIL: AH3 无法解析 {manifest}: {exc}")
    sys.exit(1)

declared = [e.get(ANDROID + "name") for e in root.findall("uses-permission")]
declared = [d for d in declared if d]

for p in REQUIRED:
    if p not in declared:
        problems += 1
        print(f"FAIL: AH3 {manifest} 未声明 {p}"
              f"（前台服务精确类型权限；缺声明则运行时被系统拒绝）")

seen, dup = set(), []
for d in declared:
    if d in seen:
        dup.append(d)
    seen.add(d)
for d in dup:
    problems += 1
    print(f"FAIL: AH4 {manifest} 重复声明 {d}")

# 必须以退出码收尾：只打印 FAIL 而退出 0 是**本脚本自己**曾有的缺陷
# （PROJECT-001J 首版遗漏 sys.exit，导致「打印 FAIL 却 rc=0」）。
# 该缺陷由 self-test 的「断言是哪个编号捕获的」守卫发现。
if problems:
    sys.exit(1)
PYEOF
[[ $? -ne 0 ]] && fail=$((fail+1))

# --- AH5：权限查询必须是真实平台查询（约束 27）---------------------------
dsf_result_mark AH5_real_permission_query
if ! grep -qE "checkSelfPermission" "$SRC"; then
  bad "AH5 $SRC: 未见 checkSelfPermission —— 权限查询不是平台真实查询（R-38 桩的形态）"
fi
# 约束 27 明确禁止的两种变体
if grep -qE "PermissionChecker|BuildConfig\.[A-Z_]*GRANTED" "$SRC"; then
  bad "AH5 $SRC: 使用了 PermissionChecker / BuildConfig 变体 —— 约束 27 要求 checkSelfPermission"
fi

# --- AH6：不得有 emptySet() 权限兜底（无兜底路径）------------------------
dsf_result_mark AH6_no_fallback
if grep -qE "declaredRuntimePermissions\(\)[^)]*\)?\s*[:=][^{]*=\s*emptySet\(\)" "$SRC"; then
  bad "AH6 $SRC: declaredRuntimePermissions() 仍以 emptySet() 兜底"
fi

if [[ $fail -ne 0 ]]; then
  dsf_result_emit "$fail"
  echo "FAIL: Android 宿主不变量检查未通过（$fail 项）"
  exit 1
fi
dsf_result_emit "$fail"
echo "PASS: Android 宿主结构与权限不变量通过（入口点 / Manifest 权限完整且不重复 / 真实权限查询 / 无兜底）"
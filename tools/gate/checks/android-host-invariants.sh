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

# --- AH7：HostSessionBridge 必需成员必须存在（CR-013 / PROJECT-001M）-------
#
# 为什么这两个文件也要守：PROJECT-001L 补上调用方后，
# androidApp 从"一个文件"变成"四个互相依赖的文件"
# （DisSleepyCatApplication / ForegroundHostService / HostSessionBridge /
# HostSurface）。001I 的事故形态是「脚本化编辑吞掉相邻函数」，
# 它不挑文件 —— 只守 ForegroundHostService.kt 等于让新增文件无保护。
#
# 与 AH1 的区别：AH1 守的是"函数被删则无法编译"的形态；
# AH7/AH8 守的是"成员被删也能编译、但语义已坏"的形态 ——
# 例如删掉 `serviceRunning` 后，`serviceCommand` 的幂等性失效，
# 真机上表现为服务反复重启，而编译与门禁全绿。
dsf_result_mark AH7_session_bridge_members
BRIDGE="app/androidApp/src/HostSessionBridge.kt"
if [[ ! -f "$BRIDGE" ]]; then
  bad "AH7 缺少 $BRIDGE（会话状态无法驱动前台服务，R-36/R-38 无从验证）"
else
  # 查**声明**而不是标识符：`serviceRunning` 在 sync() 里还作为实参出现，
  # 只 grep 标识符的话，删掉声明后检查仍然"通过" ——
  # PROJECT-001M 实测踩到，故这里必须匹配声明形态。
  for decl in "var serviceRunning: Boolean" \
              "var lastState: HostSessionState" \
              "fun sync("; do
    if ! grep -q "$decl" "$BRIDGE"; then
      bad "AH7 $BRIDGE: 缺少声明 ${decl}（删掉它可能仍能编译，但幂等/可诊断性已坏）"
    fi
  done
  # 不得自己判断启停：判定必须委托给 frontend-core 的 HostPolicy。
  #
  # 必须匹配**调用形态**（带参数），不能只 grep 类型名：
  # 文件头 KDoc 里有 `[HostPolicy.serviceCommand]` 这样的文档引用，
  # 只匹配类型名的话，把真实调用换成别的方法后检查仍然"通过"。
  # （PROJECT-001M 实测踩到第二次。）
  if ! grep -q "HostPolicy.serviceCommand(state" "$BRIDGE"; then
    bad "AH7 $BRIDGE: 未以调用形态使用 HostPolicy.serviceCommand(state, …)（桥接层不得自创启停规则，约束 26/28）"
  fi
fi

# --- AH8：HostSurface 必需成员必须存在（CR-013 / PROJECT-001M）-----------
dsf_result_mark AH8_host_surface_members
SURFACE="app/androidApp/src/HostSurface.kt"
if [[ ! -f "$SURFACE" ]]; then
  bad "AH8 缺少 $SURFACE（非模态前端表面无处安放，首启告知与降级说明会退化为无处显示）"
else
  if ! grep -qE "fun HostSurface\(" "$SURFACE"; then
    bad "AH8 $SURFACE: 缺少组合函数 HostSurface()"
  fi
  for p in surfaceKind disclosure degradationNote onRequestPermissions; do
    if ! grep -qE "^\s*${p}: " "$SURFACE"; then
      bad "AH8 $SURFACE: 缺少参数 ${p}（与 MainActivity 的调用点不符，将编译失败）"
    fi
  done
  # 非模态不变量：NONE 必须提前返回，而不是渲染空容器。
  if ! grep -q "SurfaceKind.NONE) return" "$SURFACE"; then
    bad "AH8 $SURFACE: 未对 SurfaceKind.NONE 提前返回（降级态将渲染可见表面，违反契约 framework.proto:234）"
  fi
fi

# --- AH9：DisSleepyCatApplication 必需成员（PROJECT-001N / R-39 收口）---
#
# 为什么需要它：PROJECT-001L 之后 androidApp 有四个互相依赖的文件，
# 001M/001N 的 CR-013 补了 AH7（HostSessionBridge）与 AH8（HostSurface），
# 只剩本文件无守卫。R-39 覆盖因此停在 3/4。
#
# 失效形态与 AH1/AH7 的区别（C1 的分析）：
#   - 删掉 `bridge` / `sessionCoordinator` **字段声明** -> 仍能编译吗？
#     不能（onCreate 里引用它们）。这类是弱守卫。
#   - 删掉 `attemptSession(` 这个**调用** -> **仍能编译**（字段还在，只是没人调），
#     但「会话状态恒为 UNKNOWN」这个 001L 发现的缺陷会静默回归。
#     这是本检查点真正要守的形态。
#   - 只删 `sessionCoordinator = SessionCoordinator(...)` 赋值 -> 仍能编译
#     （字段可空），但桥接永不建立。
dsf_result_mark AH9_application_members
APP_FILE="app/androidApp/src/DisSleepyCatApplication.kt"
if [[ ! -f "$APP_FILE" ]]; then
  bad "AH9 缺少 $APP_FILE（依赖装配入口缺失，进程启动即崩）"
else
  # 字段声明（查声明形态，不是标识符 —— R-39 家族纪律）
  for decl in "private var bridge: HostSessionBridge?" \
              "private var sessionCoordinator: SessionCoordinator?"; do
    if ! grep -q "$decl" "$APP_FILE"; then
      bad "AH9 $APP_FILE: 缺少字段声明 ${decl}"
    fi
  done

  # onCreate 里的两个**建立动作**。少了任何一个，链路就断，
  # 且断得悄无声息（字段可空，编译通过）。
  if ! grep -q "bridge = HostSessionBridge(this)" "$APP_FILE"; then
    bad "AH9 $APP_FILE: onCreate 未建立 HostSessionBridge（001L 的桥接会静默失效）"
  fi
  # 同上锚定到行首：调用与赋值都必须存在且都是**语句级**。
  # 只查调用的话，「`if (false) sessionCoordinator = SessionCoordinator(...)`」
  # 这种把赋值藏进死分支的改法会漏网（PROJECT-001N 注入用例 ③ 实测抓到）。
  if ! grep -qE "^[[:space:]]+sessionCoordinator = SessionCoordinator\(" "$APP_FILE"; then
    bad "AH9 $APP_FILE: onCreate 未以语句形式建立 SessionCoordinator（001M 的触发路径会静默失效）"
  fi

  # 关键**调用**：attemptSession(。少了它 -> 仍能编译，
  # 但 hostSessionState 恒为 UNKNOWN，R-36/R-38 无从验证。
  #
  # 必须匹配调用形态（带左括号）而不是类型名：文件头 KDoc 里会出现
  # `[SessionCoordinator]` 这类文档引用，只匹配类型名会让守卫失效
  # （PROJECT-001M 的 AH7 两次踩到同一形态）。
  if ! grep -q "attemptSession(" "$APP_FILE"; then
    bad "AH9 $APP_FILE: 未调用 attemptSession(（会话状态将恒为 UNKNOWN；R-36/R-38 无从验证）"
  fi

  # 状态变更入口：onSessionStateChanged 必须存在且驱动桥接。
  if ! grep -q "fun onSessionStateChanged(" "$APP_FILE"; then
    bad "AH9 $APP_FILE: 缺少 fun onSessionStateChanged(（会话层无处提交状态）"
  fi
  if ! grep -q "bridge?.sync(" "$APP_FILE"; then
    bad "AH9 $APP_FILE: onSessionStateChanged 未驱动 bridge?.sync（状态变更不会传递到服务）"
  fi
fi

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
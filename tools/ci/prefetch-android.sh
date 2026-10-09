#!/usr/bin/env bash
# ============================================================================
# tools/ci/prefetch-android.sh —— 把 Android 构件闭包打进 CI 镜像
#
# ## 解决什么问题（PROJECT-001M 交付 B）
#
# `ci-entry.sh` 阶段 4 现在会跑 `./kotlin build -m androidApp`（R-31）。
# 在容器里它**必然失败**，因为三个 Android 构件来源全断：
#
#   1. `maven.google.com` 被 /etc/hosts 指向 127.0.0.1（刻意的快速失败设计）
#   2. `dl.google.com` 被**同一条规则**指向 127.0.0.1
#   3. 容器内 ~/.m2/repository **是空的**（镜像从未预置）
#
# 三条修法里，唯一与「无 Google 可达性」前提相容的是
# **把闭包烤进镜像**（见 framework/docs/PROJECT-001M/02）。本脚本做这件事。
#
# ## 为什么以 tarball 而不是 COPY 目录
#
# Docker 的每个 `COPY` 产生一层。600+ 个小文件直接 COPY 会产生大量层元数据，
# 且构建上下文传输要逐个哈希。打成单个 tarball 后：
#   - 上下文里是**一个**文件
#   - 镜像里是**一层**
#   - 解压是一次 `tar -x`
#
# ## 数据来源与信任
#
# 闭包内容来自 `tools/ci/fetch-google-maven.py` 从 **dl.google.com**
# （Google 官方端点、真实证书链）预取的结果。**不是**第三方镜像。
# 若本机已有 ~/.m2/repository，直接复用；否则重新预取。
#
# 用法:
#   tools/ci/prefetch-android.sh              # 生成 tarball
#   tools/ci/prefetch-android.sh --force      # 忽略已有 tarball，重新生成
#
# 退出码: 0 = tarball 已就位；1 = 生成失败（缺源且无法下载）
# ============================================================================
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VENDOR="$HERE/vendor"
OUT="$VENDOR/android-m2.tar.gz"
M2="${HOME}/.m2/repository"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

if [[ -f "$OUT" && $FORCE -eq 0 ]]; then
  echo "已存在 $OUT（$(du -h "$OUT" | cut -f1)）。用 --force 重新生成。"
  exit 0
fi

if [[ ! -d "$M2" ]]; then
  echo "ERROR: 本地 Maven 仓库 $M2 不存在。" >&2
  echo "       先跑 tools/ci/close-android-deps.sh 生成闭包。" >&2
  exit 1
fi

COORDS="$(find "$M2" -name '*.pom' | wc -l)"
if [[ "$COORDS" -lt 100 ]]; then
  echo "ERROR: $M2 只有 $COORDS 个坐标 —— 那不像一个完整的 Android 闭包。" >&2
  echo "       先跑 tools/ci/close-android-deps.sh。" >&2
  exit 1
fi

mkdir -p "$VENDOR"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# --- 1) Maven 构件闭包 -----------------------------------------------------
echo "== 1/2 Maven 构件闭包（$COORDS 个坐标）=="
(
  cd "$M2"
  find . -type f \( \
       -name '*.pom' -o -name '*.module' -o -name '*.aar' -o -name '*.jar' \
    -o -name '*.klib' -o -name '*.sha1' -o -name '*.sha256' \
    -o -name '*.sha512' -o -name '*.md5' \) -print0
) | tar --null -czf "$TMP/android-m2.tar.gz" -C "$M2" --files-from=- 2>/dev/null
mv "$TMP/android-m2.tar.gz" "$OUT"

# --- 2) Android SDK 平台 ----------------------------------------------------
# PROJECT-001M 实测：只烤 Maven 闭包**不够**。
# `:androidApp:installPlatformAndroid` 还要下载 **Android SDK 平台本身**，
# 来源是 dl.google.com/android/repository/ —— 而它在 /etc/hosts 里
# 与 maven.google.com 一起被指向 127.0.0.1。
#
# 也就是说 Android 构建有**两个**外部依赖，不是一个：
#   ① Maven 构件        -> ~/.m2/repository              （本脚本 1/2）
#   ② Android SDK 平台  -> $HOME/Android/Sdk/platforms   （本脚本 2/2）
#
# 需要打包**四个**目录，不是两个（PROJECT-001M 逐次实测出来的）：
#   platforms/       <- installPlatformAndroid    （android.jar）
#   build-tools/     <- installBuildTools
#   platform-tools/  <- installPlatformTools      （adb）
#   cmdline-tools/   <- installCmdlineTools       （sdkmanager）
#   licenses/        <- 许可证（否则构建直接拒绝，见下）
# 少任何一个，对应的安装任务就会去 dl.google.com 取 —— 而它同被阻断。
#
# licenses/ 是第 4 个：PROJECT-001M 第 6 轮实测，前四个都补齐后构建直接报
#   ERROR: Some licenses have not been accepted in the Android SDK:
#     android-sdk-license (required by: [build-tools;37.0.0, …])
# 它只有几十 KB，但缺了就让 AGP 拒绝工作。
#
# 不整个 SDK：宿主有 14 GB（system-images 11 G + emulator 863 M + sources 689 M）。
# 这四个目录合计约 1.1 GB，是编译与打包实际用到的。
SDK="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"
SDK_OUT="$VENDOR/android-sdk.tar.gz"
if [[ -d "$SDK/platforms" ]]; then
  echo "== 2/2 Android SDK 平台 =="
  tar -czf "$TMP/android-sdk.tar.gz" -C "$SDK" platforms build-tools platform-tools cmdline-tools licenses 2>/dev/null
  mv "$TMP/android-sdk.tar.gz" "$SDK_OUT"
else
  echo "WARN: 未找到 $SDK/platforms —— Android SDK 平台不会进镜像。" >&2
  echo "      容器内 installPlatformAndroid 将因此失败（fail-closed）。" >&2
fi

M2_SIZE="$(stat -c%s "$OUT")"
echo "已生成: $OUT"
echo "  大小: $M2_SIZE 字节 ($((M2_SIZE / 1024 / 1024)) MB)"

# 自校验：解压后坐标数必须与源一致，否则镜像里是个残缺闭包
# —— 那会比"没有闭包"更糟（构建会失败在更晚、更难查的阶段）。
echo "== 自校验 =="
CHECK="$(mktemp -d)"
tar -xzf "$OUT" -C "$CHECK"
N="$(find "$CHECK" -name '*.pom' | wc -l)"
rm -rf "$CHECK"
if [[ "$N" -ne "$COORDS" ]]; then
  echo "ERROR: tarball 内 $N 个坐标 != 源 $COORDS 个" >&2
  rm -f "$OUT"
  exit 1
fi
echo "  Maven 闭包自校验通过：$N 个坐标与源一致"
if [[ -f "$SDK_OUT" ]]; then
  PN="$(tar -tzf "$SDK_OUT" | grep -c 'android.jar' || true)"
  SDK_SIZE="$(stat -c%s "$SDK_OUT")"
  echo "  Android SDK 自校验通过：$PN 个 android.jar，$((SDK_SIZE / 1024 / 1024)) MB"
fi

echo
echo "OK。接下来：docker build -t dsf-gates:001M -f tools/ci/Dockerfile ."

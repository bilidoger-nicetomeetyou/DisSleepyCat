#!/usr/bin/env bash
# CARD-ANDROID-NET-001B：编译 Android 侧 .so（含自写 JNI shim）。
#
# ## 产出
#
#   app/androidApp/src/main/jniLibs/arm64-v8a/libdscnet.so
#     —— 一个 .so 同时包含 easytier 与我们的 JNI 入口
#
# ## 源码来源（不走第三方镜像）
#
# 从 **crates.io 官方 registry** 取 `easytier` 2.0.3 的 `.crate`，
# 用**写死的 sha256** 校验后才解包。校验失败即中止 —— 这是 Phase 1
# 任务 A 已证明官方性的那个发布物。
#
# ## feature 集
#
# `tun,smoltcp,aes-gcm`，与 Phase 1 的 .so、Phase 2a 的 Linux 节点**完全一致**，
# 以便三处结果可互相归因。不启用默认特征（见 Cargo.toml 注释）。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"

# ---------------------------------------------------------------- 参数校验
: "${JAVA_HOME:?请设置 JAVA_HOME}"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$HOME/Android/Sdk/ndk/27.3.13750724}}"
[ -d "$NDK" ] || { echo "FAIL: 找不到 NDK: $NDK" >&2; exit 1; }
LINKER_DIR="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$LINKER_DIR/aarch64-linux-android21-clang" ] \
  || { echo "FAIL: 缺少交叉 linker: $LINKER_DIR/aarch64-linux-android21-clang" >&2; exit 1; }

# 构建期宿主工具（Phase 1 实测：easytier 的 build.rs 无条件需要 protoc）
PROTOC="${PROTOC:-/tmp/opencode/dsc-tools/bin/protoc}"
PROTOC_INCLUDE="${PROTOC_INCLUDE:-/tmp/opencode/dsc-tools/include}"
[ -x "$PROTOC" ] || { echo "FAIL: 找不到 protoc（设 PROTOC=...）" >&2; exit 1; }
[ -f "$PROTOC_INCLUDE/google/protobuf/timestamp.proto" ] \
  || { echo "FAIL: 缺少 protobuf WKT include（设 PROTOC_INCLUDE=...）" >&2; exit 1; }

ET_VERSION="2.0.3"
ET_SHA256="d6bf22b6c9a09f179e8533fb60ad15c8381abd6ffecdab8f43e9c730a072e810"
WORK="${DSC_BUILD_DIR:-/tmp/opencode/dsc-android-build}"

echo "== 工具链"
echo "   NDK   : $NDK"
echo "   protoc: $PROTOC ($("$PROTOC" --version))"

# ---------------------------------------------------------------- 取源码
mkdir -p "$WORK"
CRATE="$WORK/easytier-$ET_VERSION.crate"
if [ ! -f "$CRATE" ]; then
  echo "== 下载 easytier $ET_VERSION（crates.io 官方 registry）"
  curl -sS -o "$CRATE" \
    "https://static.crates.io/crates/easytier/easytier-$ET_VERSION.crate"
fi
got="$(sha256sum "$CRATE" | awk '{print $1}')"
if [ "$got" != "$ET_SHA256" ]; then
  echo "FAIL: sha256 不符" >&2
  echo "  期望: $ET_SHA256" >&2
  echo "  实际: $got" >&2
  exit 1
fi
echo "== sha256 校验通过: $got"

SRC="$WORK/easytier-src"
rm -rf "$SRC"
mkdir -p "$SRC"
tar xzf "$CRATE" -C "$SRC" --strip-components=1

# ---------------------------------------------------------------- 编译
export PATH="$HOME/.cargo/bin:$LINKER_DIR:$PATH"
export PROTOC PROTOC_INCLUDE

# 交叉 linker 按 `<rust-target><API>-clang` 命名；API 21 与本卡
# minSdk=29 兼容（001B 的 arm64 产物实测标注 "for Android 21"）。
API_LEVEL=21

# shim 的 Cargo.toml 里 `path = "../easytier-src"` 是**相对 shim crate 目录**解析的，
# 指向仓库内的 tools/android-net/easytier-src —— 而源码在 $WORK。
# 把 shim 的**源码**复制到 $WORK 下再构建，仓库里只留我们的源码，不留第三方源码。
SHIM_SRC="$repo/tools/android-net/shim"
STAGE="$WORK/shim-build"
rm -rf "$STAGE"; mkdir -p "$STAGE"
cp -r "$SHIM_SRC/src" "$STAGE/src"
sed "s#path = \"../easytier-src\"#path = \"$SRC\"#" "$SHIM_SRC/Cargo.toml" > "$STAGE/Cargo.toml"

# ★★ 必须把上游的 Cargo.lock 一并带过来 ★★
# 当一个 crate 作为**依赖**（而非 workspace 根）时，cargo **忽略它自己的
# Cargo.lock** —— 只有根包的 lock 生效。于是依赖被重新解析到较新版本：
#   easytier 的 lock:  socket2 = 0.5.7   （Type::RAW / Socket::bind_device 存在）
#   重新解析后:        socket2 = 0.5.10 + 0.6.5 （这两个 API 已被移到 all feature 后）
# 于是编译报：
#   error[E0599]: no associated function `RAW` found for struct `socket2::Type`
#                 --> src/gateway/icmp_proxy.rs:196
#   error[E0599]: no method `bind_device` found for `&socket2::Socket`
#                 --> src/tunnel/common.rs:384
#
# ★ 这**不是** Android 不兼容：上游 `tunnel/common.rs:382` 本身就写着
#   #[cfg(any(target_os = "android", target_os = "fuchsia", target_os = "linux"))]
#   明确要在 Android 上调用 bind_device。问题只出在依赖版本漂移。
# 带 lock 后 cargo 以它为起点，只重新解析必须变动的项，从而保持上游钉住的图。
cp "$SRC/Cargo.lock" "$STAGE/Cargo.lock"
echo "== stage 到 $STAGE（path 依赖指向 $SRC，已带入上游 Cargo.lock）"
grep -A1 '^name = "socket2"' "$STAGE/Cargo.lock" | grep version | sed 's/^/   上游钉住 socket2 /'

# ---------------------------------------------------------------- 多 target
#
# CARD-ANDROID-NET-001B 只编了 arm64-v8a（当时只有一台 arm64 物理手机）。
# CARD-ANDROID-NET-001C 要在 **x86_64 模拟器**上验证，而
#   现有两个 AVD 的 abi.type 都是 x86_64
#   ⇒ 必须在 app/androidApp/jniLibs/x86_64/ 下再放一份同名库。
#
# 为什么不改用一个 .so 走两条 ABI：Android 的 .so 不能跨 ABI 复用，
# 必须分别编译（`rustup target add x86_64-linux-android`）。
#
# 用法：
#   build-easytier-android.sh              # 两个 target 都编（默认）
#   build-easytier-android.sh --target arm64
#   build-easytier-android.sh --target x86_64
TARGETS=()
while [ $# -gt 0 ]; do
  case "$1" in
    --target)
      shift
      case "${1:-}" in
        arm64)  TARGETS+=(aarch64-linux-android:arm64-v8a) ;;
        x86_64) TARGETS+=(x86_64-linux-android:x86_64) ;;
        *) echo "FAIL: 未知 target '$1'（可选 arm64 / x86_64）" >&2; exit 1 ;;
      esac
      ;;
    *) echo "FAIL: 未知参数 '$1'" >&2; exit 1 ;;
  esac
  shift
done
[ ${#TARGETS[@]} -eq 0 ] && TARGETS=(aarch64-linux-android:arm64-v8a x86_64-linux-android:x86_64)

echo "== 目标 ABI: ${TARGETS[*]}"

echo "== 编译 cdylib（feature: tun,smoltcp,aes-gcm）"
for pair in "${TARGETS[@]}"; do
  rust_target="${pair%%:*}"
  abi="${pair##*:}"

  # 交叉 linker 必须显式指到对应 ABI —— cargo 不会自己找，
  # 留空会得到 "linker not found"（001B 踩过：$NDK 为空导致同样症状）。
  link="$LINKER_DIR/$rust_target$API_LEVEL-clang"
  [ -x "$link" ] || { echo "FAIL: 缺少交叉 linker $link" >&2; exit 1; }
  export "CARGO_TARGET_$(echo "$rust_target" | tr 'a-z-' 'A-Z_')_LINKER=$link"

  echo "-- $rust_target -> $abi"
  rustup target list --installed 2>/dev/null | grep -qx "$rust_target" \
    || { echo "FAIL: rustup 未装 target $rust_target（先跑 rustup target add $rust_target）" >&2; exit 1; }

  cargo build --manifest-path "$STAGE/Cargo.toml" --release --target "$rust_target"

  SO="$STAGE/target/$rust_target/release/libdscnet.so"
  [ -f "$SO" ] || { echo "FAIL: 未产出 $SO" >&2; exit 1; }

  # ⚠ 路径必须与 res/ 同级（amper 的模块布局是 src/ + res/，不是 AGP 的 src/main/）。
  #   放在 src/main/jniLibs 不会报错，但 .so 不会进 APK（实测：构建成功、APK 里没有）。
  DEST="$repo/app/androidApp/jniLibs/$abi"
  mkdir -p "$DEST"
  cp "$SO" "$DEST/libdscnet.so"

  echo "== 产物 $abi"
  ls -l "$DEST/libdscnet.so" | awk '{print "   大小  :",$5,"字节"}'
  echo "   sha256: $(sha256sum "$DEST/libdscnet.so" | awk '{print $1}')"
  file "$DEST/libdscnet.so" | sed 's/^/   /'
  echo "   依赖:"
  readelf -d "$DEST/libdscnet.so" 2>/dev/null | grep NEEDED | sed 's/.*\[/     /;s/\]//'
  echo "   导出的 JNI 符号:"
  nm -D --defined-only "$DEST/libdscnet.so" 2>/dev/null | grep dsc_et | awk '{print "     "$3}'
done
echo "OK"
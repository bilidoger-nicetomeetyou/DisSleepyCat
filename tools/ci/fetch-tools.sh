#!/usr/bin/env bash
# ============================================================================
# tools/ci/fetch-tools.sh —— 暂存 CI 镜像所需的**冻结**工具链
#
# 为什么需要这一步（PROJECT-001K 事实）：
#   GitHub Releases 在本网络不可达（实测：github.com 不通），
#   因此 protoc / buf 的官方 release 下载 URL 无法在镜像构建期使用。
#   改为「在有工具的机器上把二进制放进 vendor/，由 Dockerfile COPY」。
#   这样做还有一个更重要的好处：**版本由字节本身确定**，不依赖镜像里
#   某个 apt/SDK 源的可用性 —— 与 gates.yml 里 R-30 / R-22（工具链漂移）
#   的要求一致。
#
# 用法：
#   tools/ci/fetch-tools.sh            # 依次尝试各候选源，缺一个就报错
#   DSC_TOOL_DIR=/somewhere tools/ci/fetch-tools.sh
#
# 产物（全部写入 tools/ci/vendor/，该目录已由 .gitignore 精确排除）：
#   protoc                  libprotoc 36.2
#   buf                     1.73.0
#   gradle-9.5.0-bin.zip    ampler 0.13.0 要求的 Gradle 发行版
#
# 退出码：0 = 三个工具全部就位；非 0 = 有缺失（stderr 列出缺哪个）
# ============================================================================
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VENDOR="$HERE/vendor"
mkdir -p "$VENDOR"

PROTOC_VERSION=36.2
BUF_VERSION=1.73.0
GRADLE_VERSION=9.5.0

missing=()
note() { printf '  %s\n' "$*"; }
fail() { printf '  [缺失] %s\n' "$*" >&2; missing+=("$*"); }

# --- 候选源：先本地已有副本（确定性最高），再网络下载 -----------------------
candidates_protoc=(
  "${DSC_TOOL_DIR:-}/bin/protoc"
  "/tmp/opencode/dsc-tools/bin/protoc"
  "${HOME}/.local/share/dsc-tools/bin/protoc"
)
candidates_buf=(
  "${DSC_TOOL_DIR:-}/buf"
  "/tmp/opencode/dsc-tools/buf"
  "${HOME}/.local/share/dsc-tools/buf"
)
candidates_gradle=(
  "${HOME}/.gradle/wrapper/dists/gradle-${GRADLE_VERSION}-bin"/*/gradle-${GRADLE_VERSION}-bin.zip
)

echo "== 暂存冻结工具链 -> $VENDOR =="

# --- 先在候选源里找**版本精确匹配**的副本 ---------------------------------
# 版本必须精确匹配：R-22（工具链漂移）要求门禁日志里的版本可复核，
# 「大概差不多的新版」会让 PROTOC/BUF 的 --check 结果失去可比性。
find_versioned() { # find_versioned <期望的 --version 精确输出> <候选…>
  local want="$1"; shift
  local c
  for c in "$@"; do
    [ -n "$c" ] && [ -x "$c" ] || continue
    if "$c" --version 2>/dev/null | grep -qx "$want"; then printf '%s\n' "$c"; return 0; fi
  done
  return 1
}

# protoc
have="$(find_versioned "libprotoc ${PROTOC_VERSION}" "${candidates_protoc[@]}" || true)"
if [ -n "$have" ]; then
  install -m 0755 "$have" "$VENDOR/protoc"
  note "protoc: $have -> vendor/protoc ($PROTOC_VERSION)"
else
  note "protoc: 尝试从 GitHub Releases 下载（本网络通常不可达）"
  if timeout 300 curl -fsSL -o "$VENDOR/protoc.zip" \
      "https://github.com/protocolbuffers/protobuf/releases/download/v${PROTOC_VERSION}/protoc-${PROTOC_VERSION}-linux-x86_64.zip" 2>/dev/null; then
    ( cd "$VENDOR" && unzip -oq protoc.zip 'bin/protoc' && rm -f protoc.zip )
    chmod 0755 "$VENDOR/bin/protoc" && mv "$VENDOR/bin/protoc" "$VENDOR/protoc" && rmdir "$VENDOR/bin" 2>/dev/null || true
    note "protoc: 下载成功"
  else
    fail "protoc ${PROTOC_VERSION}（无可用本地副本，且 GitHub Releases 不可达）"
  fi
fi

# buf
have="$(find_versioned "${BUF_VERSION}" "${candidates_buf[@]}" || true)"
if [ -n "$have" ]; then
  install -m 0755 "$have" "$VENDOR/buf"
  note "buf: $have -> vendor/buf ($BUF_VERSION)"
else
  note "buf: 尝试从 GitHub Releases 下载"
  if timeout 600 curl -fsSL -o "$VENDOR/buf" \
      "https://github.com/bufbuild/buf/releases/download/v${BUF_VERSION}/buf-Linux-x86_64" 2>/dev/null; then
    chmod 0755 "$VENDOR/buf"; note "buf: 下载成功"
  else
    fail "buf ${BUF_VERSION}（无可用本地副本，且 GitHub Releases 不可达）"
  fi
fi

# gradle 发行版
have=""
for c in "${candidates_gradle[@]}"; do
  [ -n "$c" ] && [ -s "$c" ] || continue
  have="$c"; break
done
if [ -n "$have" ]; then
  cp -f "$have" "$VENDOR/gradle-${GRADLE_VERSION}-bin.zip"
  note "gradle: $have -> vendor/gradle-${GRADLE_VERSION}-bin.zip"
else
  note "gradle: 尝试从 services.gradle.org 下载"
  if timeout 900 curl -fsSL -o "$VENDOR/gradle-${GRADLE_VERSION}-bin.zip" \
      "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" 2>/dev/null; then
    note "gradle: 下载成功"
  else
    fail "gradle ${GRADLE_VERSION} 发行版"
  fi
fi

echo
if [ "${#missing[@]}" -eq 0 ]; then
  echo "OK：三个工具全部就位。"
  "$VENDOR/protoc" --version
  "$VENDOR/buf" --version
  ls -la "$VENDOR"
  exit 0
fi
echo "失败：缺少 ${#missing[@]} 个工具 -> ${missing[*]}" >&2
exit 1
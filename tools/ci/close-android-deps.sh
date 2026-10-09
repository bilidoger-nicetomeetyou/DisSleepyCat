#!/usr/bin/env bash
# ============================================================================
# tools/ci/close-android-deps.sh —— 自动闭环 Android 构件缺口
#
# ## 为什么需要这个脚本
#
# 本网络下 `maven.google.com`（amper 硬编码的仓库）不可达，构件靠
# `~/.m2/repository` 提供。但闭包不是一次就能算准的：
#
#   1. **版本会被冲突解析顶掉**。例如 POM 声明 `savedstate-ktx:1.2.1`，
#      而 Gradle/amper 的仲裁会选 1.4.0 —— 静态展开闭包时看不到这个提升。
#   2. **多平台变体各自算坐标**。`shared` 有 `wasmJs` 平台，
#      于是 `androidx.savedstate:savedstate-wasm-js` 也要单独取。
#   3. **amper 的 mavenLocal 要求校验和文件**，缺一个都算解析失败。
#
# 结果就是「一次跑构建 -> 差两个坐标 -> 取 -> 再跑」的往返。
# 本脚本把这个往返自动化：跑构建、解析缺口、取构件、再跑，直到成功或不再收敛。
#
# 用法:
#   tools/ci/close-android-deps.sh [--module androidApp] [--max-rounds 12]
#
# 退出码:
#   0 = 构建成功
#   1 = 未能在 max-rounds 内收敛（剩余缺口会打印）
#   2 = 环境不可用（缺少 ./kotlin 或 ~/.m2/repository）
# ============================================================================
set -uo pipefail

MODULE="androidApp"
MAX_ROUNDS=12
while [[ $# -gt 0 ]]; do
  case "$1" in
    --module) MODULE="$2"; shift 2 ;;
    --max-rounds) MAX_ROUNDS="$2"; shift 2 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$REPO"

JAVA_HOME="${JAVA_HOME:-/home/user/.jdks/temurin-26.0.2.1}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
export JAVA_TOOL_OPTIONS="-Djdk.net.hosts.file=/tmp/opencode/hosts"

[[ -x ./kotlin ]] || { echo "ERROR: 未找到 ./kotlin" >&2; exit 2; }

LOG="$(mktemp /tmp/android-build.XXXXXX.log)"

for round in $(seq 1 "$MAX_ROUNDS"); do
  echo "=========== 第 $round/$MAX_ROUNDS 轮：构建 $MODULE ==========="
  ./kotlin build -m "$MODULE" > "$LOG" 2>&1
  rc=$?

  if [[ $rc -eq 0 ]]; then
    echo "BUILD OK"
    find "$REPO" -name '*.apk' -newermt '-1 hour' 2>/dev/null | head -5
    rm -f "$LOG"
    exit 0
  fi

  # --- 解析缺口：两类线索都要抓 ---
  # a) "Unable to download checksums of file <artifact>-<ver>.[pom|module]"
  # b) "Unable to resolve dependency <g>:<a>:<v>[ -> <newv>]"
  raw="$( { grep -oE "Unable to download checksums of file [a-zA-Z0-9._-]+-[0-9][a-zA-Z0-9._-]*" "$LOG" \
              | awk '{print $NF}' | sed 's/\.\(pom\|module\)$//';
            grep -oE "Unable to resolve dependency [a-zA-Z0-9._:-]+:[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+( -> [a-zA-Z0-9._-]+)?" "$LOG" \
              | awk '{n=split($4,p,":"); v=(n==3?p[3]:""); if ($6!="") v=$6; if (v!="") print p[1]":"p[2]":"v}'; } \
           | sort -u )"

  # 从文件名反推坐标：需要 group 才能组成 GAV。闭包里已知的 group 从本地仓库反查。
  coords=""
  if [[ -n "$raw" ]]; then
    coords="$(python3 - "$raw" <<'PYEOF'
import re, sys, pathlib
repo = pathlib.Path.home()/".m2/repository"
# 建立 name-> (group, artifact, version) 索引
idx = {}
for pom in repo.rglob("*.pom"):
    rel = pom.relative_to(repo)
    parts = rel.parts
    if len(parts) < 3: continue
    version, artifact = parts[-2], parts[-3]
    group = ".".join(parts[:-3])
    idx.setdefault(f"{artifact}-{version}", f"{group}:{artifact}:{version}")
out = []
for line in sys.argv[1].splitlines():
    line = line.strip()
    if not line: continue
    if ":" in line and line.count(":") == 2:
        out.append(line)          # 已经是 GAV
    elif line in idx:
        out.append(idx[line])     # 从文件名反推（可能是新版本，索引里没有）
    else:
        # 新版本：用同名 artifact 的 group 拼出来
        stem = re.match(r"^(.*)-[0-9][0-9A-Za-z._-]*$", line)
        if stem:
            name = stem.group(1)
            for key, gav in idx.items():
                if gav.split(":")[1] == name:
                    out.append(gav.rsplit(":", 1)[0] + ":" + line[len(name)+1:])
                    break
for o in sorted(set(out)): print(o)
PYEOF
)"
  fi

  if [[ -z "$coords" ]]; then
    echo "未收敛：本轮没有解析出可取的缺口坐标。最后 25 行错误："
    tail -25 "$LOG"
    rm -f "$LOG"
    exit 1
  fi

  echo "本轮缺口（$(echo "$coords" | wc -l) 个）："
  echo "$coords" | sed 's/^/    /'

  # shellcheck disable=SC2046
  python3 tools/ci/fetch-google-maven.py --dest ~/.m2/repository --jobs 8 $coords >/dev/null 2>&1
  fr=$?
  echo "预取退出码: $fr"
done

echo "未能在 $MAX_ROUNDS 轮内收敛"
rm -f "$LOG"
exit 1
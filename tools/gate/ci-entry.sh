#!/usr/bin/env bash
# PROJECT-001B / 门禁 CI 入口（PROJECT-005 交付物 D5）
#
# 单一入口，供任意 CI 平台调用。当前仓库**尚无 CI 配置**（无 .github/ 等），
# 因此本脚本只提供"可被调用的入口 + 契约"，具体平台接线归 PROJECT-016。
#
# 契约（CI 侧必须满足）:
#   1. 只依赖本脚本的退出码：0 = 通过，非 0 = 阻断。
#   2. 不允许配置项/环境变量跳过门禁（脚本不接受 SKIP*/ALLOW* 类参数）。
#   3. 不得在 CI 侧对任何 gate 标记"允许失败"。
#   4. 缺少冻结工具链时必须失败，不得以"跳过"代替"通过"。
#      需要时用 DSC_PROTOC / DSC_BUF 指定冻结版本二进制。
#   5. 门禁日志必须完整保留（用于事后审计）。
#   6. 第 4 阶段的 Kotlin 交叉验证**不可跳过**：它是 R-10 唯一的独立实现证据。
#      CI 镜像必须提供可执行的 ./kotlin（JVM + 网络）或 DSC_KOTLIN 指定。
#
# 用法:
#   tools/gate/ci-entry.sh              全量门禁（合并门）
#   tools/gate/ci-entry.sh --with-self  全量 + 注入式自检（建议夜间/发布前）
#
# 阶段:
#   1/4 门禁全量            tools/gate/gate.sh
#   2/4 注入式自检          tools/gate/self-test.sh        （--with-self）
#   3/4 R-10 fixture 预言机 tools/contract/fixtures/verify-vectors.py --check
#   4/4 R-10 独立实现交叉验证 + 前端决策内核  ./kotlin test -m server -m frontend-core
#       + Android 外壳编译                    ./kotlin build -m androidApp  （R-31）
#
# 阶段 3 与阶段 4 是**两份独立实现**读同一份冻结 fixture：
#   3 = Python 预言机（单实现，只能发现向量被误改）
#   4 = Kotlin 实现（跨语言，能发现编码实现的系统性错误）
# 只跑阶段 3 会让 R-10 退化为形式检查，故阶段 4 fail-closed。
set -uo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"

echo "=============================================="
echo " 门禁 CI 入口（4 阶段）  $(date -u +%Y-%m-%dT%H:%M:%SZ)"
echo "=============================================="

# --- 前置：冻结工具链可用性 -----------------------------------------------
missing=0
if [[ -z "${DSC_PROTOC:-}" ]] && ! command -v protoc >/dev/null 2>&1; then
  echo "ERROR: 未找到 protoc。请安装冻结版本 (libprotoc 36.2) 或设置 DSC_PROTOC=/path/to/protoc" >&2
  missing=1
fi
if [[ -z "${DSC_BUF:-}" ]] && ! command -v buf >/dev/null 2>&1; then
  echo "ERROR: 未找到 buf。请安装冻结版本 (1.73.0) 或设置 DSC_BUF=/path/to/buf" >&2
  missing=1
fi
if [[ $missing -ne 0 ]]; then
  # fail-closed: 缺工具链时必须失败，绝不"跳过当作通过"
  echo "FAIL: 冻结工具链不可用 -> 门禁无法执行（fail-closed）" >&2
  exit 2
fi

echo "--- 阶段 1/4: 门禁全量 ---"
if ! ./tools/gate/gate.sh; then
  echo "FAIL: 存在失败门禁 -> 阻断合入" >&2
  exit 1
fi

if [[ "${1:-}" == "--with-self" ]]; then
  echo "--- 阶段 2/4: 注入式自检（证明门禁真的会 fail）"
  if ! ./tools/gate/self-test.sh; then
    echo "FAIL: 门禁自检未通过 -> 存在失效门禁，阻断合入" >&2
    exit 1
  fi
fi

echo "--- 阶段 3/4: R-10 fixture 预言机（Python，单实现）"
if ! "$PY" tools/contract/fixtures/verify-vectors.py --check; then
  echo "FAIL: R-10 fixture 不一致 -> 阻断合入" >&2
  exit 1
fi

# --- 阶段 4/4: R-10 独立实现交叉验证（fail-closed，不可跳过）-----------------
KOTLIN="${DSC_KOTLIN:-./kotlin}"
if [[ ! -x "$KOTLIN" ]]; then
  echo "ERROR: 未找到 Kotlin 运行器 '$KOTLIN'。" >&2
  echo "       阶段 4 是 R-10 唯一的跨语言独立实现证据，跳过即等于放弃该防线。" >&2
  echo "       请在 CI 镜像中提供 JVM + ./kotlin，或用 DSC_KOTLIN 指定路径。" >&2
  exit 2
fi

echo "--- 阶段 4/4: R-10 独立实现交叉验证（Kotlin vs Python 预言机）---"
if ! "$KOTLIN" test -m server; then
  echo "FAIL: Kotlin 实现与冻结 fixture 不一致 -> 阻断合入" >&2
  exit 1
fi

# 前端决策内核（PROJECT-017/006）。
#
# 与阶段 4 同为 fail-closed：契约要求的"降级不打扰用户""之后不再提示"
# 这类规则若无人执行，就会退化为注释。把它们放在 JVM 模块里，
# 使 CI 无需 Android 设备即可验证。
echo "--- 阶段 4/4: 前端决策内核（契约硬要求的可执行验证）---"
if ! "$KOTLIN" test -m frontend-core; then
  echo "FAIL: 前端决策内核违反契约硬要求 -> 阻断合入" >&2
  exit 1
fi

# --- Android 外壳编译（R-31，PROJECT-001K 启用）--------------------------------
#
# 为什么放在阶段 4 而不是新开阶段 5：它与 Kotlin 交叉验证同属
# 「需要 JVM + Android 工具链」的一类，拆分会让同一份工具链预热付两遍钱。
#
# ⚠ 这一步是本项目**唯一**能发现外壳代码缺陷的门禁。PROJECT-001K
#   首次真编译就抓到 11 个此前从未被发现的缺陷，其中两类是**环境修好后
#   才可能暴露**的：
#     1. `ForegroundHostService` 对 `HostServiceKind.serviceType`
#        （String 名字）直接调 `.toIntArray()` —— 编译期错误。
#     2. `MainActivity` 调用 `App(surfaceKind, disclosure, degradationNote,
#        onRequestPermissions)`，但 `app/shared` 的 `App()` 无参、
#        且 shared **不依赖 frontend-core**，那四个类型对它根本不可见。
#   没有这一步，这两个缺陷会一直躺到真机才炸。
#
# fail-closed：**不提供** --skip / DSC_SKIP_* 类旁路，与契约第 2 条一致。
# 缺工具链（JVM/网络不可用）时的退出码仍走 exit 2，由前面的
# `[[ ! -x "$KOTLIN" ]]` 分支负责。
echo "--- 阶段 4/4: Android 外壳编译（R-31）---"
if ! "$KOTLIN" build -m androidApp; then
  echo "FAIL: Android 外壳编译失败 -> 阻断合入" >&2
  echo "      （R-31：外壳未经编译验证不得合入；若本 runner 无法解析" >&2
  echo "       Android 构件，应修 runner，而不是跳过本步骤）" >&2
  exit 1
fi

# --- 摘要：把「子进程异常」放在最显眼的位置（PROJECT-001P / F）-----------
#
# 为什么要单列：PROJECT-001M 的间歇性 288/291 里，失败条目 detail **为空**，
# 而空 detail 恰恰是「子进程被信号杀」的典型形态 —— 被混在几百行日志里，
# 没人会注意到。PROJECT-001O 加了 SUBKILL 分类，但**没人会翻到那一行**。
#
# 所以这里把它提到摘要里：正常时是 0（一眼扫过），非 0 时第一眼就能定性。
#
# 数据来源：注入矩阵每次运行都会落一份 JSON；本函数取最近一份。
# 取不到不是错误（没跑注入矩阵时本就应有 0）—— 因此 fail-open 于**报告**，
# 但绝不 fail-open 于**退出码**：退出码语义完全未变。
subkill_summary() {
  local json="$1" sk=0 to=0
  if [[ -f "$json" ]] && command -v python3 >/dev/null 2>&1; then
    read -r sk to < <(python3 - "$json" <<'PY'
import json, sys
try:
    rows = json.load(open(sys.argv[1], encoding="utf-8"))
except Exception:
    print(0, 0); raise SystemExit
sk = sum(1 for r in rows if str(r.get("cls")) == "SUBKILL"
         or r.get("status") in ("SUBKILL", "BASELINE_SUBKILL"))
to = sum(1 for r in rows if str(r.get("cls")) == "TIMEOUT"
         or r.get("status") in ("TIMEOUT", "BASELINE_TIMEOUT"))
print(sk, to)
PY
)
  fi
  printf '%s %s' "${sk:-0}" "${to:-0}"
}

# 数据源与 self-test.sh 落盘路径一致（DSF_MATRIX_JSON）。
LAST_MATRIX_JSON="${DSF_MATRIX_JSON:-${TMPDIR:-/tmp}/dsc-matrix-latest.json}"

echo "=============================================="
echo " GATES PASS  (无豁免 / 无软失败通道)"
if [[ -f "$LAST_MATRIX_JSON" ]]; then
  read -r _sk _to <<<"$(subkill_summary "$LAST_MATRIX_JSON")"
  echo " SUBKILL=${_sk}  TIMEOUT=${_to}   <- 子进程被信号杀/超时的次数"
  if [[ "$_sk" != "0" || "$_to" != "0" ]]; then
    echo " ⚠ 非 0：这不是「规则判了 FAIL」，而是**基础设施抖动**。"
    echo "   规则: $LAST_MATRIX_JSON 的 cls/status 字段可定位到具体条目。"
  fi
else
  # 「没跑」与「跑了且是 0」是两回事，必须分开说。
  # 报 0 会让人以为检查过了。
  echo " SUBKILL=n/a  TIMEOUT=n/a   <- 本次**未跑**注入矩阵（无 --with-self）"
fi
echo "=============================================="
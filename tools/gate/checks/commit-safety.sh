#!/usr/bin/env bash
# PROJECT-001O / R-21 第 12 类守卫：提交路径的冻结面保护
#
# ## 它防的是什么（001N 的真实事故）
#
# PROJECT-001N 中，我在后台 `ci-entry.sh --with-self` 的注入矩阵
# 正在改写仓库文件时执行了 `git add -A && git commit`。
# 于是 G04 的注入变异（`default_allowed: true`）被提交进了
# `network/easytier/easytier.frozen.params.yaml` —— 一个**冻结文件**。
#
# 被三处独立机制分别抓到：GATE-03（摘要）/ GATE-04（语义）/ GATE-12（哈希）。
# 冻结机制按设计工作了，但**代价是一次提交 + 一次还原 + 一次事故复盘**。
#
# ## 为什么已有的锁不够
#
# 注入矩阵已经持有 `REPO_MUTATION` 锁（原子 mkdir + 持有者 PID 存活检查），
# 但那个锁防的是**两个注入实例互相污染**，防的是**并发**；
# 它完全不涉及「有人在注入进行期间提交」这条路径 —— 提交不是注入实例，
# 不会去抢那把锁。**锁只防并发，不防宿主在跑注入时提交。**
#
# ## 本脚本的两个模式
#
#   check     （默认，唯一模式）检查当前仓库的**暂存区**是否含冻结面漂移 /
#             注入进行中。pre-commit hook 与人手工调用都用这个模式。
#
# 行为自测在**独立脚本** commit-safety-selftest.sh 里（8 个场景），
# 由 GATE-12 的 G12-050 调用。拆成两个脚本而不是「一个脚本两种模式 + 薄封装」，
# 是因为薄封装必须自己再发一条 GATE_CHECK_RESULT，而 runner 的
# `_parse_check_result` 取的是**最后一条** —— 封装那条会把场景 id 盖掉，
# expect_assertments 就钉不住「不能偷偷删掉某个场景」了。
#
# 模式经由环境变量 `DSF_COMMIT_SAFETY_MODE` 选择，**不用命令行参数** ——
# `runner.py` 的 `chk_run_script` 只支持 `script`/`env`/`timeout`/`expect_assertions`
# 四个键，不传 argv。加参数就得改 runner，而 runner 是门禁规则的一部分
# （G12-010 冻结 `tools/gate/rules/GATE-*.yaml`），那会是一次不必要的冻结面变更。
#
# ## 依赖（约束 29：只用 git / bash / sha256sum）
#
#   git, bash 内建, sha256sum, mktemp, date, kill
# 无 jq、无 python、无第三方工具、无网络。
#
# ## 失败时给什么（约束 29：不自动修复，只给指引）
#
# 本脚本**只读**。发现问题时打印「哪一步、怎么修」并退出非零，
# 绝不代替人改文件 —— 一次自动修复就可能是一次二次事故。
set -euo pipefail

repo="${DSF_COMMIT_SAFETY_REPO:-}"
lock_file="${DSF_COMMIT_SAFETY_LOCK:-}"
mutex_dir="${DSF_COMMIT_SAFETY_MUTEX_DIR:-/tmp/dsc-mutex}"
mutex_name="REPO_MUTATION"
# 模式：argv 优先，环境变量次之，默认 check。
#
# 为什么是 argv 而不是环境变量：GATE 规则的 `env:` 是**嵌套 map**，
# 而 runner.py 的 `load_rules` 是**扁平**解析器（不支持嵌套）——
# 实测 `env: {DSF_COMMIT_SAFETY_MODE: self-test}` 会被解析成 `{}`，
# 门禁于是拿默认模式去跑、静默地测错东西（PROJECT-001O 实测踩到）。
# 门禁侧因此改用**独立脚本** commit-safety-selftest.sh（它自己发
# GATE_CHECK_RESULT），不去改门禁引擎 —— 改引擎的影响面远大于本守卫。
mode="${1:-${DSF_COMMIT_SAFETY_MODE:-check}}"

# R-37：登记每个实际执行的检查点，使「掏空检查」可被门禁发现。
# shellcheck source=tools/gate/checks/_result.sh
source "$(dirname "${BASH_SOURCE[0]}")/_result.sh"

die() { echo "$*" >&2; exit 1; }

# ---------------------------------------------------------------------------
# 模式二：check —— 检查真实仓库
# ---------------------------------------------------------------------------
run_check() {
  dsf_result_init commit-safety

  [[ -n "$repo" ]] || repo="$(git rev-parse --show-toplevel 2>/dev/null)" \
    || die "不在 git 仓库内，且未提供 DSF_COMMIT_SAFETY_REPO"
  cd "$repo"
  [[ -n "$lock_file" ]] || lock_file="framework/freeze/freeze.lock"
  [[ -f "$lock_file" ]] || die "找不到 $lock_file"

  local blocked=0
  local -a problems=()

  # --- CS1：注入进行中？ ---
  # 决策：**阻断**（不是警告）。理由见文件头 —— 在注入期间提交正是 001N 的事故形态，
  # 而陈旧锁会被自动回收（CS8 覆盖），所以阻断不会把人逼到 --no-verify。
  dsf_result_mark CS1_mutation_lock
  local lock_path="$mutex_dir/$mutex_name.lock" owner=""
  if [[ -d "$lock_path" && -f "$lock_path/pid" ]]; then
    # 读不出来就当作「没有可识别的持有者」-> 走下面的陈旧锁回收分支。
    # 这与 injection-matrix.py 自身对 OSError 的处理一致（owner = ""）。
    owner="$(tr -d '[:space:]' < "$lock_path/pid")" || owner=""
    if [[ "$owner" =~ ^[0-9]+$ ]] && kill -0 "$owner" 2>/dev/null; then
      blocked=1
      problems+=("注入矩阵 $mutex_name 正在运行（PID $owner）")
    else
      # 持有者已死 = 陈旧锁。回收它，与 injection-matrix.py 的判定一致。
      rm -rf "$lock_path"
      echo "WARN: 回收陈旧锁 $lock_path（持有者 PID ${owner:-未知} 已不存在）" >&2
    fi
  fi

  # --- CS2：暂存区的冻结文件摘要必须等于 freeze.lock ---
  # 比的是**索引**（`git show :<path>`）而不是工作树：
  # 001N 的事故是变异先进工作树、再被 `git add -A` 收进索引、最后提交。
  # 提交动作实际写入历史的正是索引内容，所以索引才是正确的比对面。
  dsf_result_mark CS2_staged_digests
  local n_entries=0
  # 索引摘要算一次，CS2 与 CS3 共用 —— 否则 CS3 会对着**已阻断**的文件
  # 再喊一遍「尚未进入索引，本次提交是安全的」，而它明明已经在索引里
  # （PROJECT-001O 端到端复刻 001N 事故时实测到的矛盾文案）。
  declare -A idx_digest=()
  while read -r want path; do
    [[ -z "${want:-}" || "${want:0:1}" == "#" ]] && continue
    [[ -z "${path:-}" ]] && continue
    n_entries=$((n_entries + 1))
    local got=""
    if got="$(git show ":$path" 2>/dev/null | sha256sum | cut -d' ' -f1)" \
       && [[ -n "$got" ]]; then
      idx_digest["$path"]="$got"
      if [[ "$got" != "$want" ]]; then
        blocked=1
        problems+=("$path 暂存区摘要不符 lock=$want 暂存=$got")
      fi
    else
      # 索引里没有这个路径（未被 git 跟踪 / 已 git rm）
      idx_digest["$path"]=""
      blocked=1
      problems+=("$path 不在 git 索引中（冻结文件缺失）")
    fi
  done < "$lock_file"
  if [[ "$n_entries" == "0" ]]; then
    blocked=1
    problems+=("$lock_file 未解析出任何条目（守卫自身失效，不能放行）")
  fi

  # --- CS3：工作树漂移只告警，不阻断 ---
  # 决策：工作树有漂移但索引干净时，**这次提交**不会污染历史，
  # 所以阻断是错的（合法 FROZEN-CHANGE 流程中该状态是瞬态的）。
  # 但它正是下一次 `git add -A` 的原料 —— 所以必须显式提醒，且不自动还原。
  dsf_result_mark CS3_worktree_drift
  local unstaged=()
  while read -r want path; do
    [[ -z "${want:-}" || "${want:0:1}" == "#" ]] && continue
    [[ -z "${path:-}" ]] && continue
    [[ -f "$path" ]] || continue
    # 索引本身就脏的（CS2 已阻断）不在这里重复告警 —— 那不是「本次提交安全」
    # 的情况，硬说安全会误导人。
    [[ "${idx_digest["$path"]:-}" == "$want" ]] || continue
    local wt
    wt="$(sha256sum "$path" | cut -d' ' -f1)"
    [[ "$wt" != "$want" ]] && unstaged+=("$path")
  done < "$lock_file"
  if [[ "${#unstaged[@]}" -gt 0 ]]; then
    echo "WARN: 以下冻结文件在工作树中与 freeze.lock 不符（本次提交不阻断）：" >&2
    printf '      - %s\n' "${unstaged[@]}" >&2
    echo "      它们尚未进入索引，因此这次提交是安全的。" >&2
    echo "      但不要随手 git add -A —— 那会把它们写进历史（PROJECT-001N 事故形态）。" >&2
    echo "      若这是有意的冻结面变更，走 FROZEN-CHANGE：" >&2
    echo "        1) framework/freeze/CHANGELOG-frozen.md 追加 CR 记录" >&2
    echo "        2) ./tools/freeze/refresh-lock.sh" >&2
    echo "        3) ./tools/gate/gate.sh" >&2
    echo "      本脚本不做自动修复（约束 29）。" >&2
  fi

  if [[ "$blocked" == "1" ]]; then
    echo "FAIL: 提交被阻断 —— 冻结面或仓库状态不安全：" >&2
    printf '  - %s\n' "${problems[@]}" >&2
    echo "" >&2
    echo "如何修：" >&2
    if [[ -n "${owner:-}" ]] && [[ " ${problems[*]} " == *"正在运行"* ]]; then
      echo "  · 注入矩阵正在运行。等它跑完（它自己会在结束时释放锁），" >&2
      echo "    然后重新 git commit。此脚本不做自动修复。" >&2
    fi
    echo "  · 若是冻结文件被意外改动：git checkout -- <该文件> 还原后重试，" >&2
    echo "    或确认这是有意的冻结面变更并走 FROZEN-CHANGE（见上）。" >&2
    echo "  · 确需绕过请用 --no-verify，但请在提交信息里写明理由。" >&2
    dsf_result_emit 1
    return 1
  fi

  echo "CS_RESULT ok: $n_entries 个冻结文件暂存区摘要一致，无注入进行中"
  dsf_result_emit 0
  return 0
}

case "$mode" in
  check) run_check ;;
  *) die "未知模式 $mode（本脚本只做 check；自测请跑 commit-safety-selftest.sh）" ;;
esac
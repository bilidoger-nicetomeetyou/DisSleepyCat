#!/usr/bin/env bash
# PROJECT-001O：commit-safety.sh 的**行为自测**（8 个场景，沙箱内真跑 git）。
#
# ## 为什么不与 commit-safety.sh 合成一个脚本的两种模式
#
# 试过「一个脚本 + 3 行封装」。行不通：runner.py 的 `_parse_check_result`
# 取的是输出里**最后一条** GATE_CHECK_RESULT。封装脚本若自己发一条，
# 就把内层那 8 个场景 id 盖掉了，G12-050 的 expect_assertions 于是钉不住
# 「不许偷偷删掉某个场景」。拆成两个各自单一职责的脚本就没这个问题 ——
# 也与既有先例一致（verify-freeze.sh 的默认模式就是门禁用的那个）。
#
# ## 这些场景防的是什么
#
# 「守卫写了但守不住」——001M 的 AH7（grep 标识符被实参满足）、
# 001N 的 AH9（子串匹配被 `if (false) x = ...` 满足）各踩过一次。
# 下面 8 个场景里，CS10 / CS11 就是被「把守卫改坏」的负向验证逼出来的：
# 它们在写出来之前并不存在。
#
# 依赖仅 git / bash / sha256sum（约束 29）。
set -uo pipefail
cd "${DSF_REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}"

# R-37：登记每个实际执行的检查点，使「掏空检查」可被门禁发现。
# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init commit-safety-selftest

GUARD="tools/gate/checks/commit-safety.sh"
[[ -f "$GUARD" ]] || { echo "FAIL: 找不到 $GUARD" >&2; exit 1; }

# —— 场景体（原 commit-safety.sh 的 run_self_test）——
# 与 commit-safety.sh 共用的常量/变量在此就地声明（两个脚本是独立的，
# 不 source 对方 —— 被测对象不该和测试代码共用实现细节）。
mutex_name="REPO_MUTATION"
out=""; rc=0; nfail=0
sandbox="$(mktemp -d)"
trap 'rm -rf "$sandbox"' EXIT

  # --- 沙箱：一个真的 git 仓库 + 一份真的 freeze.lock ---
  # 用真 git（而不是造假的目录结构）才能覆盖 `git show :<path>` 读索引的真实路径。
  git -C "$sandbox" init -q .
  mkdir -p "$sandbox/frozen" "$sandbox/framework/freeze"
  printf 'alpha\n' > "$sandbox/frozen/a.yaml"
  printf 'beta\n'  > "$sandbox/frozen/b.yaml"
  ha=""; hb=""
  ha="$(sha256sum "$sandbox/frozen/a.yaml" | cut -d' ' -f1)"
  hb="$(sha256sum "$sandbox/frozen/b.yaml" | cut -d' ' -f1)"
  {
    echo "# sandbox freeze.lock"
    echo "$ha  frozen/a.yaml"
    echo "$hb  frozen/b.yaml"
  } > "$sandbox/framework/freeze/freeze.lock"
  git -C "$sandbox" add -A

  sc_mutex="$sandbox/mutex"

  run_case() {  # run_case <标签> <期望rc> <命令...>
    local label="$1" want="$2"; shift 2
    set +e
    out="$("$@" 2>&1)"; rc=$?
    set -e
    if [[ "$rc" != "$want" ]]; then
      echo "FAIL[$label]: 期望 rc=$want 实际 rc=$rc" >&2
      echo "$out" | sed 's/^/    /' >&2
      nfail=$((nfail + 1))
      return 1
    fi
    return 0
  }

guard() {  # guard <mutex目录> [lock文件]
    DSF_COMMIT_SAFETY_REPO="$sandbox" \
    DSF_COMMIT_SAFETY_LOCK="${2:-$sandbox/framework/freeze/freeze.lock}" \
    DSF_COMMIT_SAFETY_MUTEX_DIR="$1" \
      bash "$(dirname "${BASH_SOURCE[0]}")/commit-safety.sh" check
  }

  # --- CS5 场景 1：无漂移、无锁 -> 放行 ---
  if run_case scenario_clean 0 guard "$sc_mutex"; then
    dsf_result_mark CS5_scenario_clean
  fi

  # --- CS6 场景 2：冻结文件被改**并暂存**（001N 的确切形态）-> 阻断 ---
  printf 'TAMPERED\n' > "$sandbox/frozen/a.yaml"
  git -C "$sandbox" add frozen/a.yaml
  if run_case scenario_staged_drift 1 guard "$sc_mutex"; then
    dsf_result_mark CS6_scenario_staged_drift
  fi
  # 还原
  printf 'alpha\n' > "$sandbox/frozen/a.yaml"
  git -C "$sandbox" add frozen/a.yaml

  # --- CS12 场景 2b：暂存区脏、但工作树已被还原 -> **仍必须阻断** ---
  # 这条钉住「比索引而不是比工作树」这个决定。
  # 若改比工作树，这个场景会放行 —— 而 `git commit` 写进历史的正是索引内容，
  # 也就是说：守卫会在最关键的那一刻失效。
  # 现实触发路径：编辑器自动保存还原 / 切分支后手工 checkout 文件但忘了重新 add。
  printf 'TAMPERED
' > "$sandbox/frozen/a.yaml"
  git -C "$sandbox" add frozen/a.yaml          # 索引脏
  printf 'alpha\n'    > "$sandbox/frozen/a.yaml"  # 工作树还原成 lock 值
  if run_case scenario_index_drift_worktree_clean 1 guard "$sc_mutex"; then
    dsf_result_mark CS12_scenario_index_drift_worktree_clean
  fi
  git -C "$sandbox" add frozen/a.yaml          # 索引复位

  # --- CS9 场景 3：只动非冻结文件 -> 放行（守卫不能误伤）---
  printf 'new\n' > "$sandbox/plain.txt"
  git -C "$sandbox" add plain.txt
  if run_case scenario_nonfrozen_only 0 guard "$sc_mutex"; then
    dsf_result_mark CS9_scenario_nonfrozen_only
  fi
  # 故意**不**把它移出索引：CS9 的语义就是「非冻结文件躺在索引里也必须放行」，
  # 保持该状态到本轮结束更贴近真实，也不必写清理分支
  #（旧写法里的 `|| true` 会被 W8 判为吞错误）。

  # --- CS10 场景 3b：冻结文件被移出索引（git rm --cached）-> 阻断 ---
  # 这条是 M4 变异逼出来的：`git show :<path>` 失败与「摘要不符」是两条不同分支，
  # 只测前者会让后者恒真 —— 与 001M 的 AH7 假守卫同族（两条路径只覆盖一条）。
  git -C "$sandbox" rm -q --cached frozen/b.yaml
  if run_case scenario_frozen_dropped 1 guard "$sc_mutex"; then
    dsf_result_mark CS10_scenario_frozen_dropped
  fi
  git -C "$sandbox" add frozen/b.yaml

  # --- CS7 场景 4：活着的注入实例持锁 -> 阻断 ---
  # 用本 shell 自身的 PID 作为「活着的持有者」，保证它一定活着。
  mkdir -p "$sc_mutex/$mutex_name.lock"
  echo "$$" > "$sc_mutex/$mutex_name.lock/pid"
  if run_case scenario_live_lock 1 guard "$sc_mutex"; then
    dsf_result_mark CS7_scenario_live_lock
  fi

  # --- CS8 场景 5：陈旧锁（持有者已死）-> 自动回收并放行 ---
  # 绝不能因为「锁目录还在」就永久阻断 —— 那会让人养成 --no-verify 的习惯。
  sh -c 'exit 0' &
  dead=$!
  # 只为把它回收成一个**已死**的 PID。wait 的返回值在此无关紧要，
  # 故用 if 而不是 `|| true` —— 后者会被 W8 判为吞错误。
  if ! wait "$dead" 2>/dev/null; then :; fi
  echo "$dead" > "$sc_mutex/$mutex_name.lock/pid"
  if run_case scenario_stale_lock 0 guard "$sc_mutex"; then
    # 光看退出码不够：不回收陈旧锁时退出码同样是 0（M5 变异实测漏过）。
    # 断言**锁目录真的消失了**，否则每次运行都会留垃圾，
    # 且未来某个 PID 恰好复用时会误阻断。
    if [[ -d "$sc_mutex/$mutex_name.lock" ]]; then
      echo "FAIL[scenario_stale_lock]: 陈旧锁未被回收（退出码对了但锁还在）" >&2
      nfail=$((nfail + 1))
    else
      dsf_result_mark CS8_scenario_stale_lock
    fi
  fi
  rm -rf "$sc_mutex"

  # --- CS11 场景 6：freeze.lock 解析不出任何条目 -> **阻断**（fail-closed）---
  # 这条是 M7 变异逼出来的。守卫解析不到条目时若放行，
  # 就等于「冻结面不存在 -> 一切合法」—— 那是最坏的一种放行。
  # 与约束 24（禁止建空目录假装有门禁）同一件事的两面。
  printf '# 只有注释的 freeze.lock\n' > "$sandbox/empty.lock"
  if run_case scenario_empty_lock 1 guard "$sandbox" "$sandbox/empty.lock"; then
    dsf_result_mark CS11_scenario_empty_lock
  fi

dsf_result_emit "$nfail"
exit "$nfail"

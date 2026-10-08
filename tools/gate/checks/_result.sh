#!/usr/bin/env bash
# GATE_CHECK_RESULT 结构化输出 —— R-37
#
# ## 要解决的问题
#
# `chk_run_script` 只看**退出码**。把脚本改成首行 `exit 0`，
# 门禁判 PASS —— 检查被彻底掏空，而门禁是绿的。
#
# 仅靠退出码无法区分「脚本正常跑完并通过」与「脚本被掏空后立刻成功退出」。
#
# ## 机制
#
# 脚本在**每个检查点实际执行时**登记一个断言 id，结束时输出一行：
#
# ```
# GATE_CHECK_RESULT {"check_id":"...","passed":N,"failed":M,"assertions":[...]}
# ```
#
# 门禁规则用冻结的 `expect_assertions` 比对。判定语义：
#
# | 脚本退出码 | 判定 |
# |---|---|
# | **0** | `assertions` 必须**恰好等于** `expect_assertions` |
# | 非 0 | 只要求已失败；后续检查可能被 fail-fast 跳过，`assertions` 允许是子集 |
#
# 因此可捕获三类掏空：
#
# | 掏空方式 | 为何被抓 |
# |---|---|
# | 首行加 `exit 0` | 退出码 0 但 `assertions` 为空 ≠ 期望集合 |
# | 删掉某个检查块 | 该 id 不再登记，集合缩小 |
# | 改写本文件使其输出空集合 | 集合为空 ≠ 期望集合 |
#
# ## 为什么共用一个 helper 是安全的
#
# 若本 helper 被掏空成恒输出空数组，则**全部**脚本的 `assertions` 变空，
# 与冻结期望不符 -> 门禁失败。共用不引入「单点失效仍通过」的风险。
#
# ## 用法
#
# ```bash
# source tools/gate/checks/_result.sh
# dsf_result_init <check_id>
# dsf_result_mark <assertion_id>     # 在每个检查点实际执行处调用
# dsf_result_emit <failed_count>     # 在每个退出点之前调用
# ```
#
# Python 版（脚本核心是 Python 时）：
# ```python
# ran = sorted(set(["C1"]))   # bash 层传入的 id
# ran.append("C2")
# print('GATE_CHECK_RESULT {"check_id":"...","passed":%d,"failed":%d,"assertions":[%s]}'
#       % (len(ran), len(errs), ",".join('"%s"' % x for x in ran)))
# ```

dsf_result_init() {
    DSF_CHECK_ID="$1"
    DSF_RAN=()
}

dsf_result_mark() {
    DSF_RAN+=("$1")
}

# 已登记的断言 id 数量（供脚本自检）
dsf_result_count() { printf '%d\n' "${#DSF_RAN[@]}"; }

# Python 侧可直接复用：dsf_result_json <check_id> <ran-array> <failed-count>
dsf_result_json() {
    local cid="$1" failed="$2"
    shift 2
    local -a ids=()
    if [[ "$#" -gt 0 ]]; then ids=("$@"); fi
    local ids_json
    ids_json="$(printf '%s\n' ${ids[@]+"${ids[@]}"} | "${PYTHON:-python3}" -c '
import json, sys
print(json.dumps(sorted({l.strip() for l in sys.stdin if l.strip()})))')"
    printf 'GATE_CHECK_RESULT {"check_id":"%s","passed":%d,"failed":%d,"assertions":%s}\n' \
        "$cid" "${#ids[@]}" "$failed" "$ids_json"
}

dsf_result_emit() {
    if [[ "${#DSF_RAN[@]}" -gt 0 ]]; then
        dsf_result_json "$DSF_CHECK_ID" "$1" "${DSF_RAN[@]}"
    else
        dsf_result_json "$DSF_CHECK_ID" "$1"
    fi
}
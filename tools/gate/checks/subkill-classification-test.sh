#!/usr/bin/env bash
# PROJECT-001O：B3 子进程分类负向用例的 shell 封装。
# runner.py 的 run_script 只支持 `bash <script>`，没有 run_python；
# 与 commit-safety-selftest.sh 同理由 —— 加 3 行封装好过改门禁引擎。
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
source tools/gate/checks/_result.sh
dsf_result_init subkill-classification

out="$(python3 tools/gate/checks/subkill-classification-test.py 2>&1)"
rc=$?
printf '%s\n' "$out"

# 5 条用例：自杀 SIGKILL / 正常非零退出 / 挂死超时 / 正常退出 / 自杀 SIGTERM。
# 只有全部通过才登记断言 —— 与 injection-matrix.py 的 fail-closed 口径一致。
if [[ "$rc" == "0" ]]; then
  dsf_result_mark SK1_subprocess_classification
fi
dsf_result_emit "$([[ "$rc" == "0" ]] && echo 0 || echo 1)"
exit "$rc"

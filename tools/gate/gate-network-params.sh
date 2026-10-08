#!/usr/bin/env bash
# PROJECT-001 / 门禁: EasyTier 参数与冻结文件逐键一致；禁 exit node / 子网代理 / 第二网络底座
#
# 规则来源（唯一权威）: GATE-03
# 依据: ADR-004 F-10/F-11
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-03（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-network-params.sh          单跑
#       tools/gate/gate.sh GATE-03   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-03

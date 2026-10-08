#!/usr/bin/env bash
# PROJECT-001 / 门禁: 严格对等: 无 master/primary/leader/admin 角色；无按 node_id 身份特判
#
# 规则来源（唯一权威）: GATE-08
# 依据: ADR-003 P1/P2
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-08（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-no-role-bias.sh          单跑
#       tools/gate/gate.sh GATE-08   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-08

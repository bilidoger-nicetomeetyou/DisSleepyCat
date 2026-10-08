#!/usr/bin/env bash
# PROJECT-001 / 门禁: 无账户枚举侧信道: 候选句柄不含 account_id；k-匿名下限在位
#
# 规则来源（唯一权威）: GATE-07
# 依据: ADR-002/ADR-006
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-07（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-no-identity-in-enumeration.sh          单跑
#       tools/gate/gate.sh GATE-07   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-07

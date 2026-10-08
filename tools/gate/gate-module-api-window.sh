#!/usr/bin/env bash
# PROJECT-001 / 门禁: API 窗口: framework_api 在窗口内; 窗口外拒绝不兼容化; major 走 v2
#
# 规则来源（唯一权威）: GATE-09
# 依据: ADR-010 M3/R3
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-09（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-module-api-window.sh          单跑
#       tools/gate/gate.sh GATE-09   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-09

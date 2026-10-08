#!/usr/bin/env bash
# PROJECT-001 / 门禁: 分级刻度与 account_req 映射一致; 声明式不可运行时改写; 可用性由 host 判定
#
# 规则来源（唯一权威）: GATE-10
# 依据: ADR-009 F-12/M7
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-10（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-account-req-mapping.sh          单跑
#       tools/gate/gate.sh GATE-10   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-10

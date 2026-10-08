#!/usr/bin/env bash
# PROJECT-001 / 门禁: 五级管道不可跳级: 无跨级类型引用; 帧不可明文落盘; 不确定禁止 top-1 回退
#
# 规则来源（唯一权威）: GATE-06
# 依据: ADR-002 F-08/F-09
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-06（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-pipeline-order.sh          单跑
#       tools/gate/gate.sh GATE-06   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-06

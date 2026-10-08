#!/usr/bin/env bash
# PROJECT-001 / 门禁: 信任链算法集合冻结 (ES256/Ed25519)、attestation 格式、防重放时间窗/nonce/counter、密封算法集合、Unseal 不返回明文
#
# 规则来源（唯一权威）: GATE-01
# 依据: ADR-005 F-01/F-02/F-03/F-19
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
# 新增/修改规则必须改 GATE-01（属冻结面，进 freeze.lock），
# 不得在脚本里硬写——否则门禁将无法被审查与冻结。
#
# 用法: tools/gate/gate-trust-algorithms.sh          单跑
#       tools/gate/gate.sh GATE-01   连同同组其它门禁一起跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-01

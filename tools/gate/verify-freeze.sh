#!/usr/bin/env bash
# PROJECT-001B / GATE-12 执行入口
#
# 规则来源（唯一权威）: tools/gate/rules/GATE-12.yaml
# 依据: ADR-018 (F-21) + PROJECT-000 §4.2（三层冻结的哈希层）
#
# 本脚本**不含任何规则条目**，只负责调用规则执行器。
#
# 用法: tools/gate/verify-freeze.sh          单跑
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
exec "${PYTHON:-python3}" tools/gate/runner.py --gate GATE-12
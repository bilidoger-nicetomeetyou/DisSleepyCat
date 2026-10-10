#!/usr/bin/env bash
# PROJECT-001Q / A3：停止 2 节点最小拓扑（幂等）。
set -uo pipefail
docker rm -f dsc-responder dsc-et-node-a dsc-et-node-b >/dev/null 2>&1
docker network rm dsc-minimal-2node >/dev/null 2>&1
echo "已停止（容器与网络已清理；物料保留在 \$DSC_STATE，按需手动删除）"

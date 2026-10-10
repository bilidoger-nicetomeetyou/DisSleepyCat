#!/usr/bin/env bash
# PROJECT-001Q / A4：2 节点最小拓扑的验证。
#
# ## 每一步都**据实**报告，不美化
#
# - P2P 还是 relay：从 EasyTier 自己的 `PeerConnInfo.remote_addr` 读，
#   **不**从 ping 通不通推断（ping 通只说明可达，不说明路径）。
# - 不声称 NAT 穿透：本环境**没有**对称 NAT / CGNAT 链路（见 A5）。
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-2node}"
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/topology.env"

fail=0
ok()   { echo "  [ok  ] $*"; }
bad()  { echo "  [FAIL] $*"; fail=$((fail+1)); }

echo "== 1. 虚拟 IP 是否由 node_id 确定性派生"
# 分隔符用 `|` 而不是 `:` —— node_id 形如 `dsn:...` 本身含冒号，
# 用冒号切会把字段切错（001Q 实测：切出 "014ee…:10.144.144.147"）。
for pair in "A|$DSC_NODE_A_ID|$DSC_NODE_A_IP" "B|$DSC_NODE_B_ID|$DSC_NODE_B_IP"; do
  n="${pair%%|*}"; rest="${pair#*|}"; id="${rest%%|*}"; ip="${rest#*|}"
  [[ "$ip" == 10.144.144.* ]] && ok "节点 $n 虚拟 IP $ip 在冻结网段内" \
    || bad "节点 $n 虚拟 IP $ip 不在 10.144.144.0/24"
  [[ "$id" == dsn:* ]] && ok "节点 $n node_id 形态 $id" || bad "节点 $n node_id 形态异常"
done

echo "== 2. 两端 tun0 地址"
for c in dsc-et-node-a dsc-et-node-b; do
  a="$(docker exec "$c" ip -4 -o addr show tun0 2>/dev/null | awk '{print $4}')"
  [[ -n "$a" ]] && ok "$c tun0=$a" || bad "$c 没有 tun0 地址"
done

echo "== 3. 双向连通"
docker exec dsc-et-node-a ping -c 3 -W 3 "$DSC_NODE_B_IP" >/dev/null 2>&1 \
  && ok "A -> B $DSC_NODE_B_IP 可达" || bad "A -> B 不可达"
docker exec dsc-et-node-b ping -c 3 -W 3 "$DSC_NODE_A_IP" >/dev/null 2>&1 \
  && ok "B -> A $DSC_NODE_A_IP 可达" || bad "B -> A 不可达"

echo "== 4. 连接类型（P2P 直连 vs relay）"
# 判据取自 EasyTier 自己的 PeerConnInfo.remote_addr：
# 若指向**对端容器**的地址即为直连；经第三方中继则没有这个字段。
ra="$(docker logs dsc-et-node-a 2>&1 | "$repo/network/easytier/minimal-2node/redact.sh" \
      | grep -oE 'remote_addr: Some\(Url \{ url: "[^"]+"' | tail -1 | grep -oE '"[^"]+"' | tr -d '"')"
if [[ -n "$ra" ]]; then
  # 去掉 scheme 与端口，只比对主机部分（001Q 实测：初版忘了剥 "tcp://"，
  # 于是 198.51.100.3 被判成「不是对端地址」—— 假失败）。
  host="$(printf '%s' "$ra" | sed -E 's#^[a-z]+://##; s#:[0-9]+$##')"
  if [[ "$host" =~ ^(172\.(1[6-9]|2[0-9]|3[01])\.|10\.)[0-9]+ ]]; then
    ok "直连（P2P）remote_addr=$ra —— 对端桥接/虚拟地址，非中继"
  else
    bad "remote_addr=$ra（主机部分 $host）不是预期的对端地址，需人工核查"
  fi
else
  echo "  [??] 日志里没有 remote_addr —— 无法判定连接类型（**不**猜测）"
fi

echo "== 5. 覆盖边界（据实）"
cat <<'NOTE'
  本阶段**不是** PROJECT-004 全量：
    ✗ ≥4 设备（本环境只有 1 台物理机 + 容器节点）
    ✗ 对称 NAT 打洞（本环境无对称 NAT 链路）
    ✗ CGNAT（本环境无 CGNAT 链路）
    ✗ Android 端 EasyTier（官方无 Android CLI 构建，APK 为 Tauri GUI，
      设备无 root，详见 01-easytier-2node.md §A1）
NOTE

echo
[ "$fail" -eq 0 ] && echo "PASS: 2 节点最小拓扑验证通过（覆盖范围见上）" || { echo "FAIL: $fail 项"; exit 1; }

#!/usr/bin/env bash
# PROJECT-001Q / A3：2 节点最小拓扑 —— 启动（幂等）。
#
# ## 为什么两个节点都跑在容器里
#
# EasyTier 要建 TUN 设备，TUNSETIFF 需要 CAP_NET_ADMIN。
# 本宿主用户**没有**该能力（实测 `Operation not permitted (os error 1)`），
# 而 `sudo` 需要交互口令。因此两个节点都放在容器里，各自带
# `--cap-add=NET_ADMIN --device /dev/net/tun`。
#
# 代价（如实记录）：这是「宿主内 2 容器」，**不是**「真机 + 宿主」。
# 见 A5 的覆盖边界声明。
#
# ## 为什么 IP 是身份派生的
#
# `--ipv4` 不用随手写的地址，而是 `VirtualIpDeriver.derive(node_id)` 的输出，
# 落在冻结可分配区间 `10.144.144.2-10.144.144.254`。
# 通道寻址（约束 27）要求「用 EasyTier 虚拟 IP 作为寻址」，
# 而虚拟 IP 若与 node_id 无关，那条链路就没被真正验证。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-2node}"
: "${JAVA_HOME:?请设置 JAVA_HOME（amper 自举 JDK，up.sh 用它跑身份派生）}"
IMAGE="${DSC_ET_IMAGE:-dsc-et:2.6.4}"
NET="dsc-minimal-2node"

[ -f "$STATE/deployment.env" ] || { echo "FAIL: 先跑 setup.sh（物料在 $STATE）" >&2; exit 1; }
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/identities.env"
# shellcheck source=/dev/null
. "$STATE/paths.env"

# --- 0. 幂等：先拆旧的 -------------------------------------------------------
docker rm -f dsc-et-node-a dsc-et-node-b >/dev/null 2>&1 || true
docker network rm "$NET" >/dev/null 2>&1 || true

# --- 1. 身份 -> node_id -> 虚拟 IP ------------------------------------------
# 由**真实代码路径**产出（server 的 mtls-responder --print-identity），
# 不在本脚本里另写一份派生逻辑 —— 那是第二个 oracle。
# 两个实测坑：
#  1. `VAR=v bash -c` 里数组不能内联展开 —— 数组首元素会被当成命令名执行。
#     必须经 `env` 传数组。
#  2. `Picked up JAVA_TOOL_OPTIONS: …` 由 JVM 打到 **stdout**，
#     所以 `2>/dev/null | tail -2` 会切错行。这里按形态过滤，不按行数截取。
# 输出**一行**（"<node_id> <ipv4>"）：调用方用 `read -r A B` 取两个字段，
# 而 read 只吃**第一行** —— 输出两行会让第二个字段恒为空（001Q 实测，
# 报错形态是 "FAIL:  不在冻结可分配区间"，$ip 为空）。
resolve_node() {  # resolve_node <p12> -> "<node_id> <ipv4>"（单行）
  local p12="$1" out
  out="$(env \
      JAVA_HOME="$JAVA_HOME" \
      PATH="$JAVA_HOME/bin:$PATH" \
      JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-}" \
      DSC_MTLS_IDENTITY_P12="$p12" \
      DSC_MTLS_IDENTITY_PW="$DSC_MTLS_IDENTITY_PW" \
      bash -c "cd '$repo' && ./kotlin run -m server -- mtls-responder --print-identity" \
      2>&1 | grep -E '^dsn:|^10\.144\.144\.' | paste -sd' ' - || true)"
  echo "$out"
}

read -r NODE_A_ID NODE_A_IP <<<"$(resolve_node "$DSC_MTLS_IDENTITY_P12")"
read -r NODE_B_ID NODE_B_IP <<<"$(resolve_node "$DSC_NODE_B_IDENTITY_P12")"

[[ "$NODE_A_ID" == dsn:* ]] || { echo "FAIL: 节点 A node_id 形态异常：$NODE_A_ID" >&2; exit 1; }
for ip in "$NODE_A_IP" "$NODE_B_IP"; do
  [[ "$ip" =~ ^10\.144\.144\.(2[0-9]|[3-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-4])$ ]] \
    || { echo "FAIL: $ip 不在冻结可分配区间 10.144.144.2-10.144.144.254" >&2; exit 1; }
done

echo "== 节点 A  node_id=$NODE_A_ID  ip=$NODE_A_IP"
echo "== 节点 B  node_id=$NODE_B_ID  ip=$NODE_B_IP"
umask 077
cat > "$STATE/topology.env" <<EOF
export ET_NETWORK_NAME='$ET_NETWORK_NAME'
export DSC_NODE_A_ID='$NODE_A_ID'
export DSC_NODE_A_IP='$NODE_A_IP'
export DSC_NODE_B_ID='$NODE_B_ID'
export DSC_NODE_B_IP='$NODE_B_IP'
EOF
chmod 600 "$STATE/topology.env"

# --- 2. 专用 bridge 网络（不碰宿主路由）--------------------------------------
docker network create "$NET" >/dev/null

# --- 3. 起两个节点 -----------------------------------------------------------
# secret 走**环境变量**（ET_NETWORK_SECRET），绝不上命令行（冻结参数明令）。
# 显式 `--peers`：docker bridge 不转发二层广播，EasyTier 的自动发现
# 因此不会发生（实测两节点各拿得到 tun0，但彼此 ping 100% 丢包）。
# 用容器名（bridge 内置 DNS）互相指认。
start_node() {
  local name="$1" ip="$2" peer="$3"
  docker run -d --name "$name" --network "$NET" \
    --cap-add=NET_ADMIN --device /dev/net/tun \
    -e ET_NETWORK_SECRET -e ET_NETWORK_NAME \
    -e ET_MTU=1380 -e ET_KEEPALIVE_INTERVAL=25 \
    "$IMAGE" --ipv4 "$ip" --hostname "dsc-${name##dsc-et-}" \
             --peers "tcp://$peer:11010" >/dev/null
}
start_node dsc-et-node-a "$NODE_A_IP" dsc-et-node-b
start_node dsc-et-node-b "$NODE_B_IP" dsc-et-node-a

echo "== 等待虚拟网成形（最多 60s）"
for i in $(seq 1 30); do
  a="$(docker exec dsc-et-node-a ip -4 -o addr show tun0 2>/dev/null | awk '{print $4}' | head -1)"
  b="$(docker exec dsc-et-node-b ip -4 -o addr show tun0 2>/dev/null | awk '{print $4}' | head -1)"
  if [[ -n "$a" && -n "$b" ]]; then
    echo "   A tun0=$a   B tun0=$b"
    sleep 6   # 给对等握手再一点时间
    exit 0
  fi
  sleep 2
done
echo "FAIL: 60s 内两个节点都未拿到 tun0 地址" >&2
docker logs dsc-et-node-a 2>&1 | tail -5 >&2
exit 1
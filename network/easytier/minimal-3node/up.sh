#!/usr/bin/env bash
# CARD-DIST-001：3 节点最小拓扑 —— 启动（**幂等**）。
#
# ## 幂等语义
#
# 「连跑两次不报错」的具体含义：
#   1. 不因容器/网络已存在而失败（先拆再建）
#   2. **身份与虚拟 IP 在两次之间必须完全相同** —— 它们由 p12 里的
#      node_id 确定性派生，p12 不重新生成 ⇒ IP 不变。
#      这是「幂等」的关键：若每次跑都换 IP，那不是幂等重启，是重新部署。
#
# ## 三节点角色分配（交叉，不自连）
#
# | 容器 | 网络模式 | 身份 | 职责 |
# |---|---|---|---|
# | dsc-et-node-{a,b,c} | bridge dsc-minimal-3node | 各自 p12 | EasyTier，持 tun0 与虚拟 IP |
# | dsc-responder-{a,b,c} | container:dsc-et-node-X | 节点 X | mTLS 应答，绑**自己**虚拟 IP :8443 |
# | probe（临时，见 verify-handshake.sh） | container:dsc-et-node-X | 节点 X | 客户端，只连 Y≠X |
#
# responder 必须共享该节点的 netns：bridge 容器没有 tun0，绑不了 10.144.144.x。
#
# ## 环形连法
#
# docker bridge **不转发二层广播**，自动发现不会发生（001Q 实测），
# 故 `--peers` 显式给出。A→B, B→C, C→A。
# 选环形而非全连接：环形对「关掉一个节点」有区分度（全连接下少一个仍全通，
# 环形会断成两段），正好被 verify-capacity.sh 当判据。
#
# ## ★ 关于容器权限（对卡片「容器内也保持非特权」的一处显式偏离）
#
# EasyTier 创建 TUN 设备需要 TUNSETIFF → 需要 CAP_NET_ADMIN。
# 本宿主用户**没有**该能力（001Q 实测 `Operation not permitted`），sudo 需交互口令。
# 因此用 `--cap-add=NET_ADMIN --device /dev/net/tun`：
#   - **不是** `--privileged`
#   - 只加**一项** capability
#   - 容器内进程仍为非 root（uid 保持镜像默认）
# 这是唯一可行路径，已在报告中显式记录该偏离。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"
: "${JAVA_HOME:?请设置 JAVA_HOME（amper 自举 JDK，up.sh 用它跑身份派生）}"
IMAGE="${DSC_ET_IMAGE:-dsc-et:2.6.4}"
NET="dsc-minimal-3node"
RESP_IMAGE="${DSC_RESP_IMAGE:-dsc-responder:001Q}"

[ -f "$STATE/deployment.env" ] || { echo "FAIL: 先跑 setup.sh（物料在 $STATE）" >&2; exit 1; }
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/identities.env"
# shellcheck source=/dev/null
. "$STATE/paths.env"

# --- 0. 幂等：先拆旧的 -------------------------------------------------------
docker rm -f dsc-et-node-a dsc-et-node-b dsc-et-node-c \
           dsc-responder-a dsc-responder-b dsc-responder-c >/dev/null 2>&1 || true
docker network rm "$NET" >/dev/null 2>&1 || true

# --- 1. 身份 -> node_id -> 虚拟 IP ------------------------------------------
# 由**真实代码路径**产出（mtls-responder --print-identity），不在本脚本里
# 另写一份派生逻辑 —— 那是第二个 oracle。
# 两个实测坑（沿用 001Q）：
#  1. `Picked up JAVA_TOOL_OPTIONS: …` 打在 **stdout**，按行数截取会切错行
#     ⇒ 按形态 grep 再 paste。
#  2. `read -r A B` 只吃第一行 ⇒ 必须保证输出一行。
resolve_node() {  # <p12> -> "<node_id> <ipv4>"（单行）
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
read -r NODE_C_ID NODE_C_IP <<<"$(resolve_node "$DSC_NODE_C_IDENTITY_P12")"

for pair in "A|$NODE_A_ID" "B|$NODE_B_ID" "C|$NODE_C_ID"; do
  [[ "${pair#*|}" == dsn:* ]] \
    || { echo "FAIL: 节点 ${pair%%|*} node_id 形态异常：${pair#*|}" >&2; exit 1; }
done
# 冻结可分配区间 10.144.144.2 - 10.144.144.254
for ip in "$NODE_A_IP" "$NODE_B_IP" "$NODE_C_IP"; do
  [[ "$ip" =~ ^10\.144\.144\.(2[0-9]|[3-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-4])$ ]] \
    || { echo "FAIL: $ip 不在冻结可分配区间 10.144.144.2-10.144.144.254" >&2; exit 1; }
done
# 三个虚拟 IP 必须互不相同（派生碰撞是真实风险；先在编排层拦一道给可读错误）
dupes="$(printf '%s\n%s\n%s\n' "$NODE_A_IP" "$NODE_B_IP" "$NODE_C_IP" | sort | uniq -d)"
[ -z "$dupes" ] || { echo "FAIL: 虚拟 IP 碰撞：$dupes" >&2; exit 1; }

echo "== 节点 A  node_id=$NODE_A_ID  ip=$NODE_A_IP"
echo "== 节点 B  node_id=$NODE_B_ID  ip=$NODE_B_IP"
echo "== 节点 C  node_id=$NODE_C_ID  ip=$NODE_C_IP"

# --- 2. ★ jar 挂载而非重建镜像 ----------------------------------------------
# 把**刚编译**的 server-jvm.jar 挂进 /opt/resp/libs/。
# 这样运行期字节码与源码树恒等 —— 001Q 踩过「改了代码却仍跑旧 jar」的坑
#（改了 decodeRejection，测试却跑旧字节码）。挂载从根上消除该类故障。
JAR="$repo/build/tasks/_server_jarJvm/server-jvm.jar"
[ -f "$JAR" ] || { echo "FAIL: 找不到 $JAR —— 先跑 ./kotlin build -m server" >&2; exit 1; }
JAR_SHA="$(sha256sum "$JAR" | awk '{print $1}')"
echo "== server-jvm.jar sha256=$JAR_SHA"

umask 077
cat > "$STATE/topology.env" <<EOF
export ET_NETWORK_NAME='$ET_NETWORK_NAME'
export DSC_NODE_A_ID='$NODE_A_ID'
export DSC_NODE_A_IP='$NODE_A_IP'
export DSC_NODE_B_ID='$NODE_B_ID'
export DSC_NODE_B_IP='$NODE_B_IP'
export DSC_NODE_C_ID='$NODE_C_ID'
export DSC_NODE_C_IP='$NODE_C_IP'
export DSC_SERVER_JAR_SHA256='$JAR_SHA'
export DSC_RESP_IMAGE='$RESP_IMAGE'
EOF
chmod 600 "$STATE/topology.env"

# --- 3. 专用 bridge 网络 ----------------------------------------------------
docker network create "$NET" >/dev/null

# --- 4. 起三个 EasyTier 节点（环形）-----------------------------------------
start_node() {
  local name="$1" ip="$2" peer="$3"
  docker run -d --name "$name" --network "$NET" \
    --cap-add=NET_ADMIN --device /dev/net/tun \
    -e ET_NETWORK_SECRET -e ET_NETWORK_NAME \
    -e ET_MTU=1380 -e ET_KEEPALIVE_INTERVAL=25 \
    "$IMAGE" --ipv4 "$ip" --hostname "${name#dsc-et-}" \
             --peers "tcp://$peer:11010" >/dev/null
}
start_node dsc-et-node-a "$NODE_A_IP" dsc-et-node-b
start_node dsc-et-node-b "$NODE_B_IP" dsc-et-node-c
start_node dsc-et-node-c "$NODE_C_IP" dsc-et-node-a

echo "== 等待虚拟网成形（最多 90s）"
ready=0
for i in $(seq 1 45); do
  ready=0
  for c in a b c; do
    docker exec "dsc-et-node-$c" ip -4 -o addr show tun0 >/dev/null 2>&1 && ready=$((ready+1))
  done
  [ "$ready" -eq 3 ] && break
  sleep 2
done
if [ "$ready" -ne 3 ]; then
  echo "FAIL: 90s 内未三个节点都拿到 tun0（当前 $ready/3）" >&2
  for c in a b c; do
    docker logs "dsc-et-node-$c" 2>&1 | tail -4 >&2
  done
  exit 1
fi
for c in a b c; do
  echo "   node-$c tun0=$(docker exec "dsc-et-node-$c" ip -4 -o addr show tun0 | awk '{print $4}')"
done
sleep 8   # 给对等握手再一点时间

# --- 5. 起三个服务端 responder ----------------------------------------------
start_responder() {
  local n="$1" ip="$2" trusted="$3"
  docker run -d --name "dsc-responder-$n" --network "container:dsc-et-node-$n" \
    -e "DSC_MTLS_IDENTITY_P12=/state/node-$n-identity.p12" \
    -e "DSC_MTLS_TLS_P12=/state/node-$n-tls.p12" \
    -e DSC_MTLS_IDENTITY_PW -e DSC_MTLS_TLS_PW \
    -e DSC_MTLS_TRUST_P12=/state/trust.p12 \
    -e "DSC_MTLS_TRUSTED_NODE_IDS=$trusted" \
    -v "$JAR":/opt/resp/libs/server-jvm.jar:ro \
    -v "$STATE/node-$n-identity.p12:/state/node-$n-identity.p12:ro" \
    -v "$STATE/node-$n-tls.p12:/state/node-$n-tls.p12:ro" \
    -v "$STATE/trust.p12:/state/trust.p12:ro" \
    "$RESP_IMAGE" --serve "$ip" 8443 >/dev/null
}
# 信任集合 = **另外两个**节点。本节点不在自己的信任集合里
# （沿用 001Q 的 fail-closed：空信任集合会让任何节点被拒，那是配置错误）。
start_responder a "$NODE_A_IP" "$NODE_B_ID,$NODE_C_ID"
start_responder b "$NODE_B_IP" "$NODE_A_ID,$NODE_C_ID"
start_responder c "$NODE_C_IP" "$NODE_A_ID,$NODE_B_ID"

echo "== 等待三个 responder **从对端可达**（最多 90s）"
# 判据是**从另一个节点真实 TCP 连通**，不是「进程还活着」——
# 后者无法区分「在监听」与「能被别人连上」。
reachable() { docker exec "$1" bash -c "(exec 3<>/dev/tcp/$2/8443) 2>/dev/null" >/dev/null 2>&1; }
for i in $(seq 1 45); do
  up=0
  reachable dsc-et-node-b "$NODE_A_IP" && up=$((up+1))
  reachable dsc-et-node-c "$NODE_A_IP" && up=$((up+1))
  reachable dsc-et-node-a "$NODE_B_IP" && up=$((up+1))
  reachable dsc-et-node-a "$NODE_C_IP" && up=$((up+1))
  [ "$up" -eq 4 ] && break
  sleep 2
done
for spec in "dsc-et-node-b:$NODE_A_IP" "dsc-et-node-c:$NODE_A_IP" \
            "dsc-et-node-a:$NODE_B_IP" "dsc-et-node-a:$NODE_C_IP"; do
  src="${spec%%:*}"; dst="${spec#*:}"
  if ! reachable "$src" "$dst"; then
    echo "FAIL: $src 无法 TCP 连到 $dst:8443" >&2
    docker logs "dsc-responder-a" 2>&1 | tail -10 >&2
    exit 1
  fi
  echo "   $src -> $dst:8443 可达"
done

echo "OK: 3 节点拓扑已就绪"
echo "   A $NODE_A_ID  $NODE_A_IP"
echo "   B $NODE_B_ID  $NODE_B_IP"
echo "   C $NODE_C_ID  $NODE_C_IP"
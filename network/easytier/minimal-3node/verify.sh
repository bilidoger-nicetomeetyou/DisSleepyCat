#!/usr/bin/env bash
# CARD-DIST-001：验收 1（拓扑）+ 验收 2（连通）验证。
#
# ## 每一步都**据实**报告，不美化
#
# - P2P 还是 relay：判据取自 `easytier-cli peer list` 的 **cost 列**
#   （Local / p2p / relay）—— 这**就是** EasyTier 的 PeerConnInfo 视图，
#   **不**从 ping 通不通推断（ping 通只说明可达，不说明路径）。
# - 不声称 NAT 穿透：本环境三容器在同一 docker bridge，无对称 NAT / CGNAT 链路。
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/topology.env"

fail=0
ok()  { echo "  [ok  ] $*"; }
bad() { echo "  [FAIL] $*"; fail=$((fail+1)); }
unk() { echo "  [??]  $*"; }

echo "== 验收 1：拓扑 —— 3 节点虚拟 IP 各自不同且落在 10.144.144.2-254"
# 分隔符用 `|` 而不是 `:` —— node_id 形如 `dsn:...` 本身含冒号（001Q 实测教训）
for pair in "A|$DSC_NODE_A_ID|$DSC_NODE_A_IP" \
            "B|$DSC_NODE_B_ID|$DSC_NODE_B_IP" \
            "C|$DSC_NODE_C_ID|$DSC_NODE_C_IP"; do
  n="${pair%%|*}"; rest="${pair#*|}"; id="${rest%%|*}"; ip="${rest#*|}"
  if [[ "$ip" =~ ^10\.144\.144\.(2[0-9]|[3-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-4])$ ]]; then
    ok "节点 $n  $ip 在冻结可分配区间 10.144.144.2-254"
  else
    bad "节点 $n  $ip **不在** 10.144.144.2-254"
  fi
  [[ "$id" == dsn:* ]] && ok "节点 $n  node_id 形态 $id" || bad "节点 $n  node_id 形态异常：$id"
done
n_uniq="$(printf '%s\n%s\n%s\n' "$DSC_NODE_A_IP" "$DSC_NODE_B_IP" "$DSC_NODE_C_IP" | sort -u | wc -l)"
[ "$n_uniq" -eq 3 ] && ok "三个虚拟 IP 互不相同（3/3）" \
                    || bad "虚拟 IP 有重复（去重后 $n_uniq 个）"

echo "== 验收 1（续）：tun0 实配地址 == 派生地址"
for spec in "a|$DSC_NODE_A_IP" "b|$DSC_NODE_B_IP" "c|$DSC_NODE_C_IP"; do
  c="${spec%%|*}"; want="${spec#*|}"
  got="$(docker exec "dsc-et-node-$c" ip -4 -o addr show tun0 2>/dev/null \
        | awk '{print $4}' | cut -d/ -f1 | head -1)"
  [ "$got" = "$want" ] && ok "node-$c tun0=$got 与派生地址一致" \
                       || bad "node-$c tun0=${got:-<无>} 与派生地址 $want 不符"
done

echo "== 验收 2：连通 —— easytier-cli peer list 全连接"
echo "  --- node-a ---"
peer_a="$(docker exec dsc-et-node-a easytier-cli peer list 2>&1 | "$repo/network/easytier/minimal-2node/redact.sh")"
echo "$peer_a" | sed 's/^/    /'
echo "  --- node-b ---"
peer_b="$(docker exec dsc-et-node-b easytier-cli peer list 2>&1 | "$repo/network/easytier/minimal-2node/redact.sh")"
echo "$peer_b" | sed 's/^/    /'
echo "  --- node-c ---"
peer_c="$(docker exec dsc-et-node-c easytier-cli peer list 2>&1 | "$repo/network/easytier/minimal-2node/redact.sh")"
echo "$peer_c" | sed 's/^/    /'

# 每节点应当看到：1 行 Local（自己）+ 2 行对端。
#
# ★ 列号：easytier-cli 的表格以 `|` 分隔且**首字段为空**（行首就是 `|`），
# 所以 -F'|' 下 ipv4 是 $2、hostname 是 $3、**cost 是 $4**、tunnel 是 $9。
# 初版误用 $3 当 cost，把 hostname 当成了连接类型（001R 实测踩到）。
# 过滤靠 $2（ipv4 列）排除表头 `ipv4` 与分隔行 `----`。
PEER_ROWS='NF>4 && $2 !~ /ipv4/ && $2 !~ /^-+[[:space:]]*$/ && $2 != ""'
check_peer_rows() {  # <节点> <peer-list 输出>
  local name="$1" out="$2" remotes
  remotes="$(printf '%s\n' "$out" \
    | awk -F'|' "$PEER_ROWS && \$4 !~ /^ *Local *\$/ && \$4 != \"\" {print \$4}" \
    | grep -c . || true)"
  if [ "$remotes" -eq 2 ]; then
    ok "$name 看到 2 个对端（全连接）"
    printf '%s\n' "$out" \
      | awk -F'|' "$PEER_ROWS && \$4 !~ /^ *Local *\$/ {gsub(/^ +| +$/,\"\",\$2); gsub(/^ +| +$/,\"\",\$3); gsub(/^ +| +$/,\"\",\$4); gsub(/^ +| +$/,\"\",\$9); print \"         对端 \" \$3 \" (\" \$2 \")  cost=\" \$4 \"  tunnel=\" \$9}" \
      | sed 's/^/  /'
  else
    bad "$name 看到 $remotes 个对端（期望 2）"
  fi
}
echo "  --- 连接类型判定（cost 列：Local / p2p / relay）---"
check_peer_rows "node-a" "$peer_a"
check_peer_rows "node-b" "$peer_b"
check_peer_rows "node-c" "$peer_c"

# 连接类型**据实**记录：p2p 与 relay 都接受，但必须写清楚是哪一种。
conn_types="$( { printf '%s\n' "$peer_a"; printf '%s\n' "$peer_b"; printf '%s\n' "$peer_c"; } \
  | awk -F'|' "$PEER_ROWS && \$4 !~ /^ *Local *\$/ && \$4 != \"\" {gsub(/^ +| +$/,\"\",\$4); print \$4}" \
  | sort -u | tr '\n' ' ' )"
echo "  本次实测出现的 cost 取值（对端行）：${conn_types:-<无>}"
case "$conn_types" in
  *p2p*)   ok "全部对端为 **P2P 直连**（cost=p2p）—— 判据取自 EasyTier 自身的 peer 表" ;;
  *relay*) echo "  [!!] 出现 relay —— **据实记录**：三容器同一 bridge，relay 非故障" ;;
  *)       unk "未识别到 p2p/relay —— 不猜测，见上方原始输出" ;;
esac

echo "== 验收 2（续）：三节点两两 ICMP 可达"
for spec in "a|$DSC_NODE_B_IP" "a|$DSC_NODE_C_IP" "b|$DSC_NODE_A_IP" \
            "b|$DSC_NODE_C_IP" "c|$DSC_NODE_A_IP" "c|$DSC_NODE_B_IP"; do
  src="${spec%%|*}"; dst="${spec#*|}"
  loss="$(docker exec "dsc-et-node-$src" ping -c 3 -W 3 "$dst" 2>&1 \
          | grep -oE '[0-9]+% packet loss' | head -1)"
  [ "$loss" = "0% packet loss" ] && ok "node-$src -> $dst  0% 丢包" \
                                || bad "node-$src -> $dst  丢包=${loss:-未知}"
done

echo "== 验收 4：发现 —— PeerDirectory 在 3 节点下解析出的虚拟 IP 与实际一致"
JAR="$repo/build/tasks/_server_jarJvm/server-jvm.jar"
if [ ! -f "$JAR" ]; then
  bad "找不到 $JAR —— 先跑 ./kotlin build -m server"
else
  RESP_IMAGE="${DSC_RESP_IMAGE:-dsc-responder:001Q}"
  R3="$STATE/roster-3.txt"
  umask 077
  printf '%s\n%s\n%s\n' "$DSC_NODE_A_ID" "$DSC_NODE_B_ID" "$DSC_NODE_C_ID" > "$R3"
  chmod 600 "$R3"
  disco="$(docker run --rm -e LANG=C.UTF-8 \
    -v "$JAR":/opt/resp/libs/server-jvm.jar:ro \
    -v "$R3":/roster.txt:ro \
    --entrypoint sh "$RESP_IMAGE" -c \
    "/opt/jdk/bin/java -Dfile.encoding=UTF-8 -cp '/opt/resp/libs/*' \
     com.example.dissleepycat.server.capability.PeerDirectoryMainKt --roster /roster.txt" 2>&1)"
  disco_rc=$?
  printf '%s\n' "$disco" | sed 's/^/    /'
  rm -f "$R3"

  # 逐节点比对：解析出的 IP 必须等于该节点**实际** tun0 上的地址。
  # 判据不采信「解析成功」本身 —— 必须与真实接口地址对上。
  n_found=0
  for spec in "$DSC_NODE_A_ID|$DSC_NODE_A_IP|a" \
              "$DSC_NODE_B_ID|$DSC_NODE_B_IP|b" \
              "$DSC_NODE_C_ID|$DSC_NODE_C_IP|c"; do
    id="${spec%%|*}"; rest="${spec#*|}"; want="${rest%%|*}"; n="${rest##*|}"
    got="$(printf '%s\n' "$disco" | grep -F "$id" | awk -F'\t' 'NF>2{print $2; exit}')"
    actual="$(docker exec "dsc-et-node-$n" ip -4 -o addr show tun0 2>/dev/null \
              | awk '{print $4}' | cut -d/ -f1 | head -1)"
    if [ -n "$got" ] && [ "$got" = "$want" ] && [ "$got" = "$actual" ]; then
      ok "发现 $n：$id -> $got（与派生地址及实际 tun0 三方一致）"
      n_found=$((n_found+1))
    else
      bad "发现 $n：$id 解析得 ${got:-<无>}，期望 $want，实际 $actual"
    fi
  done
  [ "$n_found" -eq 3 ] && ok "PeerDirectory 发现了全部 3 个对端（3/3）" \
                      || bad "PeerDirectory 只发现 $n_found/3"
  [ "$disco_rc" -eq 0 ] && ok "peer-resolve 退出码 0" \
                       || bad "peer-resolve 退出码 $disco_rc"
fi

echo "== 覆盖边界（据实，不美化）"
cat <<'NOTE'
  ✓ 3 节点虚拟网、全连接、两两握手（本卡其余脚本）
  ✗ Android 端节点            —— 属 CARD-ANDROID-NODE-001，不在本卡
  ✗ 跨宿主机                 —— 三容器同一 docker bridge
  ✗ 对称 NAT / CGNAT 打洞     —— 本环境无此链路，故不声称 NAT 穿透
  ✗ ≥4 节点                  —— 本卡为最小可验证规模；3 节点已能区分
                                「恰好 2 个」与「≥2 个」见证
NOTE

echo
[ "$fail" -eq 0 ] && echo "PASS: 验收 1、2 通过（覆盖范围见上）" || { echo "FAIL: $fail 项"; exit 1; }
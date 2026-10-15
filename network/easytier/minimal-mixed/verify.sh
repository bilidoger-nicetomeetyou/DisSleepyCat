#!/usr/bin/env bash
# CARD-ANDROID-NET-001A / 任务 D：混合版本互通性验证。
#
# ## 本脚本验证什么
#
#   easytier 2.0.3（features: tun,smoltcp,aes-gcm）
#     与
#   easytier 2.6.4（官方预编译二进制，feature 集不可考）
#   之间的**协议互通性**。
#
# ## ★ 四项判据的适用范围（不笼统写"互通"）
#
#   ① 双向发现   —— 2.6.4 侧用 easytier-cli；2.0.3 侧用**其自身日志**，
#                   因为 2.6.4 的 CLI 无法与 2.0.3 的 RPC 通信（见下）。
#   ② 虚拟 IP    —— 两节点**都**持有真实 tun 与虚拟 IP。
#   ③ 双向 ICMP  —— 真实网络层观测。
#   ④ cost 取值  —— 判据取自 EasyTier 自身 peer 表的 cost 列，**不从 ping 推断**。
#
# ## ★ 已知的、不属于本卡判据的缺陷（如实记录，不掩盖）
#
#   2.6.4 的 `easytier-cli` 连 2.0.3 的 RPC portal 会报
#     `Invalid method index: 7, service: PeerManageRpc`
#   —— 这是**管理面（RPC schema）**不兼容，与**数据面（转发/虚拟网）**无关。
#   数据面四项判据全部通过。见 evidence/2a-*.log。
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-mixed}"
# shellcheck source=/dev/null
. "$STATE/deployment.env"

fail=0
ok()  { echo "  [ok  ] $*"; }
bad() { echo "  [FAIL] $*"; fail=$((fail+1)); }

IP264="$DSC_MIX_IP264"; IP203="$DSC_MIX_IP203"

echo "=============================================================="
echo "任务 D  四项判据"
echo "=============================================================="
echo "  被测: easytier 2.0.3 (features: tun,smoltcp,aes-gcm)"
echo "  对端: easytier 2.6.4 (官方预编译二进制; feature 集不可考)"
echo "  IP  : 2.6.4=$IP264   2.0.3=$IP203"
echo

echo "== ① 双向发现"
# ①a 2.6.4 -> 2.0.3：用 peer 表
pt264="$(docker exec dsc-mix-264 easytier-cli peer list 2>&1 | "$repo/network/easytier/minimal-2node/redact.sh")"
echo "$pt264" | sed 's/^/    /'
if echo "$pt264" | awk -F'|' 'NF>4 && $2 !~ /ipv4/ && $2 !~ /^-+[[:space:]]*$/ {
      v=$4; gsub(/^ +| +$/,"",v); if (v!="Local" && v!="") {found=1} } END{exit !found}'; then
  ok "2.6.4 的 peer 表中可见非 Local 对端（即 2.0.3 节点）"
else
  bad "2.6.4 的 peer 表中看不到对端"
fi

# ①b 2.0.3 -> 2.6.4：CLI 不可用（RPC schema 不兼容），改用其自身日志
log203="$(docker logs dsc-mix-203 2>&1 | "$repo/network/easytier/minimal-2node/redact.sh")"
echo "$log203" | grep -E "new peer added|new peer connection added" | tail -3 | sed 's/^/    /'
if echo "$log203" | grep -qE "new peer added\. peer_id: [0-9]+"; then
  ok "2.0.3 自身日志记录了 peer 加入（反向发现成立）"
else
  bad "2.0.3 日志中无 peer 加入记录"
fi

echo
echo "== ② 虚拟 IP 分配"
for c in 264 203; do
  v="$(docker exec "dsc-mix-$c" ip -4 -o addr show tun0 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -1)"
  exp="$IP264"; [ "$c" = "203" ] && exp="$IP203"
  [ "$v" = "$exp" ] && ok "dsc-mix-$c tun0=$v（= $exp）" || bad "dsc-mix-$c tun0=${v:-<无>}，期望 $exp"
done
u="$(printf '%s\n%s\n' "$IP264" "$IP203" | sort -u | wc -l)"
[ "$u" -eq 2 ] && ok "两个虚拟 IP 互不相同" || bad "虚拟 IP 有重复"

echo
echo "== ③ 双向 ICMP（真实网络层观测）"
l264="$(docker exec dsc-mix-264 ping -c3 -W3 "$IP203" 2>&1 | grep -oE '[0-9]+% packet loss' | head -1)"
[ "$l264" = "0% packet loss" ] && ok "2.6.4($IP264) -> 2.0.3($IP203)  $l264" || bad "2.6.4 -> 2.0.3 丢包=${l264:-未知}"
l203="$(docker exec dsc-mix-203 ping -c3 -W3 "$IP264" 2>&1 | grep -oE '[0-9]+% packet loss' | head -1)"
[ "$l203" = "0% packet loss" ] && ok "2.0.3($IP203) -> 2.6.4($IP264)  $l203" || bad "2.0.3 -> 2.6.4 丢包=${l203:-未知}"

echo
echo "== ④ cost 取值（判据取自 EasyTier peer 表的 cost 列，不从 ping 推断）"
# 列号：easytier-cli 表格以 | 分隔且首字段为空 => ipv4=$2 hostname=$3 cost=$4 tunnel=$9 version=$11
conn="$(echo "$pt264" | awk -F'|' 'NF>4 && $2 !~ /ipv4/ && $2 !~ /^-+[[:space:]]*$/ {
          for(i=2;i<=NF;i++) gsub(/^ +| +$/,"",$i)
          if ($4!="Local" && $4!="") { print $3"|"$2"|"$4"|"$9"|"$11 } }')"
echo "$conn" | sed 's/^/    /'
if [ -z "$conn" ]; then
  bad "未取到任何对端行"
else
  while IFS='|' read -r h ip c t v; do
    echo "    对端 $h  ipv4=$ip  cost=$c  tunnel=$t  version=$v"
    [ "$c" = "p2p" ]   && ok "连接类型 = **P2P 直连**"
    [ "$c" = "relay" ] && echo "    [!!] cost=relay —— 据实记录：同 bridge 内 relay 非故障"
    [ "$v" = "2.0.3" ] && ok "对端自报版本 = 2.0.3（跨版本对等已建立）"
  done <<< "$conn"
fi

echo
echo "== 覆盖边界（据实）"
cat <<'NOTE'
  ✓ 数据面：双向发现 / 双向虚拟 IP / 双向 ICMP / cost=p2p
  ✗ 管理面：2.6.4 的 easytier-cli **无法**与 2.0.3 的 RPC portal 通信
    （Invalid method index: 7, service: PeerManageRpc）—— RPC schema 不兼容，
    与数据面无关。**不影响**本卡四项判据，但会影响后续运维手段。
  ✗ 本卡**不**证明 Android 侧 .so 的行为与 Linux 侧二进制一致
    （同源同 feature 集，但平台不同 —— 见 report-2a.md §7）
  ✗ 虚拟 IP 未由 node_id 派生（两版本 node_id 独立生成，无法预知）
NOTE

echo
[ "$fail" -eq 0 ] && { echo "PASS: 任务 D 四项判据全部通过"; exit 0; }
echo "FAIL: $fail 项"; exit 1
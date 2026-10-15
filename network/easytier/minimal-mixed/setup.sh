#!/usr/bin/env bash
# CARD-ANDROID-NET-001A / 任务 D：混合版本拓扑的物料准备。
#
# ## 隔离方式（与 minimal-3node 的关键区别）
#
# minimal-3node：独立 network name + 独立 secret + 独立身份，**网段共用**。
# 本卡同样如此 —— 互通性验证的前提就是两者在同一张虚拟网上。
#
# ## 虚拟 IP 不由 node_id 派生（偏离，报告中标注）
#
# 2.0.3 与 2.6.4 各自独立生成 node_id，启动前无法预知。
# 本卡判据是"能否互通"，**不要求** node_id 派生一致，
# 因此用两个固定且互不相同、落在冻结可分配区间内的地址。
set -euo pipefail

STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-mixed}"

umask 077; mkdir -p "$STATE"; chmod 700 "$STATE"

NET_NAME="dsc-mix-$(openssl rand -hex 6)"
NET_SECRET="$(openssl rand -base64 48)"
echo "$NET_SECRET" | base64 -d | wc -c | grep -qxE '([4-9][0-9]|[1-9][0-9]{2,})' \
  || { echo "FAIL: secret 熵不足" >&2; exit 1; }

# 固定、互不相同、落在 10.144.144.2-254
IP264="10.144.144.101"
IP203="10.144.144.102"
for ip in "$IP264" "$IP203"; do
  [[ "$ip" =~ ^10\.144\.144\.(2[0-9]|[3-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-4])$ ]] \
    || { echo "FAIL: $ip 越出冻结可分配区间" >&2; exit 1; }
done

# --- 2.6.4 用环境变量（它支持 ET_ 前缀）；2.0.3 **不支持**（实测）------------
# 实测：2.0.3 启动时打印 network_name="default" / network_secret=""，
#       证明 ET_NETWORK_NAME / ET_NETWORK_SECRET 在 2.0.3 上**不生效**。
#   ⇒ 2.0.3 必须用 --config-file，且该文件 0600、仓库外。
cat > "$STATE/deployment.env" <<EOF
export ET_NETWORK_NAME='$NET_NAME'
export ET_NETWORK_SECRET='$NET_SECRET'
export DSC_STATE='$STATE'
export DSC_MIX_IP264='$IP264'
export DSC_MIX_IP203='$IP203'
EOF
chmod 600 "$STATE/deployment.env"

# --- 2.0.3 的配置文件（schema 由 easytier 自 dumps 的 TOML 确认）-------------
# 顶层: hostname / ipv4 / listeners / peer
# [network_identity]: network_name / network_secret
cat > "$STATE/core203.toml" <<EOF
hostname = "mix-203"
ipv4 = "$IP203"
listeners = ["tcp://0.0.0.0:11010"]
peer = []

[network_identity]
network_name = "$NET_NAME"
network_secret = "$NET_SECRET"
EOF
chmod 600 "$STATE/core203.toml"

echo "== 网络名/secret 已生成（per-deployment，0600，不打印 secret）"
echo "== 2.0.3 配置已生成于 $STATE/core203.toml（0600，仓库外）"
echo "   IP: 2.6.4=$IP264  2.0.3=$IP203"
echo "OK"
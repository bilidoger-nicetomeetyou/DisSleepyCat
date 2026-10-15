#!/usr/bin/env bash
# CARD-ANDROID-NET-001A / 任务 D：混合版本拓扑 —— 启动（幂等）。
#
# ## 拓扑：两个节点都跑在容器里，各自持有**真实 TUN**
#
#   docker bridge dsc-mixed
#     ├─ dsc-mix-264 : 2.6.4 官方二进制（dsc-et:2.6.4，自带 easytier-core）
#     │                CAP_NET_ADMIN + /dev/net/tun → 10.144.144.101
#     └─ dsc-mix-203 : 2.0.3 本卡编译的 easytier-core（挂载进同一镜像）
#                      CAP_NET_ADMIN + /dev/net/tun → 10.144.144.102
#
# ## ★ 为什么 2.0.3 也放容器（这是本卡拓扑设计的核心决定）
#
# 最初的设想是让 2.0.3 跑**宿主进程** + `--no-tun`，靠 SOCKS5 验证。
# 实测两条都走不通：
#   1. 宿主用户无 CAP_NET_ADMIN（001Q 实测 `Operation not permitted`），
#      无法在宿主创建 TUN 设备。
#   2. `--socks5` 这个 CLI 开关**在本卡的 feature 集下不存在** ——
#      它由 `socks5` feature 携带，而卡片指定的是 `tun,smoltcp,aes-gcm`。
#      硬加 `socks5` 会让 Linux 侧与 Android 侧 feature 集不一致，
#      削弱"同一份配置"的归因价值，故不加。
#
# 改用容器后：两个节点都有**真实 tun 与虚拟 IP**，
# 于是四项判据里的**双向 ICMP 变得可验证**，且 feature 集保持不变。
#
# ## 为什么镜像可以复用
#
# `dsc-et:2.6.4` 是 Debian 12 bookworm + glibc（实测
# `/lib/x86_64-linux-gnu/libc.so.6` 存在），而本卡的 2.0.3 产物是
# 动态链接的 x86_64 ELF（`interpreter /lib64/ld-linux-x86-64.so.2`），
# 因此把二进制挂载进同一镜像即可运行，无需新拉基础镜像。
set -euo pipefail

STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-mixed}"
NET="dsc-mixed"
ET_IMAGE="${DSC_ET_IMAGE:-dsc-et:2.6.4}"
CORE203="${DSC_CORE203:?请设置 DSC_CORE203=（2.0.3 编译产物绝对路径）}"

[ -f "$STATE/deployment.env" ] || { echo "FAIL: 先跑 setup.sh" >&2; exit 1; }
# shellcheck source=/dev/null
. "$STATE/deployment.env"
[ -x "$CORE203" ] || { echo "FAIL: 2.0.3 产物不存在: $CORE203" >&2; exit 1; }

echo "== 2.0.3 产物 : $CORE203"
echo "== 2.0.3 自报版本: $("$CORE203" --version 2>&1 | head -1)"

# --- 幂等：先拆旧 -----------------------------------------------------------
docker rm -f dsc-mix-264 dsc-mix-203 >/dev/null 2>&1 || true
docker network rm "$NET" >/dev/null 2>&1 || true
sleep 1
docker network create "$NET" >/dev/null

# --- 2.6.4 节点 --------------------------------------------------------------
docker run -d --name dsc-mix-264 --network "$NET" \
  --cap-add=NET_ADMIN --device /dev/net/tun \
  -e ET_NETWORK_SECRET -e ET_NETWORK_NAME \
  -e ET_MTU=1380 -e ET_KEEPALIVE_INTERVAL=25 \
  "$ET_IMAGE" --ipv4 "$DSC_MIX_IP264" --hostname mix-264 \
           --listeners tcp://0.0.0.0:11010 \
           --peers "tcp://dsc-mix-203:11010" >/dev/null

# --- 2.0.3 节点（同镜像，挂载本卡编译的二进制 + 0600 配置）------------------
# secret 只出现在 0600 的配置文件里，**不上命令行**（避免 ps 泄漏）。
docker run -d --name dsc-mix-203 --network "$NET" \
  --cap-add=NET_ADMIN --device /dev/net/tun \
  -v "$CORE203:/opt/bin/easytier-core:ro" \
  -v "$STATE/core203.toml:/etc/easytier/core203.toml:ro" \
  --entrypoint /opt/bin/easytier-core \
  "$ET_IMAGE" --config-file /etc/easytier/core203.toml \
  --listeners tcp://0.0.0.0:11010 \
  --peers "tcp://dsc-mix-264:11010" >/dev/null

echo "== 等待两个节点取得 tun0（最多 90s）"
declare -A GOT
for i in $(seq 1 45); do
  all=1
  for c in 264 203; do
    v="$(docker exec "dsc-mix-$c" ip -4 -o addr show tun0 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -1)"
    GOT[$c]="$v"
    [ -n "$v" ] || all=0
  done
  [ "$all" -eq 1 ] && break
  sleep 2
done
for c in 264 203; do
  [ -n "${GOT[$c]}" ] \
    && echo "   dsc-mix-$c tun0=${GOT[$c]}" \
    || { echo "FAIL: dsc-mix-$c 90s 内未取得 tun0" >&2; docker logs "dsc-mix-$c" 2>&1 | tail -8 >&2; exit 1; }
done

echo "OK: 混合拓扑已就绪"
echo "   2.6.4  $DSC_MIX_IP264   dsc-mix-264"
echo "   2.0.3  $DSC_MIX_IP203   dsc-mix-203"
#!/usr/bin/env bash
# CARD-DIST-001：停止 3 节点拓扑（**幂等**）。
#
# ## 幂等语义
#
# 「连跑两次不报错」：每一步都是 `|| true` 兜底的**尽力清理**。
# 对已经不在的东西再删一次，不该是错误 —— 那会让
# 「重复执行一条清理命令」变成危险动作。
#
# ## ★ 物料默认**保留**，除非显式要求
#
# 这里有一个真实的取舍，值得写清楚：
# 删掉 $STATE 会删掉身份密钥，而 node_id 与虚拟 IP 都由它派生
# —— 删了再重建就是**全新身份**，不是重启。
# 所以默认只删运行时对象（容器/网络/临时名册），保留密钥物料；
# 需要彻底清理时显式传 --purge。
set -uo pipefail
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"
NET="dsc-minimal-3node"
PURGE=0
[ "${1:-}" = "--purge" ] && PURGE=1

echo "== 停止容器"
for c in dsc-responder-a dsc-responder-b dsc-responder-c \
         dsc-et-node-a dsc-et-node-b dsc-et-node-c; do
  # 先查存在性再删：`docker rm -f` 对不存在的容器**也返回 0**，
  # 直接用它判据会把「本来就没有」报成「已删除」——
  # 那是在日志里写下一句不成立的话（001R 实测第 2 次 down 时发现）。
  if docker ps -a --format '{{.Names}}' | grep -qx "$c"; then
    docker rm -f "$c" >/dev/null 2>&1 && echo "   已删除容器 $c" \
                                     || echo "   [warn] 删除 $c 失败"
  else
    echo "   跳过 $c（不存在）"
  fi
done

echo "== 停止网络"
if docker network rm "$NET" >/dev/null 2>&1; then
  echo "   已删除网络 $NET"
else
  echo "   跳过 $NET（不存在或仍有端点）"
fi

echo "== 清理临时名册（非密钥物料）"
for f in witness-roster.txt witness-roster-2.txt; do
  [ -f "$STATE/$f" ] && { rm -f "$STATE/$f"; echo "   已删 $f"; } || echo "   跳过 $f（不存在）"
done

echo "== 残留检查（验收 7 的判据）"
resid_c="$(docker ps -a --format '{{.Names}}' | grep -cE '^dsc-(et-node|responder)-[abc]$' || true)"
resid_n="$(docker network ls --format '{{.Name}}' | grep -cx "$NET" || true)"
echo "   残留容器: $resid_c"
echo "   残留网络: $resid_n"

if [ "$PURGE" -eq 1 ]; then
  echo "== --purge：删除密钥物料（node_id 与虚拟 IP 将随之丢失）"
  if [ -d "$STATE" ]; then
    rm -rf "$STATE" && echo "   已删除 $STATE" || echo "   删除失败：$STATE"
  else
    echo "   跳过（$STATE 不存在）"
  fi
  resid_s=0
else
  echo "== 保留密钥物料于 $STATE（node_id / 虚拟 IP 由其派生；删之即换身份）"
  resid_s=0
  [ -d "$STATE" ] || resid_s=1
fi

rc=0
[ "$resid_c" -eq 0 ] || { echo "FAIL: 仍有 $resid_c 个残留容器"; rc=1; }
[ "$resid_n" -eq 0 ] || { echo "FAIL: 仍有 $resid_n 个残留网络"; rc=1; }
[ "$resid_s" -eq 0 ] || { echo "FAIL: 状态目录状态异常"; rc=1; }

echo
[ "$rc" -eq 0 ] && echo "OK: 停止完成（幂等）" || { echo "FAIL: 有残留"; exit 1; }
exit "$rc"
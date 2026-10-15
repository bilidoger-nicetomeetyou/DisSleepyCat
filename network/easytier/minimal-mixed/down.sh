#!/usr/bin/env bash
# CARD-ANDROID-NET-001A / 任务 D：混合版本拓扑 —— 停止（幂等）。
#
# ## 物料默认**保留**（与 minimal-3node/down.sh 同取舍）
#
# 删除 $STATE 会删掉 network name 与 secret；重建即是一套全新部署。
# 且 network secret 是 per-deployment 的，删了就没法复现本次实验。
# 需要彻底清理时显式传 --purge。
set -uo pipefail
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-mixed}"
NET="dsc-mixed"
PURGE=0
[ "${1:-}" = "--purge" ] && PURGE=1

echo "== 停止容器"
for c in dsc-mix-203 dsc-mix-264; do
  # 先查存在性：docker rm -f 对不存在的容器**也返回 0**，
  # 直接用它判据会把"本来就没有"报成"已删除"（001R 实测踩过）。
  if docker ps -a --format '{{.Names}}' | grep -qx "$c"; then
    docker rm -f "$c" >/dev/null 2>&1 && echo "   已删除容器 $c" || echo "   [warn] 删除 $c 失败"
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

echo "== 残留检查"
resid_c="$(docker ps -a --format '{{.Names}}' | grep -cE '^dsc-mix-(203|264)$' || true)"
resid_n="$(docker network ls --format '{{.Name}}' | grep -cx "$NET" || true)"
echo "   残留容器: $resid_c"
echo "   残留网络: $resid_n"

if [ "$PURGE" -eq 1 ]; then
  echo "== --purge：删除物料（network secret 将不可复现）"
  [ -d "$STATE" ] && { rm -rf "$STATE" && echo "   已删除 $STATE" || echo "   删除失败"; } \
                   || echo "   跳过（$STATE 不存在）"
else
  echo "== 保留物料于 $STATE（含 0600 的 secret 与 2.0.3 配置）"
fi

rc=0
[ "$resid_c" -eq 0 ] || { echo "FAIL: 仍有 $resid_c 个残留容器"; rc=1; }
[ "$resid_n" -eq 0 ] || { echo "FAIL: 仍有 $resid_n 个残留网络"; rc=1; }
echo
[ "$rc" -eq 0 ] && { echo "OK: 停止完成（幂等）"; exit 0; }
exit 1
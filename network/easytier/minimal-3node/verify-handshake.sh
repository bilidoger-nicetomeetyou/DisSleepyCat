#!/usr/bin/env bash
# CARD-DIST-001：验收 3 —— 3 对两两组合的 mTLS 握手矩阵。
#
# ## 为什么是 6 次而不是 3 次
#
# 卡片要求「3 节点两两组合（共 3 对）」。3 个**无序**对是 {A,B} {A,C} {B,C}；
# 本脚本每个对**双向各跑一次** = 6 次。理由：mTLS 是有方向的
# （客户端持 X 身份、连 Y），只跑单向无法暴露非对称问题
# （例如某方信任集合写错，只能在「别人连它」时才显形）。
#
# ## ★ 逐字节一致的证据是**双侧**的，不是口头结论
#
# | 侧 | 取法 | 失败表现 |
# |---|---|---|
# | 客户端独立重算 | ChannelBinding.compute(...) + require(contentEquals) | 抛「通道绑定不一致」，探针非零退出 |
# | 客户端上报值 | 探针 stdout 的 channelBinding= | —— |
# | 服务端返回值 | 握手响应里的 channelBinding= | —— |
# | 服务端自己算的 | docker logs dsc-responder-X 的 binding= | —— |
#
# 前两者由客户端的 require 保证（不抛即一致）；
# 后两者由本脚本**再做一次 shell 层比对**，两侧都一致才判 PASS。
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/identities.env"
# shellcheck source=/dev/null
. "$STATE/topology.env"

fail=0; pass=0
ok()  { echo "  [ok  ] $*"; }
bad() { echo "  [FAIL] $*"; fail=$((fail+1)); }

RESP_IMAGE="${DSC_RESP_IMAGE:-dsc-responder:001Q}"
JAR="$repo/build/tasks/_server_jarJvm/server-jvm.jar"
[ -f "$JAR" ] || { echo "FAIL: 找不到 $JAR —— 先跑 ./kotlin build -m server" >&2; exit 1; }
[ -f "$STATE/trust.p12" ] || { echo "FAIL: 找不到 trust.p12 —— 先跑 setup.sh" >&2; exit 1; }

id_of()  { case "$1" in a) echo "$DSC_NODE_A_ID";; b) echo "$DSC_NODE_B_ID";; c) echo "$DSC_NODE_C_ID";; esac; }
ip_of()  { case "$1" in a) echo "$DSC_NODE_A_IP";; b) echo "$DSC_NODE_B_IP";; c) echo "$DSC_NODE_C_IP";; esac; }

# probe <src-node> <dst-ip>：在 src 的 netns 里、用 src 的身份连 dst。
# 共享 netns（--network container:dsc-et-node-$src）使探针持有 src 的
# tun0 与路由；身份走 src 的 p12。**不**自连。
#
# ★ 函数体**以 docker 为最后一条命令**：这样 `out="$(probe …)"; rc=$?`
# 拿到的是 docker 的真实退出码。初版在末尾加了 `printf '%s' "$out"`，
# 于是 $? 恒为 printf 的 0 —— 探针失败会被记成成功（001R 实测踩到）。
probe() {
  local src="$1" dst="$2"
  docker run --rm --network "container:dsc-et-node-$src" \
    -e LANG=C.UTF-8 \
    -e "DSC_MTLS_IDENTITY_P12=/state/node-$src-identity.p12" \
    -e "DSC_MTLS_TLS_P12=/state/node-$src-tls.p12" \
    -e DSC_MTLS_IDENTITY_PW -e DSC_MTLS_TLS_PW \
    -e DSC_MTLS_TRUST_P12=/state/trust.p12 \
    -e "DSC_MTLS_CLIENT_TLS_P12=/state/node-$src-tls.p12" \
    -v "$JAR":/opt/resp/libs/server-jvm.jar:ro \
    -v "$STATE/node-$src-identity.p12:/state/node-$src-identity.p12:ro" \
    -v "$STATE/node-$src-tls.p12:/state/node-$src-tls.p12:ro" \
    -v "$STATE/trust.p12:/state/trust.p12:ro" \
    --entrypoint sh "$RESP_IMAGE" -c \
      "/opt/jdk/bin/java -Dfile.encoding=UTF-8 -cp '/opt/resp/libs/*' \
       com.example.dissleepycat.server.mtls.MtlsResponderMainKt --probe '$dst' 8443" 2>&1
}

echo "== 握手矩阵：3 个无序对 × 双向 = 6 次"
for spec in "a b" "b a" "a c" "c a" "b c" "c b"; do
  set -- $spec; src="$1"; dst="$2"
  dst_ip="$(ip_of "$dst")"
  echo
  up_src=$(printf %s "$src" | tr a-z A-Z); up_dst=$(printf %s "$dst" | tr a-z A-Z)
  echo "-- $up_src -> $up_dst  (client=$(id_of "$src")  server=$(id_of "$dst") @ $dst_ip)"

  # 先记下服务端日志的行数，便于只取**本次**新增的 binding 行
  before="$(docker logs "dsc-responder-$dst" 2>&1 | wc -l)"

  out="$(probe "$src" "$dst_ip")"
  rc=$?
  binding="$(printf '%s\n' "$out" | grep -oE '^channelBinding=[0-9a-f]+' | cut -d= -f2 | head -1)"
  assigned="$(printf '%s\n' "$out" | grep -oE '^assignedNodeId=[^[:space:]]+' | cut -d= -f2 | head -1)"
  vip="$(printf '%s\n' "$out" | grep -oE '^assignedVirtualIpv4=[^[:space:]]+' | cut -d= -f2 | head -1)"
  reattest="$(printf '%s\n' "$out" | grep -oE '^requiresReattest=[^[:space:]]+' | cut -d= -f2 | head -1)"

  if [ "$rc" -ne 0 ]; then
    bad "探针退出码 $rc（非 0 = 握手失败或绑定不一致）"
    # 打**头部**而不是尾部：异常类型与原因在头部，尾部只有调用栈。
    printf '%s\n' "$out" | grep -vE '^\s+at ' | head -8 | sed 's/^/         /'
    continue
  fi
  # 客户端 require(contentEquals) 通过 => 探针能跑到打印，就是已一致。
  [ -n "$binding" ] && ok "客户端重算完成，64 字符完整值 binding=${binding:0:16}…" \
                    || { bad "客户端未输出 channelBinding"; continue; }

  # 服务端侧：取本次新增的日志行里的 binding。
  # ★ 服务端日志里的 binding 是**截断到 16 个十六进制字符**的（001Q 已如此，
  #   日志卫生考虑）。所以这里只能做**前缀比对**，不能拿它和 64 字符的
  #   完整值直接比 —— 那会永远不等，且是个**假失败**（001R 实测踩到）。
  sleep 1
  srv_binding="$(docker logs "dsc-responder-$dst" 2>&1 | tail -n +"$((before+1))" \
    | grep -oE 'binding=[0-9a-f]+' | cut -d= -f2 | tail -1)"
  if [ -z "$srv_binding" ]; then
    bad "服务端日志未出现 binding（本次新增行）"
  elif [ "$srv_binding" = "${binding:0:${#srv_binding}}" ]; then
    # 两级证据强度不同，分开陈述：
    #   ① 完整值一致 —— 客户端用自己的 exporter 重算，与**服务端线路上返回的
    #      完整值** require(contentEquals) 比对；不抛即一致（由 require 保证）。
    #   ② 前缀一致 —— 服务端**自己算**的绑定写进日志，取前 16 字符独立对照。
    ok "客户端重算值 == 服务端线路返回值（require 逐字节比对，64 字符完整值）"
    ok "服务端日志独立记录的绑定前缀一致（${#srv_binding} 字符，日志截断）"
  else
    bad "绑定前缀不一致！客户端=${binding:0:${#srv_binding}} 服务端=$srv_binding"
  fi

  # 服务端看到的客户端身份必须就是发起方的 node_id
  [ "$assigned" = "$(id_of $src)" ] \
    && ok "服务端回填 assignedNodeId=$assigned（= 客户端身份）" \
    || bad "assignedNodeId=$assigned，期望 $(id_of $src)"
  # 回填的虚拟 IP 必须由**客户端** node_id 派生（不是服务端的）
  [ "$vip" = "$(ip_of $src)" ] \
    && ok "assignedVirtualIpv4=$vip（由客户端 node_id 派生）" \
    || bad "assignedVirtualIpv4=$vip，期望 $(ip_of $src)"
  echo "         requiresReattest=${reattest:-?}（001Q 结论：attestation 未实现时如实要求重出示）"
  pass=$((pass+1))
done

echo
echo "== 握手矩阵汇总：$pass/6 通过，$fail 项失败"
if [ "$fail" -eq 0 ] && [ "$pass" -eq 6 ]; then
  echo "PASS: 3 对两两组合全部完成 mTLS 握手，绑定三输入双侧逐字节一致"
  exit 0
fi
echo "FAIL: 握手矩阵未全部通过"
exit 1
#!/usr/bin/env bash
# CARD-DIST-001：验收 6 —— 关闭任一节点后，其余两节点仍可用。
#
# ## 每次只关一个，且遍历三个（a / b / c）
#
# 卡片说「关闭**任一**节点」= 三个位置都要验。只测一个位置不能排除
# 「恰好只有某个节点被关时有影响」这种非对称故障。
#
# ## ★ 两类断言的证据强度**不同**，分开陈述
#
# | 断言 | 类型 | 能证明什么 |
# |---|---|---|
# | 其余两节点仍能 mTLS 握手 | **真实观测** | 真网络、真 TLS、真绑定 |
# | 其余两节点仍能达成仲裁 | **名册算术推导** | 用「存活=2」重跑法定数判定 |
#
# 第二条**不是**观测到「被关节点的见证真的没了」——
# 账本不联网，它无法知道节点已死。把推导说成观测就是造假。
# 但它有一个实质结论：**2 节点存活时仲裁余量恰好为 0**，
# 再掉任一节点即失去仲裁能力。这是容量上的真实发现。
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/identities.env"
# shellcheck source=/dev/null
. "$STATE/topology.env"

RESP_IMAGE="${DSC_RESP_IMAGE:-dsc-responder:001Q}"
JAR="$repo/build/tasks/_server_jarJvm/server-jvm.jar"
[ -f "$JAR" ] || { echo "FAIL: 找不到 $JAR —— 先跑 ./kotlin build -m server" >&2; exit 1; }

id_of() { case "$1" in a) echo "$DSC_NODE_A_ID";; b) echo "$DSC_NODE_B_ID";; c) echo "$DSC_NODE_C_ID";; esac; }
ip_of() { case "$1" in a) echo "$DSC_NODE_A_IP";; b) echo "$DSC_NODE_B_IP";; c) echo "$DSC_NODE_C_IP";; esac; }

probe() {
  local src="$1" dst="$2"
  docker run --rm --network "container:dsc-et-node-$src" -e LANG=C.UTF-8 \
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

fail=0
echo "== 基线：3 节点全在"
echo "   （本脚本会逐个关停再恢复；若某轮失败，恢复仍会执行）"

for victim in a b c; do
  # 算出生存集合
  alive=""
  for n in a b c; do [ "$n" != "$victim" ] && alive="$alive $n"; done
  set -- $alive; s1="$1"; s2="$2"

  echo
  uv=$(printf %s "$victim" | tr a-z A-Z); u1=$(printf %s "$s1" | tr a-z A-Z); u2=$(printf %s "$s2" | tr a-z A-Z)
  echo "== 关停节点 $uv（存活: $u1, $u2）"
  docker rm -f "dsc-et-node-$victim" "dsc-responder-$victim" >/dev/null 2>&1

  # 等存活两节点之间**真实**连通，而不是睡固定秒数。
  # 初版是 `sleep 12`，实测那次不够：探针在 Socket.connect 上失败，
  # 而同一时刻手工 ping 是通的 —— EasyTier 收敛时间不是常量。
  # 改成轮询到通为止，判据是真实 ICMP，不是时间。
  converged=0
  for i in $(seq 1 30); do
    if docker exec "dsc-et-node-$s1" ping -c1 -W2 "$(ip_of "$s2")" >/dev/null 2>&1; then
      converged=1; break
    fi
    sleep 2
  done

  remaining="$(docker ps --format '{{.Names}}' | grep -c '^dsc-et-node-' || true)"
  echo "   存活 EasyTier 节点数: $remaining（期望 2）"
  [ "$remaining" -eq 2 ] || { echo "   [FAIL] 存活节点数不是 2"; fail=$((fail+1)); }

  [ "$converged" -eq 1 ] \
    && echo "   存活两节点已连通（轮询 $((i*2))s 内收敛）" \
    || { echo "   [FAIL] 存活两节点在 60s 内未连通"; fail=$((fail+1)); }

  # --- 真实观测：存活两节点之间仍能 mTLS 握手 ---
  echo "   -- 真实观测：$u1 -> $u2 握手"
  out="$(probe "$s1" "$(ip_of "$s2")")"; rc=$?
  b1="$(printf '%s\n' "$out" | grep -oE '^channelBinding=[0-9a-f]+' | cut -d= -f2 | head -1)"
  if [ "$rc" -eq 0 ] && [ -n "$b1" ]; then
    echo "      [ok  ] 握手成功，绑定=${b1:0:16}…（客户端 require 逐字节比对通过）"
  else
    echo "      [FAIL] 握手失败 rc=$rc"
    printf '%s\n' "$out" | grep -vE '^\s+at ' | head -4 | sed 's/^/         /'
    fail=$((fail+1))
  fi

  out2="$(probe "$s2" "$(ip_of "$s1")")"; rc2=$?
  b2="$(printf '%s\n' "$out2" | grep -oE '^channelBinding=[0-9a-f]+' | cut -d= -f2 | head -1)"
  if [ "$rc2" -eq 0 ] && [ -n "$b2" ]; then
    echo "      [ok  ] 反向握手成功，绑定=${b2:0:16}…"
  else
    echo "      [FAIL] 反向握手失败 rc=$rc2"
    printf '%s\n' "$out2" | grep -vE '^\s+at ' | head -4 | sed 's/^/         /'
    fail=$((fail+1))
  fi

  # --- 名册算术推导：存活 2 节点能否达成法定数 ---
  echo "   -- 名册算术推导：存活 2 节点的仲裁"
  R2="$STATE/witness-roster-2.txt"
  umask 077; printf '%s\n%s\n' "$(id_of $s1)" "$(id_of $s2)" > "$R2"; chmod 600 "$R2"
  a_out="$(docker run --rm -e LANG=C.UTF-8 \
    -v "$JAR":/opt/resp/libs/server-jvm.jar:ro -v "$R2":/roster.txt:ro \
    --entrypoint sh "$RESP_IMAGE" -c \
    "/opt/jdk/bin/java -Dfile.encoding=UTF-8 -cp '/opt/resp/libs/*' \
     com.example.dissleepycat.server.ledger.WitnessProbeMainKt --roster /roster.txt" 2>&1)"
  a_rc=$?
  printf '%s\n' "$a_out" | sed 's/^/      /'
  w2="$(printf '%s\n' "$a_out" | grep -F 'witness/2' | grep -oE 'settled=(true|false)' | head -1 | cut -d= -f2)"
  if [ "$a_rc" -eq 0 ] && [ "$w2" = "true" ]; then
    echo "      [ok  ] 存活 2 个见证 -> settled=true（法定数恰好满足）"
    echo "      [!!] 仲裁余量恰好为 0：再掉任一节点即失去仲裁能力"
  else
    echo "      [FAIL] 存活 2 个见证 settled=${w2:-?}（期望 true），探针 rc=$a_rc"
    fail=$((fail+1))
  fi
  rm -f "$R2"

  # --- 恢复 ---
  echo "   -- 恢复节点 $uv"
  case "$victim" in
    a) p1="$DSC_NODE_A_IP"; p2="dsc-et-node-b"
       id2="$DSC_NODE_B_ID"; id3="$DSC_NODE_C_ID";;
    b) p1="$DSC_NODE_B_IP"; p2="dsc-et-node-c"
       id2="$DSC_NODE_C_ID"; id3="$DSC_NODE_A_ID";;
    c) p1="$DSC_NODE_C_IP"; p2="dsc-et-node-a"
       id2="$DSC_NODE_A_ID"; id3="$DSC_NODE_B_ID";;
  esac
  docker run -d --name "dsc-et-node-$victim" --network dsc-minimal-3node \
    --cap-add=NET_ADMIN --device /dev/net/tun \
    -e ET_NETWORK_SECRET -e ET_NETWORK_NAME \
    -e ET_MTU=1380 -e ET_KEEPALIVE_INTERVAL=25 \
    "${DSC_ET_IMAGE:-dsc-et:2.6.4}" --ipv4 "$p1" --hostname "node-$victim" \
    --peers "tcp://$p2:11010" >/dev/null
  for i in $(seq 1 30); do
    docker exec "dsc-et-node-$victim" ip -4 -o addr show tun0 >/dev/null 2>&1 && break
    sleep 2
  done
  docker run -d --name "dsc-responder-$victim" --network "container:dsc-et-node-$victim" \
    -e "DSC_MTLS_IDENTITY_P12=/state/node-$victim-identity.p12" \
    -e "DSC_MTLS_TLS_P12=/state/node-$victim-tls.p12" \
    -e DSC_MTLS_IDENTITY_PW -e DSC_MTLS_TLS_PW \
    -e DSC_MTLS_TRUST_P12=/state/trust.p12 \
    -e "DSC_MTLS_TRUSTED_NODE_IDS=$id2,$id3" \
    -v "$JAR":/opt/resp/libs/server-jvm.jar:ro \
    -v "$STATE/node-$victim-identity.p12:/state/node-$victim-identity.p12:ro" \
    -v "$STATE/node-$victim-tls.p12:/state/node-$victim-tls.p12:ro" \
    -v "$STATE/trust.p12:/state/trust.p12:ro" \
    "$RESP_IMAGE" --serve "$p1" 8443 >/dev/null
  sleep 10
  if docker exec "dsc-et-node-$s1" bash -c "(exec 3<>/dev/tcp/$p1/8443)" 2>/dev/null; then
    echo "      [ok  ] $uv 已恢复并可达"
  else
    echo "      [FAIL] $uv 恢复后仍不可达"
    fail=$((fail+1))
  fi
done

echo
echo "== 覆盖边界（据实）"
cat <<'NOTE'
  ✓ 真实观测：关停任一节点后，其余两节点双向 mTLS 握手仍成功且绑定一致
  △ 名册推导：存活 2 节点仍满足法定数（余量 0）—— 这是**推导**，
    不是观测到「被关节点的见证真的不可达」（账本不联网）
  ✗ 未验证多数派写入、拜占庭容忍、节点恢复后的账本对账
    —— 本卡为 3 节点最小规模，未实现复本同步协议
NOTE

echo
[ "$fail" -eq 0 ] && { echo "PASS: 验收 6 通过（三种关停位置均可用）"; exit 0; }
echo "FAIL: $fail 项"; exit 1
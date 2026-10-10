#!/usr/bin/env bash
# CARD-DIST-001：验收 5 —— 3 节点场景下的见证仲裁（0/1/2/3 见证）。
#
# ## ★ 范围声明（不得含糊）
#
# 本脚本验的是「**账本对已到达见证凭证的判定**」，在**真实 3 节点 node_id** 下。
# 它**不是**「真实的跨节点见证凭证交换」——
# `AppendOnlyLedger.append(witnessNodeIds)` 是内存账本，不发网络请求；
# 仓库内也不存在「谁有资格作证」的传输协议。
# 实现那个协议等于**新增协议**，超出本卡授权（验证协同，非修改协议）。
# 因此本脚本输出**不**声称「跨节点见证交换验证通过」。
#
# 见证 node_id 取自**真实拓扑**（topology.env），不是硬编码常量 ——
# 这样「3 节点」是拓扑事实，而非探针里的一个数字。
set -uo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"
# shellcheck source=/dev/null
. "$STATE/deployment.env"
# shellcheck source=/dev/null
. "$STATE/topology.env"

RESP_IMAGE="${DSC_RESP_IMAGE:-dsc-responder:001Q}"
JAR="$repo/build/tasks/_server_jarJvm/server-jvm.jar"
[ -f "$JAR" ] || { echo "FAIL: 找不到 $JAR —— 先跑 ./kotlin build -m server" >&2; exit 1; }

ROSTER="$STATE/witness-roster.txt"
umask 077
printf '%s\n%s\n%s\n' "$DSC_NODE_A_ID" "$DSC_NODE_B_ID" "$DSC_NODE_C_ID" > "$ROSTER"
chmod 600 "$ROSTER"

echo "== 名册（来自真实拓扑，0600，不含任何秘密）"
sed 's/^/   /' "$ROSTER"

echo
echo "== 仲裁探针输出"
out="$(docker run --rm -e LANG=C.UTF-8 \
  -v "$JAR":/opt/resp/libs/server-jvm.jar:ro \
  -v "$ROSTER":/roster.txt:ro \
  --entrypoint sh "$RESP_IMAGE" -c \
  "/opt/jdk/bin/java -Dfile.encoding=UTF-8 -cp '/opt/resp/libs/*' \
   com.example.dissleepycat.server.ledger.WitnessProbeMainKt --roster /roster.txt" 2>&1)"
rc=$?
printf '%s\n' "$out" | sed 's/^/   /'

echo
echo "== 判据（逐条独立复核，不只看探针的 mismatches 计数）"
# 独立复核：即便探针自称 ok，脚本也按**期望矩阵**再判一次。
# 两层判据的价值：探针与脚本是两份独立实现，不共享判定代码。
fail=0
want_line() {  # <key> <期望 settled>
  local key="$1" want="$2" got
  got="$(printf '%s\n' "$out" | grep -F "$key" | grep -oE 'settled=(true|false)' \
          | head -1 | cut -d= -f2)"
  if [ "$got" = "$want" ]; then
    echo "  [ok  ] $key  settled=$got"
  else
    echo "  [FAIL] $key  settled=${got:-<无>}，期望 $want"
    fail=$((fail+1))
  fi
}
want_line "witness/0"         false
want_line "witness/1"         false
want_line "witness/2"         true
want_line "witness/3"         true
want_line "witness/dup"       true    # [A,A,B] 去重后 2 个 —— 恰好达标
want_line "witness/dup-same"  false   # [A,A] 只有 1 个**不同**节点

echo
echo "== 法定数"
thr="$(printf '%s\n' "$out" | grep -oE 'threshold=[0-9]+' | head -1 | cut -d= -f2)"
[ "$thr" = "2" ] && echo "  [ok  ] WITNESS_THRESHOLD=$thr（冻结契约 ≥2）" \
                || { echo "  [FAIL] 阈值=$thr，期望 2"; fail=$((fail+1)); }

echo
echo "== 覆盖边界（据实）"
cat <<'NOTE'
  ✓ 在**真实 3 节点 node_id** 下，账本对 0/1/2/3 见证的 settled 判定
  ✓ 否定用例 [A,A] 证明法定数按**不同节点**计数，而非按列表长度
  ✗ **未**验证跨节点见证凭证的网络传输 —— 仓库内不存在该协议（见上方声明）
  ✗ **未**验证「谁有资格作证」—— 无签名/背书语义，只有 node_id 字符串
NOTE

echo
if [ "$fail" -eq 0 ] && [ "$rc" -eq 0 ]; then
  echo "PASS: 仲裁四种情形（0/1/2/3 见证）全部正确"
  exit 0
fi
echo "FAIL: $fail 项不符（探针退出码 $rc）"
exit 1
#!/usr/bin/env bash
# PROJECT-001 / EasyTier 拓扑校验器
#
# 两种模式:
#   static-params  只校验冻结参数与文档一致性（无需设备，可在 CI 运行）
#   live          真实拓扑验收（需要 --topology T1|T2|T3）
#
# 依据: network/easytier/rules.yaml + ADR-004。
# 注意: secret 检查**不含**任何真实 secret，只检查"是否存在 secret 泄漏形态"。
# 本脚本永不读取、不打印、不比较 secret 本身。
set -uo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"

MODE="${DSC_TOPOLOGY_MODE:-static-params}"
TOPO=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --topology) TOPO="$2"; shift 2 ;;
    --topology=*) TOPO="${1#*=}"; shift ;;
    --mode) MODE="$2"; shift 2 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

PARAMS="network/easytier/easytier.frozen.params.yaml"
RULES="network/easytier/rules.yaml"
DOC="framework/docs/PROJECT-000/03-easytier-topology.md"

# R-37：登记每个实际执行的检查点。
# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init verify-topology

fail=0
note() { echo "  [$1] $2"; }

echo "== EasyTier 拓扑校验 (mode=$MODE topo=${TOPO:-n/a}) =="

dsf_result_mark VT1_files_exist
echo "-- 文件存在性 --"
for f in "$PARAMS" "$RULES" "$DOC"; do
  if [[ -f "$f" ]]; then note ok "$f"; else note FAIL "缺失 $f"; fail=1; fi
done
if [[ $fail -ne 0 ]]; then dsf_result_emit "$fail"; exit 1; fi

dsf_result_mark VT2_frozen_params
echo "-- 冻结参数 (ADR-004 F-10/F-11) --"
expect() {
  local key="$1" want="$2"
  local got
  got="$("$PY" - "$PARAMS" "$key" <<'PYEOF'
import sys, re, pathlib
lines = pathlib.Path(sys.argv[1]).read_text(encoding='utf-8').splitlines()
key = sys.argv[2]
stack = []
for raw in lines:
    if not raw.strip() or raw.strip().startswith('#'):
        continue
    indent = len(raw) - len(raw.lstrip())
    k, _, v = raw.strip().partition(':')
    v = v.split(' #')[0].strip()
    while stack and stack[-1][0] >= indent:
        stack.pop()
    if v == '':
        stack.append((indent, k))
    else:
        prefix = '.'.join(s for _, s in stack)
        full = f'{prefix}.{k}' if prefix else k
        if full == key:
            print(v.strip('"\''))
            break
        if prefix == key:
            print(v.strip('"\''))
            break
PYEOF
)"
  if [[ "$got" == "$want" ]]; then note ok "$key = $want"; else note FAIL "$key = '${got}' 期望 '$want'"; fail=1; fi
}

expect "network.backend" "easytier"
expect "network.ipv4_pool" "10.144.144.0/24"
expect "network.virtual_ipv4_assignable" "10.144.144.2-10.144.144.254"
expect "security.mtls.required" "true"
expect "security.tunnel.encryption_required" "true"
expect "security.tunnel.application_layer_aead" "true"
expect "security.exit_node.enabled" "false"
expect "security.subnet_proxy.enabled" "false"
expect "security.secret.mode" "per-deployment"
expect "security.secret.min_entropy_bytes" "32"
expect "security.secret.default_allowed" "false"
expect "security.secret.distribution" "out-of-band-manual"
expect "nat.hole_punching" "true"
expect "nat.relay_fallback.allowed_relay_cidr" "10.144.144.0/24"
expect "application_layer.bind_cidr" "10.144.144.0/24"
expect "audit.log_payload" "false"

dsf_result_mark VT3_secret_shape_scan
echo "-- secret 泄漏形态扫描（不读取 secret 内容）--"
if grep -rInE '(network[-_]?secret|secret)[[:space:]]*[:=][[:space:]]*["'"'"']?[A-Za-z0-9+/=_-]{8,}' \
     network tools framework proto 2>/dev/null | grep -v 'rules.yaml' | grep -v 'frozen.params.yaml' >/dev/null; then
  note FAIL "发现疑似硬编码 secret"; fail=1
else
  note ok "未发现硬编码 secret 形态"
fi

dsf_result_mark VT4_topology_defined
echo "-- 拓扑定义一致性 --"
for t in T1 T2 T3; do
  if grep -q "^  $t:" "$RULES"; then note ok "拓扑 $t 已定义"; else note FAIL "拓扑 $t 缺失"; fail=1; fi
done

dsf_result_mark VT5_live_acceptance
if [[ "$MODE" == "live" ]]; then
  echo "-- live 验收 (--topology $TOPO) --"
  if [[ -z "$TOPO" ]]; then
    note FAIL "live 模式必须指定 --topology T1|T2|T3"; fail=1
  elif ! command -v easytier-cli >/dev/null 2>&1; then
    # 关键: 缺少设备/工具时 SKIPPED 并说明原因，绝不用默认值假装通过。
    note SKIP "easytier-cli 不可用 -> live 检查 SKIPPED（不得用默认值替代）"
    note SKIP "拓扑 $TOPO 的实机验收由 PROJECT-004 负责"
  else
    note SKIP "live 检查骨架就绪，实机断言由 PROJECT-004 落地"
  fi
fi

echo
dsf_result_emit "$fail"
if [[ $fail -eq 0 ]]; then
  echo "PASS: EasyTier 拓扑静态校验通过 (mode=$MODE)"
  exit 0
fi
echo "FAIL: EasyTier 拓扑校验失败"
exit 1
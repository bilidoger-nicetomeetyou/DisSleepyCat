#!/usr/bin/env bash
# PROJECT-001 / 门禁自检（--self-test）
#
# 目的: 证明门禁**真的会 fail**。
# 一个永远 PASS 的门禁比没有门禁更危险——它提供虚假安全感。
#
# 做法: 对若干条规则注入受控违例（临时修改文件），
#       断言门禁返回 FAIL，然后完整还原。
# 任何一条注入未被捕获 -> 自检失败。
set -uo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
RUNNER="tools/gate/runner.py"

pass=0
fail=0
out="$(mktemp)"

inject() {
  local file="$1" gate="$2" label="$3" mutate="$4"
  local backup rc before after
  backup="$(mktemp)"
  cp "$file" "$backup"
  before="$(sha256sum "$file" | cut -d" " -f1)"
  if ! "$PY" -c "$mutate"; then
    echo "  [ERR ] $label: 变异脚本执行失败"; cp "$backup" "$file"; rm -f "$backup"
    fail=$((fail+1)); return
  fi
  after="$(sha256sum "$file" | cut -d" " -f1)"
  # 关键: 变异未生效 -> 该自检项是假的，必须判失败而不是"通过"。
  if [[ "$before" == "$after" ]]; then
    echo "  [ERR ] $label: 变异未生效（锚点已漂移）-> 该自检项失效，判失败"
    cp "$backup" "$file"; rm -f "$backup"
    fail=$((fail+1)); return
  fi
  "$PY" "$RUNNER" --gate "$gate" >"$out" 2>&1
  rc=$?
  cp "$backup" "$file"; rm -f "$backup"
  if [[ "$rc" != "0" ]]; then
    echo "  [ok  ] $label -> 被捕获 (exit=$rc)"; pass=$((pass+1))
  else
    echo "  [FAIL] $label -> 未被捕获 (exit=0)"; fail=$((fail+1))
  fi
}

echo "== 门禁自检（注入式） =="

inject proto/account/v1/account.proto GATE-02 "注入 DeleteAccount RPC (缺席即契约)" \
"p='proto/account/v1/account.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc ResolveAccount(','  rpc DeleteAccount(A) returns (B);'+chr(10)+'  rpc ResolveAccount(',1))"

inject proto/account_state/v1/account_state.proto GATE-07 "注入 OUTCOME_BLOCKED (账户成为门槛)" \
"p='proto/account_state/v1/account_state.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  OUTCOME_ALLOWED = 1;','  OUTCOME_ALLOWED = 1;'+chr(10)+'  OUTCOME_BLOCKED = 90;',1))"

inject proto/dialog/v1/dialog.proto GATE-07 "注入 ShowDialog RPC (模态打断)" \
"p='proto/dialog/v1/dialog.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc StartDialog(','  rpc ShowDialog(A) returns (B);'+chr(10)+'  rpc StartDialog(',1))"

inject proto/storage/v1/storage.proto GATE-02 "注入 storage.Update RPC (破坏 append-only)" \
"p='proto/storage/v1/storage.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc Append(','  rpc Update(A) returns (B);'+chr(10)+'  rpc Append(',1))"

inject proto/identification/v1/identification.proto GATE-06 "注入 Top1Fallback RPC (不确定取 top-1)" \
"p='proto/identification/v1/identification.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc Identify(','  rpc Top1Fallback(A) returns (B);'+chr(10)+'  rpc Identify(',1))"

inject proto/node_capability/v1/node_capability.proto GATE-08 "注入 ROLE_MASTER (破坏节点对等)" \
"p='proto/node_capability/v1/node_capability.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  ROLE_TRANSPORT_RELAY = 5;','  ROLE_TRANSPORT_RELAY = 5;'+chr(10)+'  ROLE_MASTER = 90;',1))"

inject proto/account/v1/account.proto GATE-02 "注入 Account.node_id (硬件绑定账户)" \
"p='proto/account/v1/account.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  string derivation_alg = 6;','  string node_id = 90;'+chr(10)+'  string derivation_alg = 6;',1))"

inject proto/passive/v1/passive.proto GATE-07 "注入 passive.Notify RPC (打扰用户)" \
"p='proto/passive/v1/passive.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc ConfigurePassive(','  rpc Notify(A) returns (B);'+chr(10)+'  rpc ConfigurePassive(',1))"

inject proto/account_state/v1/account_state.proto GATE-07 "注入模态提示表面 HINT_SURFACE_DIALOG" \
"p='proto/account_state/v1/account_state.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  HINT_SURFACE_INLINE_STATUS = 3;','  HINT_SURFACE_INLINE_STATUS = 3;'+chr(10)+'  HINT_SURFACE_DIALOG = 90;',1))"

inject proto/framework/v1/framework.proto GATE-11 "破坏 reserved 尾段 (R1/R8)" \
"p='proto/framework/v1/framework.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  reserved 4 to 23;'+chr(10)+'}'+chr(10)+chr(10)+'message RotateCredentialResponse','  reserved 2 to 3;'+chr(10)+'}'+chr(10)+chr(10)+'message RotateCredentialRequest',1))"

inject network/easytier/easytier.frozen.params.yaml GATE-03 "启用 exit_node (破坏网络底座)" \
"p='network/easytier/easytier.frozen.params.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('    enabled: false                 # forbidden','    enabled: true                  # forbidden',1))"

inject network/easytier/easytier.frozen.params.yaml GATE-04 "允许默认 network-secret" \
"p='network/easytier/easytier.frozen.params.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('    default_allowed: false','    default_allowed: true',1))"

inject tools/contract/fixtures/same-person.json GATE-02 "篡改 R-10 向量期望值" \
"import json;p='tools/contract/fixtures/same-person.json';d=json.load(open(p,encoding='utf-8'));d['cases'][1]['account_id']='AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';json.dump(d,open(p,'w',encoding='utf-8'),ensure_ascii=False,indent=2)"

# --- ADR-015 L0 离线白名单（PROJECT-001F F1/E5）---
inject framework/policy/l0-offline-whitelist.yaml GATE-10 "L1 断网改为 pending (R15-C1: 账户成门槛)" \
"p='framework/policy/l0-offline-whitelist.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  default_offline_outcome: degrade_to_global_default','  default_offline_outcome: pending',1))"

inject framework/policy/l0-offline-whitelist.yaml GATE-10 "删掉一个 W3 声明 (R15-C3 非机器可判定)" \
"import re;p='framework/policy/l0-offline-whitelist.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(re.sub(r'^    w3_no_persistent_write: true\n','',s,count=1,flags=re.M))"

inject framework/policy/l0-offline-whitelist.yaml GATE-10 "允许端侧身份判定 (ADR-015 禁止项)" \
"p='framework/policy/l0-offline-whitelist.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  local_identity_decision: forbidden','  local_identity_decision: allowed',1))"

inject framework/policy/l0-offline-whitelist.yaml GATE-10 "放宽采样上限到 60 (R-18 弱网背压)" \
"p='framework/policy/l0-offline-whitelist.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('max_samples_per_minute_ceiling: 3','max_samples_per_minute_ceiling: 60',1))"

inject framework/policy/l0-offline-whitelist.yaml GATE-10 "白名单条目提升到 L1 (L1 走降级路径而非完整可用)" \
"p='framework/policy/l0-offline-whitelist.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  - prefix: ui/'+chr(10)+'    tier: L0','  - prefix: ui/'+chr(10)+'    tier: L1',1))"

# --- ADR-017 知识因子文案库（PROJECT-001F F2/F6）---
inject framework/text/dialog/zh-CN/knowledge-factors.yaml GATE-07 "混入未实测的 T2 类模板 (R17-C2)" \
"p='framework/text/dialog/zh-CN/knowledge-factors.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s+chr(10)+'  - template_id: t2_nickname_pattern'+chr(10)+'    factor_class: T2'+chr(10)+'    proximity_risk: PROXIMITY_LOW'+chr(10)+'    leak_measured: false'+chr(10)+'    entropy_bits: 15'+chr(10)+'    answer_space: open_set'+chr(10)+'    template_version: 1'+chr(10)+'    text: x'+chr(10))"

inject framework/text/dialog/zh-CN/knowledge-factors.yaml GATE-07 "active_locales 加 ja-JP (R17-C3)" \
"p='framework/text/dialog/zh-CN/knowledge-factors.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  - en'+chr(10),'  - en'+chr(10)+'  - ja-JP'+chr(10),1))"

inject framework/text/dialog/zh-CN/knowledge-factors.yaml GATE-07 "改用机器翻译兜底 (R17-C4)" \
"p='framework/text/dialog/zh-CN/knowledge-factors.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('missing_locale_fallback: skip_factor','missing_locale_fallback: machine_translation',1))"

inject framework/text/dialog/zh-CN/knowledge-factors.yaml GATE-07 "熵降到下限以下 (ADR-017 熵下限)" \
"p='framework/text/dialog/zh-CN/knowledge-factors.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('    entropy_bits: 12','    entropy_bits: 8',1))"

inject framework/text/dialog/zh-CN/knowledge-factors.yaml GATE-07 "答案空间改为固定枚举 (暴力枚举面)" \
"p='framework/text/dialog/zh-CN/knowledge-factors.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('    answer_space: open_set','    answer_space: closed_enum',1))"

inject framework/text/dialog/zh-CN/knowledge-factors.yaml GATE-07 "模板数推过 24 上限 (R17-C1)" \
"p='framework/text/dialog/zh-CN/knowledge-factors.yaml';s=open(p,encoding='utf-8').read();blk='  - template_id: t1_extra_x'+chr(10)+'    factor_class: T1'+chr(10)+'    proximity_risk: PROXIMITY_LOW'+chr(10)+'    leak_measured: false'+chr(10)+'    entropy_bits: 13'+chr(10)+'    answer_space: open_set'+chr(10)+'    template_version: 1'+chr(10)+'    text: extra'+chr(10);open(p,'w',encoding='utf-8').write(s+chr(10)+blk+blk+blk)"

inject .gitignore GATE-11 "行尾注释使 ignore 规则静默失效 (R-35 第 3 例)" \
"p='.gitignore';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('__pycache__/','__pycache__/   # 故意注入的行尾注释',1))"

rm -f "$out"
echo
echo "自检结果: pass=$pass fail=$fail"
[[ $fail -eq 0 ]] || exit 1
echo "PASS: 全部注入式自检均被门禁捕获"

#!/usr/bin/env bash
# PROJECT-001 / 门禁自检（--self-test）
#
# 目的: 证明门禁**真的会 fail**。
# 一个永远 PASS 的门禁比没有门禁更危险——它提供虚假安全感。
#
# 做法: 对若干条规则注入受控违例（临时修改文件），
#       断言门禁返回 FAIL，**且断言是「预期的那个断言编号」捕获的**，
#       然后完整还原。
# 任何一条注入未被捕获 -> 自检失败。
#
# ## 两层用例（PROJECT-001H A）
#
# | 层 | 位置 | 验证什么 |
# |---|---|---|
# | 策略级 | 本文件，人写 | 规则背后的**意图**能不能被违反 |
# | 机械级 | `injection-matrix.py`，自动反推 | 规则的**执行链路**通不通 / 会不会恒 PASS |
#
# 两者不可互相替代：机械级由规则自身参数反推，证明不了「意图对不对」；
# 策略级不可能为 287 条规则逐条手写。
#
# ## R-21 纪律
#
# - 变异未生效（锚点漂移） -> 该用例失效，判失败而不是「通过」
# - 门禁整体退出码非 0 但**预期断言编号未出现** -> 判失败
#   （否则一次注入可能被**无关**规则捕获，例如改动冻结面必然触发 G12-040，
#    这会让任何注入都"看起来被捕获"）
set -uo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
RUNNER="tools/gate/runner.py"

# 与 gate.sh 相同的工具链映射：gate.sh 内部 export 不会传回本脚本，
# 若不自映射，逐规则矩阵里的 G11-001/002/010/011 会在「变异前就 FAIL」。
[[ -n "${DSC_PROTOC:-}" ]] && export PROTOC="$DSC_PROTOC"
[[ -n "${DSC_BUF:-}" ]] && export BUF="$DSC_BUF"

pass=0
fail=0
strategy_pass=0
out="$(mktemp)"
probe_dir=""

cleanup() {
  rm -f "$out"
  [[ -n "$probe_dir" ]] && rm -rf "$probe_dir"
}
trap cleanup EXIT

# inject <file> <gate> <label> <mutate-py> [expect-rule-ids,逗号分隔]
inject() {
  local file="$1" gate="$2" label="$3" mutate="$4" expect="${5:-}"
  local backup rc before after missing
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

  # 断言必须是**预期的那几个编号**捕获的，而不只是"有东西 fail 了"。
  missing=""
  if [[ -n "$expect" ]]; then
    local IFS=','
    for id in $expect; do
      grep -q "\[FAIL\] $id\b" "$out" || missing="$missing $id"
    done
  fi

  if [[ -n "$missing" ]]; then
    echo "  [FAIL] $label -> 被捕获但**预期的断言编号未出现**:$missing（多半是别的规则捕获的）"
    fail=$((fail+1))
  elif [[ "$rc" != "0" ]]; then
    echo "  [ok  ] $label -> 被捕获 (exit=$rc${expect:+, 编号: $expect})"; pass=$((pass+1)); strategy_pass=$((strategy_pass+1))
  else
    echo "  [FAIL] $label -> 未被捕获 (exit=0)"; fail=$((fail+1))
  fi
}

# inject_new <相对路径> <gate> <label> <内容> [expect-rule-ids]
# 用于「新建一个不该存在的文件」这类变异。
# 与 inject 分开是因为它的还原语义不同（删除而非恢复内容）。
inject_new() {
  local rel="$1" gate="$2" label="$3" content="$4" expect="${5:-}"
  local rc missing
  mkdir -p "$(dirname "$rel")"
  [[ -e "$rel" ]] && { echo "  [ERR ] $label: $rel 已存在"; fail=$((fail+1)); return; }
  printf '%s' "$content" > "$rel"
  [[ -n "$(sha256sum "$rel" | cut -d' ' -f1)" ]] || { echo "  [ERR ] $label: 文件未创建"; fail=$((fail+1)); return; }
  "$PY" "$RUNNER" --gate "$gate" >"$out" 2>&1
  rc=$?
  rm -f "$rel"
  rmdir -p "$(dirname "$rel")" 2>/dev/null || true
  missing=""
  if [[ -n "$expect" ]]; then
    local IFS=','
    for id in $expect; do
      grep -q "\[FAIL\] $id\b" "$out" || missing="$missing $id"
    done
  fi
  if [[ -n "$missing" ]]; then
    echo "  [FAIL] $label -> 预期的断言编号未出现:$missing"; fail=$((fail+1))
  elif [[ "$rc" != "0" ]]; then
    echo "  [ok  ] $label -> 被捕获 (exit=$rc${expect:+, 编号: $expect})"; pass=$((pass+1)); strategy_pass=$((strategy_pass+1))
  else
    echo "  [FAIL] $label -> 未被捕获 (exit=0)"; fail=$((fail+1))
  fi
}

echo "== 门禁自检（注入式，策略级） =="

inject proto/account/v1/account.proto GATE-02 "注入 DeleteAccount RPC (缺席即契约)" \
  "p='proto/account/v1/account.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc ResolveAccount(','  rpc DeleteAccount(A) returns (B);'+chr(10)+'  rpc ResolveAccount(',1))" \
  "G02-010"

inject proto/account_state/v1/account_state.proto GATE-07 "注入 OUTCOME_BLOCKED (账户成为门槛)" \
  "p='proto/account_state/v1/account_state.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  OUTCOME_ALLOWED = 1;','  OUTCOME_ALLOWED = 1;'+chr(10)+'  OUTCOME_BLOCKED = 90;',1))" \
  "G07-030"

inject proto/dialog/v1/dialog.proto GATE-07 "注入 ShowDialog RPC (模态打断)" \
  "p='proto/dialog/v1/dialog.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc StartDialog(','  rpc ShowDialog(A) returns (B);'+chr(10)+'  rpc StartDialog(',1))" \
  "G07-002"

inject proto/storage/v1/storage.proto GATE-02 "注入 storage.Update RPC (破坏 append-only)" \
  "p='proto/storage/v1/storage.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc Append(','  rpc Update(A) returns (B);'+chr(10)+'  rpc Append(',1))"

inject proto/identification/v1/identification.proto GATE-06 "注入 Top1Fallback RPC (不确定取 top-1)" \
  "p='proto/identification/v1/identification.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc Identify(','  rpc Top1Fallback(A) returns (B);'+chr(10)+'  rpc Identify(',1))"

inject proto/node_capability/v1/node_capability.proto GATE-08 "注入 ROLE_MASTER (破坏节点对等)" \
  "p='proto/node_capability/v1/node_capability.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  ROLE_TRANSPORT_RELAY = 5;','  ROLE_TRANSPORT_RELAY = 5;'+chr(10)+'  ROLE_MASTER = 90;',1))" \
  "G08-010"

inject proto/account/v1/account.proto GATE-02 "注入 Account.node_id (硬件绑定账户)" \
  "p='proto/account/v1/account.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  string derivation_alg = 6;','  string node_id = 90;'+chr(10)+'  string derivation_alg = 6;',1))"

inject proto/passive/v1/passive.proto GATE-07 "注入 passive.Notify RPC (打扰用户)" \
  "p='proto/passive/v1/passive.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  rpc ConfigurePassive(','  rpc Notify(A) returns (B);'+chr(10)+'  rpc ConfigurePassive(',1))"

inject proto/account_state/v1/account_state.proto GATE-07 "注入模态提示表面 HINT_SURFACE_DIALOG" \
  "p='proto/account_state/v1/account_state.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  HINT_SURFACE_INLINE_STATUS = 3;','  HINT_SURFACE_INLINE_STATUS = 3;'+chr(10)+'  HINT_SURFACE_DIALOG = 90;',1))"

inject proto/framework/v1/framework.proto GATE-11 "破坏 reserved 尾段 (R1/R8)" \
  "p='proto/framework/v1/framework.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  reserved 4 to 23;'+chr(10)+'}'+chr(10)+chr(10)+'message RotateCredentialResponse','  reserved 2 to 3;'+chr(10)+'}'+chr(10)+chr(10)+'message RotateCredentialRequest',1))"

inject network/easytier/easytier.frozen.params.yaml GATE-03 "启用 exit_node (破坏网络底座)" \
  "p='network/easytier/easytier.frozen.params.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('    enabled: false                 # forbidden','    enabled: true                  # forbidden',1))" \
  "G03-007"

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

# --- R-35（配置注释吞掉规则）---
inject .gitignore GATE-11 "行尾注释使 ignore 规则静默失效 (R-35 第 3 例)" \
  "p='.gitignore';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('__pycache__/','__pycache__/   # 故意注入的行尾注释',1))" \
  "G11-130"

# --- PROJECT-001H A：DECISION-006 §6 备份防线（4 类 + 脚本缺失）---
inject app/androidApp/src/AndroidManifest.xml GATE-05 "allowBackup 改回 true (DECISION-006 失效)" \
  "p='app/androidApp/src/AndroidManifest.xml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('android:allowBackup=\"false\"','android:allowBackup=\"true\"',1))" \
  "G05-060"
inject app/androidApp/res/xml/data_extraction_rules.xml GATE-05 "三通道规则少 2 个 exclude (集合不完整)" \
  "p='app/androidApp/res/xml/data_extraction_rules.xml';s=open(p,encoding='utf-8').read();s=s.replace('        <exclude domain=\"sharedpref\" />'+chr(10)+'        <exclude domain=\"external\" />'+chr(10),'',1);open(p,'w',encoding='utf-8').write(s)" \
  "G05-060"
inject app/androidApp/res/xml/backup_rules.xml GATE-05 "API<=30 规则被掏空 (full-backup-content 无 exclude)" \
  "import re;p='app/androidApp/res/xml/backup_rules.xml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(re.sub(r'<exclude [^>]*/>','',s))" \
  "G05-060"
inject app/androidApp/src/AndroidManifest.xml GATE-05 "删掉 fullBackupContent 引用 (API<=30 敞口)" \
  "p='app/androidApp/src/AndroidManifest.xml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('            android:fullBackupContent=\"@xml/backup_rules\"'+chr(10),'',1))" \
  "G05-060"
rm_f_probe="app/androidApp/res/xml/data_extraction_rules.xml"
if [[ -f "$rm_f_probe" ]]; then
  # PROJECT-001K 修复：备份路径原为硬编码的 /tmp/opencode/der.bak。
  #
  # ## 为什么这是必须修的（不是洁癖）
  #
  # /tmp/opencode 是**某台开发机的私有目录**，被写死进了入库脚本。
  # 在那台机器上它存在 -> 一切正常；在**任何其它环境**（CI 容器、新克隆、
  # 另一台开发机）里 `cp` 备份失败，但脚本**不看返回值**就继续：
  #   1) cp 备份失败（静默）
  #   2) rm -f 删掉一个**已入库**的源文件        <- 破坏仓库
  #   3) 恢复用的 cp 同样失败 -> 文件**永久消失**
  # 而本用例此时仍会打印 [ok] —— 因为 G05-060 确实抓到了"文件缺失"，
  # 于是**验证动作本身被记为通过**。PROJECT-001K 在容器里实测到：
  # 门禁自检把 app/androidApp/res/xml/data_extraction_rules.xml 删掉后
  # 不再恢复，随后注入矩阵的 G05-060 基线报「文件缺失」。
  #
  # 这与 PROJECT-001I（脚本化编辑吞掉相邻函数）同族，且更隐蔽：
  # 001I 至少会报错，这里是**破坏 + 报成功**。
  #
  # 修法：与本文件 inject() 一致地用 mktemp，且**备份失败就不删**。
  der_bak="$(mktemp)"
  if ! cp "$rm_f_probe" "$der_bak"; then
    echo "  [ERR ] 备份 $rm_f_probe 失败 -> 放弃本用例（宁可不测，不可破坏仓库）"
    fail=$((fail+1)); rm -f "$der_bak"
  elif [[ ! -s "$der_bak" ]]; then
    echo "  [ERR ] 备份 $der_bak 为空 -> 放弃本用例（宁可不测，不可破坏仓库）"
    fail=$((fail+1)); rm -f "$der_bak"
  else
    rm -f "$rm_f_probe"
    "$PY" "$RUNNER" --gate GATE-05 >"$out" 2>&1; rc=$?
    cp "$der_bak" "$rm_f_probe"; rm -f "$der_bak"
    # 恢复必须被验证：否则本用例可能在仓库已损坏的状态下报 [ok]。
    if [[ ! -f "$rm_f_probe" ]]; then
      echo "  [ERR ] 恢复 $rm_f_probe 失败 -> 本用例判失败（仓库已损坏）"; fail=$((fail+1))
    elif [[ $rc -ne 0 ]] && grep -q "\[FAIL\] G05-060\b" "$out"; then
      echo "  [ok  ] 删掉 data_extraction_rules.xml -> 被捕获 (exit=$rc, 编号: G05-060)"; pass=$((pass+1)); strategy_pass=$((strategy_pass+1))
    else
      echo "  [FAIL] 删掉 data_extraction_rules.xml -> 未被 G05-060 捕获 (exit=$rc)"; fail=$((fail+1))
    fi
  fi
fi

# --- PROJECT-001H A：门禁引擎守卫（G11-140）---
# 往规则文件里塞一条 files glob 零匹配的规则 —— 这正是 GATE-07 那 17 条假门禁的形态。
inject tools/gate/rules/GATE-05.yaml GATE-11 "零匹配 glob 的规则 (E3 守卫: 17 条假门禁同形态)" \
  "p='tools/gate/rules/GATE-05.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s+chr(10)+'  - id: G05-999'+chr(10)+'    check: regex_absent'+chr(10)+'    files: [app/does-not-exist/**]'+chr(10)+'    pattern: ZZZZ'+chr(10)+'    severity: block'+chr(10))" \
  "G11-140"
# 重复规则 id —— 旧执行器会让后者静默覆盖前者
inject tools/gate/rules/GATE-05.yaml GATE-11 "重复规则 id (E2 守卫)" \
  "p='tools/gate/rules/GATE-05.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s+chr(10)+'  - id: G05-020'+chr(10)+'    check: regex_absent'+chr(10)+'    files: [app/**]'+chr(10)+'    pattern: ZZZZ'+chr(10)+'    severity: block'+chr(10))" \
  "G11-140"
# message 作用域不存在 —— 契约改名后旧规则会静默失效
inject tools/gate/rules/GATE-07.yaml GATE-11 "作用域 message 不存在 (E4 守卫)" \
  "p='tools/gate/rules/GATE-07.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('    message: ConsentRecord'+chr(10)+'    field: claims_revocable','    message: ConsentRecord_RENAMED'+chr(10)+'    field: claims_revocable',1))" \
  "G11-140"

# --- PROJECT-001H A：被掩盖的契约缺陷（修好假门禁后立刻抓到的）---
inject proto/onboarding/v1/onboarding.proto GATE-07 "契约字段改回错拼 claims_revokable" \
  "p='proto/onboarding/v1/onboarding.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('bool claims_revocable = 9;','bool claims_revokable = 9;',1))" \
  "G07-064"

# --- PROJECT-001H A：被掩盖的规则缺陷（G03-016 的 [ \\t]* 守卫）---
inject network/easytier/easytier.frozen.params.yaml GATE-03 "exit_node 同行写成 true ([ \\t]* 守卫)" \
  "p='network/easytier/easytier.frozen.params.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  exit_node:'+chr(10),'  exit_node: true'+chr(10),1))" \
  "G03-016"

# --- PROJECT-001H A：G11-072 的前瞻守卫 + buf lint ---
inject buf.yaml GATE-11 "buf.yaml modules 混入非 proto 条目 (前瞻守卫)" \
  "p='buf.yaml';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('  - path: proto'+chr(10),'  - path: proto'+chr(10)+'  - name: injected'+chr(10),1))" \
  "G11-072"
inject proto/framework/v1/framework.proto GATE-11 "字段名非 lower_snake_case (protoc 过 / buf lint 报错)" \
  "p='proto/framework/v1/framework.proto';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write(s.replace('message Meta {','message Meta {'+chr(10)+'  string BAD_FIELD_NAME = 90;',1))" \
  "G11-011"

# --- PROJECT-001I A：R-36 androidApp 单 oracle（负向验证，约束 27）---
# 改造前这两条规则先被证明是 FAIL 的（已实测），此处再证其「会捕获漂移」。
inject app/androidApp/src/ForegroundHostService.kt GATE-05 "撤掉 preflightFor 委派（回到并行实现）" \
  "p='app/androidApp/src/ForegroundHostService.kt';s=open(p,encoding='utf-8').read();s=s.replace('HostServiceKind.preflightFor(','HostServiceKind.missingRuntimePermissions(',1);open(p,'w',encoding='utf-8').write(s)" \
  "G05-070"
inject app/androidApp/src/ForegroundHostService.kt GATE-05 "恢复内联 SDK_INT < 34 版本门槛（两个 oracle）" \
  "p='app/androidApp/src/ForegroundHostService.kt';s=open(p,encoding='utf-8').read();s=s.replace('        HostServiceKind.preflightFor(','        if (Build.VERSION.SDK_INT < 34) return emptyList()'+chr(10)+'        HostServiceKind.preflightFor(',1);open(p,'w',encoding='utf-8').write(s)" \
  "G05-071"

# --- PROJECT-001I B：R-37 掏空检测（4 类掏空形态）---
inject tools/gate/checks/l0-offline-whitelist.sh GATE-10 "掏空 1/4: 脚本首行 exit 0" \
  "p='tools/gate/checks/l0-offline-whitelist.sh';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write('exit 0'+chr(10)+s)" \
  "G11-120"
inject tools/gate/checks/l0-offline-whitelist.sh GATE-10 "掏空 2/4: 断言集合被清空" \
  "p='tools/gate/checks/l0-offline-whitelist.sh';s=open(p,encoding='utf-8').read();s=s.replace('\"assertions\": sorted(ran)','\"assertions\": []',1);open(p,'w',encoding='utf-8').write(s)" \
  "G11-120"
inject tools/gate/checks/repo-hygiene.sh GATE-11 "掏空 3/4: 删除一个检查点的登记 (W3 消失)" \
  "p='tools/gate/checks/repo-hygiene.sh';s=open(p,encoding='utf-8').read();s=s.replace('  dsf_result_mark W3'+chr(10),'',1);open(p,'w',encoding='utf-8').write(s)" \
  "G11-130"
inject tools/gate/checks/repo-hygiene.sh GATE-11 "掏空 4/4: 结构化输出定义被移除" \
  "p='tools/gate/checks/repo-hygiene.sh';s=open(p,encoding='utf-8').read();s=s.replace('source tools/gate/checks/_result.sh','true',1);open(p,'w',encoding='utf-8').write(s)" \
  "G11-130"

# --- PROJECT-001J A4：余下 5 个 run_script 脚本的掏空检测 ---
inject tools/freeze/verify-freeze.sh GATE-12 "掏空: verify-freeze 首行 exit 0" \
  "p='tools/freeze/verify-freeze.sh';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write('exit 0'+chr(10)+s)" \
  "G12-040"
inject tools/contract/check-reserved.sh GATE-11 "掏空: check-reserved 清空 assertions" \
  "p='tools/contract/check-reserved.sh';s=open(p,encoding='utf-8').read();s=s.replace('\"assertions\": ids','\"assertions\": []',1);open(p,'w',encoding='utf-8').write(s)" \
  "G11-030"
inject network/easytier/verify-topology.sh GATE-04 "掏空: verify-topology 删检查点登记 (VT2)" \
  "p='network/easytier/verify-topology.sh';s=open(p,encoding='utf-8').read();s=s.replace('dsf_result_mark VT2_frozen_params'+chr(10),'',1);open(p,'w',encoding='utf-8').write(s)" \
  "G04-010"
inject tools/contract/fixtures/run-fixtures.sh GATE-02 "掏空: run-fixtures 首行 exit 0" \
  "p='tools/contract/fixtures/run-fixtures.sh';s=open(p,encoding='utf-8').read();open(p,'w',encoding='utf-8').write('exit 0'+chr(10)+s)" \
  "G02-060"
inject tools/contract/check-negative-contract.sh GATE-11 "掏空: 移除 GATE_CHECK_RESULT 定义" \
  "p='tools/contract/check-negative-contract.sh';s=open(p,encoding='utf-8').read();s=s.replace('GATE_CHECK_RESULT','DISABLED');open(p,'w',encoding='utf-8').write(s)" \
  "G11-051"

# --- PROJECT-001J D3：Android 宿主结构回归（PROJECT-001I 事故的直接形态）---
inject app/androidApp/src/ForegroundHostService.kt GATE-05 "删掉 ensureStartedIfNeeded（001I 事故回归）" \
  "p='app/androidApp/src/ForegroundHostService.kt';s=open(p,encoding='utf-8').read();i=s.index('    private fun ensureStartedIfNeeded(');j=s.index(chr(10)+'    }',i)+7;open(p,'w',encoding='utf-8').write(s[:i]+s[j:])" \
  "G05-072"
inject app/androidApp/src/ForegroundHostService.kt GATE-05 "恢复 emptySet() 权限桩（R-38 回归）" \
  "p='app/androidApp/src/ForegroundHostService.kt';s=open(p,encoding='utf-8').read();i=s.index('    private fun declaredRuntimePermissions(');j=s.index(chr(10)+'    }',i)+7;open(p,'w',encoding='utf-8').write(s[:i]+'    private fun declaredRuntimePermissions(): Set<String> = emptySet()'+s[j:])" \
  "G05-072"
inject app/androidApp/src/AndroidManifest.xml GATE-05 "删掉精确类型权限声明 (FOREGROUND_SERVICE_CONNECTED_DEVICE)" \
  "p='app/androidApp/src/AndroidManifest.xml';s=open(p,encoding='utf-8').read();s=s.replace('    <uses-permission android:name=\"android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE\" />'+chr(10),'',1);open(p,'w',encoding='utf-8').write(s)" \
  "G05-072"

# --- R-34（W3：门禁脚本必须入库）---
inject_new tools/gate/checks/_probe-injection.sh GATE-11 "新增未入库的门禁脚本 (R-34 / W3)" \
  '#!/usr/bin/env bash
# 故意创建的未入库脚本，用于验证 W3 守卫
echo probe
' "G11-130"

echo
echo "== 逐规则注入矩阵（机械层，每条规则 1 个镜像注入） =="
# 落盘 JSON：ci-entry.sh 的摘要要从里面读 SUBKILL / TIMEOUT 计数
# （PROJECT-001P / F）。不落盘的话那个摘要**恒为 0** ——
# 一个永远显示「正常」却其实没接数据源的指示灯，比没有更糟。
#
# 路径固定为 dsc-matrix-latest.json：不带时间戳，避免 tmp 里堆一串过期副本，
# 也让 ci-entry 不必去猜「最近哪一份」。
DSF_MATRIX_JSON="${DSF_MATRIX_JSON:-${TMPDIR:-/tmp}/dsc-matrix-latest.json}"
if "$PY" tools/gate/injection-matrix.py --json "$DSF_MATRIX_JSON"; then
  pass=$((pass+1))
  echo "  [ok  ] 逐规则注入矩阵全部通过"
else
  fail=$((fail+1))
  echo "  [FAIL] 逐规则注入矩阵存在未被捕获或失效的用例"
fi

echo
echo "== 规则相互作用检查（两两矩阵） =="
if "$PY" tools/gate/pairwise-matrix.py --static; then
  pass=$((pass+1)); strategy_pass=$((strategy_pass+1))
  echo "  [ok  ] 互为反向规则检查（含 D4 负向验证）通过"
else
  fail=$((fail+1))
  echo "  [FAIL] 互为反向规则检查未通过"
fi

echo
echo "自检结果: pass=$pass fail=$fail"
# 规则条数动态取，避免再出现「报告写 287、实际 289」这类陈旧数字
rule_count="$(grep -ch '^  - id:' tools/gate/rules/GATE-*.yaml | paste -sd+ | bc)"
echo "  策略级注入 $strategy_pass 项 + 逐规则矩阵 $rule_count 条（机械层，每条规则 1 个）"
[[ $fail -eq 0 ]] || exit 1
echo "PASS: 全部注入式自检均被门禁捕获"
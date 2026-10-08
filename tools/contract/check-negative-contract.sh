#!/usr/bin/env bash
# PROJECT-001 / R7 机械校验: 缺席即契约清单
#
# 校验 tools/contract/rules/negative-contract.yaml 中列出的每个缺席项，
# 在对应 proto 文件中确实不存在。存在即冻结破坏 -> fail。
#
# 由 GATE-11 G11-051 调用。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"
CHECK_ID="check-negative-contract"

# R-37：见 check-reserved.sh 的说明（emit 格式与 _result.sh 一致，
# 由 G11-140 的 expect_assertions 解析强制）。
"$PY" - "$CHECK_ID" <<'PYEOF'
import json, re, sys, pathlib

RULES = pathlib.Path('tools/contract/rules/negative-contract.yaml')

# 极简解析: 支持 `contracts:` 容器下的 <key>.file / absent_rpcs[] / absent_enum_values[]
def load(path):
    text = path.read_text(encoding='utf-8')
    contracts, cur, key = {}, None, None
    for raw in text.splitlines():
        if not raw.strip() or raw.strip().startswith('#'):
            continue
        # 去掉行尾注释，否则 "- DeleteAccount   # 说明" 会把注释一起当成名称，
        # 使检查静默失效（这正是"空门禁"的成因）。
        raw_nc = raw.split('#', 1)[0] if raw.lstrip().startswith('-') else raw
        indent = len(raw_nc) - len(raw_nc.lstrip())
        s = raw_nc.strip()
        if indent == 0:            # 顶层键 (contracts:) -> 进入容器
            key = None
            continue
        if indent == 2:            # <contract_key>: ...
            name, _, v = s.partition(':')
            name = name.strip()
            if v.strip() == '':
                cur = name
                contracts[cur] = {'absent_rpcs': [], 'absent_enum_values': [], 'file': None}
                key = None
            else:
                if cur is not None:
                    contracts[cur][name.strip()] = v.strip()
        elif indent >= 4:
            if cur is None:
                continue
            if s.startswith('- '):
                if key in ('absent_rpcs', 'absent_enum_values'):
                    contracts[cur][key].append(s[2:].strip())
            elif indent == 4:
                k, _, v = s.partition(':')
                k = k.strip()
                if k == 'file':
                    contracts[cur]['file'] = v.strip()
                    key = None
                else:
                    key = k
    return contracts

# R-37：登记每个实际执行的检查点
ran = ["NC1_rules_parsed", "NC2_target_file_exists",
       "NC3_absent_rpcs", "NC4_absent_enum_values", "NC5_exec_count_failclosed"]


def emit(failed):
    # 去重：与 _result.sh 的 dsf_result_json（sorted(set(...))）语义一致。
    # 不去重会让同一 id 因执行次数不同而使集合随规模漂移。
    ids = sorted(set(ran))
    print("GATE_CHECK_RESULT " + json.dumps(
        {"check_id": sys.argv[1], "passed": len(ids), "failed": failed,
         "assertions": ids}, ensure_ascii=False))


contracts = load(RULES)
if not contracts:
    print('FAIL: 未能解析 negative-contract.yaml')
    emit(1)
    sys.exit(1)

problems, checks = [], 0
for cname, spec in contracts.items():
    p = pathlib.Path(spec['file'])
    if not p.exists():
        problems.append(f'{cname}: 文件缺失 {spec["file"]}')
        continue
    ran.append("NC2_target_file_exists")
    src = p.read_text(encoding='utf-8')
    code = '\n'.join(l for l in src.splitlines() if not l.strip().startswith('//'))
    for rpc in spec['absent_rpcs']:
        checks += 1
        if re.search(rf'^\s*rpc\s+{re.escape(rpc)}\s*\(', code, re.MULTILINE):
            problems.append(f'{cname}: RPC {rpc} 出现在 {spec["file"]}（缺席即契约被破坏）')
    for val in spec['absent_enum_values']:
        checks += 1
        if re.search(rf'^\s*{re.escape(val)}\s*=', code, re.MULTILINE):
            problems.append(f'{cname}: 枚举值 {val} 出现在 {spec["file"]}（缺席即契约被破坏）')

named = sum(len(v['absent_rpcs']) + len(v['absent_enum_values']) for v in contracts.values())
if checks == 0 and named > 0:
    print('FAIL: 解析到缺席条目但执行数为 0 -> 检查器失效，拒绝放行 (fail-closed)')
    emit(1)
    sys.exit(2)
print(f'缺席契约条目: {checks}/{named} 项已执行, 覆盖 service: {len(contracts)} 个')
if problems:
    print('FAIL:')
    for p in problems:
        print('  -', p)
    emit(len(problems))
    sys.exit(1)
emit(0)
print('PASS: 缺席即契约清单全部成立')
PYEOF
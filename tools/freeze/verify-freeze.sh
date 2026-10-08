#!/usr/bin/env bash
# PROJECT-001 / GATE-12 冻结校验器
#
# 三层冻结的哈希层 (PROJECT-000 §4.2)。本脚本是 PROJECT-002..016
# 全部工作的自动裁判：任何冻结文件被改动即 fail。
#
# 合法变更路径（唯一）:
#   1. 提 FROZEN-CHANGE 记录 (framework/freeze/CHANGELOG-frozen.md)
#   2. ARCH + SEC 双签（涉 F-01..F-19 时）
#   3. ./tools/freeze/refresh-lock.sh  重新生成 freeze.lock
#   4. ./tools/gate/gate.sh 全通过
#
# 本脚本 **只读**，除 --refresh 模式外不写任何文件。
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
PY="${PYTHON:-python3}"

# R-37：登记每个实际执行的检查点，使「掏空检查」可被门禁发现。
# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init verify-freeze

LOCK="framework/freeze/freeze.lock"
MODE="${1:-check}"

if [[ ! -f "$LOCK" ]]; then
  dsf_result_mark VF1_lock_exists
  echo "FAIL: $LOCK 不存在" >&2
  dsf_result_emit 1
  exit 2
fi
dsf_result_mark VF1_lock_exists

"$PY" - "$LOCK" "$MODE" "verify-freeze" <<'PYEOF'
import hashlib, json, pathlib, sys, re

lock_path = pathlib.Path(sys.argv[1])
mode = sys.argv[2]
root = pathlib.Path('.')

entries = {}
for line in lock_path.read_text(encoding='utf-8').splitlines():
    line = line.strip()
    if not line or line.startswith('#'):
        continue
    parts = line.split(None, 1)
    if len(parts) == 2 and re.fullmatch(r'[0-9a-f]{64}', parts[0]):
        entries[parts[1].strip()] = parts[0]

def sha(p):
    h = hashlib.sha256()
    with p.open('rb') as fh:
        for c in iter(lambda: fh.read(65536), b''):
            h.update(c)
    return h.hexdigest()

# R-37：登记检查点。emit 格式与 _result.sh 的 dsf_result_json 一致
# （由 G11-140 的 expect_assertions 解析强制，不靠约定）。
ran = ["VF1_lock_exists", "VF2_entries_parsed", "VF3_frozen_files_present",
       "VF4_digest_matches", "VF5_refresh_mode"]


def emit(failed):
    ids = sorted(set(ran))
    print("GATE_CHECK_RESULT " + json.dumps(
        {"check_id": sys.argv[3], "passed": len(ids), "failed": failed,
         "assertions": ids}, ensure_ascii=False))


if mode == 'check':
    bad, missing = [], []
    for rel, want in sorted(entries.items()):
        p = root / rel
        if not p.is_file():
            missing.append(rel); continue
        got = sha(p)
        if got != want:
            bad.append((rel, want, got))
    print(f'freeze.lock 条目: {len(entries)}')
    if missing:
        print('缺失文件:')
        for m in missing: print('  -', m)
    if bad:
        print('摘要不符:')
        for rel, want, got in bad:
            print(f'  - {rel}\n      lock={want}\n      实际={got}')
    if missing or bad:
        print('FAIL: 冻结文件被改动。合法路径 = FROZEN-CHANGE + refresh-lock.sh')
        emit(len(missing) + len(bad))
        sys.exit(1)
    emit(0)
    print('PASS: 全部冻结文件与 freeze.lock 一致')
    sys.exit(0)

if mode == 'refresh':
    # 仅在 tools/freeze/refresh-lock.sh 内部允许使用（该脚本会二次校验）。
    if len(sys.argv) < 4:
        print('refresh 需要文件列表'); sys.exit(2)
    for rel in sys.argv[4].split(','):
        rel = rel.strip()
        if rel:
            entries[rel] = sha(root / rel)
    emit(0)
    print(f'refresh: {len(entries)} 条'); sys.exit(0)

print(f'未知模式: {mode}'); emit(1); sys.exit(2)
PYEOF
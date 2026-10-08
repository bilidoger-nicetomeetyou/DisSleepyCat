#!/usr/bin/env python3
"""PROJECT-001I B2 / 检查脚本行为等价性捕获器

## 目的

结构化输出改造（B）的授权范围严格限定「**不改变任何脚本的检查逻辑**」。
「不改变」不能靠声称，必须能被机械比对。

本脚本对每个 `tools/gate/checks/*.sh` 在**两个场景**下捕获：

| 场景 | 含义 |
|---|---|
| `normal` | 仓库当前真实状态（应通过） |
| `bad:<label>` | 注入一个**已知违规**（应失败，且 FAIL 行可枚举） |

捕获内容 = **退出码** + **全部 FAIL 行的集合**（排序后逐行）。

改造前捕获一次（基线），改造后捕获一次，两次输出必须**逐字节相同**。
追加的结构化 JSON 行不是 FAIL 行，因此不参与比对 —— 这正是
「只追加、不改逻辑」的可验证形式。

## 用法

    python3 tools/gate/script-equivalence.py capture <out-file>
    python3 tools/gate/script-equivalence.py diff <baseline> <after>
"""

from __future__ import annotations

import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent

# (脚本, 场景标签, 目标文件, 变异 python 语句)
SCENARIOS: list[tuple[str, str, str, str]] = [
    ("tools/gate/checks/backup-rules.sh", "normal", None, None),
    ("tools/gate/checks/backup-rules.sh", "bad:allowBackup_true",
     "app/androidApp/src/AndroidManifest.xml",
     "s=s.replace('android:allowBackup=\"false\"','android:allowBackup=\"true\"',1)"),
    ("tools/gate/checks/backup-rules.sh", "bad:missing_rules_file",
     "app/androidApp/res/xml/backup_rules.xml", "raise SystemExit(77)"),
    ("tools/gate/checks/gate-engine-integrity.sh", "normal", None, None),
    ("tools/gate/checks/gate-engine-integrity.sh", "bad:zero_match_glob",
     "tools/gate/rules/GATE-05.yaml",
     "s=s+chr(10)+'  - id: G05-998'+chr(10)+'    check: regex_absent'+chr(10)"
     "+'    files: [app/nope-not-here/**]'+chr(10)+'    pattern: ZZZZPROBE'+chr(10)"
     "+'    severity: block'+chr(10)"),
    ("tools/gate/checks/gate-engine-integrity.sh", "bad:dup_rule_id",
     "tools/gate/rules/GATE-05.yaml",
     "s=s+chr(10)+'  - id: G05-020'+chr(10)+'    check: regex_absent'+chr(10)"
     "+'    files: [app/**]'+chr(10)+'    pattern: ZZZZPROBE'+chr(10)"
     "+'    severity: block'+chr(10)"),
    ("tools/gate/checks/knowledge-corpus.sh", "normal", None, None),
    ("tools/gate/checks/knowledge-corpus.sh", "bad:entropy_below_floor",
     "framework/text/dialog/zh-CN/knowledge-factors.yaml",
     "s=s.replace('    entropy_bits: 12','    entropy_bits: 8',1)"),
    ("tools/gate/checks/knowledge-corpus.sh", "bad:missing_locale",
     "framework/text/dialog/zh-CN/knowledge-factors.yaml",
     "s=s.replace('  - en'+chr(10),'  - ja-JP'+chr(10),1)"),
    ("tools/gate/checks/l0-offline-whitelist.sh", "normal", None, None),
    ("tools/gate/checks/l0-offline-whitelist.sh", "bad:offline_pending",
     "framework/policy/l0-offline-whitelist.yaml",
     "s=s.replace('  default_offline_outcome: degrade_to_global_default',"
     "'  default_offline_outcome: pending',1)"),
    ("tools/gate/checks/l0-offline-whitelist.sh", "bad:w3_removed",
     "framework/policy/l0-offline-whitelist.yaml",
     "import re;s=re.sub(r'^    w3_no_persistent_write: true'+chr(10),'',s,count=1,flags=re.M)"),
    ("tools/gate/checks/repo-hygiene.sh", "normal", None, None),
    ("tools/gate/checks/repo-hygiene.sh", "bad:gitignore_trailing_comment",
     ".gitignore",
     "s=s.replace('__pycache__/','__pycache__/   # injected',1)"),
    ("tools/gate/checks/repo-hygiene.sh", "bad:untracked_gate_script",
     ".gitignore", "raise SystemExit(77)"),
    # --- PROJECT-001J A2：checks/ 之外的 5 个 run_script 脚本（3 场景/脚本）---
    ("tools/contract/fixtures/run-fixtures.sh", "normal", None, None),
    ("tools/contract/fixtures/run-fixtures.sh", "bad:fixture_missing",
     "tools/contract/fixtures/same-person.json", "raise SystemExit(77)"),
    ("tools/contract/fixtures/run-fixtures.sh", "bad:vector_expectation",
     "tools/contract/fixtures/same-person.json",
     "import json\n"
     "d = json.loads(src)\n"
     "d['cases'][1]['account_id'] = 'A' * 38\n"
     "s = json.dumps(d, ensure_ascii=False, indent=2) + chr(10)"),
    ("network/easytier/verify-topology.sh", "normal", None, None),
    ("network/easytier/verify-topology.sh", "bad:exit_node_enabled",
     "network/easytier/easytier.frozen.params.yaml",
     "s = s.replace('  exit_node:' + chr(10) + '    enabled: false',"
     " '  exit_node:' + chr(10) + '    enabled: true', 1)"),
    ("network/easytier/verify-topology.sh", "bad:rules_missing",
     "network/easytier/rules.yaml", "raise SystemExit(77)"),
    ("tools/contract/check-reserved.sh", "normal", None, None),
    # 注意锚点必须是 **message 级** reserved 尾段：
    # check-reserved.sh 只检查 kind == 'message'，enum 内的 reserved 不在其范围
    # （初版误用 framework.proto 的 enum 段 reserved 1000..1999，场景静默无效）。
    ("tools/contract/check-reserved.sh", "bad:reserved_tail_removed",
     "proto/account/v1/account.proto",
     "s = s.replace('  reserved 8 to 27;' + chr(10), '', 1)"),
    ("tools/contract/check-reserved.sh", "bad:field_uses_reserved_number",
     "proto/account/v1/account.proto",
     "s = s.replace('  reserved 8 to 27;', '  string __INJECTED = 8;' + chr(10)"
     " + '  reserved 8 to 27;', 1)"),
    ("tools/contract/check-negative-contract.sh", "normal", None, None),
    ("tools/contract/check-negative-contract.sh", "bad:absent_rpc_present",
     "proto/account/v1/account.proto",
     "s = s.replace('  rpc ResolveAccount(',"
     " '  rpc DeleteAccount(dsf.framework.v1.Meta) returns (dsf.framework.v1.Meta);' + chr(10)"
     " + '  rpc ResolveAccount(', 1)"),
    ("tools/contract/check-negative-contract.sh", "bad:rules_missing",
     "tools/contract/rules/negative-contract.yaml", "raise SystemExit(77)"),
    ("tools/freeze/verify-freeze.sh", "normal", None, None),
    ("tools/freeze/verify-freeze.sh", "bad:frozen_file_modified",
     "buf.yaml",
     "s = s + chr(10) + '# PROJECT-001J 探测用注入行' + chr(10)"),
    ("tools/freeze/verify-freeze.sh", "bad:lock_missing",
     "framework/freeze/freeze.lock", "raise SystemExit(77)"),
]


def run(script: str) -> tuple[int, list[str]]:
    r = subprocess.run(["bash", script], cwd=str(ROOT), capture_output=True,
                       text=True, timeout=600)
    out = (r.stdout or "") + (r.stderr or "")
    fails = sorted({ln.strip() for ln in out.splitlines() if "FAIL" in ln})
    return r.returncode, fails


def capture() -> list[str]:
    lines: list[str] = []
    for script, label, target, mutation in SCENARIOS:
        sp = ROOT / script
        if not sp.is_file():
            lines.append(f"### {script} | {label} | MISSING-SCRIPT")
            continue
        backup: bytes | None = None
        deleted = False
        try:
            if target:
                tp = ROOT / target
                if mutation.endswith("raise SystemExit(77)"):
                    # 删文件场景（覆盖「缺文件 = 防线不存在」）
                    backup = tp.read_bytes()
                    tp.unlink()
                    deleted = True
                else:
                    backup = tp.read_bytes()
                    src = backup.decode("utf-8")
                    ns: dict = {}
                    exec(f"s=src\n{mutation}", {"src": src, "chr": chr}, ns)  # noqa: S102
                    new = ns["s"]
                    if new == src:
                        lines.append(f"### {script} | {label} | ANCHOR-NOT-APPLIED")
                        continue
                    tp.write_text(new, encoding="utf-8")
            rc, fails = run(script)
            lines.append(f"### {script} | {label} | rc={rc}")
            lines.extend(fails)
        finally:
            if deleted and backup is not None:
                (ROOT / target).write_bytes(backup)
            elif backup is not None:
                (ROOT / target).write_bytes(backup)
    return lines


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    mode = sys.argv[1]
    if mode == "capture":
        lines = capture()
        pathlib.Path(sys.argv[2]).write_text("\n".join(lines) + "\n", encoding="utf-8")
        print(f"已捕获 {len(lines)} 行 -> {sys.argv[2]}")
        return 0
    if mode == "diff":
        a = pathlib.Path(sys.argv[2]).read_text(encoding="utf-8").splitlines()
        b = pathlib.Path(sys.argv[3]).read_text(encoding="utf-8").splitlines()
        if a == b:
            print("PASS: 改造前后逐场景行为完全一致（退出码 + FAIL 行集合）")
            return 0
        print("FAIL: 改造前后行为不一致")
        import difflib
        for ln in difflib.unified_diff(a, b, "before", "after", lineterm="", n=1):
            print("  " + ln)
        return 1
    print(f"未知模式 {mode}")
    return 2


if __name__ == "__main__":
    sys.exit(main())
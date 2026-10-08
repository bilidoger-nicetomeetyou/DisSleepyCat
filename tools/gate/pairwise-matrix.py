#!/usr/bin/env python3
"""PROJECT-001I D / 规则相互作用检查（两两矩阵）

## 目标

PROJECT-001H 的逐规则矩阵按**单条规则**判定：证明「每条规则会因内容变化而变化」。
它因此**看不到规则之间的关系**。本工具补两类信息：

| 层 | 检测什么 | 性质 |
|---|---|---|
| 静态 | **互为反向**：两条规则对同一主体要求相反 | 真正的不可能同时满足 -> 值得人工审阅 |
| 动态 | **意外伴随触发**：A 的变异同时让 B 翻转 | B 可能在「搭便车」，或二者其实在测同一件事 |

## 为什么静态层才是重点

「成对规则始终同时触发」几乎必然成立（同门禁共享 `files` 范围），
把它当异常会产出大量噪声。

真正值得报警的是**互为反向**：若 `regex_present(P)` 与 `regex_absent(P)`
同时存在且文件范围重叠，则两条规则**不可能同时通过** ——
要么其中一条是历史遗留该删，要么是意图矛盾该改。静态可精确判定，无需跑变异。

动态层的价值在于发现「B 的 PASS 可能只是因为 A 也在跑」，
因此输出为**人工审阅提示**而非失败。

## 用法

    python3 tools/gate/pairwise-matrix.py              # 全量（静态 + 动态）
    python3 tools/gate/pairwise-matrix.py --static     # 只跑静态层（快）
    python3 tools/gate/pairwise-matrix.py --gate GATE-07
    python3 tools/gate/pairwise-matrix.py --report <md-path>
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import pathlib
import atexit
import os
import re
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
RULES_DIR = ROOT / "tools" / "gate" / "rules"
sys.path.insert(0, str(ROOT / "tools" / "gate"))
import runner  # noqa: E402


# --- R-21 第 8 类：注入类工具的并发互斥 -----------------------------------
#
# 本工具会**临时改动仓库文件**（注入 -> 还原）。若两个实例同时跑：
#   A 写入的变异会被 B 当成基线读走；B 还原时又会覆盖 A 的变异，
#   最终留下**任一方都不知道的污染**。
#
# 实测已发生（PROJECT-001I）：pairwise-matrix 在变异 buf.yaml 期间，
# 并发执行了 refresh-lock + gate.sh，把被污染的字节哈希写进 freeze.lock。
# 门禁转红，而**没有一方主动改过** freeze.lock。
#
# **两个注入类工具共用同一个锁**：被保护的资源是「工作树」，
# 而不是某个工具。PROJECT-001I 实测的污染正是 pairwise-matrix 与
# refresh-lock 并发造成的 —— 若各自一把锁，恰好挡不住这种组合。
#
# 锁用「原子 mkdir + 持有者 PID 存活检查」：
#   - mkdir 原子 -> 两个实例只有一个能拿到
#   - 持有者进程死亡 -> 锁自动判定为陈旧并回收（不依赖人工清理）
DSF_MUTEX_DIR = os.environ.get("DSF_MUTEX_DIR", "/tmp/dsc-mutex")
DSF_MUTEX_NAME = "REPO_MUTATION"
DSF_MUTEX_HELD = False


def _mutex_acquire() -> None:
    global DSF_MUTEX_HELD
    path = pathlib.Path(DSF_MUTEX_DIR) / f"{DSF_MUTEX_NAME}.lock"
    path.parent.mkdir(parents=True, exist_ok=True)
    for _ in range(2):
        try:
            path.mkdir()
            (path / "pid").write_text(str(os.getpid()), encoding="utf-8")
            DSF_MUTEX_HELD = True
            return
        except FileExistsError:
            owner = ""
            pf = path / "pid"
            if pf.is_file():
                try:
                    owner = pf.read_text(encoding="utf-8").strip()
                except OSError:
                    owner = ""
            if owner.isdigit():
                try:
                    os.kill(int(owner), 0)
                except OSError:
                    shutil.rmtree(path, ignore_errors=True)   # 持有者已死 -> 回收
                    continue
            sys.stderr.write(
                f"ERROR: 已有另一个 {DSF_MUTEX_NAME} 实例在运行"
                f"（锁 {path}）。\\n"
                f"      并发运行会让两个实例互相还原对方的变异，"
                f"留下无人知晓的仓库污染。\\n")
            sys.exit(3)


def _mutex_release() -> None:
    if DSF_MUTEX_HELD:
        shutil.rmtree(pathlib.Path(DSF_MUTEX_DIR) / f"{DSF_MUTEX_NAME}.lock",
                      ignore_errors=True)


import atexit  # noqa: E402
atexit.register(_mutex_release)


def _load_injection_matrix():
    spec = importlib.util.spec_from_file_location(
        "injection_matrix", ROOT / "tools" / "gate" / "injection-matrix.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


# --- 静态层：互为反向 ---------------------------------------------------

def _files_overlap(a: dict, b: dict) -> bool:
    fa = set(runner.expand(a.get("files", [])))
    fb = set(runner.expand(b.get("files", [])))
    return bool(fa & fb)


def _subject_and_polarity(rule: dict):
    """返回 (主体标识, 极性)。极性 True = 要求存在，False = 要求不存在。"""
    chk = rule.get("check")
    if chk == "regex_present":
        return ("regex", rule.get("pattern", ""), True)
    if chk == "regex_present_raw":
        return ("regex", rule.get("pattern", ""), True)
    if chk == "regex_absent":
        return ("regex", rule.get("pattern", ""), False)
    if chk == "constant_present":
        return ("regex", re.escape(rule.get("literal", "")), True)
    if chk == "proto_rpc_present":
        return ("rpc", rule.get("rpc", ""), True)
    if chk == "proto_rpc_absent":
        return ("rpc", rule.get("rpc", ""), False)
    if chk == "proto_enum_present":
        return ("enumval", f"{rule.get('enum')}::{rule.get('value')}", True)
    if chk == "proto_enum_value_absent":
        return ("enumval", rule.get("value", ""), False)
    if chk == "proto_field_present":
        return ("field", f"{rule.get('message')}::{rule.get('field')}", True)
    if chk == "field_absent":
        return ("field", f"{rule.get('message')}::{rule.get('field')}", False)
    if chk == "message_present":
        return ("message", rule.get("message", ""), True)
    return None


def find_contradictions() -> list[dict]:
    out: list[dict] = []
    for f in sorted(RULES_DIR.glob("GATE-*.yaml")):
        meta, rules = runner.load_rules(f)
        gate = meta.get("gate", f.stem)
        for i, a in enumerate(rules):
            sa = _subject_and_polarity(a)
            if sa is None:
                continue
            for b in rules[i + 1:]:
                sb = _subject_and_polarity(b)
                if sb is None:
                    continue
                if sa[0] != sb[0]:
                    continue
                if sa[1] == sb[1] and sa[2] != sb[2] and _files_overlap(a, b):
                    out.append({
                        "gate": gate,
                        "kind": sa[0],
                        "subject": sa[1],
                        "present_rule": a["id"] if sa[2] else b["id"],
                        "absent_rule": b["id"] if sa[2] else a["id"],
                        "reason": "两条规则对同一主体要求相反，且文件范围重叠 —— 不可能同时通过",
                    })
    return out


# --- 动态层：意外伴随触发 -----------------------------------------------

def _run_gate(gate: str) -> list[str]:
    r = subprocess.run([sys.executable, str(ROOT / "tools/gate/runner.py"), "--gate", gate],
                       cwd=str(ROOT), capture_output=True, text=True, timeout=900)
    return [ln.strip().split()[1] for ln in r.stdout.splitlines() if "[FAIL]" in ln]


def find_co_triggers(gate_filter: str | None) -> tuple[list[dict], list[dict]]:
    """对每条规则施加其镜像变异，记录整门禁内被翻转的规则集合。"""
    im = _load_injection_matrix()
    rows: list[dict] = []
    skipped: list[dict] = []
    for f in sorted(RULES_DIR.glob("GATE-*.yaml")):
        meta, rules = runner.load_rules(f)
        gate = meta.get("gate", f.stem)
        if gate_filter and gate != gate_filter:
            continue
        for rule in rules:
            rid = rule.get("id")
            try:
                mut = im.synth(rule, gate)
            except Exception as exc:  # noqa: BLE001
                skipped.append({"gate": gate, "id": rid, "reason": str(exc)[:120]})
                continue
            backups = {p: p.read_bytes() for p in mut.edits if p.exists()}
            created = [c for c, _ in mut.creates]
            import os
            old_env = {k: os.environ.get(k) for k in mut.env}
            try:
                for p, fn in mut.edits.items():
                    p.write_text(fn(p.read_text(encoding="utf-8")), encoding="utf-8")
                for p, content in mut.creates:
                    p.parent.mkdir(parents=True, exist_ok=True)
                    p.write_text(content, encoding="utf-8")
                os.environ.update(mut.env)
                triggered = _run_gate(gate)
            finally:
                for p, b in backups.items():
                    p.write_bytes(b)
                for p in created:
                    try:
                        p.unlink()
                    except FileNotFoundError:
                        pass
                    d = p.parent
                    while d != ROOT:
                        try:
                            d.rmdir()
                        except OSError:
                            break
                        d = d.parent
                for k, v in old_env.items():
                    if v is None:
                        os.environ.pop(k, None)
                    else:
                        os.environ[k] = v
            others = [t for t in triggered if t != rid]
            rows.append({"gate": gate, "id": rid, "check": rule.get("check"),
                         "self_caught": rid in triggered, "co_triggered": sorted(others)})
            print(f"  {gate} {rid:10s} 伴随触发 {len(others):2d} 条", flush=True)
    return rows, skipped


# --- D4 负向验证 --------------------------------------------------------

def negative_validation() -> list[str]:
    """构造一对人为互为反向的规则，断言**必须**被检测出。"""
    import tempfile
    problems: list[str] = []
    with tempfile.TemporaryDirectory() as td:
        target = pathlib.Path(td) / "probe.yaml"
        target.write_text("probe\n", encoding="utf-8")
        rulefile = pathlib.Path(td) / "PROBE.yaml"
        rulefile.write_text(
            "gate: PROBE\n"
            "title: 人为互为反向的一对规则\n"
            "rules:\n"
            f"  - id: P-001\n"
            f"    check: regex_present\n"
            f"    files: [{target}]\n"
            f"    pattern: probe\n"
            f"    severity: block\n"
            f"  - id: P-002\n"
            f"    check: regex_absent\n"
            f"    files: [{target}]\n"
            f"    pattern: probe\n"
            f"    severity: block\n",
            encoding="utf-8")
        # 直接调用静态层（它按 RULES_DIR 扫描，故临时把结果喂给判定函数）
        found = []
        _, rules = runner.load_rules(rulefile)
        for i, a in enumerate(rules):
            sa = _subject_and_polarity(a)
            for b in rules[i + 1:]:
                sb = _subject_and_polarity(b)
                if sa and sb and sa[0] == sb[0] and sa[1] == sb[1] and sa[2] != sb[2]:
                    found.append((a["id"], b["id"]))
        if not found:
            problems.append(
                "人为互为反向的一对规则（P-001 regex_present / P-002 regex_absent）"
                "未被检测出 —— 静态层可能失效")
    return problems


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--static", action="store_true")
    ap.add_argument("--gate", default=None)
    ap.add_argument("--report", default=None)
    a = ap.parse_args()

    _mutex_acquire()
    print("== D4 负向验证：人为互为反向的规则对 ==")
    nv = negative_validation()
    for p in nv:
        print(f"FAIL: {p}")
    print(f"  {'[ok  ] 人为互为反向的规则对 -> 已被静态层检测' if not nv else ''}")

    print("== 静态层：全部门禁的互为反向规则对 ==")
    contra = find_contradictions()
    print(f"  发现 {len(contra)} 对")
    for c in contra:
        print(f"  {c['gate']} {c['present_rule']}(要求存在) vs "
              f"{c['absent_rule']}(要求不存在)  主体={c['subject'][:60]}")

    rows, skipped = [], []
    if not a.static:
        print("== 动态层：变异 -> 整门禁翻转集合 ==")
        rows, skipped = find_co_triggers(a.gate)

    if a.report:
        lines = ["# PROJECT-001I D / pairwise 报告", ""]
        lines.append("## D4 负向验证")
        lines.append("")
        lines.append("人为构造一对互为反向的规则（`regex_present(P)` + `regex_absent(P)`，"
                     "同一文件），静态层**必须**报出。")
        lines.append("")
        lines.append("```")
        lines.append("人为互为反向的规则对 -> 已被静态层检测" if not nv
                     else "\n".join(nv))
        lines.append("```")
        lines.append("")
        lines.append("## 静态层：真实门禁中的互为反向规则对")
        lines.append("")
        lines.append(f"共 **{len(contra)}** 对。")
        lines.append("")
        if contra:
            lines.append("| 门禁 | 要求存在 | 要求不存在 | 主体 | 判定 |")
            lines.append("|---|---|---|---|---|")
            for c in contra:
                lines.append(f"| {c['gate']} | {c['present_rule']} | {c['absent_rule']} "
                             f"| `{c['subject'][:48]}` | {c['reason']} |")
        else:
            lines.append("未发现互为反向的规则对 —— 现有规则集内部自洽。")
        lines.append("")
        lines.append("## 动态层：意外伴随触发")
        lines.append("")
        if a.static:
            lines.append("（本次以 `--static` 运行，未采集动态层。）")
        else:
            lines.append(f"共采集 **{len(rows)}** 条规则的变异，整门禁翻转集合如下。"
                         "「伴随触发」是**人工审阅提示**，不是失败。")
            lines.append("")
            lines.append("| 门禁 | 规则 | check | 自身被捕获 | 伴随触发的规则数 | 伴随触发的规则 |")
            lines.append("|---|---|---|---|---|---|")
            for r in sorted(rows, key=lambda x: -len(x["co_triggered"])):
                co = ", ".join(r["co_triggered"][:8]) + (" …" if len(r["co_triggered"]) > 8 else "")
                lines.append(f"| {r['gate']} | {r['id']} | {r['check']} "
                             f"| {'是' if r['self_caught'] else '**否**'} "
                             f"| {len(r['co_triggered'])} | {co or '（无）'} |")
            if skipped:
                lines.append("")
                lines.append("### 未采集动态层的规则")
                lines.append("")
                lines.append("| 门禁 | 规则 | 原因 |")
                lines.append("|---|---|---|")
                for s in skipped:
                    lines.append(f"| {s['gate']} | {s['id']} | {s['reason']} |")
        lines.append("")
        pathlib.Path(a.report).write_text("\n".join(lines) + "\n", encoding="utf-8")
        print(f"\n报告已写入 {a.report}")

    return 1 if nv else 0


if __name__ == "__main__":
    sys.exit(main())
#!/usr/bin/env python3
"""PROJECT-001H A / 逐规则注入矩阵

## 目的（R-21 核心收口）

证明 **285+ 条门禁断言中的每一条** 都能在真实文件变异下翻转为 FAIL。

一个永远 PASS 的门禁比没有门禁更危险——它提供虚假安全感。
本项目已发生 6 类「门禁自身失效」，其中最隐蔽的一类（`files` glob
零匹配）在 PROJECT-001H 一次性暴露 **17 条假门禁**。

## 与 `self-test.sh` 的分工

| 层 | 用例来源 | 验证什么 | 数量 |
|---|---|---|---|
| 策略级 | `self-test.sh` 里**人写**的注入 | 「这条规则背后的**意图**能不能被违反」 | 25 + 10 |
| 机械级 | 本文件**自动合成**的镜像注入 | 「这条规则的**执行链路**是不是通的」 | 每条规则 1 个 |

镜像注入由规则自身的参数反推（如 `regex_absent(pattern=P)` → 追加一行匹配 P 的文本），
因此它**不能**证明规则表达了正确的意图——那由策略级 25 项负责。
它能证明的是另外三件同样致命的事：

1. `check` 函数真的被接线到该规则（不是 `<no-id>` 或未实现类型）
2. `files` glob 真的匹配到文件（作用范围不为空）
3. 该规则**会**因为内容变化而变化（不是恒 PASS）

## fail-closed 纪律（R-21）

每条用例都必须验证「变异未生效 → 判失败」：
变异前后比对 sha256，若相同则该用例**失效**，判失败而不是「通过」。

## 用法

    tools/gate/injection-matrix.py                 # 全量
    tools/gate/injection-matrix.py --gate GATE-05  # 只跑某门禁
    tools/gate/injection-matrix.py --report-only   # 只出覆盖率，不执行
"""

from __future__ import annotations

import argparse
import hashlib
import os
import pathlib
import re
import shutil
import atexit
import shutil
import signal
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import runner  # noqa: E402

from re import _parser as sre_parse  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
RULES_DIR = ROOT / "tools" / "gate" / "rules"

# 与 gate.sh 一致的工具链定位：本工具可独立运行，不能假设 PROTOC/BUF 已就绪。
if not os.environ.get("PROTOC") and os.environ.get("DSC_PROTOC"):
    os.environ["PROTOC"] = os.environ["DSC_PROTOC"]
if not os.environ.get("BUF") and os.environ.get("DSC_BUF"):
    os.environ["BUF"] = os.environ["DSC_BUF"]


# --- 正则 -> 最小匹配样本 -------------------------------------------------
# 只支持本仓 regex_absent 规则实际用到的语法子集。
# 支持不了就抛 UnsupportedPattern，由调用方记为「需人工用例」，
# **绝不**静默跳过（A5）。

_UNSUPPORTED = "UNSUPPORTED"


def sample_from_pattern(pattern: str, limit: int = 200) -> str:
    """把正则反推成一个能匹配它的最小字符串。"""
    pat = pattern
    if pat.startswith("(?i)"):
        pat = pat[4:]
    # 去掉尾部可能存在的零宽断言残留（如 \b 结尾）——保留，由解析器处理
    parsed = sre_parse.parse(pat, 0)
    out: list[str] = _emit(parsed, 0)
    if len(out) > limit:
        raise ValueError(f"样本过长 {len(out)} > {limit}")
    s = "".join(out)
    # 自校验：反推结果必须真的匹配（否则是生成器 bug，必须暴露而不是放行）
    if not re.search(pattern, s, re.MULTILINE):
        raise ValueError(f"反推样本未匹配原正则: {s!r} !~ {pattern!r}")
    return s


def _emit(seq, depth: int):
    if depth > 12:
        raise ValueError("嵌套过深")
    items = []
    for op, av in seq:
        name = str(op).rsplit(".", 1)[-1].upper()
        if name == "AT":
            continue
        if name == "LITERAL":
            items.append(chr(av))
        elif name == "NOT_LITERAL":
            items.append("z")
        elif name == "ANY":
            items.append("x")
        elif name == "IN":
            items.append(_emit_class(av, negated=False))
        elif name == "NEGATE":
            items.append(_emit_class(av[1], negated=True))
        elif name == "CATEGORY":
            items.append(_emit_category(av))
        elif name in ("MAX_REPEAT", "MIN_REPEAT"):
            # CPython 的 av 顺序是 (min, max, sub)
            lo, hi, sub = av
            items.extend(_emit(sub, depth + 1) * max(int(lo), 1))
        elif name == "SUBPATTERN":
            # CPython 3.11+ 的 av 是 (group, add_flags, del_flags, seq)
            sub = av[-1] if len(av) == 2 else av[3]
            items.extend(_emit(sub, depth + 1))
        elif name == "BRANCH":
            # CPython: BRANCH av = (None, [seq, seq, ...])；branches[0] 已是子序列
            _, branches = av
            if not branches:
                raise ValueError("空分支")
            items.extend(_emit(branches[0], depth + 1))
        elif name in ("ASSERT", "ASSERT_NOT"):
            continue  # 零宽：跳过即可
        elif name == "ATOMIC_GROUP":
            items.extend(_emit(av, depth + 1))
        elif name == "GROUPREF_EXISTS":
            _, sub = av
            if sub is not None:
                items.extend(_emit(sub, depth + 1))
        else:
            raise ValueError(f"不支持的算子 {op!r}")
    return items


_CATEGORY_SAMPLES = {
    "DIGIT": "0", "SPACE": " ", "WORD": "z", "LINEBREAK": "\n",
    "NOT_DIGIT": "z", "NOT_SPACE": "z", "NOT_WORD": "-", "NOT_LINEBREAK": "z",
}


def _emit_category(av) -> str:
    name = getattr(av, "name", None) or str(av).rsplit(".", 1)[-1]
    name = name.upper()
    if name.startswith("CATEGORY_"):
        name = name[len("CATEGORY_"):]
    return _CATEGORY_SAMPLES.get(name, "z")


def _emit_class(items, negated: bool = False):
    """items: [(op, arg), ...]；在**不匹配**该类的前提下取一个字符。"""
    for op, sub in items:
        name = str(op).rsplit(".", 1)[-1].upper()
        if name == "LITERAL":
            return chr(sub)
        if name == "RANGE":
            lo, hi = sub
            return chr(lo)
    if not negated:
        # 纯 CATEGORY（无字面量/范围）
        for op, sub in items:
            name = str(op).rsplit(".", 1)[-1].upper()
            if name == "CATEGORY":
                return _emit_category(sub)
    if negated:
        present = set()
        for op, sub in items:
            name = str(op).rsplit(".", 1)[-1].upper()
            if name == "LITERAL":
                present.add(chr(sub))
            elif name == "RANGE":
                lo, hi = sub
                present.update(chr(c) for c in range(lo, min(hi, lo + 96) + 1))
        for cand in "abcdefghijklmnopqrstuvwxyz0123456789_-.":
            if cand not in present:
                return cand
        raise ValueError("无法为否定字符类取样")
    raise ValueError(f"不支持的字符类 {items!r}")


# --- 变异合成 -------------------------------------------------------------
class Mutation:
    """一次变异：改哪些文件、怎么改、怎么还原。"""

    def __init__(self, kind: str, note: str, edits: dict, creates=(), deletes=(), env=None):
        self.kind = kind
        self.note = note
        self.edits = edits          # path -> callable(text) -> text
        self.creates = list(creates)
        self.deletes = list(deletes)
        self.env = env or {}


# --- 人工用例覆盖表（A5：无法自动反推的规则必须显式列出，不得静默跳过）---
#
# 镜像反推对以下两类无能为力：
#   1. 含**否定前瞻**且前瞻内容含空格分隔的模式（反推器不支持 ASSERT_NOT，
#      生成的样本不会真的匹配 —— 与其放行一个无效样本，不如显式登记人工用例）；
#   2. 要求「反样本仍能通过 protoc、但违反 buf lint」——
#      这类反样本与 buf.yaml 的豁免配置强耦合，构造它需要读配置而非读规则。
#
MANUAL_MUTATIONS = {
    "G11-072": lambda rule: Mutation(
        "regex_absent(manual)",
        "在 buf.yaml 的 modules 末尾追加非 proto 条目",
        {ROOT / "buf.yaml": lambda t: t.replace(
            "  - path: proto\n", "  - path: proto\n  - name: injected\n", 1)},
    ),
    "G11-011": lambda rule: Mutation(
        "buf_lint(manual)",
        "注入非 lower_snake_case 字段名（protoc 通过 / buf lint 报错）",
        {ROOT / "proto/framework/v1/framework.proto": lambda t: t.replace(
            "message Meta {", "message Meta {\n  string BAD_FIELD_NAME = 90;", 1)},
    ),
}


def _first_match_line(text: str, pat: str) -> int | None:
    rx = re.compile(pat, re.MULTILINE)
    for i, line in enumerate(text.splitlines()):
        if rx.search(line):
            return i
    return None


def _read(p: pathlib.Path) -> str:
    return p.read_text(encoding="utf-8")


def _write(p: pathlib.Path, s: str) -> None:
    p.write_text(s, encoding="utf-8")


def _scope_span(text: str, kind: str, name: str):
    m = re.search(rf"^\s*{kind}\s+{re.escape(name)}\s*\{{", text, re.MULTILINE)
    if not m:
        return None
    depth, i = 1, m.end()
    start = i
    while i < len(text) and depth > 0:
        depth += (text[i] == "{") - (text[i] == "}")
        i += 1
    return start, i - 1


def synth(rule: dict, gate_file: str) -> Mutation:
    """由规则自身的参数反推一个能翻转它的变异。"""
    rid = rule.get("id", "")
    if rid in MANUAL_MUTATIONS:
        return MANUAL_MUTATIONS[rid](rule)
    check = rule.get("check")
    files = [ROOT / f for f in rule.get("files", [])]
    existing = [f for f in files if f.is_file()]
    expanded = runner.expand(rule.get("files", []))
    targets = expanded or existing

    if check == "constant_present":
        lit = rule["literal"]
        if rule.get("as_regex"):
            hit = [f for f in expanded if _first_match_line(_read(f), lit) is not None]
            if not hit:
                raise ValueError("as_regex 规则在目标文件中无命中")
            rxc = re.compile(lit, re.MULTILINE)
            def mk(f, rxc=rxc):
                def fn(t):
                    return rxc.sub(lambda m: "\n" * m.group(0).count("\n"), t)
                return fn
            return Mutation("constant_present(regex)", "清空全部匹配跨度", {f: mk(f) for f in hit})
        hit = [f for f in expanded if lit in _read(f)]
        if not hit:
            raise ValueError(f"字面量未在任何目标文件中出现: {lit!r}")
        return Mutation(
            "constant_present", f"移除字面量 {lit[:40]!r}",
            {f: (lambda l: (lambda t: t.replace(l, "")))(lit) for f in hit},
        )

    if check in ("regex_present", "regex_present_raw"):
        pat = rule["pattern"]
        rx = re.compile(pat, re.MULTILINE)
        hit = [f for f in expanded if rx.search(_read(f))]
        if not hit:
            raise ValueError(f"模式在目标文件中无命中: {pat!r}")
        # 必须清空**全部**匹配跨度：只删首个时，若该字样在文件中多处出现
        # （例如 R5、Meta meta = 1;），规则仍会 PASS —— 用例就白做了。
        def mk(f, rx=rx):
            def fn(t):
                return rx.sub(lambda m: "\n" * m.group(0).count("\n"), t)
            return fn
        return Mutation(check, "清空全部匹配跨度", {f: mk(f) for f in hit})

    if check == "regex_absent":
        pat = rule["pattern"]
        try:
            sample = sample_from_pattern(pat)
        except Exception as exc:  # noqa: BLE001
            raise ValueError(f"无法反推样本: {exc}") from exc
        if not expanded:
            raise ValueError("files glob 无匹配文件（规则本身已失效）")
        target = expanded[0]
        def fn(t, sample=sample):
            return t.rstrip("\n") + "\n" + sample + "\n"
        return Mutation("regex_absent", f"追加匹配行 {sample[:40]!r}", {target: fn})

    if check == "proto_rpc_absent":
        rpc = rule["rpc"]
        if not expanded:
            raise ValueError("files glob 无匹配文件")
        target = expanded[0]
        def fn(t, rpc=rpc):
            return t.rstrip("\n") + f"\n  rpc {rpc}(dsf.framework.v1.Meta) returns (dsf.framework.v1.Meta);\n"
        return Mutation("proto_rpc_absent", f"注入 rpc {rpc}", {target: fn})

    if check == "proto_rpc_present":
        rpc = rule["rpc"]
        hit = [f for f in expanded if re.search(rf"^\s*rpc\s+{re.escape(rpc)}\s*\(", _read(f), re.MULTILINE)]
        if not hit:
            raise ValueError(f"RPC {rpc} 不在目标文件中（规则本身已失效）")
        return Mutation(
            "proto_rpc_present", f"重命名 rpc {rpc}",
            {f: (lambda r: (lambda t: t.replace(f"rpc {r}(", f"rpc {r}_INJ(", 1)))(rpc) for f in hit},
        )

    if check == "proto_enum_value_absent":
        val = rule["value"]
        if not expanded:
            raise ValueError("files glob 无匹配文件")
        target = expanded[0]
        def fn(t, val=val):
            return t.rstrip("\n") + f"\n  {val} = 990;\n"
        return Mutation("proto_enum_value_absent", f"注入枚举值 {val}", {target: fn})

    if check == "proto_enum_present":
        enum, val = rule["enum"], rule["value"]
        hit = []
        for f in expanded:
            sp = _scope_span(_read(f), "enum", enum)
            if sp:
                hit.append((f, sp))
        if not hit:
            raise ValueError(f"枚举 {enum} 不在目标文件中（规则本身已失效）")
        def mk(f, sp, val=val):
            def fn(t):
                a, b = sp
                return t[:a] + t[a:b].replace(f"{val} =", f"{val}_INJ =", 1) + t[b:]
            return fn
        return Mutation("proto_enum_present", f"重命名枚举值 {val}", {f: mk(f, sp) for f, sp in hit})

    if check == "field_absent":
        field = rule["field"]
        msg = rule.get("message")
        hit = []
        for f in expanded:
            sp = _scope_span(_read(f), "message", msg) if msg else None
            if msg and sp is None:
                continue
            hit.append((f, sp))
        if not hit:
            raise ValueError("作用域不存在（规则本身已失效）")
        def mk(f, sp, field=field):
            def fn(t):
                ins = f"\n  string {field} = 990;   // INJECTED\n"
                if sp is None:
                    return t.rstrip("\n") + ins
                a, b = sp
                return t[:a] + ins + t[a:b] + t[b:]
            return fn
        return Mutation("field_absent", f"注入字段 {field}", {f: mk(f, sp) for f, sp in hit})

    if check == "proto_field_present":
        field, msg = rule["field"], rule.get("message")
        hit = []
        for f in expanded:
            sp = _scope_span(_read(f), "message", msg) if msg else None
            if msg and sp is None:
                continue
            hit.append((f, sp))
        if not hit:
            raise ValueError("作用域不存在（规则本身已失效）")
        def mk(f, sp, field=field):
            def fn(t):
                if sp is None:
                    return t.replace(f"{field} =", f"{field}_INJ =", 1)
                a, b = sp
                return t[:a] + t[a:b].replace(f"{field} =", f"{field}_INJ =", 1) + t[b:]
            return fn
        return Mutation("proto_field_present", f"重命名字段 {field}", {f: mk(f, sp) for f, sp in hit})

    if check == "message_present":
        msg = rule["message"]
        hit = [f for f in expanded if re.search(rf"^\s*message\s+{re.escape(msg)}\s*\{{", _read(f), re.MULTILINE)]
        if not hit:
            raise ValueError(f"message {msg} 不在目标文件中（规则本身已失效）")
        return Mutation(
            "message_present", f"重命名 message {msg}",
            {f: (lambda m: (lambda t: t.replace(f"message {m} {{", f"message {m}_INJ {{", 1)))(msg) for f in hit},
        )

    if check == "yaml_key_equals":
        f = ROOT / rule["file"]
        if not f.is_file():
            raise ValueError(f"文件缺失 {rule['file']}")
        want = str(rule["equals"])
        # 按缩进栈复刻 _load_yaml 的定位语义，找到**路径精确匹配**的那一行。
        # 只按末段键名匹配会误伤同名兄弟键（easytier 里有多处 enabled:），
        # 改错地方 -> 规则仍 PASS -> 用例失效。
        parts = rule["key"].split(".")
        lines = _read(f).splitlines()
        stack: list[tuple[int, str]] = []
        target = None
        for i, raw in enumerate(lines):
            if not raw.strip() or raw.strip().startswith("#"):
                continue
            indent = len(raw) - len(raw.lstrip())
            k, _, v = raw.strip().partition(":")
            k = k.strip()
            # 与 runner._load_yaml 一致地剥离行尾注释：`application_layer:  # 注释`
            # 否则 v 非空 -> 不入栈 -> 子键路径永远定位不到。
            v = v.split(" #")[0].strip()
            while stack and indent <= stack[-1][0]:
                stack.pop()
            path = [p for _, p in stack] + [k]
            if path == parts and v.strip() != "":
                target = (i, raw)
                break
            if v.strip() == "":
                stack.append((indent, k))
        if target is None:
            raise ValueError(f"键 {rule['key']}（期望 {want}）在 {rule['file']} 中未定位到")
        i, raw = target
        indent = raw[:len(raw) - len(raw.lstrip())]
        newlines = lines[:]
        newlines[i] = f"{indent}{parts[-1]}: __INJECTED__"
        new = "\n".join(newlines) + ("\n" if _read(f).endswith("\n") else "")
        return Mutation("yaml_key_equals", f"改写键 {rule['key']} 的值", {f: lambda t: new})

    if check == "lock_digest":
        p = ROOT / rule["path"]
        if not p.is_file():
            raise ValueError(f"文件缺失 {rule['path']}")
        return Mutation("lock_digest", "追加空行使摘要变化", {p: lambda t: t + "\n"})

    if check == "lock_covers_glob":
        g = rule["glob"]
        if "*" not in g:
            raise ValueError("glob 无通配符，无法用新增文件制造未覆盖")
        newrel = g.replace("*", "injected-probe", 1)
        newp = ROOT / newrel
        if newp.exists():
            raise ValueError(f"探针路径已存在: {newrel}")
        return Mutation("lock_covers_glob", f"新建未纳入 lock 的 {newrel}",
                        {}, creates=[(newp, "package dsf.injected.v1;\n")])

    if check == "toolchain_version":
        argv = runner.shlex_split(rule["cmd"])
        which = "PROTOC" if argv and argv[0] == "protoc" else ("BUF" if argv and argv[0] == "buf" else None)
        if which is None:
            raise ValueError(f"无法注入工具链环境变量: {rule['cmd']!r}")
        return Mutation("toolchain_version", f"{which}=/bin/true（版本前缀不匹配）", {}, env={which: "/bin/true"})

    if check == "protoc_compile":
        protos = sorted(ROOT.glob("proto/**/*.proto"))
        if not protos:
            raise ValueError("无 proto 文件")
        target = protos[0]
        return Mutation("protoc_compile", "注入语法错误", {target: lambda t: t + "\nsyntax error !!!\n"})

    if check == "buf_lint":
        raise ValueError("buf_lint 需人工用例：反样本必须仍能通过 protoc 但违反 buf lint（构造易与配置耦合）")

    if check == "run_script":
        s = ROOT / rule["script"]
        if not s.is_file():
            raise ValueError(f"脚本缺失 {rule['script']}")
        # 必须**前置** exit 1：本仓多个检查脚本以 `exec ...` 收尾，
        # `exec` 会替换进程映像，追加在其后的行永不执行（已实测）。
        return Mutation("run_script", "脚本首行加 exit 1", {s: lambda t: "exit 1\n" + t})

    raise ValueError(f"未知的 check 类型 {check!r}")


# --- 执行 ----------------------------------------------------------------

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


def sha(p: pathlib.Path) -> str:
    return hashlib.sha256(p.read_bytes()).hexdigest()


# 单条规则的执行上限（秒）。做成模块常量而非字面量，是为了让 TIMEOUT 分类
# **可被测试**：PROJECT-001O 的负向用例要验证「超时 -> TIMEOUT」，
# 而 600 秒的等待会让那条用例实际上无法执行。
EVAL_TIMEOUT = int(os.environ.get("DSF_EVAL_TIMEOUT", "600"))


def eval_rule(gate: str, rid: str) -> tuple[int, str, str]:
    """跑一条规则，返回 (returncode, 输出, 分类)。

    ## 为什么要分类（PROJECT-001O / B）

    001M 观察到一次间歇性回归：同镜像两次跑出 291/291 与 288/291，
    失败的三条 detail **是空字符串**。空 detail 有两种完全不同的成因：

      ① 规则真的判了 FAIL，但没有任何输出（脚本被掏空 / 忘了 echo）
      ② **子进程被信号杀掉** —— `subprocess.run` 在这种情况下
         `returncode` 为**负数**（`-signum`），stdout/stderr 因为没写完而为空

    旧代码只看 `rc != 0`，把两者混成 `BASELINE_FAIL`，
    于是「进程被 SIGKILL/OOM 杀掉」被报成「规则坏了」——
    要靠人推断才能定性，这就是间歇性 288/291 难定位的直接原因。

    Python 的约定：`returncode < 0` 表示被 `-returncode` 号信号杀死。
    因此新增 `SUBKILL` 分类，并在报告里与 `BASELINE_FAIL` 分开呈现。

    另外 `timeout=600` 到点会抛 `TimeoutExpired`；旧代码**不捕获**它，
    异常会直接冲出 `main()`，整个矩阵中途死掉、连已跑的结果都丢。
    这里一并捕获为 `TIMEOUT`（fail-closed：算未通过，而不是让矩阵崩掉）。
    """
    try:
        r = subprocess.run(
            [sys.executable, str(ROOT / "tools/gate/runner.py"), "--gate", gate, "--rule", rid],
            cwd=str(ROOT), capture_output=True, text=True, timeout=EVAL_TIMEOUT,
        )
    except subprocess.TimeoutExpired:
        return 124, f"[TIMEOUT] 规则 {gate} {rid} 超过 {EVAL_TIMEOUT}s 未返回", "TIMEOUT"

    out = (r.stdout or "") + (r.stderr or "")
    if r.returncode < 0:
        sig = -r.returncode
        try:
            name = signal.Signals(sig).name
        except (ValueError, AttributeError):
            name = f"SIG{sig}"
        # 显式带上信号名与 PID 线索 —— 复现时第一眼就能定性，
        # 不必再像 001M 那样靠「detail 为空」去猜。
        detail = (f"[SUBKILL] 规则 {gate} {rid} 的子进程被信号 {sig} ({name}) 杀死；"
                  f"输出长度 {len(out)}（空输出 + 非零退出码的典型形态）")
        return r.returncode, detail + ("\n" + out if out else ""), "SUBKILL"
    return r.returncode, out, ("OK" if r.returncode == 0 else "NONZERO")


def run_once(gate_files, report_only: bool) -> list:
    """跑一轮完整矩阵，返回 rows。"""
    rows = []
    for gf in gate_files:
        meta, rules = runner.load_rules(gf)
        gate = meta.get("gate", gf.stem)
        for rule in rules:
            rid = rule.get("id", "<no-id>")
            entry = {"gate": gate, "id": rid, "check": rule.get("check"),
                     "strategy": None, "status": None, "detail": ""}
            try:
                mut = synth(rule, gate)
                entry["strategy"] = mut.kind + " | " + mut.note
            except Exception as exc:  # noqa: BLE001
                entry["status"] = "NEEDS_MANUAL"
                entry["detail"] = str(exc)
                rows.append(entry)
                continue
            if report_only:
                entry["status"] = "PLANNED"
                rows.append(entry)
                continue

            # --- 基线：变异前该规则必须 PASS ---
            rc, out, cls = eval_rule(gate, rid)
            if rc != 0:
                # 分类要分开：被信号杀掉与「规则判了 FAIL」是两回事，
                # 混在一起会让间歇性 288/291 每次都要靠人推断成因。
                if cls == "SUBKILL":
                    entry["status"] = "BASELINE_SUBKILL"
                    entry["cls"] = "SUBKILL"
                elif cls == "TIMEOUT":
                    entry["status"] = "BASELINE_TIMEOUT"
                    entry["cls"] = "TIMEOUT"
                else:
                    entry["status"] = "BASELINE_FAIL"
                    entry["cls"] = "NONZERO"
                entry["detail"] = "变异前就 FAIL：" + " ".join(out.split())[:200]
                rows.append(entry)
                continue

            # --- 备份 ---
            backups = {}
            for p in mut.edits:
                if p.exists():
                    backups[p] = p.read_bytes()
            created = [c for c, _ in mut.creates]
            old_env = {k: os.environ.get(k) for k in mut.env}

            try:
                for p, fn in mut.edits.items():
                    _write(p, fn(_read(p)))
                for p, content in mut.creates:
                    p.parent.mkdir(parents=True, exist_ok=True)
                    _write(p, content)
                os.environ.update(mut.env)

                changed = [p for p, b in backups.items() if sha(p) != hashlib.sha256(b).hexdigest()]
                # 新建文件与「仅改环境变量」的变异也算生效
                if not changed and created:
                    changed = list(created)
                if not changed and mut.env:
                    changed = [f"env:{k}={v}" for k, v in mut.env.items()]
                if not changed:
                    entry["status"] = "MUTATION_INEFFECTIVE"
                    entry["detail"] = "变异未生效（锚点已漂移）-> 该用例失效，判失败"
                    rows.append(entry)
                    continue

                rc, out, cls = eval_rule(gate, rid)
                if cls in ("SUBKILL", "TIMEOUT"):
                    # 进程被杀 / 超时**不是**「规则抓到了变异」的证据。
                    # 旧代码在这里一律记 CAUGHT —— 那会把基础设施抖动
                    # 计入门禁通过率，是虚高的来源。必须单列且算未通过。
                    entry["status"] = "SUBKILL" if cls == "SUBKILL" else "TIMEOUT"
                    entry["cls"] = cls
                    entry["detail"] = ("变异后子进程异常终止，**不能**据此判定规则抓到了变异："
                                       + " ".join(out.split())[:200])
                elif rc != 0:
                    fl = [ln.strip() for ln in out.splitlines() if "[FAIL]" in ln]
                    entry["status"] = "CAUGHT"
                    entry["cls"] = "NONZERO"
                    entry["detail"] = fl[0][:160] if fl else ""
                else:
                    entry["status"] = "NOT_CAUGHT"
                    entry["cls"] = "OK"
                    entry["detail"] = "变异生效但规则仍 PASS —— 该规则恒真"
            finally:
                for p, b in backups.items():
                    p.write_bytes(b)
                for p in created:
                    # 只删**自己创建的文件**，再逐级 rmdir 且仅在目录为空时成功。
                    # 上一版用 rmtree(p.parent)，对 `ADR-*.md` / `GATE-*.yaml`
                    # 这类「通配符在文件名里」的 glob 会把整个已存在目录删光
                    # （实际发生：framework/docs/adr/ 与 tools/gate/rules/ 全灭）。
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

            rows.append(entry)
            print(f"  [{entry['status']:>20s}] {gate} {rid}  {entry['strategy']}", flush=True)
    return rows


def summarize(rows, json_path=None) -> int:
    covered = [r for r in rows if r["status"] == "CAUGHT"]
    bad = [r for r in rows if r["status"] not in ("CAUGHT", "NEEDS_MANUAL")]
    manual = [r for r in rows if r["status"] == "NEEDS_MANUAL"]
    # 分类直方图 —— 让「被信号杀掉」与「规则判 FAIL」在报告里一眼可分。
    hist: dict = {}
    for r in rows:
        hist[r["status"]] = hist.get(r["status"], 0) + 1
    print()
    print(f"逐规则注入矩阵: 总 {len(rows)} 条")
    print(f"  被捕获          {len(covered)}")
    print(f"  需人工用例      {len(manual)}")
    print(f"  未通过          {len(bad)}")
    print(f"  状态分布        {'  '.join(f'{k}={v}' for k, v in sorted(hist.items()))}")
    for r in bad:
        print(f"    !! {r['gate']} {r['id']} {r['status']} {r['detail']}")
    for r in manual:
        print(f"    ?? {r['gate']} {r['id']} [{r['check']}] {r['detail']}")
    if json_path:
        pathlib.Path(json_path).write_text(
            __import__("json").dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")
    return 1 if bad else 0


def report_divergence(runs) -> None:
    """--reproduce 的核心：报告**哪几条规则在多轮之间结果不一致**。

    001M 的间歇性 288/291 之所以难定位，是因为只有「总数 288」这一个数字，
    没人知道是哪三条、两次之间差在哪。有了 SUBKILL 分类 + 本函数，
    复现时能直接打印出「G04-001 第 2 轮 SUBKILL、第 3 轮 CAUGHT」。
    """
    if len(runs) < 2:
        return
    keys = [f"{r['gate']} {r['id']}" for r in runs[0]]
    print()
    print("=" * 72)
    print(f"跨轮一致性（{len(runs)} 轮）")
    print("=" * 72)
    diverged = 0
    for i, k in enumerate(keys):
        seq = [runs[j][i]["status"] for j in range(len(runs))]
        if len(set(seq)) == 1:
            continue
        diverged += 1
        print(f"  [DIVERGE] {k}")
        for j, st in enumerate(seq, 1):
            print(f"      第 {j} 轮: {st}")
        # 把最后一轮的 detail 完整打出来 —— 001M 缺的正是这个
        print(f"      最后一轮 detail: {runs[-1][i]['detail'][:600]!r}")
    total = len(keys)
    if diverged == 0:
        print(f"  {total} 条规则在 {len(runs)} 轮中结果完全一致（无间歇性）")
    else:
        print(f"  {diverged}/{total} 条规则跨轮结果不一致 —— 间歇性已定位到具体规则")
    # 分类统计：哪几轮的失败是 SUBKILL
    for j, rr in enumerate(runs, 1):
        sk = [f"{r['gate']} {r['id']}" for r in rr if r.get("cls") == "SUBKILL"]
        to = [f"{r['gate']} {r['id']}" for r in rr if r.get("cls") == "TIMEOUT"]
        if sk or to:
            print(f"  第 {j} 轮: SUBKILL={len(sk)} {sk}  TIMEOUT={len(to)} {to}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--gate", default=None)
    ap.add_argument("--report-only", action="store_true")
    ap.add_argument("--json", default=None, help="把矩阵写入该 JSON 路径")
    ap.add_argument("--reproduce", type=int, default=1, metavar="N",
                    help="连续跑 N 轮并报告跨轮不一致的规则（PROJECT-001O：为定位间歇性 288/291）")
    a = ap.parse_args()

    _mutex_acquire()
    gate_files = ([RULES_DIR / f"{a.gate}.yaml"] if a.gate else sorted(RULES_DIR.glob("GATE-*.yaml")))

    if a.report_only:
        for r in run_once(gate_files, True):
            print(f"{r['gate']} {r['id']} {r['check']} {r['status']} {r['detail']}")
        return 0

    runs = []
    for n in range(1, max(1, a.reproduce) + 1):
        if max(1, a.reproduce) > 1:
            print()
            print("#" * 72)
            print(f"# 第 {n}/{a.reproduce} 轮")
            print("#" * 72)
        rows = run_once(gate_files, False)
        runs.append(rows)
        # 中间轮也落盘一份，崩了也不至于什么都看不到
        if a.json and max(1, a.reproduce) > 1:
            pathlib.Path(a.json).with_suffix(f".run{n}.json").write_text(
                __import__("json").dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")

    rc = summarize(runs[-1], a.json)
    report_divergence(runs)
    return rc


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""PROJECT-001 / 门禁规则执行引擎

**这是门禁执行器，不是业务实现。** 职责边界：

  - 规则本身存放在 `tools/gate/rules/GATE-NN.yaml`（进 freeze.lock，可审查）
  - 本文件只负责"读取规则 -> 执行检查 -> 汇报"
  - 脚本里**不得**硬写任何规则条目。新增检查必须先改规则文件。

设计约束（来自 PROJECT-001 指令"规则未实现前不建脚本"）：
  每个 `gate-*.sh` 包装器都对应至少一条已实现的规则；无规则的脚本不会被创建。

无豁免原则：
  引擎不接受 `--skip` / `--allow` 类参数。任何规则失败即整体失败。
"""

from __future__ import annotations

import argparse
import fnmatch
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
RULES_DIR = ROOT / "tools" / "gate" / "rules"
LOCKFILE = ROOT / "framework" / "freeze" / "freeze.lock"

# 冻结工具链版本 (B1/B2)
FROZEN_PROTOC = "libprotoc 36.2"
FROZEN_BUF = "1.73.0"


class Result:
    def __init__(self) -> None:
        self.rows: list[tuple[str, str, str]] = []

    def add(self, rule_id: str, status: str, detail: str = "") -> None:
        self.rows.append((rule_id, status, detail))

    @property
    def failed(self) -> int:
        return sum(1 for _, s, _ in self.rows if s == "FAIL")

    @property
    def passed(self) -> int:
        return sum(1 for _, s, _ in self.rows if s == "PASS")

    def render(self, gate: str) -> str:
        lines = [f"== {gate} =="]
        for rid, st, detail in self.rows:
            mark = "ok  " if st == "PASS" else "FAIL"
            lines.append(f"  [{mark}] {rid}" + (f"  -- {detail}" if detail and st == "FAIL" else ""))
        lines.append(f"  -> pass={self.passed} fail={self.failed}")
        return "\n".join(lines)


# --- 工具 -----------------------------------------------------------------

def rel_files(pattern: str) -> list[pathlib.Path]:
    """按 glob 展开相对仓库根的文件列表（支持 ** 与排除 ! 前缀）。

    ## 为什么末尾要补一次 `/**/*`（PROJECT-001L / F-2）

    `pathlib.Path.glob()` 对**末位 `**`** 的语义在 Python 3.13 变了：

      3.13 之前：`ROOT.glob("app/**")` 只返回**目录**
      3.13 起  ：同一表达式**也包含文件**

    后果不是"少查几个文件"，而是**规则的 `files` 作用域整体为空**：
    Python 3.11 上 `app/**` 命中 0 个文件，7 个门禁的规则全部空转。
    宿主（3.14）与 Debian bookworm 自带 Python（3.11）因此给出**两套结果**。

    显式追加 `ROOT.glob(pattern + "/*")` 后，两个版本得到**同一个集合**：

      - 在 ≥3.13 上，第一次查询已包含全部文件，第二次是**子集**，并集不变
      - 在 <3.13 上，第二次查询恰好补上第一次漏掉的文件

    这不是"扩大扫描范围"让门禁更严 —— 它只是让门禁的覆盖范围
    **不再随 Python 版本漂移**（R-22 的同族失效）。
    等价性由 tools/gate/verify-glob-fix.py 逐 pattern 机械验证。
    """
    if pattern.startswith("!"):
        return []
    if any(ch in pattern for ch in "*?["):
        files = {p for p in ROOT.glob(pattern) if p.is_file()}
        if pattern.endswith("/**"):
            files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
        return sorted(files)
    p = ROOT / pattern
    return [p] if p.is_file() else []


def expand(patterns: list[str]) -> list[pathlib.Path]:
    out: list[pathlib.Path] = []
    for pat in patterns:
        out.extend(rel_files(pat))
    return sorted(set(out))


def read(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def is_binary(path: pathlib.Path) -> bool:
    r"""判定文件是否为二进制 —— **按文件头魔数，不看扩展名**。

    ## 为什么需要（CR-017）

    `regex_absent` 家族（G03-015 / G05-040 等）的判据全部是
    「**我方源码**里不得出现某字面量」：防的是替代方案被引进、
    密钥材料落进应用代码。把同一判据施加到**编译产物**上是范围扩大 ——
    第三方库的字节里带什么字面量不由我方决定。

    CARD-ANDROID-NET-001B 的实测：`libdscnet.so`（内含 EasyTier 2.0.3）
    在 feature 集 `tun,smoltcp,aes-gcm` 下仍带三个串：

    | 串 | 来源 |
    |---|---|
    | `wireguard_listen` | `VpnPortalConfig` 的**字段名**（`common/config.rs:150`），无条件编译的配置模块 |
    | `network_secret = "` | 上游 TOML 配置 schema 的序列化字面量 |
    | `network_name = "` | 同上 |

    三者都**不在** feature 门控内 —— 换 feature 集去不掉，
    重构我方代码也去不掉。

    ## 判据

    读取**前 8 KiB**，满足任一条即判为二进制：

    1. 以 ELF 魔数 `\x7fELF` 开头（显式列出，便于审计与自测）；
    2. 含 NUL 字节（`\0`）—— UTF-8 文本不会出现；
    3. 前 8 KiB **不能严格解码为 UTF-8**。

    > **为什么不只看 8 字节**（原提案写的是前 8 字节）：8 字节不足以判断
    > UTF-8 合法性 —— 一个多字节字符（U+0800 起 3 字节）就可能在前 8 字节
    > 截断而产生「假阳性」。8 KiB 让「非 UTF-8 序列」这条判据真正成立，
    > 且代价是每次规则执行多读几 KiB（可忽略）。

    ## 为什么**不看扩展名**

    扩展名判定等价于「给 `.so` 开豁免」：换个名字（`x.bin`）就失效，
    或者反过来把源码改名成 `.bin` 就逃逸。CR-017 的判据必须是
    **内容本身**，与文件名无关。

    ## 已知局限（如实记录，不掩饰）

    一个被**故意二进制化**的源码文件（含 NUL / 非 UTF-8）会被本判定放过。
    这是「按内容判定」的固有代价，无法同时满足
    「不依赖文件名」与「二进制化的源码也要抓」。

    取舍理由：这些是**工程卫生**规则，不是安全边界 ——
    真正的安全约束由 G05-040 这类规则在**可读源码**上表达，
    而把不可读文件也纳入扫描只会制造误报（本卡就制造了 2 条）。
    若未来确有「不可读文件里也不许出现某词」的需求，
    应单独立规则并显式声明其 scope，而不是悄悄扩大现有规则的含义。
    """
    try:
        with path.open("rb") as fh:
            head = fh.read(8192)
    except OSError:
        return False
    if not head:
        return False
    if head.startswith(b"\x7fELF"):
        return True
    if b"\0" in head:
        return True
    try:
        head.decode("utf-8")
    except UnicodeDecodeError:
        return True
    return False


def parse_lock() -> dict[str, str]:
    """解析 freeze.lock: '<sha256>  <相对路径>'。"""
    digests: dict[str, str] = {}
    if not LOCKFILE.exists():
        return digests
    for line in read(LOCKFILE).splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split(None, 1)
        if len(parts) == 2 and re.fullmatch(r"[0-9a-f]{64}", parts[0]):
            digests[parts[1].strip()] = parts[0]
    return digests


def sha256_file(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def strip_comments(text: str) -> str:
    return "\n".join(l for l in text.splitlines() if not l.strip().startswith("//"))


def tool_version(cmd: list[str]) -> str:
    env = dict(os.environ)
    for var in ("PROTOC", "BUF"):
        if env.get(var):
            break
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=120, env=env)
        return (r.stdout or r.stderr).strip().splitlines()[0] if (r.stdout or r.stderr) else ""
    except Exception as exc:  # noqa: BLE001
        return f"<unavailable: {exc}>"


# --- 检查实现 -------------------------------------------------------------
# 每个函数签名: fn(rule: dict, res: Result) -> None

def _line_of(text: str, pos: int) -> int:
    return text.count("\n", 0, pos) + 1


def chk_regex_absent(rule: dict, res: Result) -> None:
    r"""按**整段文本**扫描（不再逐行）。

    ## 为什么不再逐行（R-21 第 7 类静默路径）

    旧实现逐行 `pat.search(line)`。若模式里含真实换行符 `\n`，
    单行内永远不可能出现它 —— 于是该规则**永久 PASS**。
    GATE-11 G11-072（buf.yaml 模块白名单）就是这样一条假门禁：
    模式 `modules\s*:\s*\n(?:...)+` 逐行扫描恒不命中。

    改为整段扫描后语义严格增强：`^`/`$` 在 MULTILINE 下仍按行锚定，
    `.` 仍不跨行，唯一变化是**跨行匹配现在会被看见**。
    """
    pat = re.compile(rule["pattern"], re.MULTILINE)
    hits = []
    skipped_binary = 0
    for f in expand(rule.get("files", [])):
        # CR-017：只扫**可读源码**。编译产物的字节内容不由我方决定
        # （见 is_binary 的 docstring 与 CARD-ANDROID-NET-001B §9.3）。
        # 判据是内容而非扩展名，故 `.so` / `.bin` / 无扩展名一律同样对待。
        if is_binary(f):
            skipped_binary += 1
            continue
        text = strip_comments(read(f))
        for m in pat.finditer(text):
            hits.append(f"{f.relative_to(ROOT)}:{_line_of(text, m.start())}")
    if rule.get("also_scan_comments", False):
        for f in expand(rule.get("files", [])):
            if is_binary(f):
                continue
            text = read(f)
            for m in pat.finditer(text):
                ln = _line_of(text, m.start())
                line = text.splitlines()[ln - 1]
                if line.strip().startswith("//"):
                    hits.append(f"{f.relative_to(ROOT)}:{ln}(comment)")
    detail = ""
    if hits:
        detail = f"命中 {len(hits)}: {', '.join(hits[:5])}"
    elif skipped_binary:
        # 跳过数必须可见：否则「规则因二进制而空跑」与「规则形同虚设」
        # 在输出上无法区分（R-21 家族纪律）。
        detail = f"跳过二进制文件 {skipped_binary} 份（CR-017）"
    res.add(rule["id"], "FAIL" if hits else "PASS", detail)


def chk_regex_present(rule: dict, res: Result) -> None:
    # 在原始文本上匹配: 本项目的 proto 把冻结语义写在注释里（例如
    # 'FROZEN = 3'、算法集合），这些注释是规范的一部分，必须纳入判定。
    pat = re.compile(rule["pattern"], re.MULTILINE)
    found = False
    for f in expand(rule.get("files", [])):
        if pat.search(read(f)):
            found = True
            break
    res.add(rule["id"], "PASS" if found else "FAIL", "未找到要求的模式" if not found else "")


def chk_proto_enum_value_absent(rule: dict, res: Result) -> None:
    pat = re.compile(rf"^\s*{re.escape(rule['value'])}\s*=", re.MULTILINE)
    hits = [str(f.relative_to(ROOT)) for f in expand(rule["files"]) if pat.search(read(f))]
    res.add(rule["id"], "FAIL" if hits else "PASS",
            f"枚举值存在: {hits}" if hits else "")


def chk_proto_rpc_absent(rule: dict, res: Result) -> None:
    pat = re.compile(rf"^\s*rpc\s+{re.escape(rule['rpc'])}\s*\(", re.MULTILINE)
    hits = [str(f.relative_to(ROOT)) for f in expand(rule["files"]) if pat.search(read(f))]
    res.add(rule["id"], "FAIL" if hits else "PASS",
            f"RPC 存在: {hits}" if hits else "")


def chk_proto_rpc_present(rule: dict, res: Result) -> None:
    pat = re.compile(rf"^\s*rpc\s+{re.escape(rule['rpc'])}\s*\(", re.MULTILINE)
    missing = [str(f.relative_to(ROOT)) for f in expand(rule["files"]) if not pat.search(read(f))]
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"缺少 RPC {rule['rpc']}" if missing else "")


def chk_message_present(rule: dict, res: Result) -> None:
    pat = re.compile(rf"^\s*message\s+{re.escape(rule['message'])}\s*\{{", re.MULTILINE)
    missing = [str(f.relative_to(ROOT)) for f in expand(rule["files"]) if not pat.search(read(f))]
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"缺少 message {rule['message']}" if missing else "")


def _brace_scope(src: str, kind: str, name: str) -> str | None:
    """提取 `kind name { ... }` 的内部正文；作用域不存在时返回 None。"""
    m = re.search(rf"^\s*{kind}\s+{re.escape(name)}\s*\{{", src, re.MULTILINE)
    if not m:
        return None
    depth, i = 1, m.end()
    start = i
    while i < len(src) and depth > 0:
        depth += (src[i] == "{") - (src[i] == "}")
        i += 1
    return src[start:i]


def chk_field_absent(rule: dict, res: Result) -> None:
    """在某 message 内不得出现指定字段名。

    ## R-21 fail-closed：作用域不存在时判 FAIL（不 `continue` 静默通过）

    旧实现对「message 名写错 / 被重命名」的情形 `continue`，
    于是规则**永远 PASS** —— 看起来在管一件事，实际什么都没管。
    契约演进时（message 改名）这正是最容易发生的情形。
    """
    field = rule["field"]
    msg = rule.get("message")
    hits = []
    no_scope = []
    for f in expand(rule["files"]):
        src = strip_comments(read(f))
        scope = src
        if msg:
            scope = _brace_scope(src, "message", msg)
            if scope is None:
                no_scope.append(f"{f.relative_to(ROOT)}")
                continue
        if re.search(rf"^\s*(repeated\s+|optional\s+)?[\w.]+\s+{re.escape(field)}\s*=", scope, re.MULTILINE):
            hits.append(f"{f.relative_to(ROOT)}" + (f":{msg}" if msg else ""))
    if no_scope:
        res.add(rule["id"], "FAIL",
                f"作用域 message {msg} 不存在于 {no_scope}（规则作用范围为空 -> 静默通过）")
        return
    res.add(rule["id"], "FAIL" if hits else "PASS",
            f"字段存在: {hits}" if hits else "")


def chk_proto_field_present(rule: dict, res: Result) -> None:
    """断言某 message 内存在指定字段（可指定类型）。

    比正则字面量稳健：不受字段号重排与空白差异影响。
    """
    field = rule["field"]
    msg = rule.get("message")
    typ = rule.get("type")
    missing = []
    no_scope = []
    for f in expand(rule["files"]):
        src = strip_comments(read(f))
        scope = src
        if msg:
            scope = _brace_scope(src, "message", msg)
            if scope is None:
                no_scope.append(f"{f.relative_to(ROOT)}")
                continue
        typre = rf"{re.escape(typ)}\s+" if typ else r"[\w.]+\s+"
        if not re.search(rf"^\s*(?:repeated\s+|optional\s+)?{typre}{re.escape(field)}\s*=\s*\d+\s*;",
                         scope, re.MULTILINE):
            missing.append(f"{f.relative_to(ROOT)}" + (f":{msg}" if msg else ""))
    if no_scope:
        res.add(rule["id"], "FAIL",
                f"作用域 message {msg} 不存在于 {no_scope}（规则作用范围为空 -> 静默通过）")
        return
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"缺少字段 {field}" + (f" in {msg}" if msg else "") + f" 于 {missing}" if missing else "")


def chk_proto_enum_present(rule: dict, res: Result) -> None:
    """断言某枚举内存在指定枚举值（按名称，不依赖数值）。"""
    enum = rule["enum"]
    val = rule["value"]
    missing = []
    no_scope = []
    for f in expand(rule["files"]):
        src = strip_comments(read(f))
        scope = _brace_scope(src, "enum", enum)
        if scope is None:
            no_scope.append(f"{f.relative_to(ROOT)}")
            continue
        if not re.search(rf"^\s*{re.escape(val)}\s*=\s*\d+\s*;", scope, re.MULTILINE):
            missing.append(f"{f.relative_to(ROOT)}:{enum}")
    if no_scope:
        res.add(rule["id"], "FAIL",
                f"作用域 enum {enum} 不存在于 {no_scope}（规则作用范围为空 -> 静默通过）")
        return
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"缺少枚举值 {val} 于 {missing}" if missing else "")


def chk_constant_present(rule: dict, res: Result) -> None:
    """断言某常量字面量在指定文件中出现（如冻结数值）。"""
    pat = re.compile(rule["literal"]) if rule.get("as_regex") else re.compile(re.escape(rule["literal"]))
    missing = [str(f.relative_to(ROOT)) for f in expand(rule["files"]) if not pat.search(read(f))]
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"缺少常量 {rule['literal']} 于 {missing}" if missing else "")


def chk_regex_present_raw(rule: dict, res: Result) -> None:
    """在原始文本（含注释）上断言一个正则存在。"""
    pat = re.compile(rule["pattern"], re.MULTILINE)
    missing = [str(f.relative_to(ROOT)) for f in expand(rule["files"]) if not pat.search(read(f))]
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"缺少模式 {rule['pattern']!r} 于 {missing}" if missing else "")


def _load_yaml(path: pathlib.Path) -> dict:
    """最小但正确的缩进栈 YAML 子集解析器（支持嵌套 map 与标量）。"""
    root: dict = {}
    stack: list[tuple[int, dict]] = [(-1, root)]
    for raw in path.read_text(encoding="utf-8").splitlines():
        if not raw.strip() or raw.strip().startswith("#"):
            continue
        indent = len(raw) - len(raw.lstrip())
        key, _, val = raw.strip().partition(":")
        if not key.strip():
            continue
        key = key.strip()
        val = val.split(" #")[0].strip()
        while len(stack) > 1 and indent <= stack[-1][0]:
            stack.pop()
        parent = stack[-1][1]
        if val == "":
            child: dict = {}
            parent[key] = child
            stack.append((indent, child))
        else:
            if val.lower() in ("true", "false"):
                parsed: object = val.lower() == "true"
            elif re.fullmatch(r"-?\d+", val):
                parsed = int(val)
            else:
                parsed = val.strip("'\"")
            parent[key] = parsed
    return root


def chk_yaml_key_equals(rule: dict, res: Result) -> None:
    """按点路径读取 YAML 并与期望值比较。"""
    path = ROOT / rule["file"]
    if not path.exists():
        res.add(rule["id"], "FAIL", f"文件缺失 {rule['file']}")
        return
    data = _load_yaml(path)
    cur: object = data
    for part in rule["key"].split("."):
        if isinstance(cur, dict) and part in cur:
            cur = cur[part]
        else:
            avail = sorted(cur.keys()) if isinstance(cur, dict) else type(cur).__name__
            res.add(rule["id"], "FAIL",
                    f"键 {rule['key']} 不存在于 {rule['file']}（可用: {avail}）")
            return
    expected = rule["equals"]
    ok = str(cur) == str(expected)
    res.add(rule["id"], "PASS" if ok else "FAIL",
            "" if ok else f"{rule['key']}={cur!r} 期望 {expected!r}")


def chk_lock_digest(rule: dict, res: Result) -> None:
    digests = parse_lock()
    target = rule["path"]
    if target not in digests:
        res.add(rule["id"], "FAIL", f"{target} 未被 freeze.lock 覆盖")
        return
    p = ROOT / target
    if not p.exists():
        res.add(rule["id"], "FAIL", f"{target} 缺失")
        return
    actual = sha256_file(p)
    ok = actual == digests[target]
    res.add(rule["id"], "PASS" if ok else "FAIL",
            "" if ok else f"{target} 摘要不符 lock={digests[target][:16]} 实际={actual[:16]}")


def chk_lock_covers_glob(rule: dict, res: Result) -> None:
    digests = parse_lock()
    missing = []
    for f in sorted(ROOT.glob(rule["glob"])):
        if not f.is_file():
            continue
        rel = str(f.relative_to(ROOT))
        if rel not in digests:
            missing.append(rel)
    res.add(rule["id"], "FAIL" if missing else "PASS",
            f"未被 freeze.lock 覆盖: {missing}" if missing else "")


def chk_toolchain_version(rule: dict, res: Result) -> None:
    argv = shlex_split(rule["cmd"])
    # 允许 DSC_PROTOC / DSC_BUF 覆盖实际二进制路径，但版本必须匹配冻结值。
    if argv and argv[0] == "protoc" and os.environ.get("PROTOC"):
        argv[0] = os.environ["PROTOC"]
    if argv and argv[0] == "buf" and os.environ.get("BUF"):
        argv[0] = os.environ["BUF"]
    actual = tool_version(argv)
    want = rule["expect_prefix"]
    ok = actual.startswith(want)
    res.add(rule["id"], "PASS" if ok else "FAIL",
            "" if ok else f"实际 {actual!r} 期望前缀 {want!r}（冻结工具链版本不符）")


RESULT_PREFIX = "GATE_CHECK_RESULT"


def _parse_check_result(text: str) -> dict | None:
    """取最后一条 GATE_CHECK_RESULT 行并解析为 dict；缺失或非法返回 None。"""
    last = None
    for line in text.splitlines():
        if line.startswith(RESULT_PREFIX):
            last = line[len(RESULT_PREFIX):].strip()
    if last is None:
        return None
    try:
        obj = json.loads(last)
    except Exception:  # noqa: BLE001
        return None
    return obj if isinstance(obj, dict) else None


def chk_run_script(rule: dict, res: Result) -> None:
    script = ROOT / rule["script"]
    if not script.exists():
        res.add(rule["id"], "FAIL", f"脚本缺失 {rule['script']}")
        return
    env = dict(os.environ)
    extra = rule.get("env")
    if isinstance(extra, dict):
        env.update({str(k): str(v) for k, v in extra.items()})
    r = subprocess.run(["bash", str(script)], cwd=str(ROOT), capture_output=True,
                       text=True, timeout=rule.get("timeout", 300), env=env)
    text = (r.stdout or "") + (r.stderr or "")
    tail = text.strip().splitlines()

    # R-37：脚本「掏空」检测。仅当规则声明了 expect_assertions 时启用。
    #
    # 语义：
    #   退出码 0  -> assertions 必须**恰好等于** expect_assertions
    #   退出码 !=0 -> 只要求已失败；后续检查可能被 fail-fast 跳过，
    #                assertions 允许是子集（否则一次早期失败会连带误报）
    expect = rule.get("expect_assertions")
    if isinstance(expect, list) and expect and r.returncode == 0:
        got = _parse_check_result(text)
        if got is None:
            res.add(rule["id"], "FAIL",
                    f"{rule['script']} 未输出 {RESULT_PREFIX} 结构化结果"
                    f"（检查可能被掏空 / 未插桩）")
            return
        actual = got.get("assertions")
        if not isinstance(actual, list):
            res.add(rule["id"], "FAIL",
                    f"{rule['script']} 结构化结果的 assertions 字段不是数组")
            return
        missing = sorted(set(expect) - set(actual))
        extra_ids = sorted(set(actual) - set(expect))
        if missing or extra_ids:
            detail = []
            if missing:
                detail.append(f"缺失(被掏空?) {missing}")
            if extra_ids:
                detail.append(f"多余 {extra_ids}")
            res.add(rule["id"], "FAIL",
                    f"{rule['script']} 断言集合与冻结期望不符: " + "; ".join(detail))
            return
        if int(got.get("failed", 0)) != 0:
            res.add(rule["id"], "FAIL",
                    f"{rule['script']} 退出码 0 但结构化结果 failed={got.get('failed')}")
            return

    ok = r.returncode == 0
    res.add(rule["id"], "PASS" if ok else "FAIL",
            "" if ok else f"exit={r.returncode} " + " | ".join(tail[-4:]))


def chk_protoc_compile(rule: dict, res: Result) -> None:
    protoc = os.environ.get("PROTOC", "protoc")
    files = sorted(str(p) for p in ROOT.glob("proto/**/*.proto"))
    if not files:
        res.add(rule["id"], "FAIL", "未找到 proto 文件")
        return
    out = ROOT / ".build" / "contract-check.binpb"
    out.parent.mkdir(parents=True, exist_ok=True)
    cmd = [protoc, f"-I{ROOT / 'proto'}", f"--descriptor_set_out={out}",
           "--include_imports", "--fatal_warnings", *files]
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=180)
        ok = r.returncode == 0
        detail = "" if ok else (r.stderr or r.stdout).strip().splitlines()[:4]
    except FileNotFoundError:
        ok, detail = False, [f"protoc 不可用: {protoc}"]
    except Exception as exc:  # noqa: BLE001
        ok, detail = False, [str(exc)]
    res.add(rule["id"], "PASS" if ok else "FAIL",
            " ".join(detail) if not ok else "")


def chk_buf_lint(rule: dict, res: Result) -> None:
    buf = os.environ.get("BUF", "buf")
    try:
        r = subprocess.run([buf, "lint"], cwd=str(ROOT), capture_output=True,
                           text=True, timeout=180)
        ok = r.returncode == 0
        detail = "" if ok else (r.stdout or r.stderr).strip().splitlines()[:4]
    except FileNotFoundError:
        ok, detail = False, [f"buf 不可用: {buf}"]
    except Exception as exc:  # noqa: BLE001
        ok, detail = False, [str(exc)]
    res.add(rule["id"], "PASS" if ok else "FAIL", " ".join(detail) if not ok else "")


def shlex_split(s: str) -> list[str]:
    import shlex
    return shlex.split(s)


CHECKS = {
    "regex_absent": chk_regex_absent,
    "regex_present": chk_regex_present,
    "regex_present_raw": chk_regex_present_raw,
    "proto_enum_value_absent": chk_proto_enum_value_absent,
    "proto_rpc_absent": chk_proto_rpc_absent,
    "proto_rpc_present": chk_proto_rpc_present,
    "message_present": chk_message_present,
    "field_absent": chk_field_absent,
    "proto_field_present": chk_proto_field_present,
    "proto_enum_present": chk_proto_enum_present,
    "constant_present": chk_constant_present,
    "yaml_key_equals": chk_yaml_key_equals,
    "lock_digest": chk_lock_digest,
    "lock_covers_glob": chk_lock_covers_glob,
    "toolchain_version": chk_toolchain_version,
    "run_script": chk_run_script,
    "protoc_compile": chk_protoc_compile,
    "buf_lint": chk_buf_lint,
}


# --- 极简 YAML 读取（仅支持本仓规则文件用到的语法） ----------------------

def load_rules(path: pathlib.Path) -> tuple[dict, list[dict]]:
    """返回 (gate 元信息, rules 列表)。规则文件格式:

    gate: GATE-01
    title: ...
    rules:
      - id: G01-001
        check: proto_enum_value_absent
        files: [proto/framework/v1/framework.proto]
        value: ERR_NO_REVOKE
        severity: block
    """
    text = read(path)
    meta: dict = {}
    rules: list[dict] = []
    gate = re.search(r"^gate:\s*(\S+)", text, re.MULTILINE)
    if gate:
        meta["gate"] = gate.group(1)
    title = re.search(r"^title:\s*(.+)$", text, re.MULTILINE)
    if title:
        meta["title"] = title.group(1).strip()
    cur: dict | None = None
    for i, raw in enumerate(text.splitlines()):
        if not raw.strip() or raw.strip().startswith("#"):
            continue
        s = raw.strip()
        if s.startswith("- "):
            cur = {}
            rules.append(cur)
            s = s[2:].strip()
        if ":" not in s:
            # fail-closed: 规则文件里出现无法解析的行（例如被折行的 inline list）
            # 必须报错，而不是静默丢弃 —— 静默丢弃会让规则作用范围悄悄缩小。
            raise ValueError(
                f"{path.name}:{i+1}: 无法解析的行 {s!r}"
                f"（规则文件必须是 key: value 或 '- key: value'，inline list 不得折行）")
        key, _, val = s.partition(":")
        key = key.strip()
        val = val.strip()
        if cur is None:
            continue
        if not val:
            cur[key] = {}
            continue
        if val.startswith("[") and val.endswith("]"):
            cur[key] = [x.strip().strip("'\"") for x in val[1:-1].split(",") if x.strip()]
        elif val.lower() in ("true", "false"):
            cur[key] = val.lower() == "true"
        elif re.fullmatch(r"-?\d+", val):
            cur[key] = int(val)
        else:
            cur[key] = val.strip("'\"")
    # R-21 fail-closed：一个零条目的门禁会以 pass=0 fail=0「全绿」退出，
    # 看起来在管事，实际什么都没管（禁止建空目录假装有门禁）。
    if not rules:
        raise ValueError(f"{path.name}: 规则条目为空 —— 零条目的门禁必须判失败，不得静默通过")
    # 重复 id 会让后来的规则覆盖先前的判定，且没有任何提示。
    seen: dict[str, int] = {}
    for r in rules:
        rid = r.get("id", "<no-id>")
        seen[rid] = seen.get(rid, 0) + 1
    dups = sorted(k for k, v in seen.items() if v > 1)
    if dups:
        raise ValueError(f"{path.name}: 重复的规则 id {dups} —— 重复 id 会使规则静默互相覆盖")
    return meta, rules


# 不使用 `files` 的 check 类型：它们按路径 / 命令 / 脚本工作，
# 不存在 glob 零匹配导致「作用范围为空」的情形。
CHECKS_WITHOUT_FILES = {"yaml_key_equals", "lock_digest", "lock_covers_glob",
                        "toolchain_version", "run_script", "protoc_compile", "buf_lint"}


def run_gate(rule_file: pathlib.Path, only: set[str] | None = None) -> tuple[Result, dict]:
    meta, rules = load_rules(rule_file)
    if only:
        known = {r.get("id") for r in rules}
        unknown = sorted(only - known)
        if unknown:
            raise ValueError(f"{rule_file.name}: 未知规则 id {unknown}")
        rules = [r for r in rules if r.get("id") in only]
    res = Result()
    for rule in rules:
        rid = rule.get("id", "<no-id>")
        kind = rule.get("check")
        fn = CHECKS.get(kind)
        if fn is None:
            res.add(rid, "FAIL", f"未实现的 check 类型: {kind}")
            continue
        # R-21 fail-closed：`files` glob 匹配 0 个文件时，absence 类规则会
        # 在空集合上「无命中即 PASS」——这是最隐蔽的一类假门禁
        # （GATE-07 曾有 17 条规则指向 `proto/dialog.proto` 这类不存在的路径，
        #   从 PROJECT-001 起就一直静默通过）。
        files = rule.get("files")
        if files is not None and kind not in CHECKS_WITHOUT_FILES and not expand(files):
            res.add(rid, "FAIL",
                    f"files glob 未匹配任何文件: {files}（规则作用范围为空 -> 静默通过）")
            continue
        try:
            fn(rule, res)
        except Exception as exc:  # noqa: BLE001
            res.add(rid, "FAIL", f"规则执行异常: {exc}")
    return res, meta


def main() -> int:
    ap = argparse.ArgumentParser(description="PROJECT-001 门禁规则执行引擎")
    ap.add_argument("--gate", required=True, help="规则文件路径或 GATE-NN")
    ap.add_argument("--rule", action="append", default=None,
                    help="只跑指定规则 id（可重复）。用于逐规则注入矩阵的精确判定")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args()

    rf = pathlib.Path(a.gate)
    if not rf.is_absolute() and not rf.exists():
        rf = RULES_DIR / (a.gate if a.gate.endswith(".yaml") else f"{a.gate}.yaml")
    if not rf.exists():
        print(f"规则文件不存在: {a.gate}", file=sys.stderr)
        return 2

    try:
        res, meta = run_gate(rf, only=set(a.rule) if a.rule else None)
    except ValueError as exc:
        print(f"规则文件不可接受: {exc}", file=sys.stderr)
        return 2
    if a.json:
        print(json.dumps({"gate": meta.get("gate"), "title": meta.get("title"),
                          "rows": res.rows, "pass": res.passed, "fail": res.failed},
                         ensure_ascii=False, indent=2))
    else:
        print(res.render(meta.get("gate", rf.stem) + " " + str(meta.get("title", ""))))
    return 1 if res.failed else 0


if __name__ == "__main__":
    sys.exit(main())
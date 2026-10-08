#!/usr/bin/env python3
r"""PROJECT-001I C / 门禁工具自身的静态守卫扫描（W6–W10）

## 为什么需要它

PROJECT-001H 的 `G11-140` 只扫描 `tools/gate/rules/*.yaml`。
本阶段把扫描范围扩到 **执行门禁的代码本身**：

| # | 守卫 | 失效场景 |
|---|---|---|
| W6 | `checks/*.sh` 必须声明结构化输出 | R-37 改造被回退，掏空检测失效 |
| W7 | ~~必须含显式非零 `exit`~~ **已撤销** | 见下方「为什么没有 W7」 |
| W8 | `checks/*.sh` 不得吞错误（`\|\| true` 等） | 中间检查失败被 `\|\| true` 吞掉 |
| W9 | `runner.py` / `injection-matrix.py` 必须 `ast.parse` 通过 | 文件被截断（PROJECT-001H H1 事故形态） |
| W10 | `injection-matrix.py` 必须仍含两个判失败分支 | fail-closed 纪律被删 |

## 为什么 W6–W10 单独成一个文件

它们是**纯文本/语法**检查，不依赖 `runner`。
因此可以把它指向任意目录 —— 这正是**层 3 反例**（`gate-engine-integrity.sh` 层 3）
得以成立的前提：把真实脚本复制到临时目录、改坏、指向临时目录扫描，
断言**必须报出问题**。

若这些检查内嵌在 bash 里且硬编码真实路径，就无法构造反例，
只能做「扫描真实文件」—— 那与没有守卫区别不大。

## 为什么没有 W7（曾有，已撤销）

初版 W7 要求每个 `checks/*.sh` 都含显式非零 `exit`。实测产生**误报**：
`backup-rules.sh` 把最后一条命令交给解释器（`python3 - <<PY`），
非零退出码由解释器的 `sys.exit(1)` 自然传播，脚本文本里因此没有 `exit 1`。

更重要的是，**W7 与 W6 冗余**：

- 脚本被截断在末尾 -> `dsf_result_emit` 那一行消失 -> W6 报「未声明结构化输出」
- 脚本被截断在中部 -> bash 语法错误 -> `bash` 非零退出 -> 门禁失败

两条路径都已被覆盖。**为一个已被覆盖的性质再加一条规则，只会让门禁更吵，
不会更严**（PROJECT-001H 约束 24）。截断形态的反例因此改挂到 W6 之下。



## 用法

    python3 tools/gate/checks/_engine_scan.py <root-dir>
    # root-dir 下需有 tools/gate/{checks,runner.py,injection-matrix.py}

退出码 0 = 无问题；1 = 有问题（逐条打印 `FAIL: ...`）。
"""

from __future__ import annotations

import ast
import pathlib
import sys

TEXT = ".py"

# 吞掉失败的模式：把非零退出变成零
SWALLOW_PATTERNS = ("|| true", "|| :", "||true")


def scan(root: pathlib.Path) -> list[str]:
    problems: list[str] = []
    gate = root / "tools" / "gate"
    checks_dir = gate / "checks"
    scripts = sorted(checks_dir.glob("*.sh")) if checks_dir.is_dir() else []

    # --- W6: 结构化输出（R-37 回归守卫）---
    for s in scripts:
        body = s.read_text(encoding="utf-8")
        if s.name == "_result.sh":
            continue  # 定义者本身
        if "dsf_result_emit" not in body and "GATE_CHECK_RESULT" not in body:
            problems.append(
                f"W6 {s.relative_to(root)}: 未声明结构化输出"
                f"（无 dsf_result_emit / GATE_CHECK_RESULT）"
                f" —— R-37 的掏空检测对该脚本失效")

    # --- W8: 不得吞错误 ---
    for s in scripts:
        body = s.read_text(encoding="utf-8")
        # 注释里的说明文字不算；只查非注释行
        for i, line in enumerate(body.splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("#"):
                continue
            for pat in SWALLOW_PATTERNS:
                if pat in line:
                    problems.append(
                        f"W8 {s.relative_to(root)}:{i}: 出现吞错误模式 {pat!r}"
                        f" —— 中间检查失败会被静默转为成功")

    # --- W9: Python 工具必须可解析（截断守卫）---
    for name in ("runner.py", "injection-matrix.py", "script-equivalence.py",
                 "pairwise-matrix.py"):
        p = gate / name
        if not p.is_file():
            continue
        try:
            ast.parse(p.read_text(encoding="utf-8"), filename=str(p))
        except SyntaxError as exc:
            problems.append(
                f"W9 {p.relative_to(root)}:{exc.lineno}: Python 语法错误 {exc.msg}"
                f" —— 文件可能被截断（PROJECT-001H H1 事故形态）")

    # --- W10: fail-closed 纪律不得被删 ---
    im = gate / "injection-matrix.py"
    if im.is_file():
        body = im.read_text(encoding="utf-8")
        for token in ("MUTATION_INEFFECTIVE", "NOT_CAUGHT"):
            if token not in body:
                problems.append(
                    f"W10 {im.relative_to(root)}: 缺少 {token!r} 判失败分支"
                    f" —— 注入矩阵的 fail-closed 纪律被删除")
    return problems


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    root = pathlib.Path(sys.argv[1]).resolve()
    problems = scan(root)
    if problems:
        for p in problems:
            print(f"FAIL: {p}")
        return 1
    gate = root / "tools" / "gate"
    n = len(list((gate / "checks").glob("*.sh"))) if (gate / "checks").is_dir() else 0
    print(f"  ok: {n} 个检查脚本 / Python 工具静态守卫通过"
          f"（W6 结构化输出 / W8 无吞错 / W9 语法 / W10 fail-closed）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
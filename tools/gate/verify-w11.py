#!/usr/bin/env python3
"""PROJECT-001P / C4：W11（F-2 补齐行守卫）的负向验证harness。

## 为什么用 Python 而不是 shell

shell heredoc 在「多行 Python 代码里含三引号 + 反斜杠 + 双引号」时
会层层转义，实测连续三次把变异写坏（一次锚点未命中、两次「变异无效」）。
**一个写坏的变异等于没测** —— 001O 已经为此付过代价
（sed 缩进不匹配导致「变异通过」，什么也证明不了）。

## 纪律

每个变异：
  1. 先确认锚点命中（`assert`），否则判**用例无效**而不是通过
  2. 输出实际差异行数，0 直接判无效
  3. 跑 `_engine_scan.py`，要求 exit != 0 且报出 W11
  4. 还原

外加一条**反向检验**：只留 docstring、不留代码行时，W11 必须**不**被满足 ——
`runner.py` 的 `rel_files` docstring 里原文写着那行 glob，
naive grep 会被注释满足（AH7/AH9 同族的假守卫）。
"""
import pathlib
import subprocess
import sys

REPO = pathlib.Path(__file__).resolve().parents[2]
RUNNER = REPO / "tools/gate/runner.py"
COVERAGE = REPO / "tools/gate/checks/glob-coverage.sh"
SCAN = REPO / "tools/gate/checks/_engine_scan.py"

CODE_LINE = '        if pattern.endswith("/**"):\n            files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}\n'
ASSIGN = '        files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}\n'


def snapshot() -> dict:
    return {p: p.read_bytes() for p in (RUNNER, COVERAGE)}


def restore(snap: dict) -> None:
    for p, b in snap.items():
        p.write_bytes(b)


def diff_lines(snap: dict) -> int:
    n = 0
    for p, b in snap.items():
        before = b.decode("utf-8").splitlines()
        after = p.read_text(encoding="utf-8").splitlines()
        n += sum(1 for x, y in zip(before, after) if x != y)
        n += abs(len(before) - len(after))
    return n


def scan() -> tuple:
    r = subprocess.run([sys.executable, str(SCAN), "."],
                       cwd=str(REPO), capture_output=True, text=True)
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def mutate(path: pathlib.Path, old: str, new: str) -> None:
    s = path.read_text(encoding="utf-8")
    assert old in s, f"锚点未命中于 {path.name} —— 用例无效，不能算通过"
    path.write_text(s.replace(old, new, 1), encoding="utf-8")


def main() -> int:
    snap = snapshot()
    cases = [
        ("N1 删 runner.py 的补齐行", lambda: mutate(RUNNER, CODE_LINE, "")),
        ("N2 删 glob-coverage.sh 的补齐行", lambda: mutate(COVERAGE, CODE_LINE, "")),
        ("N3 补齐行降级为注释", lambda: mutate(RUNNER, ASSIGN,
                                       "        # " + ASSIGN.strip() + "\n")),
        ("N4 两处都删", lambda: (mutate(RUNNER, CODE_LINE, ""),
                               mutate(COVERAGE, CODE_LINE, ""))),
        # N5 首版写成 mutate(RUNNER, 'ROOT.glob(pattern + "/*")', ...)，
        # 结果 replace(old,new,1) 命中的**第一个**是 docstring 里那处
        # —— 代码行根本没被改，W11 正确地没报，harness 却判成「漏过」。
        # 一条写坏的变异等于没测（001O 的 sed 缩进事故同族）。
        # 因此这里用整条代码行作锚点，精确落到第 92 行那处。
        ("N5 补齐行改成别的 pattern（保留赋值形态）",
         lambda: mutate(RUNNER, CODE_LINE,
                        '        if pattern.endswith("/**"):\n'
                        '            files |= {p for p in ROOT.glob(pattern + "*.tmp") if p.is_file()}\n')),
    ]
    fails = []
    for label, fn in cases:
        restore(snap)
        try:
            fn()
        except AssertionError as exc:
            print(f"  ❌ {label}: {exc}")
            fails.append(label)
            continue
        d = diff_lines(snap)
        if d == 0:
            print(f"  ❌ {label}: 变异无效（差异 0 行）")
            fails.append(label)
            continue
        rc, out = scan()
        hit = "W11" in out
        if rc != 0 and hit:
            print(f"  ✅ {label} (差异 {d} 行) -> W11 抓到")
        else:
            print(f"  ❌ {label} (差异 {d} 行, rc={rc}, W11命中={hit})")
            fails.append(label)

    # --- 反向检验：docstring 单独存在时 W11 必须**不**被满足 ---
    restore(snap)
    mutate(RUNNER, CODE_LINE, "")
    naive_hits = RUNNER.read_text(encoding="utf-8").count('ROOT.glob(pattern + "/*")')
    rc, out = scan()
    restore(snap)
    if rc != 0:
        print(f"  ✅ 反向检验：代码行删掉后（裸 grep 仍命中 {naive_hits} 处 docstring）"
              f"W11 正确报失败 —— docstring 不会顶替代码行")
    else:
        print(f"  ❌ 反向检验：W11 被 docstring 满足了（裸 grep 命中 {naive_hits} 处）"
              f"—— 假守卫")
        fails.append("反向检验")

    rc, out = scan()
    print()
    if rc != 0:
        print("还原后仍有 W11 问题：")
        print(out)
        fails.append("还原")
    if fails:
        print(f"失败 {len(fails)} 项: {fails}")
        return 1
    print(f"全部 {len(cases)} 个变异 + 1 条反向检验通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
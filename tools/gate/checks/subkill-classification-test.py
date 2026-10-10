#!/usr/bin/env python3
"""PROJECT-001O / B3：eval_rule 子进程分类的负向用例。

## 为什么需要这个文件

001M 观察到间歇性 288/291，失败条目 detail **为空字符串**。
空 detail 有两种成因，处置完全不同：

  ① 规则真判了 FAIL 但无输出（脚本被掏空）
  ② 子进程被信号杀（`returncode < 0`）—— 基础设施抖动

旧代码把两者都记成 `BASELINE_FAIL`，所以要靠人推断。
PROJECT-001O 新增 `SUBKILL` / `TIMEOUT` 分类 —— 但**分类本身也要被验证**，
否则又是一次「看起来写对了」的守卫（001M 的 AH7、001N 的 AH9 各踩过一次）。

## 怎么测才算真测到

不能 monkeypatch `subprocess.run` —— 那样测的是 mock 不是代码。
这里改为：把 `injection-matrix.ROOT` 指向一个临时沙箱，沙箱里放一个
**真的** `tools/gate/runner.py` 桩，让它按需要自杀 / 非零退出 / 挂死。
`eval_rule` 走的仍是真实的 subprocess 路径，只是被测进程换成了桩。

三条用例：
  U1 自杀（SIGKILL）        -> SUBKILL      （rc 为负数）
  U2 正常非零退出（exit 1） -> NONZERO      （rc 为正数）
  U3 挂死                  -> TIMEOUT      （TimeoutExpired）
外加：
  U4 正常退出（exit 0）     -> OK           （回归：确认没把正常路径误判）
"""
import importlib.util
import os
import pathlib
import subprocess
import sys
import tempfile

REPO = pathlib.Path(__file__).resolve().parents[3]   # tools/gate/checks/ -> 仓库根

STUB = '''import os, sys, signal, time
mode = os.environ.get("STUB_MODE", "exit1")
if mode == "kill":
    os.kill(os.getpid(), signal.SIGKILL)
elif mode == "sigterm":
    os.kill(os.getpid(), signal.SIGTERM)
elif mode == "hang":
    time.sleep(3600)
elif mode == "ok":
    sys.exit(0)
else:
    sys.exit(1)
'''


def load_module(root: pathlib.Path, timeout: int):
    """以沙箱 ROOT + 指定超时加载 injection-matrix。"""
    env = dict(os.environ, DSF_EVAL_TIMEOUT=str(timeout))
    spec = importlib.util.spec_from_file_location("im_sandbox", REPO / "tools/gate/injection-matrix.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    mod.ROOT = root
    mod.EVAL_TIMEOUT = timeout
    del env
    return mod


def main() -> int:
    fails = []
    with tempfile.TemporaryDirectory() as td:
        root = pathlib.Path(td)
        (root / "tools/gate").mkdir(parents=True)
        (root / "tools/gate/runner.py").write_text(STUB, encoding="utf-8")
        mod = load_module(root, timeout=2)

        cases = [
            ("U1 自杀 SIGKILL",        "kill",    "SUBKILL", True),
            ("U2 正常非零退出",        "exit1",   "NONZERO", False),
            ("U3 挂死超时",            "hang",    "TIMEOUT", False),
            ("U4 正常退出（回归）",    "ok",      "OK",      False),
            ("U5 自杀 SIGTERM",        "sigterm", "SUBKILL", True),
        ]
        for label, stub_mode, want_cls, want_neg_rc in cases:
            os.environ["STUB_MODE"] = stub_mode
            rc, out, cls = mod.eval_rule("GATE-XX", "GXX-001")
            neg = rc < 0
            ok = (cls == want_cls) and (neg == want_neg_rc)
            print(f"  {'OK  ' if ok else 'FAIL'} {label}: cls={cls} rc={rc} "
                  f"(期望 cls={want_cls}{', rc<0' if want_neg_rc else ''})")
            if not ok:
                fails.append(f"{label}: cls={cls} rc={rc}，期望 {want_cls}")
                print(f"       输出: {out[:200]!r}")
            elif want_neg_rc:
                # 信号杀时必须显式带上信号名，否则复现时仍要靠人猜
                if "SIGKILL" not in out and "SIGTERM" not in out:
                    fails.append(f"{label}: 输出未带信号名")
                    print(f"       输出缺少信号名: {out[:200]!r}")
                else:
                    print(f"       输出带信号名: {out.splitlines()[0][:90]}")

    os.environ.pop("STUB_MODE", None)
    if fails:
        print(f"\n失败 {len(fails)} 条:")
        for f in fails:
            print(f"  - {f}")
        return 1
    print(f"\n全部 {len(cases)} 条子进程分类用例通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
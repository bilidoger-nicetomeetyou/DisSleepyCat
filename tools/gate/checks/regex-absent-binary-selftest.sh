#!/usr/bin/env bash
# CR-017：regex_absent「跳过二进制」的行为自测（6 个场景，沙箱内真跑 runner.py）。
#
# ## 这个脚本防的是什么
#
# CR-017 给 `regex_absent` 加了「跳过二进制文件」的判定。这是一条
# **会削弱门禁**的改动 —— 万一实现写错（例如手滑写成按扩展名跳过），
# 结果就是「禁用词随便藏进任何非 .kt 文件即可绕过」。这类
# 「守卫写了但守不住」在本项目已踩过两次（001M 的 AH7、001N 的 AH9）。
#
# 因此本脚本**不复述实现**，而是 import 真实的 tools/gate/runner.py，
# 在临时目录里造样本、调真实的 chk_regex_absent，看真实的 PASS/FAIL。
#
# ## 判据（CR-017 指令第 ① 条）
#
#   含禁用词的二进制 → **必须放过**
#   含禁用词的 .kt   → **必须抓住**
#
# 二者缺一，修法就是错的：只满足前者 = 给 .so 开豁免；只满足后者 = 没修。
#
# 样本一律由内嵌 Python 生成 —— 用 printf 的八进制转义写多字节内容极易失控。
#
# ⚠ 样本里 `network_secret = ` 的**值必须够短**（这里用 "x"）：
#   G04-001 与 VT3 的 secret 形态判据都是
#   network[-_]?secret\s*[:=]\s*["']?[A-Za-z0-9+/=_-]{8,}
#   值写成 8 位以上就会被这两个**真实**规则判成硬编码 secret（实测踩过）。
#   本脚本只需样本含禁用词供 pattern 匹配，不需要长得像真凭据。
# 依赖仅 python3 / bash（约束 29）。
set -uo pipefail
cd "${DSF_REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}"

# R-37：登记每个实际执行的检查点，使「掏空检查」可被门禁发现。
# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init regex-absent-binary-selftest

[[ -f tools/gate/runner.py ]] || { echo "FAIL: 找不到 runner.py" >&2; exit 1; }

sandbox="$(mktemp -d)"
trap 'rm -rf "$sandbox"' EXIT

PATTERN='tailscale|zerotier|wireguard|frpc?\b|frps?\b'

# 造样本：<文件名> <类别> <文本内容>
# 类别 text = 纯 UTF-8 可打印文本；binary = 含 NUL 的字节流。
make_sample() {
  local name="$1" kind="$2" body="$3"
  SANDBOX="$sandbox" NAME="$name" KIND="$kind" BODY="$body" python3 - <<'PY'
import os, pathlib
p = pathlib.Path(os.environ["SANDBOX"]) / os.environ["NAME"]
if os.environ["KIND"] == "text":
    p.write_text(os.environ["BODY"], encoding="utf-8")
else:
    # 前 8 字节是 UTF-8 可打印文本，其后接 NUL —— 模拟真实 .so 的 rodata 布局
    head = os.environ["BODY"].encode("utf-8")[:8]
    p.write_bytes(head + b"\x00" * 16 + os.environ["BODY"].encode("utf-8"))
PY
}

# 调真实实现，看真实 PASS/FAIL。
run_rule() {
  SANDBOX="$sandbox" PATTERN="$PATTERN" python3 - <<'PY'
import importlib.util, json, os, pathlib

spec = importlib.util.spec_from_file_location("dsc_runner", "tools/gate/runner.py")
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)

runner.ROOT = pathlib.Path(os.environ["SANDBOX"])
res = runner.Result()
runner.chk_regex_absent(
    {"id": "CR017_SELFTEST", "check": "regex_absent",
     "files": ["**"], "pattern": os.environ["PATTERN"]},
    res,
)
print(json.dumps({"status": res.rows[0][1], "detail": res.rows[0][2]},
                 ensure_ascii=False))
PY
}

nfail=0
expect() { # expect <场景名> <期望 PASS|FAIL> <文件名> <类别> <内容>
  local name="$1" want="$2" fname="$3" kind="$4" body="$5" got
  rm -f "$sandbox"/* 2>/dev/null
  make_sample "$fname" "$kind" "$body"
  got="$(run_rule | python3 -c 'import json,sys; print(json.load(sys.stdin)["status"])')"
  dsf_result_mark "$name"
  if [ "$got" = "$want" ]; then
    printf 'ok   %-42s %s\n' "$name" "$got"
  else
    printf 'FAIL %-42s 期望=%s 实际=%s\n' "$name" "$want" "$got"
    nfail=$((nfail + 1))
  fi
}

# --- 场景 1（CR-017 指令指定的注入用例 A）：含禁用词的 .so 必须被放过 ---
expect "CR017_binary_so_forbidden_skipped" PASS \
  "libfoo.so" binary 'wireguard_listen network_secret = "x" zerotier'

# --- 场景 2（CR-017 指令指定的注入用例 B）：含禁用词的 .kt 必须被抓住 ---
# 这是**不能被削弱**的那一半：修法若把 .kt 也跳过，本场景立刻红。
expect "CR017_kt_forbidden_caught" FAIL \
  "Bad.kt" text 'package a
val x = "tailscale"
val y = "wireguard"
'

# --- 场景 3：扩展名不是判定依据（.bin 也放过）---
# 防「手滑写成 if name.endswith(".so") 就跳过」这种伪修法。
expect "CR017_bin_extension_forbidden_skipped" PASS \
  "payload.bin" binary 'zerotier frps'

# --- 场景 4：无扩展名的二进制同样放过 ---
expect "CR017_noext_binary_skipped" PASS \
  "blob" binary 'frpc'

# --- 场景 5：反向验证 —— 故意二进制化的 .kt 会**被放过** ---
# 这是 is_binary docstring 里写明的已知局限，此处把行为钉死，
# 免得日后有人以为它是 bug 而「顺手修好」，或反过来误以为已被覆盖。
# 判定：放过是**正确**行为 —— 判据是内容而非文件名。若改成按扩展名抓 .kt，
# 则场景 3/4 会立刻红，两条约束互斥，不可能同时满足。
expect "CR017_binized_kt_skipped_known_limit" PASS \
  "Sneaky.kt" binary 'package a
val x = "wireguard"'

# --- 场景 6：多字节序列跨越第 8 字节边界，不得误判成二进制 ---
# 防「只读 8 字节就判 UTF-8 合法性」这种过窄实现。
#
# 样本构造经过实测挑选（不是随手写的）：5 个 ASCII + 一个 4 字节字符 U+10000，
# 使该字符占据第 5..8 字节 —— **恰好被 8 字节的读取边界截断**。
#   前 8 字节 = 78 78 78 78 78 f0 90 80   ← 末尾是不完整序列
# 于是：朴素 8 字节实现 → 严格解码失败 → 误判为二进制 → **放过含禁用词的源码**；
#       本实现 8 KiB    → 完整序列可见 → 正确判为文本 → 抓住。
# 二者行为不同，故本场景确有鉴别力（改回只读 8 字节它就会红）。
expect "CR017_multibyte_boundary_not_misjudged" FAIL \
  "Multibyte.kt" text 'xxxxx𐀀zerotier
'

printf '\n%s\n' "失败场景数: $nfail"
dsf_result_emit "$nfail"
exit "$nfail"
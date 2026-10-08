#!/usr/bin/env bash
# L0 断网离线白名单校验 —— GATE-10 / ADR-015 R15-C1 / R15-C3
#
# 由 PROJECT-011 产出白名单后落地（PROJECT-001F F1/E5）。
#
# 校验项：
#   V1  文件存在且可解析
#   V2  l0_offline_provides 存在且非空
#   V3  每条目显式声明 W1/W2/W3 三个布尔（R15-C3 机器可判定的核心）
#   V4  白名单内 tier 只能是 L0
#   V5  R15-C1：L1 断网默认必须是 degrade_to_global_default，且禁止 pending
#   V6  R15-C1：pending 只允许 L2 / L2+
#   V7  ADR-015 §4 五项禁止全部为 forbidden
#   V8  采样上限不得超过契约 PassivePolicy 的 3
#   V9  恢复行为不得要求用户操作
#
# fail-closed：任何一项不满足即 exit 1，不输出"部分通过"。
set -uo pipefail

POLICY="${1:-framework/policy/l0-offline-whitelist.yaml}"

if [[ ! -f "$POLICY" ]]; then
  echo "FAIL V1: 白名单文件缺失 $POLICY —— L0 离线可用性无依据"
  exit 2
fi

PY="${PYTHON:-python3}"
exec "$PY" - "$POLICY" "V1" <<'PYEOF'
import sys, re, pathlib, json

path = pathlib.Path(sys.argv[1])
text = path.read_text(encoding="utf-8")
errs = []

# R-37：登记实际执行的检查点（掏空检查 -> id 消失 -> 门禁发现）。
ran = list(sys.argv[2:]) if len(sys.argv) > 2 else []


def mark(cid):
    if cid not in ran:
        ran.append(cid)


def emit(failed):
    print("GATE_CHECK_RESULT " + json.dumps(
        {"check_id": "l0-offline-whitelist", "passed": len(ran),
         "failed": failed, "assertions": sorted(ran)}, ensure_ascii=False))

# --- 极简取值 ---
def strip_comment(line):
    """去掉行尾注释（保留 # 号前的值）。"""
    out = []
    in_quote = False
    for ch in line:
        if ch in ("'", '"'):
            in_quote = not in_quote
        if ch == "#" and not in_quote:
            break
        out.append(ch)
    return "".join(out).rstrip()


def section_items(text, list_key):
    """取出某个顶层列表键下的条目块（`  - key: value` 起始）。"""
    lines = text.splitlines()
    out, cur, inside = [], None, False
    for raw in lines:
        if raw and not raw[0].isspace() and not raw.lstrip().startswith("#"):
            inside = strip_comment(raw).rstrip() == list_key + ":"
            if inside:
                cur = []
            continue
        if not inside:
            continue
        line = strip_comment(raw)
        if not line:
            continue
        if re.match(r"^\s{2}-\s+\S", raw):
            if cur:
                out.append(cur)
            cur = [line]
        elif cur is not None:
            cur.append(line)
    if cur:
        out.append(cur)
    return out


def item_scalar(item_lines, key):
    for l in item_lines:
        m = re.match(r"^\s*-\s*" + re.escape(key) + r"\s*:\s*(.*)$", l)
        if m:
            return m.group(1).strip()
        m = re.match(r"^\s*" + re.escape(key) + r"\s*:\s*(.*)$", l)
        if m:
            return m.group(1).strip()
    return None


def top_scalar(text, key):
    """顶层 `key: value`（0 缩进，或缩进但在 section 之外）。"""
    for raw in text.splitlines():
        if raw and raw[0].isspace():
            continue
        line = strip_comment(raw)
        m = re.match(r"^" + re.escape(key) + r"\s*:\s*(.*)$", line)
        if m:
            return m.group(1).strip()
    return None


def nested_scalar(text, section, key):
    """在某个顶层 section 块内找 `key: value`（任意缩进）。"""
    lines = text.splitlines()
    inside, found = False, None
    for raw in lines:
        if raw and not raw[0].isspace() and not raw.lstrip().startswith("#"):
            inside = strip_comment(raw).rstrip() == section + ":"
            continue
        if inside:
            line = strip_comment(raw)
            m = re.match(r"^\s*" + re.escape(key) + r"\s*:\s*(.*)$", line)
            if m:
                return m.group(1).strip()
    return found


# V2 白名单条目存在

mark("V2")
if "l0_offline_provides:" not in text:
    errs.append("V2: 缺少 l0_offline_provides 键")
entries = section_items(text, "l0_offline_provides")
if len(entries) < 1:
    errs.append("V2: l0_offline_provides 为空 —— L0 离线白名单不得为空")

# V3 每条目三个布尔（W1/W2/W3）

mark("V3")
for key in ("w1_no_identity_in_output", "w2_no_biometric_input", "w3_no_persistent_write"):
    missing = [i for i, it in enumerate(entries) if item_scalar(it, key) is None]
    if missing:
        errs.append(f"V3: 条目 {missing} 缺 {key} —— "
                    f"每条目必须显式声明 W1/W2/W3（R15-C3 机器可判定）")
    for it in entries:
        v = item_scalar(it, key)
        if v is not None and v not in ("true", "false"):
            errs.append(f"V3: {key} 取值非法 {v!r}（只允许 true/false）")

# V4 白名单内 tier 只能是 L0

mark("V4")
for it in entries:
    t = item_scalar(it, "tier")
    if t is None:
        errs.append("V4: 白名单条目缺 tier")
    elif t != "L0":
        errs.append(f"V4: 白名单内 tier={t}，只允许 L0（L1 走 l1_offline_behavior）")

# V5 R15-C1：L1 断网默认必须是 degrade_to_global_default

mark("V5")
default_outcome = nested_scalar(text, "l1_offline_behavior", "default_offline_outcome")
if default_outcome != "degrade_to_global_default":
    errs.append(f"V5: default_offline_outcome={default_outcome!r}，"
                f"必须为 degrade_to_global_default（R15-C1）")
forbidden_pending = nested_scalar(text, "l1_offline_behavior",
                                  "forbidden_offline_outcome_for_l1")
if forbidden_pending != "pending":
    errs.append("V5: forbidden_offline_outcome_for_l1 必须为 pending（R15-C1）")
for key in ("must_return_valid_result", "must_declare_degraded_behavior_id",
            "must_not_repeat_hint"):
    v = nested_scalar(text, "l1_offline_behavior", key)
    if v != "true":
        errs.append(f"V5: {key}={v!r} 必须为 true（ADR-015 §4 / module-grading §4）")

# V6 pending 只允许 L2 / L2+

mark("V6")
allowed = nested_scalar(text, "l1_offline_behavior", "pending_allowed_for_tiers")
if allowed is not None:
    parts = [p.strip() for p in allowed.strip("[]").split(",") if p.strip()]
    if parts != ["L2", "L2+"]:
        errs.append(f"V6: pending_allowed_for_tiers={allowed!r}，"
                    f"只允许 L2 / L2+（ADR-015 §1）")

# V7 ADR-015 §4 五项禁止

mark("V7")
for key in ("local_identity_decision", "identity_decision_cache",
            "offline_mode_switch", "modal_link_degraded_notice",
            "unbounded_sample_buffer"):
    v = nested_scalar(text, "forbidden", key)
    if v != "forbidden":
        errs.append(f"V7: {key}={v!r}，必须为 forbidden（ADR-015 §4）")
degraded_surface = nested_scalar(text, "forbidden", "degraded_surface_kind")
if degraded_surface not in ("INLINE_STATUS", "CHIP", "BANNER"):
    errs.append(f"V7: degraded_surface_kind={degraded_surface!r}，"
                f"只允许三种非模态表面（ADR-009 F-16）")

# V8 采样上限不得超过契约的 3

mark("V8")
ceil = nested_scalar(text, "sampling_bounds", "max_samples_per_minute_ceiling")
if ceil != "3":
    errs.append(f"V8: max_samples_per_minute_ceiling={ceil!r}，"
                f"不得超过契约 passive.proto PassivePolicy 的 3")
if nested_scalar(text, "sampling_bounds", "buffer_unbounded_allowed") != "false":
    errs.append("V8: buffer_unbounded_allowed 必须为 false（ADR-015 §4.5）")
if nested_scalar(text, "sampling_bounds", "on_recovery") != "discard_first":
    errs.append("V8: on_recovery 必须为 discard_first（丢弃优于缓存，ADR-002）")

# V9 恢复不得要求用户操作

mark("V9")
if nested_scalar(text, "recovery", "user_action_required") != "false":
    errs.append("V9: user_action_required 必须为 false（ADR-009 §9.2 不得打扰用户）")
if nested_scalar(text, "recovery",
                 "account_state_mutation_on_link_change") != "forbidden":
    errs.append("V9: 链路变化不得改写账户状态（ADR-015 §5）")

if errs:
    for e in errs:
        print("FAIL", e)
    emit(len(errs))
    sys.exit(1)

emit(0)
print(f"PASS: L0 离线白名单校验通过"
      f"（{len(entries)} 条白名单条目，W1-W3 全显式，R15-C1 已落）")
PYEOF
#!/usr/bin/env bash
# 知识因子文案库校验 —— GATE-07 / ADR-017 R17-C1 / R17-C2 / R17-C3 / R17-C4
#
# 由 PROJECT-009 产出文案库后落地（PROJECT-001F F2）。
#
# 校验项：
#   C1  两个 locale 文件都存在（R17-C3：P0 只冻结 zh-CN + en）
#   C2  active_locales 恰为 [zh-CN, en]（R17-C3）
#   C3  每 locale 条数 <= max_templates_per_locale 且 <= 24（R17-C1）
#   C4  只允许 included_factor_classes 中声明的因子类（R17-C2：T1-only）
#   C5  T2 类必须 leak_measured: true 才可入库（R17-C2）
#   C6  missing_locale_fallback 必须为 skip_factor（R17-C4：禁用机器翻译兜底）
#   C7  出现机器翻译兜底标记即失败（R17-C4）
#   C8  每模板 entropy_bits >= entropy_floor_bits（ADR-017 §4）
#   C9  每模板 answer_space 必须为 open_set（禁暴力枚举面，ADR-017 §3）
#   C10 每模板 template_id 唯一；两个 locale 必须**独立**（非翻译对）
#
# fail-closed：任一 locale 任一项不满足即 exit 1。
set -uo pipefail

ROOT="${DSF_REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}"
cd "$ROOT"

ZH="framework/text/dialog/zh-CN/knowledge-factors.yaml"
EN="framework/text/dialog/en/knowledge-factors.yaml"

for f in "$ZH" "$EN"; do
  if [[ ! -f "$f" ]]; then
    echo "FAIL C1: 文案库文件缺失 $f —— 知识因子无可用文案（R17-C3：zh-CN 与 en 都必须存在）"
    exit 2
  fi
done

PY="${PYTHON:-python3}"
exec "$PY" - "$ZH" "$EN" "C1" <<'PYEOF'
import sys, re, pathlib, json

# 熵下限（ADR-017 §4），独立于被检文件声明的 floor，双向校验
CONTRACT_ENTROPY_FLOOR = 12
# ADR-017 R17-C1 首批模板规模上限
HARD_MAX_PER_LOCALE = 24
# R17-C3：P0 只冻结这两个
EXPECTED_LOCALES = ["zh-CN", "en"]
# R17-C4：缺 locale 时的唯一允许兜底
REQUIRED_FALLBACK = "skip_factor"
# R17-C4：机器翻译兜底标记（出现即失败）
MT_MARKERS = ["machine_translation", "auto_translate", "mt_fallback",
              "machine_translated", "machine-generated"]

errs = []

# R-37：登记实际执行的检查点（掏空检查 -> id 消失 -> 门禁发现）。
ran = list(sys.argv[3:]) if len(sys.argv) > 3 else []


def mark(cid):
    if cid not in ran:
        ran.append(cid)


def emit(failed):
    print("GATE_CHECK_RESULT " + json.dumps(
        {"check_id": "knowledge-corpus", "passed": len(ran),
         "failed": failed, "assertions": sorted(ran)}, ensure_ascii=False))

def strip_comment(line):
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
    """取出顶层列表键下的条目块。条目首行为 `  - key: value`。"""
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
    """在条目块内取值；同时支持首行带 `- ` 与后续缩进续行。"""
    for l in item_lines:
        m = re.match(r"^\s*-\s*" + re.escape(key) + r"\s*:\s*(.*)$", l)
        if m:
            return m.group(1).strip().strip("\"'")
    for l in item_lines:
        m = re.match(r"^\s+" + re.escape(key) + r"\s*:\s*(.*)$", l)
        if m:
            return m.group(1).strip().strip("\"'")
    return None


def item_text(item_lines, key):
    """取值并剥掉引号。"""
    v = item_scalar(item_lines, key)
    if v is None:
        return None
    if len(v) >= 2 and v[0] == v[-1] and v[0] in ("'", '"'):
        v = v[1:-1]
    return v


def top_scalar(text, key):
    """顶层 `key: value`（0 缩进）。"""
    for raw in text.splitlines():
        if raw and (raw[0].isspace() or raw.lstrip().startswith("#")):
            continue
        line = strip_comment(raw)
        m = re.match(r"^" + re.escape(key) + r"\s*:\s*(.*)$", line)
        if m:
            v = m.group(1).strip()
            if v:
                return v
    return None


def top_list(text, key):
    """顶层列表 `key:` + 缩进 `- item`。"""
    lines = text.splitlines()
    out, inside = [], False
    for raw in lines:
        if raw and not raw[0].isspace() and not raw.lstrip().startswith("#"):
            inside = strip_comment(raw).rstrip() == key + ":"
            continue
        if inside:
            m = re.match(r"^\s*-\s*(.+?)\s*$", raw)
            if m:
                out.append(m.group(1).strip())
    return out or None


ids_by_locale = {}
texts_by_locale = {}

for path, locale in ((sys.argv[1], "zh-CN"), (sys.argv[2], "en")):
    p = pathlib.Path(path)
    text = p.read_text(encoding="utf-8")

    # --- C7 机器翻译兜底标记 ---
    mark("C7")
    lowered = text.lower()
    for marker in MT_MARKERS:
        if marker in lowered:
            errs.append(f"C7 [{locale}]: 出现机器翻译兜底标记 '{marker}'"
                        f" —— 机器翻译会静默改变熵与泄漏评估（R17-C4 明确禁止）")

    # --- C2 active_locales 恰为 [zh-CN, en] ---
    mark("C2")
    active = top_list(text, "active_locales")
    if active is None:
        errs.append(f"C2 [{locale}]: 缺少 active_locales 键（R17-C3）")
    else:
        if sorted(active) != sorted(EXPECTED_LOCALES):
            errs.append(f"C2 [{locale}]: active_locales={active}，"
                        f"R17-C3 要求 P0 只冻结 {EXPECTED_LOCALES}")
        if locale not in active:
            errs.append(f"C2 [{locale}]: 本文件 locale 未出现在 active_locales 中")

    # --- C3 条数上限 ---
    mark("C3")
    declared_cap = top_scalar(text, "max_templates_per_locale")
    if declared_cap is None:
        errs.append(f"C3 [{locale}]: 缺少 max_templates_per_locale（R17-C1）")
    else:
        try:
            cap = int(declared_cap)
        except ValueError:
            errs.append(f"C3 [{locale}]: max_templates_per_locale 非整数 {declared_cap!r}")
            cap = HARD_MAX_PER_LOCALE
        if cap > HARD_MAX_PER_LOCALE:
            errs.append(f"C3 [{locale}]: 声明上限 {cap} > 硬上限 {HARD_MAX_PER_LOCALE}"
                        f"（R17-C1：文案库是安全资产，每条都需熵评估与泄漏评审）")

    # --- C6 缺 locale 兜底必须是跳过 ---
    mark("C6")
    fallback = top_scalar(text, "missing_locale_fallback")
    if fallback != REQUIRED_FALLBACK:
        errs.append(f"C6 [{locale}]: missing_locale_fallback={fallback!r}，"
                    f"必须为 {REQUIRED_FALLBACK}（R17-C4：缺 locale 时跳过该因子，"
                    f"绝不用机器翻译临时代替）")

    # --- 熵下限声明 vs 契约 ---
    declared_floor = top_scalar(text, "entropy_floor_bits")
    if declared_floor is None or declared_floor != str(CONTRACT_ENTROPY_FLOOR):
        errs.append(f"C8 [{locale}]: entropy_floor_bits={declared_floor!r}，"
                    f"契约 KnowledgeFactor 要求 >= {CONTRACT_ENTROPY_FLOOR}"
                    f"（ADR-017 §4）")

    # --- C4 允许的因子类 ---
    mark("C4")
    allowed_classes = top_list(text, "included_factor_classes") or []

    # --- 模板条目 ---
    items = section_items(text, "templates")
    if not items:
        errs.append(f"C3 [{locale}]: templates 为空")
    if declared_cap is not None:
        try:
            cap_i = int(declared_cap)
            if len(items) > min(cap_i, HARD_MAX_PER_LOCALE):
                errs.append(f"C3 [{locale}]: 模板数 {len(items)} 超过上限 "
                            f"{min(cap_i, HARD_MAX_PER_LOCALE)}（R17-C1）")
        except ValueError:
            pass

    ids, texts = [], []
    for idx, item in enumerate(items):
        tid = item_scalar(item, "template_id")
        cls = item_scalar(item, "factor_class")
        prox = item_scalar(item, "proximity_risk")
        leak = item_scalar(item, "leak_measured")
        ent = item_scalar(item, "entropy_bits")
        space = item_scalar(item, "answer_space")
        body = item_text(item, "text")

        if not tid:
            errs.append(f"C4 [{locale}#{idx}]: 缺 template_id")
        else:
            ids.append(tid)
        if not body:
            errs.append(f"C10 [{locale}#{idx}]: 缺 text")
        else:
            texts.append(body)

        # C4 因子类必须在白名单内
        if cls not in allowed_classes:
            errs.append(f"C4 [{locale}/{tid}]: factor_class={cls!r} 不在 "
                        f"included_factor_classes={allowed_classes} 内")
        mark("C5")
        if cls not in ("T1",):
            # C5 T2 及以后必须 leak_measured: true（R17-C2）
            if leak != "true":
                errs.append(f"C5 [{locale}/{tid}]: factor_class={cls} "
                            f"且 leak_measured={leak!r} —— "
                            f"T2 类未实测旁听泄漏量前不得入库（R17-C2）")

        mark("C8")
        # C8 熵下限
        if ent is None:
            errs.append(f"C8 [{locale}/{tid}]: 缺 entropy_bits")
        else:
            try:
                if int(ent) < CONTRACT_ENTROPY_FLOOR:
                    errs.append(f"C8 [{locale}/{tid}]: entropy_bits={ent} "
                                f"< 下限 {CONTRACT_ENTROPY_FLOOR}（ADR-017 §4）")
            except ValueError:
                errs.append(f"C8 [{locale}/{tid}]: entropy_bits 非整数 {ent!r}")

        mark("C9")
        # C9 答案空间必须开放集（禁暴力枚举面）
        if space != "open_set":
            errs.append(f"C9 [{locale}/{tid}]: answer_space={space!r}，"
                        f"必须为 open_set（ADR-017 §3：任何可在 2 次尝试内"
                        f"暴力枚举完的答案空间被禁止）")

        # proximity_risk 合法性
        if prox not in ("PROXIMITY_LOW", "PROXIMITY_CONDITIONAL", "PROXIMITY_HIGH"):
            errs.append(f"C4 [{locale}/{tid}]: proximity_risk={prox!r} 取值非法")

    dupes = {i for i in ids if ids.count(i) > 1}
    if dupes:
        errs.append(f"C10 [{locale}]: template_id 重复 {sorted(dupes)}")

    ids_by_locale[locale] = ids
    texts_by_locale[locale] = texts

# --- C10 两个 locale 必须独立撰写，而非翻译 ---
mark("C10")
zh_texts = set(texts_by_locale.get("zh-CN", []))
en_texts = set(texts_by_locale.get("en", []))
overlap = zh_texts & en_texts
if overlap:
    errs.append(f"C10: 两个 locale 存在完全相同的文案 {sorted(overlap)[:3]} —— "
                f"暗示一方是另一方的直接翻译（ADR-017 R17-C3：熵是语言相关性质）")

if errs:
    for e in errs:
        print("FAIL", e)
    emit(len(errs))
    sys.exit(1)

emit(0)
print(f"PASS: 知识因子文案库校验通过"
      f"（zh-CN {len(ids_by_locale.get('zh-CN', []))} 条 / "
      f"en {len(ids_by_locale.get('en', []))} 条，"
      f"T1-only，熵下限 {CONTRACT_ENTROPY_FLOOR}，"
      f"active_locales={[EXPECTED_LOCALES]}）")
PYEOF
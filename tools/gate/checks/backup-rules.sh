#!/usr/bin/env bash
# PROJECT-001H B / DECISION-006 §6 机械化: 备份与数据迁移三条通道全排除
#
# 规则来源（唯一权威）: GATE-05 (G05-060..G05-064)
# 依据: DECISION-006（ACCEPTED，ARCH-005 + SEC-005）+ ADR-005 §决策 1
#
# ## 为什么需要这个脚本（而不是 5 条正则）
#
# DECISION-006 的保证是「三个通道**全部**排除」——
# 这是一个**集合完整性**断言，不是「某个字符串存在」断言。
# 正则能断言 `android:allowBackup="false"` 在，
# 但断不出 `data_extraction_rules.xml` 里是否少了某个 `<exclude domain=...>`。
#
# 「少写一条 exclude」的后果是该 domain 整体可备份，
# 而 XML 不会报错、规则文件不会报错、门禁也不会报错——**静默敞口**。
# 因此这一族必须用能枚举 domain 的解析式检查。
#
# ## 失败安全（双保险）
#
# 主防线 `allowBackup=false`；副防线两个规则文件。
# 本脚本同时检查三层，任一层被误改都会被本脚本抓到。
#
# 用法: tools/gate/checks/backup-rules.sh
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$repo"

"${PYTHON:-python3}" - <<'PY'
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
ROOT = pathlib.Path(".")

MANIFEST = ROOT / "app/androidApp/src/AndroidManifest.xml"
DER = ROOT / "app/androidApp/res/xml/data_extraction_rules.xml"
BRC = ROOT / "app/androidApp/res/xml/backup_rules.xml"

# 三个通道各自必须排除的核心 domain。
# 少一条 = 该 domain 整体进入备份面。
CORE_DOMAINS = ["root", "database", "sharedpref", "external", "file"]

errors: list[str] = []
# R-37：登记每个实际执行的检查点（掏空检查 -> id 不再出现 -> 门禁发现）。
ran: list[str] = []


def mark(cid: str) -> None:
    if cid not in ran:
        ran.append(cid)


def emit(failed: int) -> None:
    print("GATE_CHECK_RESULT " + __import__("json").dumps(
        {"check_id": "backup-rules", "passed": len(ran), "failed": failed,
         "assertions": sorted(ran)}, ensure_ascii=False))


def err(msg: str) -> None:
    errors.append(msg)


# --- 1. 文件存在（缺文件 = 敞口，不是"不需要"） ---------------------------
mark("B1_files_exist")
for p in (MANIFEST, DER, BRC):
    if not p.is_file():
        err(f"文件缺失 {p}（缺文件等于该层防线不存在）")

if errors:
    for e in errors:
        print(f"FAIL: {e}")
    emit(len(errors))
    sys.exit(1)

manifest_text = MANIFEST.read_text(encoding="utf-8")

# --- 2. AndroidManifest 三项声明 ------------------------------------------
mark("B2_manifest_app")
app = ET.parse(MANIFEST).getroot().find("application")
if app is None:
    print("FAIL: AndroidManifest 缺少 <application>")
    sys.exit(1)

mark("B3_allow_backup_false")
if app.get(ANDROID_NS + "allowBackup") != "false":
    err(f"android:allowBackup={app.get(ANDROID_NS + 'allowBackup')!r}，必须为 \"false\"")

mark("B4_data_extraction_rules_ref")
if app.get(ANDROID_NS + "dataExtractionRules") != "@xml/data_extraction_rules":
    err("android:dataExtractionRules 未指向 @xml/data_extraction_rules"
        f"（实测 {app.get(ANDROID_NS + 'dataExtractionRules')!r}）")

mark("B5_full_backup_content_ref")
if app.get(ANDROID_NS + "fullBackupContent") != "@xml/backup_rules":
    err("android:fullBackupContent 未指向 @xml/backup_rules"
        f"（实测 {app.get(ANDROID_NS + 'fullBackupContent')!r}）")

# allowBackup 不得出现第二个取值（属性重复 / 变体写法）
mark("B6_allow_backup_single")
if len(re.findall(r'android:allowBackup\s*=\s*"', manifest_text)) != 1:
    err("android:allowBackup 出现次数不为 1（可能有重复属性或变体写法）")

# --- 3. data_extraction_rules.xml：三个通道各自全排除 -----------------------
mark("B7_der_channels")
der_root = ET.parse(DER).getroot()
for channel in ("cloud-backup", "device-transfer"):
    mark("B7_channel_" + channel)
    node = der_root.find(channel)
    if node is None:
        err(f"data_extraction_rules.xml 缺少 <{channel}> 通道")
        continue
    excluded = {e.get("domain") for e in node.findall("exclude")}
    missing = [d for d in CORE_DOMAINS if d not in excluded]
    if missing:
        err(f"<{channel}> 未排除 domain {missing}（少一条即该 domain 整体可备份）")
    if node.findall("include"):
        err(f"<{channel}> 出现 <include>（不得有 include 覆盖 exclude）")

mark("B9_no_include")
if der_root.findall("include"):
    err("data_extraction_rules.xml 顶层出现 <include>")

# --- 4. backup_rules.xml：API<=30 全排除 ----------------------------------
mark("B8_brc_all_excluded")
brc_root = ET.parse(BRC).getroot()
excluded = {e.get("domain") for e in brc_root.findall("exclude")}
missing = [d for d in CORE_DOMAINS if d not in excluded]
if missing:
    err(f"backup_rules.xml 未排除 domain {missing}（API<=30 敞口）")
if brc_root.findall("include"):
    err("backup_rules.xml 出现 <include>（不得有 include 覆盖 exclude）")

# --- 5. R-33 残留声明必须在案（防止将来误以为该面已消失） ------------------
mark("B10_r33_declared")
if "R-33" not in manifest_text:
    err("AndroidManifest 缺少 R-33 残留面声明（该风险未被平台机制完全覆盖）")

if errors:
    for e in errors:
        print(f"FAIL: {e}")
    emit(len(errors))
    sys.exit(1)

emit(0)
print(
    "PASS: 备份防线检查通过"
    "（allowBackup=false + dataExtractionRules + fullBackupContent，"
    "cloud-backup/device-transfer/API<=30 三层各排除 "
    + "/".join(CORE_DOMAINS)
    + "，R-33 残留面已声明）"
)
PY
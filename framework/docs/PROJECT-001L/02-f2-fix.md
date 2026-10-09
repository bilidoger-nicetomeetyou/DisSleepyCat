# PROJECT-001L / 02 —— F-2 修复：`runner.py` 的 glob 版本依赖

> 交付物：B（B1–B5）
> 日期：2026-10-09
> **结论：已修复并验证。** 宿主 3.14 上 47 个 pattern **零差异**；
> Python 3.11 上命中文件数从 **85 → 455**（与 3.14 完全一致）。

---

## 1. 缺陷回顾

`tools/gate/runner.py` 的 `rel_files()` 用 `pathlib.Path.glob(pattern)`
展开规则的 `files:` 范围。Python 3.13 改了**末位 `**`** 的语义：

| Python | `ROOT.glob("app/**")` 返回 |
|---|---|
| **3.13 之前** | 只返回**目录** |
| **3.13 起** | 也包含**文件** |

后果不是"少查几个文件"，而是**规则的 `files` 作用域整体为空** ——
**7 个门禁的全部规则空转**。它们显示 FAIL 而非 PASS，
是 R-21 的 fail-closed 守卫在救场（门禁自己发现了自己的静默失效）。

这是 R-21 第 10 类，与第 6 类（`files` glob 零匹配）是同一失败形态的两面：
**守卫保护了规则，但没有保护引擎自己。**

---

## 2. B1：修法

```python
def rel_files(pattern: str) -> list[pathlib.Path]:
    """..."""
    if pattern.startswith("!"):
        return []
    if any(ch in pattern for ch in "*?["):
        files = {p for p in ROOT.glob(pattern) if p.is_file()}
        if pattern.endswith("/**"):
            files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
        return sorted(files)
    p = ROOT / pattern
    return [p] if p.is_file() else []
```

### 2.1 为什么这样修

关键性质：**只补一次 `/**/*` 查询，不扩大语义。**

| Python 版本 | 第一次 `ROOT.glob(pat)` | 追加 `ROOT.glob(pat + "/*")` | 并集 |
|---|---|---|---|
| ≥ 3.13 | 已含全部文件 | 是第一次结果的**子集** | **与第一次相同** |
| < 3.13 | 只含目录 → 过滤后为空 | 含全部文件 | **恢复到 ≥3.13 的结果** |

即：在宿主（3.14）上是**严格 no-op**；在旧 Python 上是**补齐**。
它不是"让门禁更严"，只是让覆盖范围**不再随 Python 版本漂移**。

### 2.2 副产品：返回值确定性提升

原实现返回 `list[Path]`（`glob` 的顺序），新实现返回 `sorted(...)`。
`expand()` 已经会 `sorted(set(out))`，所以最终结果不受影响；
但 `rel_files()` 单独调用时现在有确定顺序 —— 排障时日志可复现。

---

## 3. B2：逐 pattern 验证

### 3.1 工具

新增 `tools/gate/verify-glob-fix.py`，从 `tools/gate/rules/GATE-*.yaml`
**实解析**出全部 `files:` / `glob:` pattern，逐个人工展开比对：

```bash
python3 tools/gate/verify-glob-fix.py --mode before --out before.json
python3 tools/gate/verify-glob-fix.py --mode after  --out after.json
python3 tools/gate/verify-glob-fix.py --compare before.json after.json
python3 tools/gate/verify-glob-fix.py --pattern 'app/**'      # 单个 pattern 前后对照
python3 tools/gate/verify-glob-fix.py --assert-no-empty       # 负向守卫
```

### 3.2 pattern 清单（47 个，从规则实解析）

```
README.md  buf.yaml  libs.versions.toml  project.yaml  reports/INDEX.md
app/**  app/androidApp/**  app/shared/**  app/webApp/**
app/androidApp/src/ForegroundHostService.kt
core/**  modules/**  server/**  tools/**
tools/**/*.py  tools/**/*.sh
network/**  network/easytier/**
framework/**  framework/docs/**  framework/freeze/**
framework/docs/adr/ADR-015-offline-l0-whitelist.md
framework/docs/adr/ADR-016-ledger-checkpoint-folding.md
framework/docs/adr/ADR-017-knowledge-factor-text-corpus.md
framework/freeze/CHANGELOG-frozen.md
framework/freeze/R-07-STATUS.yaml
framework/freeze/R-10-STATUS.yaml
framework/freeze/freeze.lock
framework/policy/l0-offline-whitelist.yaml
framework/text/dialog/en/knowledge-factors.yaml
framework/text/dialog/zh-CN/knowledge-factors.yaml
proto/**  + 12 个逐文件路径（account / account_state / auto_register /
capture / dialog / framework / identification / module / node_capability /
onboarding / passive / storage）
tools/contract/fixtures/derivation-spec.md
tools/contract/fixtures/verify-vectors.py
tools/contract/rules/contract-rules.yaml
```

### 3.3 宿主 Python 3.14.4：修复前后**零差异**

```
$ python3 tools/gate/verify-glob-fix.py --mode before --out before.json
Python 3.14.4  mode=before
pattern 数: 47   命中文件总数: 455   空匹配 pattern: 0

$ python3 tools/gate/verify-glob-fix.py --mode after --out after.json
Python 3.14.4  mode=after
pattern 数: 47   命中文件总数: 455   空匹配 pattern: 0

$ python3 tools/gate/verify-glob-fix.py --compare before.json after.json
pattern 数: 47
修复前命中文件总数: 455
修复后命中文件总数: 455
零差异 ✅（修复在本 Python 版本上是严格 no-op）
```

**约束 26 达成。**

### 3.4 Python 3.11.2（容器内）：修复前后差异巨大

```
修复前（3.11）:  pattern 数 47 / 命中文件总数 85 / 空匹配 pattern 14
  [空] app/**  app/androidApp/**  app/shared/**  app/webApp/**
       core/**  framework/**  framework/docs/**  framework/freeze/**
       modules/**  network/**  network/easytier/**  proto/**  server/**  tools/**

修复后（3.11）:  pattern 数 47 / 命中文件总数 455 / 空匹配 pattern 0
```

**唯一未修时（3.11）只有 85 个文件被扫，修后 455 个 —— 门禁此前在旧 Python 上有 81% 的范围是盲的。**

---

## 4. B3：负向验证

### 4.1 单 pattern 前后对照（Python 3.11）

```
$ --pattern 'app/**'
  pattern: app/**
  修复前（本 Python: 3.11.2）: 0 个文件
  修复后                   : 44 个文件

$ --pattern 'framework/docs/**'
  修复前: 0 个文件
  修复后: 64 个文件

$ --pattern 'tools/**'
  修复前: (少 83 个)
  修复后: 全部命中（含 tools/ci/*、tools/gate/*.py 等）
```

### 4.2 负向守卫 `--assert-no-empty`

```python
# 任何以 /** 结尾的 pattern 若命中 0 个文件即判失败。
# 这正是 Python < 3.13 上的静默失效形态。
```

| 环境 | 结果 |
|---|---|
| 宿主 3.14（修复后） | 14 个 `/**` pattern，命中 0 个的 **0** → `rc=0` 通过 |
| 容器 3.11（修复后） | 14 个 `/**` pattern，命中 0 个的 **0** → `rc=0` 通过 |

**这条守卫在修复前的 3.11 上必然命中**（14 个 pattern 全空）——
即它具备「未生效判失败」的能力，满足约束 23 的负向验证要求。

⚠ 但它**目前不是门禁规则**，是一个可手动运行的脚本。
要纳入门禁需新增规则 + 注入用例（见 §6）。

---

## 5. B4：门禁回归验证

| 环境 | 门禁 | 注入矩阵 | 自检 | 退出码 |
|---|---|---|---|---|
| 宿主（3.14.4） | 12/12 PASS，失败 **0** | **290/290** | **pass=54 fail=0** | **0** |
| 容器（3.13.16，镜像 `dsf-gates:001L`） | 12/12 PASS，失败 **0** | **290/290** | **pass=54 fail=0** | **1**（Android 阶段，见下） |

容器退出码为 1 的原因**不是**本次修复 —— 阶段 1/2/3 全过（290/290、54/0），
失败在阶段 4 的 Android 外壳编译，根因是 `~/.m2/repository` 为空 +
`dl.google.com` 也被 hosts 阻断。详见 `03-gates-timeout.md` §4。

---

## 6. 本阶段未做

1. **未把 `--assert-no-empty` 纳入门禁规则** —— 那需要新增 GATE 规则 +
   注入用例 + 规则文件（约束 23）。约束 25 说「只补真实缺口」；
   这个缺口是真实的（引擎自身范围曾静默失效且无守卫），
   但它与 F-2 的修复是两件事，混在一次改动里会让审查失焦。
   建议下一次开 CR-013 时一并处理。
2. **未改 `freeze.lock`** —— `runner.py` 不在冻结覆盖范围内。
3. **未把验证脚本接进 `ci-entry.sh`** —— 同上，属新增门禁步骤，需单独授权。

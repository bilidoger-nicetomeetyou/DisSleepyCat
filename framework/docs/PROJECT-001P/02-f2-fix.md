# PROJECT-001P / 02 —— F-2 修复复核：runner.py 的 glob 展开

> 交付物：B（B1–B5）
> 日期：2026-10-10
> **结论：修复已在仓库且生效；逐 pattern 零差异已验证；并发现一个真实缺口（→ `03-cr-016.md`）。**

---

## 1. B1：修法现状

**F-2 的修复已由 PROJECT-001L（`180ac94`）落地，本阶段不需要重新应用。**
复核确认它在 `tools/gate/runner.py` 的 `rel_files()` 里：

```python
if any(ch in pattern for ch in "*?["):
    files = {p for p in ROOT.glob(pattern) if p.is_file()}
    if pattern.endswith("/**"):
        files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
    return sorted(files)
```

配套的 `tools/gate/verify-glob-fix.py` 与 `tools/gate/checks/glob-coverage.sh`
（本仓库从无同名冲突文件 —— 命令里「若尚未存在」的假设不成立）。

---

## 2. B2：逐 pattern 验证

### 2.1 宿主 3.14 —— 严格 no-op

```
$ python3 tools/gate/verify-glob-fix.py --mode before --out /tmp/b.json
$ python3 tools/gate/verify-glob-fix.py --mode after  --out /tmp/a.json
$ python3 tools/gate/verify-glob-fix.py --compare /tmp/b.json /tmp/a.json

pattern 数: 48
修复前命中文件总数: 527
修复后命中文件总数: 527

零差异 ✅（修复在本 Python 版本上是严格 no-op）
```

**48 个 pattern、527 个文件、零差异。**
在 ≥3.13 上第一次查询已含全部文件，第二次是子集，并集不变。

### 2.2 真机 Python 3.11.17 —— 修复确实必要

```
$ docker run --rm -v $PWD:/repo:ro -w /repo python:3.11-slim …
Python: 3.11.17

修复前逻辑：  以 /** 结尾的 pattern 命中 0 个 → app/**, app/androidApp/**, …（14 个）
修复后逻辑：  pattern 数 48，命中 527，空匹配 0
```

逐 pattern 恢复量（`--compare` 输出）：

| pattern | 修复前 | 修复后 |
|---|---|---|
| `modules/**` | 0 | 2 |
| `network/**` | 0 | 3 |
| `network/easytier/**` | 0 | 3 |
| `proto/**` | 0 | 12 |
| `server/**` | 0 | 29 |
| `tools/**` | 0 | 102 |

**修复前 14 个 `/**` pattern 全部命中 0 个文件** —— 意味着这些规则的作用域
**整体为空**：`regex_absent` 会恒 PASS（无文件可扫），
`regex_present` / `constant_present` 会恒 FAIL。
R-21 的 fail-closed 守卫靠后者报错，靠不住前者。

---

## 3. B3：负向验证

### 3.1 在 3.11 上，旧逻辑的 14 个空 pattern 被确认

```
修复前为空的 /** pattern: 14
示例: ['app/**', 'app/androidApp/**', 'app/shared/**', 'app/webApp/**']
```

`verify-glob-fix.py --assert-no-empty`（用**修复后**逻辑）在 3.11 与 3.14 上均通过：

```
以 /** 结尾的 pattern: 14 个，其中命中 0 个的: 0
通过：所有 /** pattern 都命中非空文件集
```

### 3.2 ⚠ 但「旧逻辑是否会被 `--assert-no-empty` 抓到」这件事**无法用现有工具回答**

`--assert-no-empty` 内部调的是 `rel_files_after()`，**只校验修复后的逻辑**。
它**无法**被指向旧行为来证明自己敏感。

这直接导致了 CR-016 的发现 —— 见下节。

---

## 4. ★ B3 的副产品：一个真实缺口

为了回答「`--assert-no-empty` 到底抓不抓得住旧逻辑」，我做了个更直接的实验：
**把 F-2 的修复行从 `runner.py` 删掉，跑门禁。**

结果（宿主 3.14 / 容器 3.13 都一样）：

```
$ bash tools/gate/checks/glob-coverage.sh
末位 /** 的 pattern: 14 个，命中 0 个文件的: 0
PASS: 谓词 glob 覆盖正常（末位 /** 全部命中非空，总规模未萎缩）
```

### **删掉 F-2 修复，门禁照样全绿。**

| 层面 | 为什么抓不住 |
|---|---|
| G1「末位 `/**` 全部命中非空」 | 3.13 起 `**` 本身含文件 → 即使没修复也非空 |
| G2「总规模下限」 | 同上，总数不变 |
| 注入矩阵 | 296 条规则在 3.13 上全部照常通过 |

**CI 镜像正是 3.13** ⇒ 「回退 F-2」这个操作对 CI 是**静默**的。

这不是「重复已有守卫」的问题 —— G1 已经在门禁里、用的就是修复后逻辑、
**它对这条退化恰好不敏感**。缺的是结构侧的看守 ⇒ `03-cr-016.md` 的 W11。

---

## 5. B4：296 条矩阵不受影响

`runner.py` 的这一行在 001L 落地后已被 296 条矩阵验证过（001L 的 291 条 +
001O/001P 新增的 5 条）。本阶段**未改动** `rel_files()`，
`./tools/gate/gate.sh` → **ALL GATES PASS**，
`ci-entry.sh --with-self` → 矩阵 296/296、自检 54/0。

---

## 6. B5：结论

| 项 | 结论 |
|---|---|
| F-2 修复是否需要重新应用 | **不需要**，001L 已落地 |
| 宿主 3.14 逐 pattern 零差异 | ✅ 48 pattern / 527 文件 / 零差异 |
| 3.11 上修复是否必要 | ✅ **必要**：14 个 `/**` 从空变非空 |
| 是否影响 296 条矩阵 | ✅ 不影响 |
| **是否有人看守这个修复** | ❌ **没有** → CR-016 / W11 |

---

## 7. 未做

1. **未改 `runner.py`**（修复已正确落地，改动只会引入风险）
2. **未把 CI 镜像降到 <3.13**（那会让镜像与宿主语义分叉，得不偿失；
   正确解法是 W11 这类与 Python 版本无关的结构守卫）
3. **未扩展 `--assert-no-empty` 支持 `--logic before`** ——
   W11 从结构侧覆盖了同一缺口，再加一个正交开关属重复（约束 25）
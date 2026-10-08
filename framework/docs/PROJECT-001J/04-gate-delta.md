# PROJECT-001J · 04 门禁增量

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 门禁断言 | 289 → **290**（+1） |
| 新增规则 | `G05-072`（1 条，5 个冻结检查点） |
| 规则字段新增 | 5 条 `run_script` 规则新增冻结 `expect_assertions`（22 个 id） |
| 冻结检查点 id | 53 → **80** |
| 策略级注入 | 45 → **53**（+8） |
| 逐规则矩阵 | 289 → **290 / 290** |
| 机械化脚本 | 新增 `tools/gate/checks/android-host-invariants.sh` |
| 冻结变更 | **CR-012**（CHANGELOG + ARCH-011/SEC-011 双签 + refresh-lock + gate.sh） |

---

## 1. D1/D3：`G05-072` Android 宿主结构与权限不变量

### 1.1 为什么这是「真实缺口」而非「看起来更严」

PROJECT-001H 曾按约束 25 **撤销** W7，理由是「为一个已被覆盖的性质再加规则，
只会让门禁更吵，不会更严」。

`G05-072` 的五项检查**没有任何一项**被既有机制覆盖，且其中一项
（AH1）已造成**实际生产损失**：

| 检查 | 既有覆盖 | 缺口 |
|---|---|---|
| AH1 必需入口点存在 | ❌ 无 | **已造成 2 个函数被删、文件不可编译** |
| AH3 Manifest 权限完整 | ❌ 无 | 代码用到的权限可能未声明 |
| AH4 无重复声明 | ❌ 无 | — |
| AH5 真实权限查询 | ❌ 无 | 约束 27 此前只写在文档里 |
| AH6 无 emptySet 兜底 | ❌ 无 | R-38 桩可回归 |

### 1.2 每条检查的负向验证

| 验证 | 捕获 |
|---|---|
| 删掉 `ensureStartedIfNeeded`（**PROJECT-001I 事故形态**） | ✅ |
| 删掉 `declaredRuntimePermissions` | ✅ |
| 删掉 `FOREGROUND_SERVICE_CONNECTED_DEVICE` 声明 | ✅ |
| 重复声明权限 | ✅ |
| 改用 `PermissionChecker` 变体 | ✅ |
| 恢复 `emptySet()` 桩 | ✅ |

6 项全部命中，无一漏网。

---

## 2. 规则字段：`expect_assertions` 扩到 11 条

| 规则 | 脚本 | id 数 | 本卡 |
|---|---|---|---|
| `G02-060` | `run-fixtures.sh` | 3 | ✅ 新增 |
| `G04-010` | `verify-topology.sh` | 5 | ✅ 新增 |
| `G11-030` | `check-reserved.sh` | 4 | ✅ 新增 |
| `G11-051` | `check-negative-contract.sh` | 5 | ✅ 新增 |
| `G12-040` | `verify-freeze.sh` | 5 | ✅ 新增 |
| `G05-072` | `android-host-invariants.sh` | 5 | ✅ 新增 |
| `G05-060` / `G07-120` / `G11-120` / `G11-130` / `G11-140` | PROJECT-001I 的 5 个 | 53 | 沿用 |
| **合计** | **11 条** | **80** | **+27** |

**R-37 至此 11/11 全量闭环。**

---

## 3. 本卡在新增检查脚本自身的两个缺陷

### 3.1 「打印 FAIL 却退出 0」

首版 `android-host-invariants.sh` 的 AH3 只在 `except` 分支 `sys.exit(1)`，
正常失败路径 `print("FAIL: ...")` 后**不退出** —— 于是打印 FAIL 而 `rc=0`。

即：**检查脚本自己犯了它要检查的那类错误**。

它被 `self-test.sh` 的「断言是**哪个编号**捕获的」守卫发现：

```
[FAIL] 删掉精确类型权限声明 -> 被捕获但**预期的断言编号未出现**: G05-072
```

> 若只看退出码，这个缺陷会以「注入被捕获」的面目通过 —— 而它根本没被捕获。
> 这是 PROJECT-001I 引入该守卫的直接回报。

已修：内嵌 Python 用 `problems` 计数并以 `sys.exit(1)` 收尾；
`dsf_result_emit` 上报真实 `fail` 数。

### 3.2 无效变异（4 项）

对 4 个 bash 脚本做的「清空 assertions」「移除 `GATE_CHECK_RESULT`」变异
**无处可改** —— 那些字面量在 `_result.sh` 里，脚本本身不含。

经 helper 层复测，4 项全部被捕获（详见 `01-r37-full-closure.md` §4.2）。

---

## 4. 更正 CR-011 的一处不准确表述

CR-012 §三 已记录：CR-011 声称「helper 被掏空则**全部**脚本失效」，
实测**不准确** —— `_result.sh` 只被 **bash** 脚本共用（5 个），
**Python 内核**的 5 个脚本自带 emit，不经 helper。

| 掏空 `_result.sh` | 结果 |
|---|---|
| 5 个 bash 脚本的规则 | 全部捕获 |
| 5 个 Python 脚本的规则 | **不受影响** |

更正已写入 CR-012，避免后续据错误前提做设计。

---

## 5. D2：新增规则清单（共 1 条）

| 规则 | 门禁 | 检查脚本 | 负向验证 | 注入用例 |
|---|---|---|---|---|
| `G05-072` | GATE-05 | `android-host-invariants.sh` | 6 项全中 | 3 项已注册 `self-test.sh` |

**没有为 R-37 或 R-38 之外的目的新增规则。**

---

## 6. 门禁清单

| 门禁 | 前 | 后 | | 门禁 | 前 | 后 |
|---|---|---|---|---|---|---|
| GATE-01 | 13 | 13 | | GATE-07 | 43 | 43 |
| GATE-02 | 34 | 34 | | GATE-08 | 22 | 22 |
| GATE-03 | 16 | 16 | | GATE-09 | 26 | 26 |
| GATE-04 | 10 | 10 | | GATE-10 | 26 | 26 |
| GATE-05 | 22 | **23** | | GATE-11 | 29 | 29 |
| GATE-06 | 27 | 27 | | GATE-12 | 21 | 21 |
| **合计** | **289** | **290** | | | | **12/12 PASS** |

---

## 7. 测试

| 套件 | 前 | 后 |
|---|---|---|
| `server` | 193 | **193**（未改业务代码） |
| `frontend-core` | 45 | **52**（+7：R-38 权限语义） |
| **合计** | **238** | **245/245** |

---

## 8. 验证结果

| 项 | 结果 |
|---|---|
| `gate.sh` | **12/12 PASS**（290 断言） |
| 逐规则注入矩阵 | **290 / 290** 捕获 |
| `self-test.sh` | **54 pass / 0 fail**（53 策略级 + pairwise + 矩阵） |
| 等价性（10 脚本 × 30 场景） | **PASS：逐场景行为完全一致** |
| pairwise 静态层（约束 29） | **0 对**互为反向 + D4 负向验证通过 |
| `ci-entry.sh --with-self` | **EXIT=0** |

---

## 9. 关联

`tools/gate/checks/android-host-invariants.sh` ·
`tools/gate/rules/GATE-05.yaml`（`G05-072`）·
`tools/gate/rules/GATE-02/04/11/12.yaml`（`expect_assertions`）·
`tools/gate/self-test.sh`（+8 注入）· `tools/gate/runner.py` ·
`tools/gate/script-equivalence.py` · `tools/gate/pairwise-matrix.py` ·
`framework/freeze/CHANGELOG-frozen.md` CR-012 ·
`framework/docs/PROJECT-001J/01-r37-full-closure.md` ·
`framework/docs/PROJECT-001J/02-r38-real-permissions.md` ·
`reports/PROJECT-001J.md` §D

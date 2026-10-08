# PROJECT-001J · 01 R-37 全量闭环（10/10）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 授权 | PROJECT-001J A：改 `tools/contract/**`、`network/easytier/**`、`tools/freeze/**` 下 5 个 `run_script` 脚本，**仅限追加结构化输出** |
| 结果 | **11/11** `run_script` 脚本具备结构化输出 + 冻结 `expect_assertions` |
| 等价性 | 10 脚本 × **30 场景**逐行一致 |
| 掏空检测 | 4 类形态 × 5 个新脚本，全部被捕获 |
| 状态 | **已闭环** |
| 冻结变更 | CR-012 |

---

## 1. PROJECT-001I 的残余与本卡范围

PROJECT-001I 后 R-37 为「部分闭环 5/10」：`tools/gate/checks/` 下 5 个脚本已插桩，
**其余 5 个在 `checks/` 之外**，仍只看退出码。

本卡授权覆盖的 5 个：

| 规则 | 脚本 | 内核 | 检查点 id |
|---|---|---|---|
| `G02-060` | `tools/contract/fixtures/run-fixtures.sh` | bash | 3 |
| `G04-010` | `network/easytier/verify-topology.sh` | bash | 5 |
| `G11-030` | `tools/contract/check-reserved.sh` | Python | 4 |
| `G11-051` | `tools/contract/check-negative-contract.sh` | Python | 5 |
| `G12-040` | `tools/freeze/verify-freeze.sh` | Python | 5 |

运行时实测：**11/11**（含 PROJECT-001I 的 5 个 + 本卡 5 个 + 本卡新增的 `G05-072`）。

---

## 2. 插桩方式

| 内核 | 方式 |
|---|---|
| bash | `source tools/gate/checks/_result.sh` + `dsf_result_mark` / `dsf_result_emit`（**不重复定义 helper**，约束 28） |
| Python | `emit()` 为 heredoc 内的 3 行 print；`check_id` 经 argv 传入 |

### 2.1 两个必须注意的坑（PROJECT-001H/001I 已各踩过一次）

| 坑 | 本卡的处理 |
|---|---|
| 条件分支内的登记 | `VT5_live_acceptance` 放在 `if [[ "$MODE" == "live" ]]` **之前**，否则 static 模式下集合缺项 |
| 未去重 | `NC2_target_file_exists` 每个 contract 触发一次 -> Python 侧 emit 必须 `sorted(set(ran))`，与 `_result.sh` 的 `dsf_result_json` 语义一致 |

后者若不去重，集合会随契约规模漂移，冻结期望随之失效。

---

## 3. 等价性证明（约束 26）

`tools/gate/script-equivalence.py`：

| 项 | 值 |
|---|---|
| 脚本数 | **10** |
| 场景数 | **30**（每个脚本 `normal` + 2 个已知违规） |
| 已知违规类型 | **8 类**：`fixture_missing` / `vector_expectation` / `exit_node_enabled` / `rules_missing` / `reserved_tail_removed` / `field_uses_reserved_number` / `absent_rpc_present` / `frozen_file_modified` / `lock_missing` / `gitignore_trailing_comment` 等 |
| 捕获内容 | **退出码 + 全部 FAIL 行集合**（排序后逐行） |
| 判定 | **PASS：改造前后逐场景行为完全一致** |

基线：`framework/docs/PROJECT-001J/baseline-scripts.txt`（57 行，改造**前**捕获）。

新增的 `GATE_CHECK_RESULT` 行**不是** FAIL 行，故不参与比对 ——
这正是「只追加、不改逻辑」的可验证形式。

### 3.1 harness 自身抓出 3 个无效场景

首版 15 个新场景中有 **3 个是无效的**（变异没真正移除被守卫的构造）：

| 场景 | 无效原因 | 修正 |
|---|---|---|
| `vector_expectation` | 变异未赋值给 `s`（harness 以 `ns["s"]` 判定是否生效） | 改为设置 `s` |
| `reserved_tail_removed` | 锚点 `reserved 1000 to 1999` 落在 **enum** 上，而 `check-reserved.sh` 只扫 `kind == 'message'` | 换成 message 级尾段 |
| `field_uses_reserved_number` | 同上 | 同上 |

> 与 PROJECT-001I 的层 3 结论一致：**「场景被登记」不等于「场景有效」**。
> 前者只能靠 harness 的「变异未生效即判失败」发现 ——
> 而 `rc=0` 的静默无效**不会**触发该机制，只能靠人看退出码。

---

## 4. 掏空检测（4 类形态）

判定语义（与 PROJECT-001I 一致）：

| 脚本退出码 | 判定 |
|---|---|
| **0** | `assertions` 必须**恰好等于**冻结的 `expect_assertions` |
| 非 0 | 只要求已失败；允许**子集**（fail-fast 会跳过后续检查） |

| 形态 | 捕获机制 |
|---|---|
| 首行加 `exit 0` | 退出码 0 但**无结构化输出** |
| 删掉某个检查点登记 | 该 id 不再出现 -> 集合缩小 |
| 清空 `assertions` | 集合为空 |
| 移除 `GATE_CHECK_RESULT` 定义 | 无结构化输出 |

### 4.1 直接测试：20 项中 16 项直接捕获

4 项「未捕获」经核查为**无效变异**而非检测缺口：那些 bash 脚本不含
`GATE_CHECK_RESULT` 字面量（它在 `_result.sh` 里），变异无处可改。

### 4.2 helper 层测试：4 项补齐，并**更正 CR-011 的不准确表述**

改为变异 `tools/gate/checks/_result.sh`（5 个 bash 脚本共用）后，4 项全部被捕获。

> **更正**：CR-011 写道「若 helper 被掏空成恒输出空数组，则**全部**脚本的
> `assertions` 变空」。**该表述不准确。**
>
> 实测：`_result.sh` 只被 **bash** 脚本共用（5 个）；**Python 内核**的 5 个脚本
> 自带 emit 语句，不经 helper。掏空 helper 的结果与该边界完全一致：
> 5 个 bash 脚本的规则捕获，5 个 Python 脚本的规则**不受影响**。
>
> 即「共用 helper 不覆盖 Python 内核脚本」这一点此前未被记录。
> 现于 CR-012 更正，避免后续据错误前提做设计。

### 4.3 为什么这不是缺陷

Python 内核脚本的 emit 只有 3 行 print，**不构成 helper 定义**（约束 28 禁止的是
「重复定义 helper」，不是「必须经由 helper」）。格式一致性由
`G11-140` 的 `expect_assertions` 解析**强制**（JSON 解析失败即判 FAIL），
不靠约定。

---

## 5. 已注册的注入（8 项）

| 注入 | 期望捕获 |
|---|---|
| `verify-freeze` 首行 `exit 0` | `G12-040` |
| `check-reserved` 清空 `assertions` | `G11-030` |
| `verify-topology` 删 `VT2` 登记 | `G04-010` |
| `run-fixtures` 首行 `exit 0` | `G02-060` |
| `check-negative-contract` 移除输出定义 | `G11-051` |
| 删掉 `ensureStartedIfNeeded`（001I 事故回归） | `G05-072` |
| 恢复 `emptySet()` 权限桩（R-38 回归） | `G05-072` |
| 删掉精确类型权限声明 | `G05-072` |

---

## 6. 顺带发现的健壮性问题（**未修**，超出授权）

`tools/contract/check-negative-contract.sh` 在 `negative-contract.yaml` **缺失**时
抛未捕获的 Python traceback，而非给出可读的 fail-closed 信息：

```
Traceback (most recent call last):
  ...
  File "<stdin>", line 7, in load
    return text
```

退出码仍非 0（因此**不构成静默通过**），但错误信息不可读。

| 项 | 说明 |
|---|---|
| 是否本卡授权范围 | ❌ 否（授权限定「只追加结构化输出」） |
| 是否已修 | ❌ **未修** |
| 处置 | 记为技术债；修它需要改动 `load()` 的错误处理逻辑 |
| 当前风险 | 低 —— 退出码非 0，门禁不会误判通过 |

---

## 7. 关联

`tools/contract/fixtures/run-fixtures.sh` · `network/easytier/verify-topology.sh` ·
`tools/contract/check-reserved.sh` · `tools/contract/check-negative-contract.sh` ·
`tools/freeze/verify-freeze.sh` ·
`tools/gate/checks/_result.sh` · `tools/gate/runner.py`（`chk_run_script`）·
`tools/gate/script-equivalence.py` · `framework/docs/PROJECT-001J/baseline-scripts.txt` ·
`tools/gate/rules/GATE-02/04/11/12.yaml`（`expect_assertions`）·
`tools/gate/self-test.sh`（8 项注入）·
`framework/freeze/CHANGELOG-frozen.md` CR-011 / CR-012 ·
`reports/PROJECT-001I.md` §B · 风险 R-21 / R-37

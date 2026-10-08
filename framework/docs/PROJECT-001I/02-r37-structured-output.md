# PROJECT-001I · 02 R-37 处理：`run_script` 结构化输出与掏空检测

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 授权 | PROJECT-001I B：改 `tools/gate/checks/*.sh`，**只追加结构化输出，不改检查逻辑** |
| 实际 | `checks/` 下 **5 个脚本**全部改造（授权文本写「10 个」，实测为 5 个，见 §5） |
| 等价性 | **逐脚本验证通过**（5 脚本 × 15 场景，退出码 + FAIL 行集合逐行一致） |
| 状态 | **部分闭环**（见 §5 的残余） |
| 冻结变更 | CR-011（5 条规则新增 `expect_assertions` 字段，冻结 **53 个检查点 id**） |

---

## 1. 要解决的问题

`chk_run_script` 只看**退出码**。把脚本改成首行 `exit 0`，
门禁判 PASS —— **检查被彻底掏空，而门禁是绿的**。

仅靠退出码无法区分「脚本正常跑完并通过」与「脚本被掏空后立刻成功退出」。

---

## 2. 机制

每个脚本在**每个检查点实际执行时**登记一个断言 id，结束时输出一行：

```
GATE_CHECK_RESULT {"check_id":"...","passed":N,"failed":M,"assertions":[...]}
```

门禁规则用**冻结的** `expect_assertions` 比对：

| 脚本退出码 | 判定 |
|---|---|
| **0** | `assertions` 必须**恰好等于** `expect_assertions` |
| 非 0 | 只要求已失败；`assertions` 允许是**子集**（fail-fast 会跳过后续检查） |

> 为什么非 0 时放宽为子集：脚本在早期失败时**本就应该**停止后续检查
> （例如 `backup-rules.sh` 的文件缺失分支会 `exit 1`）。
> 若非 0 时也要求全等，一次早期失败会连带把后续 id 报成缺失 —— 噪声。

### 2.1 可捕获的掏空形态（4 类，全部实测命中）

| 掏空方式 | 为何被抓 |
|---|---|
| 首行加 `exit 0` | 退出码 0 但**无结构化输出** |
| 删掉某个检查点 | 该 id 不再登记 -> 集合缩小 |
| 清空 `assertions` | 集合为空 ≠ 冻结集合 |
| 移除 emit 定义与调用点 | 无结构化输出 |

---

## 3. 改造清单

| 脚本 | `check_id` | 冻结 id 数 |
|---|---|---|
| `tools/gate/checks/backup-rules.sh` | `backup-rules` | 12（`B1`–`B10`，B7 含 3 个子项） |
| `tools/gate/checks/knowledge-corpus.sh` | `knowledge-corpus` | 10（`C1`–`C10`） |
| `tools/gate/checks/l0-offline-whitelist.sh` | `l0-offline-whitelist` | 9（`V1`–`V9`） |
| `tools/gate/checks/repo-hygiene.sh` | `repo-hygiene` | 5（`W1`–`W5`） |
| `tools/gate/checks/gate-engine-integrity.sh` | `gate-engine-integrity` | 17（层 1a/1b + 层 2 九项 + 层 3 六项 + 3 对照组） |
| **合计** | | **53** |

### 3.1 共用 helper：`tools/gate/checks/_result.sh`

```
dsf_result_init <check_id>
dsf_result_mark <assertion_id>     # 在每个检查点实际执行处调用
dsf_result_emit <failed_count>     # 在每个退出点之前调用
```

**为什么共用是安全的**：若 helper 被掏空成恒输出空数组，
则**全部**脚本的 `assertions` 变空，与冻结期望不符 -> 门禁失败。
共用不引入「单点失效仍通过」的风险。

---

## 4. 等价性证明（约束 25）

`tools/gate/script-equivalence.py` 对每个脚本在两个场景下捕获：

| 场景 | 含义 |
|---|---|
| `normal` | 仓库当前真实状态（应通过） |
| `bad:<label>` | 注入一个**已知违规**（应失败，FAIL 行可枚举） |

共 **5 脚本 × 15 场景**（含 **8 个不同的已知违规注入**：
`allowBackup_true` / `missing_rules_file` / `zero_match_glob` / `dup_rule_id` /
`entropy_below_floor` / `missing_locale` / `offline_pending` / `w3_removed` /
`gitignore_trailing_comment` / `untracked_gate_script`）。

捕获内容 = **退出码** + **全部 FAIL 行的集合**（排序后逐行）。

| 时点 | 结果 |
|---|---|
| 改造前（基线） | `framework/docs/PROJECT-001I/baseline-scripts.txt`（32 行） |
| 改造后 | 逐行 `diff` |
| 判定 | **PASS: 改造前后逐场景行为完全一致** |

新增的 `GATE_CHECK_RESULT` 行**不是** FAIL 行，因此不参与比对 ——
这正是「只追加、不改逻辑」的可验证形式。

---

## 5. 残余：授权文本写「10 个脚本」，实测只有 5 个

PROJECT-001I 的授权原文为「`tools/gate/checks/*.sh`（全部 10 个脚本）」。
实测 `tools/gate/checks/` 下**只有 5 个检查脚本**。

「10」实际指的是 **`run_script` 规则的数量**（10 条规则指向 10 个不同脚本），
其中**只有 5 个在 `tools/gate/checks/` 内**：

| 在 `checks/`（**已改造**） | 在 `checks/` 之外（**未授权，未改造**） |
|---|---|
| `backup-rules.sh`（G05-060） | `tools/contract/fixtures/run-fixtures.sh`（G02-060） |
| `knowledge-corpus.sh`（G07-120） | `network/easytier/verify-topology.sh`（G04-010） |
| `l0-offline-whitelist.sh`（G11-120） | `tools/contract/check-reserved.sh`（G11-030） |
| `repo-hygiene.sh`（G11-130） | `tools/contract/check-negative-contract.sh`（G11-051） |
| `gate-engine-integrity.sh`（G11-140） | `tools/freeze/verify-freeze.sh`（G12-040） |

`expect_assertions` 是**可选字段**：未声明该字段的 `run_script` 规则
**不做**结构化输出检查，行为与改造前完全一致。

**因此 R-37 状态是「部分闭环」而非「已闭环」**：
5/10 的 `run_script` 脚本具备掏空检测，其余 5 个仍只看退出码。

### 5.1 关闭剩余 5 个的前置条件

| # | 步骤 | 授权需求 |
|---|---|---|
| 1 | 授权改 `tools/contract/**`、`network/easytier/**`、`tools/freeze/**` | **需要新授权** |
| 2 | 逐个插桩 + 逐个等价验证（与本卡同流程） | — |
| 3 | 补 `expect_assertions` 冻结字段（CR-012） | 需双签 |

---

## 6. 改造过程中抓到的自身缺陷

| # | 缺陷 | 后果 |
|---|---|---|
| 1 | `${2[@]+"${2[@]}"}` 在本 bash 下 **bad substitution** | `dsf_result_emit` 报错；脚本在 `exit 1` 前继续执行 -> **FAIL 之后还打印 PASS** |
| 2 | `ksp` 参数偏移：argv 为 `['-', ZH, EN, 'C1']`，却写成 `sys.argv[4:]` | `C1` 丢失 |
| 3 | `C5` / `C9` 的登记放在**失败分支内** | 条件不成立时永不登记 -> 集合缺项 |
| 4 | W8 守卫扫到了**自己的反例字面量** | 守卫误报自身 |
| 5 | 反例的自检行含 `\|\| true` 字面量 | 同上 |

其中 #1 最值得警惕：**输出函数报错后脚本继续往下走**，
会出现「打印了 FAIL 却退出 0」的假通过。
修正方式是用显式 `if [[ ... ]]` + 长度/位置断言，
而不是依赖输出函数一定成功。

---

## 7. 关联

`tools/gate/checks/_result.sh` · `tools/gate/checks/*.sh`（5 个）·
`tools/gate/runner.py`（`chk_run_script` + `_parse_check_result`）·
`tools/gate/script-equivalence.py` ·
`framework/docs/PROJECT-001I/baseline-scripts.txt` ·
`tools/gate/rules/GATE-05.yaml`（G05-060）· `GATE-07.yaml`（G07-120）·
`GATE-10.yaml`（G11-120）· `GATE-11.yaml`（G11-130 / G11-140）·
`tools/gate/self-test.sh`（4 项掏空注入）·
`framework/freeze/CHANGELOG-frozen.md` CR-011 ·
`reports/PROJECT-001I.md` §B · 风险 R-21 / R-37

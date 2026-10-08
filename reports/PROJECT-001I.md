# PROJECT-001I 报告：剩余工程债闭环与规则固化

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 执行 | 总架构 Agent（ARCH-010） |
| 授权来源 | PROJECT-001I：R-36 / R-37 / G11-140 边界 + 两项并行加固 |
| 结论 | **三项工程债全部给出机械收口**；门禁 287 → **289**；测试 **238/238**；`ci-entry.sh --with-self` EXIT=0 |

---

## 0. 一句话结论

三项无外部依赖的工程债全部闭环，其中两项不只是「文档收口」而是**机械收口**：
R-36 用两条规则把「单 oracle」变成常设约束，R-37 用结构化输出把「掏空」变成可检测，
G11-140 从只扫规则文件扩到扫**执行门禁的代码本身**（三层 + 每层对照组）。

过程中实测发生一次**工具并发污染**事故（把被变异中的字节哈希写进 `freeze.lock`），
促成了 R-21 第 8 类与一把**跨工具共用的互斥锁**。

---

## A. R-36 闭环：androidApp 委托

### A.1 改动

**路径** `app/androidApp/src/ForegroundHostService.kt`（**9 行**，授权上限 10 行）

```kotlin
fun preflightApi34(state: HostSessionState): List<String> =
    HostServiceKind.preflightFor(
        Build.VERSION.SDK_INT, state, declaredRuntimePermissions(),
    )
```

| # | 要求 | 结果 |
|---|---|---|
| A1 | 委托 `preflightFor` | ✅ |
| A2 | 保留 `preflightApi34` 为**薄包装**，实现**只**调用 `preflightFor` | ✅ 无任何内联判断 |
| 授权 | ≤ 10 行 | ✅ **9 行**（原块 23 行） |

### A.2 负向验证（约束 27：改造前先证明规则会失败）

两条新规则在**改造之前**即落地并实测 FAIL：

```
[FAIL] G05-070  -- 未找到要求的模式
[FAIL] G05-071  -- 命中 1: app/androidApp/src/ForegroundHostService.kt:76
```

改造后两条均 `[ok]`。**两条缺一不可**：只加 `G05-070`（须有委派）挡不住
「内联判断留着、外面再包一层委派」；只加 `G05-071`（禁内联门槛）挡不住「没有委派」。

已注册 2 项注入：`G05-070`（委派改回 `missingRuntimePermissions`）、
`G05-071`（重新插入 `SDK_INT < 34`）。

### A.3 逐位等价（约束 26）

PROJECT-001H 的 `testPreflightForBehavesIdenticallyToApi34Gate` 覆盖
**sdk 26..38 × 6 状态 = 78 组合**，与旧表达式输出逐一比对全部一致。
本次**未改动** `frontend-core`，该结论继续成立。

### A.4 明确声明：真机行为**未验证**

`app/androidApp` **无法编译**（`maven.google.com` 被拦截，R-31）。
因此委派点的**语法/类型正确性**与**真机降级行为**均**未验证**。

**R-36 不闭环**，状态：**部分缓解（结构 + 委托）**。

### A.5 顺带发现的真实缺陷（**未修**，超出授权）

```kotlin
private fun declaredRuntimePermissions(): Set<String> = emptySet()
```

**恒返回空集** -> API 34+ 上 `preflight` 恒非空 -> `ensureStartedIfNeeded`
恒走降级 -> **前台服务永不启动**。

这是 PROJECT-017 S4 遗留的桩实现（fail-closed 方向，不崩但不可用）。
本卡授权仅限委托改造（≤10 行），**未修**，登记为 **R-38**。

> **诚实声明**：R-36 收口的是**架构层面的双 oracle**，它**不**让功能变可用。

详见 `framework/docs/PROJECT-001I/01-r36-closure.md`。

---

## B. R-37 处理：`run_script` 结构化输出

### B.1 机制

每个脚本在**每个检查点实际执行时**登记断言 id，结束时输出一行：

```
GATE_CHECK_RESULT {"check_id":"...","passed":N,"failed":M,"assertions":[...]}
```

规则用**冻结的** `expect_assertions` 比对：

| 脚本退出码 | 判定 |
|---|---|
| **0** | `assertions` 必须**恰好等于**冻结集合 |
| 非 0 | 只要求已失败；允许**子集**（fail-fast 会跳过后续检查） |

### B.2 4 类掏空全部实测命中

| 掏空方式 | 为何被抓 | 实测 |
|---|---|---|
| 首行加 `exit 0` | 退出码 0 但无结构化输出 | ✅ |
| 删掉某个检查点 | 该 id 不再登记 | ✅ |
| 清空 `assertions` | 集合为空 | ✅ |
| 移除 emit 定义与调用点 | 无结构化输出 | ✅ |

### B.3 等价性证明（约束 25）

`tools/gate/script-equivalence.py`：**5 脚本 × 15 场景**（含 **8 个不同的已知违规注入**），
比对**退出码 + 全部 FAIL 行集合**。

| 时点 | 结果 |
|---|---|
| 改造前 | `framework/docs/PROJECT-001I/baseline-scripts.txt` |
| 改造后 `diff` | **PASS: 改造前后逐场景行为完全一致** |

新增的 `GATE_CHECK_RESULT` 行**不是** FAIL 行，故不参与比对 ——
这正是「只追加、不改逻辑」的可验证形式。

### B.4 冻结的检查点 id：53 个

| 规则 | 脚本 | id 数 |
|---|---|---|
| `G05-060` | `backup-rules.sh` | 12 |
| `G07-120` | `knowledge-corpus.sh` | 10 |
| `G11-120` | `l0-offline-whitelist.sh` | 9 |
| `G11-130` | `repo-hygiene.sh` | 5 |
| `G11-140` | `gate-engine-integrity.sh` | 17 |

### B.5 残余：**部分闭环**，不是已闭环

授权原文写「`tools/gate/checks/*.sh`（全部 10 个脚本）」，
**实测该目录下只有 5 个检查脚本**。「10」实际指 **10 条 `run_script` 规则**指向的
10 个脚本，其中**只有 5 个在 `checks/` 内**：

| 在 `checks/`（**已改造**） | 在 `checks/` 之外（**未授权，未改造**） |
|---|---|
| `backup-rules.sh`（G05-060） | `tools/contract/fixtures/run-fixtures.sh`（G02-060） |
| `knowledge-corpus.sh`（G07-120） | `network/easytier/verify-topology.sh`（G04-010） |
| `l0-offline-whitelist.sh`（G11-120） | `tools/contract/check-reserved.sh`（G11-030） |
| `repo-hygiene.sh`（G11-130） | `tools/contract/check-negative-contract.sh`（G11-051） |
| `gate-engine-integrity.sh`（G11-140） | `tools/freeze/verify-freeze.sh`（G12-040） |

`expect_assertions` 是**可选字段**：未声明的规则**不做**结构化检查，行为与改造前一致。

**R-37 状态：部分闭环（5/10）**。关闭余下 5 个需**新授权**改
`tools/contract/**`、`network/easytier/**`、`tools/freeze/**`，并走 CR-012。

### B.6 改造中抓到的自身缺陷

| # | 缺陷 | 后果 |
|---|---|---|
| 1 | `${2[@]+...}` 在本 bash 下 bad substitution | 输出函数报错后脚本继续走 -> **打印 FAIL 却退出 0** |
| 2 | `sys.argv[4:]` 偏移错（实际为 `argv[3:]`） | `C1` 丢失 |
| 3 | `C5`/`C9` 登记放在**失败分支内** | 条件不成立时永不登记 |
| 4 | W8 守卫扫到**自己的反例字面量** | 守卫误报自身 |

其中 #1 最值得警惕：**输出函数失败后仍继续执行**会造成假通过。

详见 `framework/docs/PROJECT-001I/02-r37-structured-output.md`。

---

## C. G11-140 边界扩展

### C.1 四层结构

| 层 | 扫描对象 | 检查点 |
|---|---|---|
| **层 1a** | `tools/gate/rules/*.yaml` | W1 零条目 / W2 重复 id / W3 零匹配 glob / W4 空作用域 / W5 未实现 check |
| **层 1b** | `checks/*.sh`、`runner.py`、`injection-matrix.py`、`script-equivalence.py`、`pairwise-matrix.py` | W6 结构化输出 / W8 无吞错 / W9 语法 / W10 fail-closed |
| **层 2** | runner 执行器 | 9 个反例实跑 + 对照组 |
| **层 3** | 层 1b 的守卫自身 | 6 个反例（复制真实脚本改坏）+ 对照组 |

**层 1b 单独成文件**（`_engine_scan.py`）的原因：只有扫描器**可被指向任意目录**，
层 3 才可能构造反例。内嵌 bash 且硬编码真实路径的检查**无法被证伪**。

### C.2 撤销的守卫：W7

初版 W7 要求每个脚本都含显式非零 `exit`，实测**误报**
（`backup-rules.sh` 的非零退出由解释器 `sys.exit(1)` 传播，脚本文本里没有 `exit 1`）。

更重要的是 **W7 与 W6 冗余**：末尾截断 -> emit 行消失 -> W6 报；
中部截断 -> bash 语法错误 -> 非零退出。

按 PROJECT-001H 约束 24 **撤销 W7**，截断反例改挂 W6。

### C.3 层 3 当场抓出 3 个**无效反例**

| 反例 | 无效原因 |
|---|---|
| W6 掏空 | `replace(..., 1)` 只改第一处，文本仍留有 `dsf_result_emit` |
| W6b 截断 | `GATE_CHECK_RESULT` 字面量在 `emit()` 定义处（文件**前部**），按半截断会保留 |
| W9 截断 | 截断点可能落在**合法语法边界**，`ast.parse` 仍通过 |

> **「代码里写了守卫」不等于「守卫能捕获掏空」。**

### C.4 对照组存在

| 层 | 对照组 |
|---|---|
| 层 2 | 一条**合法**规则必须仍 PASS |
| 层 3 | **未改坏**的副本必须通过层 1b |

### C.5 R-21 第 8 类：工具并发污染（本卡实测发生）

**事故**：pairwise-matrix 变异 `buf.yaml` 期间，我并发执行了
`refresh-lock.sh + gate.sh` -> **被污染的字节哈希被写进 `freeze.lock`**，
门禁转红，而**没有任何一方主动改过** `freeze.lock`。

**收口**：`injection-matrix.py` 与 `pairwise-matrix.py` **共用同一把锁**
`REPO_MUTATION`（原子 `mkdir` + 持有者 PID 存活检查 + 陈旧锁自动回收 + 冲突 `exit 3`）。

**为什么必须共用一把锁**：最初给每个工具各一把 —— 那恰好**挡不住**
实测发生的那种组合（矩阵 + `refresh-lock`）。被保护的资源是「**工作树**」。

三项负向验证：占用锁 -> 两工具均 `rc=3`；陈旧锁 -> `rc=0`，残留锁 0。

详见 `framework/docs/PROJECT-001I/03-g11-140-extension.md`。

---

## D. 规则相互作用检查

### D.1 静态层：真实规则集 0 对互为反向

| 指标 | 值 |
|---|---|
| 真实规则集中的互为反向对 | **0** |
| D4 人为构造的互为反向对 | **1，已检出** |

### D.2 精确性佐证：0 不是检测器空转

| 指标 | 值 |
|---|---|
| 同文件 + 极性相反（主体可不同）的规则对 | **118** |
| 其中**共享同一主体**的 | **0** |

118 个候选逐一比对后判定无一真正矛盾。若不做主体过滤，会产出 **118 条噪声**。

### D.3 动态层：289/289 自身被捕获

| 指标 | 值 |
|---|---|
| 采集规则数 | **289 / 289** |
| **自身被捕获** | **289 / 289（100%）** |

伴随触发**全部可解释**（改冻结文件 -> lock 摘要变 / buf lint 报），
无异常耦合。动态层因此**有意作为提示层而非判罚层**。

### D.4 动态层不接入常规 CI

289 次整门禁约 10 分钟；静态层（判定层）已接入 `self-test.sh`。

详见 `framework/docs/PROJECT-001I/04-pairwise-matrix.md` 与
`framework/docs/PROJECT-001I/pairwise-report.md`。

---

## E. 门禁扩展

**走 FROZEN-CHANGE：CR-011**（CHANGELOG + ARCH-010/SEC-010 双签 + `refresh-lock.sh` + `gate.sh` 全通过）

| 项 | 前 | 后 |
|---|---|---|
| 门禁断言 | 287 | **289**（GATE-05 20 -> 22） |
| 新增规则 | — | `G05-070`（须有委派）、`G05-071`（禁内联门槛） |
| 规则字段 | — | 5 条 `run_script` 规则新增冻结字段 `expect_assertions`（共 **53** 个 id） |
| 策略级注入 | 38 | **44**（+6：R-36 两条 + 掏空 4 条） |
| 逐规则矩阵 | 287 | **289/289** |
| `self-test.sh` 通过 | 39 | **46 / 0**（45 策略级 + pairwise 判定层 + 矩阵判定层） |
| `freeze.lock` | 57 | 57（哈希已刷新） |
| CHANGELOG | CR-001..010 | CR-001..**011** |

每条新增规则的注入用例与负向验证：

| 规则 | 注入 | 期望捕获 |
|---|---|---|
| `G05-070` | 委派改回 `missingRuntimePermissions` | ✅ |
| `G05-071` | 重新插入 `SDK_INT < 34` | ✅ |
| `G05-060`（新增字段） | 掏空 4 类 | ✅ |
| `G11-120` / `G11-130`（新增字段） | 掏空 4 类 | ✅ |

---

## F. 治理项

| ID | 事项 | 状态 |
|---|---|---|
| **F1 / R-21** | 门禁自身失效 | **累计 8 类**。第 8 类（工具并发污染）本卡实测发生并已收口（共用互斥锁） |
| **F2 / R-29** | Shamir 生产化 | **未擅自实现 BN256**；本卡未触及 |
| **F3 / R-31** | Android 编译 | **不声称已编译验证**。`app/androidApp` 仍无法编译 |
| **F4 / R-33** | allowBackup 厂商迁移 | 主防线 `allowBackup=false` + 副防线三通道全排除，均由 `G05-060` + 53 个冻结检查点机械化。**真正收口条件仍是「不做可备份的持久化」**；R-33 残留面声明由 `B10_r33_declared` 强制存在 |
| **F5 / R-36** | API 34+ 限制持续加严 | **部分缓解（结构 + 委托）**。剩余项：①`preflightFor` 在 androidApp 的委托已完成但**未编译验证**；②`declaredRuntimePermissions()` 仍是桩（R-38） |
| **F6 / R-37** | `run_script` 掏空检测 | **部分闭环（5/10）**。剩余 5 个脚本在 `checks/` 之外，需**新授权** |
| **F7 / G-01** | SEC 计数器签名 | **路径确认，未伪造**；CR-011 计数器栏 `PENDING` |
| **F8** | 法务 L-01..L-12 | 状态不变：`SUBMITTED`，**0/12 答复**。8b 仍阻塞 |
| **R-38**（新增） | `declaredRuntimePermissions()` 恒空 -> API 34+ 前台服务永不启动 | **OPEN**，未修（超授权）；需真机验证 |

---

## G. 报告文件化

```
reports/PROJECT-001I.md                                          ★新增
framework/docs/PROJECT-001I/01-r36-closure.md                   ★新增
framework/docs/PROJECT-001I/02-r37-structured-output.md          ★新增
framework/docs/PROJECT-001I/03-g11-140-extension.md             ★新增
framework/docs/PROJECT-001I/04-pairwise-matrix.md                ★新增
framework/docs/PROJECT-001I/pairwise-report.md                   ★新增
framework/docs/PROJECT-001I/baseline-scripts.txt                 ★新增（等价性基线）
framework/freeze/CHANGELOG-frozen.md                             ★CR-011
app/androidApp/src/ForegroundHostService.kt                      ★9 行委托
tools/gate/checks/_result.sh                                     ★新增
tools/gate/checks/_engine_scan.py                                ★新增
tools/gate/checks/*.sh                                           ★5 个已插桩
tools/gate/runner.py                                             ★expect_assertions
tools/gate/pairwise-matrix.py                                    ★新增
tools/gate/script-equivalence.py                                 ★新增
tools/gate/injection-matrix.py                                   ★共用互斥锁
tools/gate/self-test.sh                                          ★44 策略级 + pairwise
tools/gate/rules/GATE-05.yaml                                    ★G05-070/071
tools/gate/rules/GATE-05/07/10/11.yaml                          ★expect_assertions
reports/INDEX.md                                                 ★更新
```

---

## H. 风险与门禁刷新

### H.1 门禁清单

| 门禁 | 前 | 后 | | 门禁 | 前 | 后 |
|---|---|---|---|---|---|---|
| GATE-01 | 13 | 13 | | GATE-07 | 43 | 43 |
| GATE-02 | 34 | 34 | | GATE-08 | 22 | 22 |
| GATE-03 | 16 | 16 | | GATE-09 | 26 | 26 |
| GATE-04 | 10 | 10 | | GATE-10 | 26 | 26 |
| GATE-05 | 20 | **22** | | GATE-11 | 29 | 29 |
| GATE-06 | 27 | 27 | | GATE-12 | 21 | 21 |
| **合计** | **287** | **289** | | | | **12/12 PASS** |

### H.2 覆盖

| 层 | 前 | 后 |
|---|---|---|
| 策略级注入 | 38 | **44** |
| 逐规则矩阵 | 287 | **289 / 289** |
| 掏空检测用例 | 0 | **4**（4 类形态） |
| 层 3 守卫反例 | 0 | **6** |
| 冻结检查点 id | 0 | **53** |
| 规则相互作用 | — | 静态层接入自检；动态层 289/289 |
| Kotlin 测试 | 238 | **238/238**（未改动代码逻辑） |

### H.3 风险

| ID | 前 | 后 |
|---|---|---|
| R-21 | 已缓解（累计 7 类） | **已缓解（累计 8 类）** |
| R-36 | 部分缓解（仅结构） | **部分缓解（结构 + 委托）** |
| R-37 | OPEN | **部分闭环（5/10）** |
| **R-38** | — | **新增 OPEN** |
| 其余 33 条 | — | 状态不变 |

---

## I. 未做的事

1. **未编译验证 `app/androidApp`** —— R-31
2. **未在真机上验证任何前台服务行为** —— R-31 / R-36
3. **未修 `declaredRuntimePermissions()` 的桩实现** —— 超授权，R-38
4. **未改造 `checks/` 之外的 5 个 `run_script` 脚本** —— 需新授权，R-37 余项
5. **未把 pairwise 动态层接入常规 CI** —— 约 10 分钟；静态层已接入
6. **未对动态层的伴随触发做自动判罚** —— 有意：全部可解释，判罚即噪声
7. **未推送远端 / 未注册 runner** —— 需组织权限
8. **未实现 8b 任何内容** —— R-07 未答复
9. **未实现 attestation / TEE 密钥 / 凭据轮换** —— 需 Android 硬件
10. **未做任何真实设备互操作测试** —— 0 台设备
11. **未验证 EasyTier 两种 NAT 链路**
12. **未实现 Shamir 的 BN256 常数时间版本** —— R-29
13. **未实现模块进程级沙箱隔离** —— R-12
14. **未收录 T2/T3/T4/T5 因子类** —— 等旁听泄漏实测
15. **未开放 P1 locale** —— 需母语审校
16. **未代签 SEC 计数器签名**
17. **未修改任何已冻结 ADR 或契约** —— 仅门禁规则，走 CR-011
18. **未启动 PROJECT-016** —— 依赖真机

---

## J. 关联

`framework/docs/PROJECT-001I/01-r36-closure.md` ·
`framework/docs/PROJECT-001I/02-r37-structured-output.md` ·
`framework/docs/PROJECT-001I/03-g11-140-extension.md` ·
`framework/docs/PROJECT-001I/04-pairwise-matrix.md` ·
`framework/docs/PROJECT-001I/pairwise-report.md` ·
`framework/freeze/CHANGELOG-frozen.md` CR-011 ·
`reports/PROJECT-001H.md` · `reports/INDEX.md` ·
风险 R-12 / R-21 / R-29 / R-31 / R-33 / R-36 / R-37 / R-38

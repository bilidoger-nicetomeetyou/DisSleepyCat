# PROJECT-001O —— 守卫加固与文档同步

> 角色：ARCH　日期：2026-10-10　状态：**部分闭环**（R-21 第 12 类已加守卫；间歇性未复现；容器未复跑）
> 前置：PROJECT-001N（core-session 下沉、容器 EXIT=0、CR-014、R-39 4/4、R-21 增至 12 类）

---

## 0. 执行摘要

三项授权全部执行。一项抓出三个我自己代码里的真实缺陷，一项明确「未复现」。

| 项 | 结果 |
|---|---|
| **A：R-21 第 12 类守卫** | ✅ 落地。8 行为场景 / 7 变异全命中；端到端复刻 001N 事故后 `git commit` rc=1、HEAD 未变 |
| **B：`eval_rule` 子进程分类** | ✅ `SUBKILL` / `TIMEOUT` 落地；5 用例 + 2 变异全命中 |
| **C：间歇性 288/291** | ❌ **未复现、未定位**（`--reproduce 5` = 1480 次求值，0 异常 0 分歧） |
| **D：文档同步** | ✅ INDEX / `ci/README.md` / LEGAL-R07 三处；R-30 复核为**已实测满足** |

### 0.1 三件最该记住的事

**① 守卫在我自己身上抓出 4 个缺陷。**

新增的 `commit-safety.sh` 里我写了 3 处 `|| true`，
被 `G11-140` 的 **W8** 判 FAIL；另一个脚本缺结构化输出被 **W6** 判 FAIL。

更有意思的是 `G12-052`：我把 hook 改成显式 `check` 模式时，
那次编辑**静默失败**、正则双重转义，导致这条规则**一直是坏的** ——
因为 hook 和规则「一起变对」了，看不出来。补了负向验证才确认它真的在守。

> R-39 的纪律不止是「别写假守卫」，
> 也包括「让既有守卫继续盯着新写的代码」。

**② 三个守卫的洞是被变异逼出来的，不是想出来的。**

| 变异 | 首次 | 处置 |
|---|---|---|
| M4 冻结文件缺失不阻断 | ❌ **漏过** | 补 CS10 |
| M5 陈旧锁不回收 | ❌ **漏过** | 强化 CS8（断言锁目录真的消失） |
| M7 空 `freeze.lock` 放行 | ❌ **漏过** | 补 CS11 |

另有一个**变异无效**的坑：第一次跑 M1 时 sed 缩进不匹配、
**根本没改到文件**，于是「变异通过」——
一个没生效的变异什么也证明不了。现在每个变异都先输出差异行数。

**③ 间歇性没复现，但我知道我的复现设计有个缺陷。**

001M 的两次观测**都在容器里**（`--memory=8g --cpus=6`），
而我这次在**宿主**跑 —— 宿主没有内存压力，自然复现不出来。
正确做法是容器里跑 5 轮，约 3.5 小时，超出预算。
这条已如实写进 `03-intermittent.md`，不当成「已排除」。

---

## A. R-21 第 12 类守卫：提交路径保护

完整报告：`framework/docs/PROJECT-001O/01-commit-safety.md`

### A1 失效链与「可提前发现的信号」

```
T0  后台 ci-entry.sh --with-self
T1    └─ injection-matrix.py 取得 REPO_MUTATION 锁
T2-T3  └─ 注入：_write(easytier.frozen.params.yaml, default_allowed: false -> true)
T4  宿主 git add -A          <-- 变异进索引
T5  宿主 git commit          <-- 变异进历史
T6  注入 finally 还原（对已提交的树无效）
```

| 信号 | 本可利用？ | 为什么没用上 |
|---|---|---|
| freeze.lock 哈希 | ✅ | G03/G04/G12 **事后**全抓到了，但**没有一条在提交前检查** |
| REPO_MUTATION 锁 | ✅ | 锁**确实被持有**，但只被注入实例自己看 —— 提交路径根本不查它 |
| 脏/未跟踪文件 | ❌ | 变异发生在**已被跟踪**的冻结文件上，`git status` 看不出异常 |

**根因一句话**：`REPO_MUTATION` 锁防**两个注入实例互相污染**（并发），
提交不是注入实例、不会去抢那把锁。

### A2 设计与三个决策

| 检查 | 语义 | 决策 |
|---|---|---|
| CS1 | 活锁占用 | **阻断** |
| CS2 | 暂存区摘要 ≠ lock | **阻断** |
| CS3 | 工作树脏但索引干净 | **仅告警** |

- **锁占用为什么阻断**：注入期间提交正是事故形态；
  陈旧锁自动回收，所以阻断**不会**把人逼到 `--no-verify`（CS8 覆盖）。
- **工作树漂移为什么只告警**：索引干净时**这次提交不会污染历史**；
  且合法 FROZEN-CHANGE 流程中该状态是瞬态的。但它是下次 `git add -A` 的原料，必须提醒。
- **比索引而非工作树**：`git commit` 写进历史的是索引内容。
  比工作树会让「索引脏但工作树已还原」在最关键的那一刻放行。
  该决定由 **CS12** 钉住、**M6** 变异验证。

### A3 实现要点与两个坑

依赖仅 `git` / `bash` / `sha256sum`；**只读**，不做自动修复（约束 29）。

- **坑① GATE 规则的 `env:` 是嵌套 map，而 `load_rules` 是扁平解析器**
  → 实测被解析成 `{}`，门禁拿**默认模式**跑、**静默测错东西**。
  修法：**不改门禁引擎**，改用独立脚本 + argv。
- **坑② 薄封装会覆盖被钉住的断言集**：
  `_parse_check_result` 取输出里**最后一条** `GATE_CHECK_RESULT`，
  封装自己发一条就把内层 8 个场景 id 盖掉了。
  修法：**不封装**，拆成两个单一职责的脚本。

### A4/A5 场景与负向验证

8 个行为场景（沙箱**真跑 git**）；7 个变异，逐个先验证变异确实生效。
**CS10 / CS11 是被 M4 / M7 逼出来补的**，CS8 被 M5 逼着强化。

**端到端**（复刻 001N 事故）：`git commit` rc=1、HEAD 未变。
那对哈希与 001N 当时 `G12-040` 报的**完全一致** ——
守卫在提交前给出的诊断，和门禁事后给出的诊断是同一个事实。

### A6 CR-015

CHANGELOG + ARCH-014/SEC-014 双签 + `refresh-lock.sh`（57 条目）+ `gate.sh` 全绿。

**归属裁决**：放 **GATE-12**，不新建 GATE-13 ——
它守的正是冻结面完整性，与 G12-040 同族；
新建会让对外的「门禁组数」从 12 变 13，成本大于收益（约束 25）。

---

## B. `eval_rule` 子进程分类

完整报告：`framework/docs/PROJECT-001O/02-subkill.md`

### B1 问题

001M 的失败条目 detail **为空**。空 detail 有两种成因：

| 成因 | `rc` | `out` |
|---|---|---|
| 规则判 FAIL 但没输出 | 正数 | 空 |
| **子进程被信号杀** | **负数** | 空 |

旧代码只看 `rc != 0`，两者混为一谈。
且 `timeout` 到点抛的 `TimeoutExpired` **完全不捕获**，会让整个矩阵中途死掉、结果全丢。

### B2 实现

新增 `SUBKILL`（`returncode < 0`）/ `TIMEOUT`（捕获 `TimeoutExpired`），
detail **显式带信号名与输出长度**。保留全部既有分类语义。

**一处必须改的判定**：变异后 `rc != 0` 旧代码**一律记 `CAUGHT`**。
子进程被杀**不是**「规则抓到了变异」的证据 ——
那种情况现在算**未通过**，否则基础设施抖动会虚高门禁通过率。

新增 `--reproduce N`：打印 `状态分布` 直方图 + `跨轮一致性` 段
（**哪几条规则不一致、逐轮列出、完整 600 字符 detail**）——
001M 当时只有「总数 288」一个数字，没人知道是哪三条。

### B3 负向用例

**不 monkeypatch `subprocess.run`**（那样测的是 mock 不是代码）：
把 `ROOT` 指向沙箱，沙箱里放**真的** `runner.py` 桩。

| 用例 | 期望 | 结果 |
|---|---|---|
| U1 自杀 SIGKILL（rc=-9） | SUBKILL | ✅ |
| U2 正常非零退出（rc=1） | NONZERO | ✅ |
| U3 挂死 | TIMEOUT | ✅ |
| U4 正常退出（rc=0） | OK | ✅ |
| U5 自杀 SIGTERM（rc=-15） | SUBKILL | ✅ |

变异 2 个：`if r.returncode < 0:` → `if False:`（U1/U5 失败）；
`except TimeoutExpired` → `except ValueError`（异常冲出）。全抓到。

为此把 `timeout` 抽成 `EVAL_TIMEOUT`（`DSF_EVAL_TIMEOUT` 可覆盖）——
否则「超时 → TIMEOUT」那条用例要真等 10 分钟，
写一条永远不会跑的用例比不写更糟（它给人「已覆盖」的错觉）。

---

## C. 间歇性 288/291 —— **未复现、未定位**

完整报告：`framework/docs/PROJECT-001O/03-intermittent.md`

```
5 轮 × 296 条 = 1480 次求值
  状态分布  CAUGHT=1480
  SUBKILL=0   TIMEOUT=0
  跨轮不一致：0 条
```

001M 失败的三条（`G04-001/002/009`）本次 **5/5 全部 CAUGHT**。

**❗ 我的复现设计有缺陷**：001M 的观测**都在容器**（8 GB 限额），
本次在**宿主**跑（无内存压力）。所以本次**不能**证明容器侧的间歇性消失了。
容器内 5 轮约 3.5 小时，超出预算。

**但有一件事已经解决了**：下次真发生时能不能第一眼定性。
`SUBKILL` 分类 + `DIVERGE` 段 + 完整 detail 会直接给出
**哪几条、第几轮、什么信号、输出多长** —— 不必再靠「detail 为空」去猜。

---

## D. 文档同步

完整报告：`framework/docs/PROJECT-001O/04-doc-sync.md`

| 文件 | 变更 |
|---|---|
| `reports/INDEX.md` | 关键数字 → 296 规则 / 21 commits / 7 模块 / CR-001..015 / R-21 12 类；R-36/R-38/R-30/R-39 行更新；**新增** R-21 第 12 类行 |
| `tools/ci/README.md` | **新增 §2.1 R-30 复核**；**§7 已知边界 +第5条「改了冻结文件必须重建镜像」**；**新增 §7.5 提交守卫**、**§7.6 `--reproduce`** |
| `reports/LEGAL-R07.md` | **新增复核记录表**（2026-10-09 / 2026-10-10） |

**R-30 复核结论**：**已实测满足**（容器 EXIT=0，阶段 4 全跑完）。
但 **「能否删 `openjdk-17`」仍 OPEN** —— 判定它要改镜像构建参数并完整复跑，
不在授权内。我**没有**回答这个问题，也没有假装回答。

**LEGAL-R07 复核**：L-01..L-12 **全部在位**（12 条，编号 1..12 连续、无缺号无越界），
`已答复 0/12` 与 `R-07-STATUS.yaml` 的 `false` 一致，G11-102 守卫仍在位。
这是**清单**复核，不是**内容**复核（各条表述未逐条重读）。

---

## E. 门禁扩展

完整报告：`framework/docs/PROJECT-001O/05-gate-delta.md`

**只 CR-015 一条**，新增 5 条规则：`G12-050/051/052/053` + `G11-160`。

| 指标 | 001N | **001O** |
|---|---|---|
| 门禁组数 | 12 | **12**（未新建 GATE-13） |
| **规则数** | 291 | **296** |
| 新增检查点 | 1 | **9** |
| 逐规则注入矩阵 | 291/291 | **296/296** |
| 策略级注入 / 自检 | 53 / 54 | **53 / 54** |
| Kotlin 测试 | 251 | **251** |
| `freeze.lock` | 57 | **57**（哈希刷新） |
| FROZEN-CHANGE | CR-014 | **CR-015** |

**口径变更**：「断言数」→「规则数」——
`G12-050` 一条规则带 8 个断言，两者自此不再相等。

**宿主**：`ci-entry.sh --with-self` **EXIT=0 / 10m48s**，
296/296、54/0、251 测试、`Build successful`。
**容器**：⏳ 未复跑（CR-015 改了规则文件，镜像里是旧副本）——
按 README §7.5 必须**先重建镜像**。

---

## F. 治理项

| 项 | 结论 |
|---|---|
| **F1 R-21** | 12 类，**第 12 类已加守卫**（`commit-safety.sh` + hook + G12-050~053） |
| **F2 R-29** | 未擅自实现 BN256 Shamir，保持 OPEN |
| **F3 R-31** | 已闭环，不重开（宿主与容器均 Build successful） |
| **F4 R-33** | 厂商迁移残余面**重申**：三通道全排除 + 双保险，`G05-060` 机械化，未改动 |
| **F5 R-36 / R-38** | **状态不变，仍 OPEN**（阻塞 ①④）；本阶段未触碰任何会话状态 |
| **F6 R-37** | 已闭环，不重开 |
| **F7 R-39** | **AH 覆盖保持 4/4**；家族又抓 3 次（W8×3 / W6 / G12-052 转义） |
| **F8 SEC 计数器签名** | 路径确认（CR-015 计数器栏），**不伪造**，PENDING |
| **F9 法务 L-01..L-12** | **SUBMITTED 0/12**，距提交 2 天；本阶段只做清单复核 |

---

## G. 报告文件清单

```
reports/PROJECT-001O.md                              ★ 本文件
reports/INDEX.md                                      已更新
reports/LEGAL-R07.md                                  新增复核记录

framework/docs/PROJECT-001O/01-commit-safety.md       A  提交守卫 + 端到端复刻
framework/docs/PROJECT-001O/02-subkill.md             B  子进程分类
framework/docs/PROJECT-001O/03-intermittent.md         C  --reproduce 5 结果
framework/docs/PROJECT-001O/04-doc-sync.md            D  三处文档同步
framework/docs/PROJECT-001O/05-gate-delta.md          E  CR-015 / 规则 291->296
framework/docs/PROJECT-001O/06-risk-and-gates.md       F/G 风险与治理

tools/gate/checks/commit-safety.sh                    新增：提交守卫
tools/gate/checks/commit-safety-selftest.sh           新增：8 个行为场景
tools/gate/checks/subkill-classification-test.py      新增：子进程分类用例
tools/gate/checks/subkill-classification-test.sh      新增：run_script 封装
tools/ci/git-hooks/pre-commit                        新增：hook 源
tools/gate/injection-matrix.py                        SUBKILL/TIMEOUT/--reproduce
tools/gate/rules/GATE-11.yaml                         +G11-160
tools/gate/rules/GATE-12.yaml                         +G12-050..053
framework/freeze/CHANGELOG-frozen.md                 +CR-015
framework/freeze/freeze.lock                          CR-015 哈希刷新
tools/ci/README.md                                    §2.1 / §7.5 / §7.6 / §7-5
```

---

## 下一步建议（按性价比）

| # | 事项 | 理由 |
|---|---|---|
| 1 | **重建镜像 + 容器 `ci-entry.sh --with-self`** | CR-015 改了规则文件，容器结论已过期；这是唯一能把「宿主与容器一致」重新坐实的动作 |
| 2 | **容器内 `--reproduce 3`**（约 2 h） | 间歇性只在容器观测过；`--reproduce` 已把成本从「做不到」降到「可排期」 |
| 3 | **PROJECT-003：Android mTLS + `node_id` 派生** | R-36/R-38 的唯一剩余工程阻塞（④） |
| 4 | **采购 API ≥34 + StrongBox** | 阻塞 ①；周期最长，与 ③ 并行 |
| 5 | `ci-entry.sh` 摘要首行显示 `SUBKILL` 计数 | 真发生时 CI 日志一眼可见 |
| 6 | 法务催办 L-01..L-12 | 仍 0/12，阻塞 8b 与 ADR-014 |

---

## 未做的事（明确声明）

1. **间歇性 288/291 未复现、未定位** —— 未复现 ≠ 已修复
2. **容器未复跑**（需先重建镜像）
3. **未在容器里跑 `--reproduce`**（3.5 h 超预算）
4. **未回答「能否删 `openjdk-17`」**（R-30 子问题仍 OPEN）
5. **未逐条重读 LEGAL-R07 的问题内容**（只做清单完整性复核）
6. **未把 `tools/gate/checks/` 纳入冻结区**（架构决策，超范围）
7. **未正式登记 R-21 第 13 类候选**（薄封装盖掉断言集）
8. **未实现 PROJECT-003**；**未采购设备** ⇒ R-36/R-38 **仍 OPEN**（约束 19）
9. **未推远端 / 未注册 runner**（`github.com` 不可达）
10. **未伪造 SEC 人类计数器签名**（PENDING）
11. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29）
    ｜**未持有 `K_framework` 生产值**｜**未配置默认 network-secret**
12. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
13. **未在注释出现 denylist 字面量**（R-32，已过 296 条断言）
14. **未用过宽 `.gitignore` 通配**（R-34，本阶段未改 `.gitignore`）
15. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（约束 25：
    归属 GATE-12 而非新建 GATE-13，并列出 4 处**明确不加**）
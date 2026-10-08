# PROJECT-001 — PROTO 冻结（契约定版 / 工具链 / 门禁骨架）

| 项 | 值 |
|---|---|
| 项目 | PROJECT-001 |
| 角色 | PROTO（协议契约 Agent） |
| 状态 | 已闭环 |
| 交付 | 12 契约冻结 + 工具链冻结 + freeze.lock(51) + 12 组门禁 + R-10 fixture + 4 ADR 草案 |
| 门禁实测 | **12/12 PASS，251 条断言**；自检 13/13 注入全部被捕获 |
| 契约编译 | `protoc --fatal_warnings` **EXIT=0**；`buf lint` / `buf build` **EXIT=0** |
| 未改动 | 任何 `.kt` 文件、`project.yaml` |

> **归档说明**：本报告是 PROJECT-001 当时的快照（251 断言 / 51 条目 / 24 条 fixture 断言）。
> PROJECT-001B 已将其实测值推进到 **255 断言 / 52 条目 / 35 条 fixture 断言**，
> 并封闭了 R-10 的 6 个新缺口（FIX-002）。当前状态见 `reports/PROJECT-001B.md`。

---

## 1. 执行摘要

本阶段把 PROJECT-000 的框架边界落成**可执行、可冻结、可回归**的契约基线。

### 五条结论

1. **契约不只是文档，是门禁的对象。** 12 个 proto 编译通过只是起点；真正的交付是 **251 条门禁断言 + 13 项注入式自检**，它们让"薄前端""不可删除""非模态"这些原本只是散文的原则变成会 fail 的检查。

2. **fixture 专项抓到了一个会造成永久数据损坏的规格缺陷（FIX-001）。** 初稿把 `record_version` 编进了身份派生输入，而 `AugmentAccount` 每次成功都会递增它 —— 这意味着**每次账户增强都会 fork 出新的 `account_id`**，而系统没有"合并两个账户"的操作。这是 R-10 最隐蔽的一种形态，且只靠代码审查发现不了。

3. **自检暴露了门禁自身的两种假阳性来源**，两者都已修掉：
   - YAML 行尾注释让 104 项"缺席即契约"检查静默失效（每项实际都没执行）；
   - 自检的变异锚点漂移会让注入项"从未真正注入"，却报告为"未被捕获"。现在变异未生效会**直接判失败**（fail-closed）。

4. **工具链版本必须被门禁校验，不能只是文档。** `GATE-11` 断言实际 `protoc` 是 36.2、`buf` 是 1.73.0。文档写"用 36.2"和门禁检查"你用的确实是 36.2"是两件不同的事，后者才防得住"本地旧版、CI 新版"。

5. **契约演进路径被实测验证过，不是声称的。** 用真实 `buf breaking --against` 验证了三种变更：字段重编号 → exit 100；删除 RPC（破坏缺席即契约）→ exit 100；纯加性变更 → exit 0。

### 一处需要 ARCH 裁决的偏差

指令要求"proto 契约写入 `tools/contract/`"。本次**未迁移**，契约仍在 `proto/**`，原因见 §9 DECISION-001：契约源位置已是冻结面（14 条哈希 + 20+ 文档引用），在本阶段移动它等于用工具链交付顺带改动冻结面。

> 该项已于 PROJECT-001B 由 ARCH 正式裁决并冻结为 **F-21**（ADR-018），见 `reports/PROJECT-001B.md`。

---

## 2. proto 契约清单与关键消息定义

```
proto/framework/v1/framework.proto            A1  前后端接口 / 会话 / 错误码
proto/onboarding/v1/onboarding.proto          A2  首次告知 / 权限 / 同意记录
proto/capture/v1/capture.proto                A3  渐进式采集 / 质量判断 / 状态机
proto/auto_register/v1/auto_register.proto    A4  自动注册 / 分片提交 / 唯一性检查
proto/account/v1/account.proto                A5  账户 / 承诺 / 辅助数据 / 永久性
proto/account_state/v1/account_state.proto    A6  账户状态机 / 状态推送
proto/identification/v1/identification.proto  A7  识别 / 候选集 / 对话触发
proto/dialog/v1/dialog.proto                  A8  对话挑战 / 知识因子 / 消歧
proto/module/v1/module.proto                  A9  模块注册 / 发现 / 可用性检查
proto/node_capability/v1/node_capability.proto A10 节点能力 / 角色 / gossip
proto/storage/v1/storage.proto                A11 Shamir 分片 / 读写 / 定位 / 反熵
proto/passive/v1/passive.proto                A12 无感触发 / 后台识别
```

### 规模

| 指标 | 值 |
|---|---|
| 契约文件 | 12 |
| message 总数 | 234（`check-reserved.sh` 实测） |
| service 数 | 12（每文件 1 个） |
| rpc 总数 | 81 |
| 缺席即契约条目 | **104 项 / 11 个 service** |
| 每个 message 的 reserved 尾段 | 234/234 |

### 各契约新增的关键 message

| 契约 | 关键 message | 解决的问题 |
|---|---|---|
| framework | `ErrorCode`（冻结枚举目录） | 字符串错误码无法被门禁校验、易被字符串比较当控制流 |
| framework | `FrontendCapabilityKind` / `FrontendSurfaceDeclaration` | 把 ADR-001 五类能力写进契约，使薄前端边界可机械校验 |
| framework | `SessionDescriptor` + `WatchSessions` | 约束 3 的通道/会话语义 |
| framework | `AccountReq`（**由 module.proto 上移**） | CR-002：打破导入环 + 分级刻度属框架级 |
| onboarding | `ConsentRecord` | "用户看到了什么"的唯一权威；不可编辑、不可撤销 |
| capture | `CaptureState`（9 态）+ `RampPlan` + `QualityVerdict` | 渐进式采集；质量预筛**不得**挑最佳帧 |
| auto_register | `TemplateShard` / `UniquenessCheck` | 分片提交；只读唯一性检查（强制 `pipeline_proof` 防探测） |
| account | `TemplateCommitment` / `AuxiliaryData` / `PermanenceAttestation` | 承诺、辅助数据、永久性机器可验证 |
| account_state | `ACCOUNT_DEIDENTIFIED` + 冻结相变表 | ADR-014 去标识化终态；**非** DELETED |
| identification | `CandidateSet`（k-匿名下限）+ `DialogTrigger` | 无枚举侧信道；对话触发服务端自动产生 |
| dialog | `KnowledgeFactor` + `DisambiguationState` | 知识因子熵下限与旁听风险；多轮消歧状态 |
| module | `ModuleAvailability` + `DiscoverModules` | 可用性由 host 判定（M7） |
| node_capability | `NodeRole`（零权限）+ `DigestVector` | 角色描述性不授权；反熵不覆盖 |
| storage | `ShardSet` / `ShardLocator` / `AntiEntropy` | Shamir 分片族（顺序见 T6）；定位；反熵 |
| passive | `PassiveTrigger` / `BackgroundIdentification` | 无感触发（服务端 arm）；后台识别预算 |

### 两处关键设计决策

**T6 Shamir 顺序（明文 → 分片 → 每片密封 → 分发）**
反向顺序（先密封后分片）被拒绝：那只把同一密块拆开，不提供"单节点不可解"的增益，
却扩大了明文接触面。约束：单片永不可解；分片明文永不过网；组装只在单节点 TEE 内进行。

**I4 k-匿名下限**
候选数低于 `k_anonymity_floor` 时抑制 top1/top2 差分。否则"有没有第二候选"
就成为账户存在性 oracle。

---

## 3. 工具链冻结清单与 freeze.lock 内容

### B1/B2 版本与校验

| 工具 | 冻结版本 | 门禁 |
|---|---|---|
| protoc | `libprotoc 36.2` | GATE-11 G11-001（**实测比对实际二进制版本**） |
| buf | `1.73.0` | GATE-11 G11-002 |

### B3 生成目标语言与路径（配置冻结，本阶段不执行）

```
tools/contract/buf.gen.yaml
  Kotlin (JVM/Android)  -> protoc-gen-kotlin + protoc-gen-grpc-kotlin
  out: gen/kotlin        （实际写入需显式 --out，默认 .build/，禁止提交）
  managed: java_package_prefix = com.example.dissleepycat.proto
           go_package_prefix   = github.com/dissleepycat/dsf/gen
```

`generate.sh` 双闸门：`DSF_ALLOW_CODEGEN=1` **且** 显式 `--out`；
拒绝写入冻结区（`proto/`、`framework/freeze/`）。默认 dry-run。

### freeze.lock 内容

```
framework/freeze/freeze.lock        51 条目，覆盖 6 类
framework/freeze/CHANGELOG-frozen.md CR-001 / CR-002 / CR-003 / FIX-001 / 待签署 7 项
framework/freeze/rules.yaml         冻结校验规则（C2）
```

51 条目 = 12 契约 + 13 ADR + 12 门禁规则 + 3 契约规则 + 4 fixture JSON
+ 3 单文件（`FROZEN-FRAMEWORK.yaml` / `CHANGELOG-frozen.md` /
`easytier.frozen.params.yaml` / `derivation-spec.md` / `buf.gen.yaml` / `buf.yaml`）。

> **规则本身进冻结区**是关键设计：否则规则可被静默改写，门禁就形同虚设。

实测：`verify-freeze.sh` → 51/51 一致，PASS。

---

## 4. 门禁骨架与规则映射

### 设计原则：脚本里没有规则

```
tools/gate/rules/GATE-NN.yaml   规则（唯一权威源，进 freeze.lock）
tools/gate/runner.py            规则执行引擎（16 种检查类型）
tools/gate/gate-NN-*.sh         包装器（只调执行器，不含任何规则条目）
tools/gate/gate.sh              聚合入口（不接受 --skip/--allow/--force）
tools/gate/self-test.sh         注入式自检（fail-closed）
```

满足指令"规则未实现前不建脚本"：24 个门禁包装器全部对应已实现的规则；
`self-test.sh` 断言它们**真的会 fail**。

### 规则 ↔ 门禁映射

| 门禁 | 断言数 | 覆盖 |
|---|---|---|
| GATE-01 信任链 | 13 | 算法集合、防重放（±60s/nonce/counter）、两级信封、Unseal 恒 false |
| GATE-02 账户 | 34 | 派生公式、104 项缺席契约、无硬件字段、见证 ≥2、**R-10 fixture** |
| GATE-03 网络 | 16 | 15 个冻结参数逐键比对 + 禁第二网络底座 |
| GATE-04 密钥 | 10 | 禁默认 network-secret、禁仓库内生产密钥、拓扑静态校验 |
| GATE-05 前端 | 19 | 无端侧推理/帧落盘/模态/账户写/账户判定/密钥 |
| GATE-06 管道 | 27 | 五级不可跳级、帧 AAD 五要素、禁 top-1 回退、trace 贯通 |
| GATE-07 非模态 | 39 | 无 ShowDialog 类 RPC、无 OUTCOME_BLOCKED、无枚举侧信道、首启一次 |
| GATE-08 节点 | 22 | 唯一所有权仲裁、禁角色偏置、禁身份特判、租约 |
| GATE-09 模块 | 26 | 双验签、API 窗口拒绝而非兼容化、manifest-only |
| GATE-10 分级 | 20 | 四值刻度、声明式不可运行时改写、可用性由 host 判定 |
| GATE-11 契约 | 14 | 工具链版本、protoc 编译、buf lint、R1/R7/R8、缺席契约 104 项 |
| GATE-12 冻结 | 11 | freeze.lock 条目、规则与 fixture 全覆盖 |

### 支持脚本（C 项）

```
tools/contract/compile.sh                 契约编译 + 版本校验
tools/contract/generate.sh                代码生成（双闸门，默认 dry-run）
tools/contract/check-reserved.sh          R1/R8 + 字段号唯一性（234 message）
tools/contract/check-negative-contract.sh 104 项缺席契约 + fail-closed 守卫
tools/contract/fixtures/run-fixtures.sh   R-10 fixture 入口
tools/freeze/verify-freeze.sh             GATE-12 执行器
tools/freeze/refresh-lock.sh              唯一允许重写 freeze.lock 的脚本
tools/e2e/dryrun.sh                       端到端干跑（缺实现报 SKIPPED，不报 PASS）
network/easytier/verify-topology.sh       T1/T2/T3（static + live）
```

### 实测结果

```
$ tools/gate/gate.sh
GATE-01 rc=0 ... GATE-12 rc=0
失败门禁数: 0
ALL GATES PASS          (251 断言)

$ tools/gate/self-test.sh
[ok  ] 注入 DeleteAccount RPC (缺席即契约)          -> 被捕获
[ok  ] 注入 OUTCOME_BLOCKED (账户成为门槛)          -> 被捕获
[ok  ] 注入 ShowDialog RPC (模态打断)               -> 被捕获
[ok  ] 注入 storage.Update RPC (破坏 append-only)   -> 被捕获
[ok  ] 注入 Top1Fallback RPC (不确定取 top-1)       -> 被捕获
[ok  ] 注入 ROLE_MASTER (破坏节点对等)               -> 被捕获
[ok  ] 注入 Account.node_id (硬件绑定账户)           -> 被捕获
[ok  ] 注入 passive.Notify RPC (打扰用户)           -> 被捕获
[ok  ] 注入 HINT_SURFACE_DIALOG (模态提示)          -> 被捕获
[ok  ] 破坏 reserved 尾段 (R1/R8)                   -> 被捕获
[ok  ] 启用 exit_node (破坏网络底座)                -> 被捕获
[ok  ] 允许默认 network-secret                      -> 被捕获
[ok  ] 篡改 R-10 向量期望值                          -> 被捕获
自检结果: pass=13 fail=0
```

---

## 5. 一致性 fixture 与 R-10 验证结果

### 派生函数冻结规范

```
tools/contract/fixtures/derivation-spec.md
  deterministic-v1 = 长度前缀 TLV（不使用 protobuf wire format 作为输入）
    理由: protobuf 的默认值省略 / map 顺序 / 字段声明顺序都引入实现差异风险
  canonical_template_digest = SHA-256(canonical_template_bundle)      # 32B
  account_id = base64url(HMAC-SHA256(K_framework, digest))[0:16]      # 128 bit
```

**关键设计：模态与算法编码枚举"名称"而非"数字"。**
若编码数字，一次"为了可读性重排枚举"就会改变所有人的 `account_id`——
而账户不可撤销、不可重注册，这类改动无法回滚。

### fixture 内容（D1–D4）

| 文件 | 内容 | 断言 |
|---|---|---|
| `account-id-vectors.json` | D1 基础向量 + 5 个负例 | 5 |
| `same-person.json` | D2 同人 3 节点 / 3 时间 / 3 顺序 | 3 |
| `different-person.json` | D3 三人两两不同 | 4 |
| `collision-boundary.json` | D4 截断与边界 | 4 |

**实测：24 条断言全部通过**（后续由 PROJECT-001B 推进至 35 条）。

D4 不做真实 SHA-256 碰撞（不可行），做的是**可执行的边界证明**：
截断恰为 16 字节（≠ 全长、≠15 字节）、digest 差末字节 → 必须不同、
换 salt → 必须变化、digest 前 16 字节相同后 16 不同 → 必须不同
（证明未在 digest 侧提前截断）。

### FIX-001：fixture 抓到的永久损坏缺陷

初稿 §1.2 把 `record_version` 编入 record（tag `0x15`），而 D1-005 的意图是
"版本不参与身份"。fixture 校验器首轮运行即报出该自相矛盾。裁决：

> `record_version` 列入 `EXCLUDED_FROM_DERIVATION`，tag `0x15` 移除。

理由链：`AugmentAccount` 递增 version → 若参与派生，**每次增强都 fork 身份** →
账户不可撤销、不可重注册且无合并操作 → 永久不可修复。

**推广规则**：任何会随时间单调递增的字段都不得参与身份派生。

### 诚实的验证边界

`verify-vectors.py` 的 `--emit` 与 `--check` 共享同一份编码实现，因此 `--check`
能捕获"向量被误改 / 编码被无意改动"，**不能**替代跨语言验证。

**独立验证 = PROJECT-012**（Kotlin 实现对本目录向量做一致性测试）。
在此之前 R-10 状态**不得**从 OPEN 改为 MITIGATED。
（`tools/contract/rules/fixture-rules.yaml` 已把这条写成机器可读的断言。）

---

## 6. ADR-014/015/016/017 草案

| ADR | 主题 | 状态 | 阻塞 |
|---|---|---|---|
| ADR-014 | 去标识化 + 密钥销毁出口（不删账本） | DRAFT | **需法务**（L-01..L-12） |
| ADR-015 | 断网时 L0 本地降级白名单边界 | DRAFT | 可进 ARCH 决策 |
| ADR-016 | append-only 账本 checkpoint 折叠 | DRAFT | 可进 ARCH 决策 |
| ADR-017 | 知识因子冻结文案库与本地化范围 | DRAFT | 可进 ARCH 决策 |

### ADR-014 核心：不可撤销 vs 删除权的技术边界

```
冲突本质不是"要不要删除"，而是"删除什么"。

L1 数据主（模板 DEK、辅助数据密钥）  ->  销毁（不可恢复）
L2 账本条目（LedgerEntry）            ->  保留（append-only）
L3 身份索引（account_id / digest）   ->  保留（不可重分配）

销毁 L1 后：唯一性成立、不可重分配成立，而内容永久不可解密。
```

关键论证：**唯一性靠身份索引保证，不靠内容。** 因此"不可访问"足以满足删除权，
且不需要破坏 append-only。

`ACCOUNT_DEIDENTIFIED` 是**新增终态**，不是 `DELETED`——枚举中仍无
`REVOKED`/`DELETED`（GATE-02 持续断言）。用户看到的是"数据已不可访问"，
而不是一个不存在的承诺。

**风险**：若法务（L-04）答复要求销毁 digest，则与约束 7 正面冲突
（digest 销毁 ⇒ 身份可被重新注册 ⇒ 违反不可重注册）。必须升级到 ARCH + 产品决策，
**不得由工程单方妥协**。

---

## 7. 任务卡刷新与依赖图

> 完整任务卡见 `framework/docs/PROJECT-001/03-task-cards.md`（PROJECT-002..016，
> 含背景/目标/接口/安全要求/验收/测试命令/禁止事项）。

### PROJECT-001 是其余全部卡的前置

```
              ┌──────────── PROJECT-001 (完成) ────────────┐
              │  契约冻结 / 工具链 / freeze.lock / 12 组门禁   │
              └───────────────────┬────────────────────────┘
                                  │
    ┌──────────────┬──────────────┼──────────────┬──────────────┐
    ▼              ▼              ▼              ▼              ▼
PROJECT-005   PROJECT-003    PROJECT-006    PROJECT-010    PROJECT-011
  QA 门禁      SEC+NET        FE 采集        MOD 加载      FE+MOD 分级
    │              │              │              │              │
    │              ▼              │              │              │
    │        PROJECT-004         │              │              │
    │         NET 拓扑            │              │              │
    │              │              │              │              │
    └──────────────┼──────────────┴──────┬───────┴──────────────┘
                   ▼                     ▼
              PROJECT-002          PROJECT-013
              SERVER 框架         FE+SERVER 被动 L0
                   │
     ┌────────┬────┴────┬──────────┬──────────┐
     ▼        ▼         ▼          ▼          ▼
PROJECT-007 PROJECT-008 PROJECT-009 PROJECT-012 PROJECT-014
 注册状态机  账户唯一性  对话消歧   分布式存储   节点能力
                ▲         (R-10 验收)
     ┌──────────┴────────────────────────┐
     ▼                                   ▼
PROJECT-015 (QA e2e 干跑)          PROJECT-016 (门禁流水线 + 签署)
```

### 并行可行性

| 波次 | 可并行启动 | 卡 |
|---|---|---|
| W1（PROJECT-001 完成后立即） | 5 张完全独立 | 003, 005, 006, 010, 011 |
| W2（W1 产出后） | 3 张 | 004, 007, 009 |
| W3（依赖 W1/W2） | 3 张 | 008, 012, 014 |
| W4（收尾） | 2 张串行 | 015, 016 |

**关键路径**：`001 → 003 → 008/012 → 016`。
R-10（PROJECT-012 的跨节点一致性验收）在关键路径上，**建议优先投入**。

---

## 8. 风险与门禁刷新

### R-10 置顶

| 项 | 值 |
|---|---|
| 风险 | 跨节点模板派生不一致 → 同一人产生两个 `account_id` |
| 概率 | 中 |
| 影响 | **严重**（唯一会造成永久不可修复数据损坏的缺陷） |
| 机理 | 账户不可撤销、不可重注册，系统**不存在**"合并两个账户"的操作（合并即删除其一） |

### R-07 标注需法务

状态 `OPEN / BLOCKED-LEGAL`，指向 `framework/docs/legal/R-07-legal-review-checklist.md`（12 项）。

### 新增/升级风险

| ID | 风险 | 变化 |
|---|---|---|
| R-10 | 跨节点派生不一致 | **置顶**；本阶段完成规范+向量，独立验证待 PROJECT-012 |
| R-07 | 不可撤销 vs 删除权 | 标 `BLOCKED-LEGAL`；ADR-014 + 12 项清单已就绪 |
| R-20 | 门禁规则被静默改写 | **缓解**：规则进 freeze.lock（GATE-12 G12-010/011） |
| R-21 | 门禁自身失效（假阳性） | **缓解**：`self-test.sh` 13 项注入 + fail-closed 守卫 |
| R-22 | 工具链版本漂移（本地旧版/CI 新版） | **缓解**：GATE-11 实测二进制版本 |
| R-23 | 单调递增字段参与身份派生 | **新增**（FIX-001 的推广）；已确立规则 + 排除清单 29 项 |
| R-24 | buf 风格豁免被当作技术债累积 | **新增**：豁免清单在 `buf.yaml` 内逐条注明理由，共 6 条 |

### GATE-12 作为所有后续 PR 的自动裁判

```
任何冻结文件被改动
   → freeze.lock 摘要不符
   → GATE-12 fail
   → 阻断合入

合法路径（唯一）:
   1. CHANGELOG-frozen.md 追加 FROZEN-CHANGE 记录
   2. ARCH + SEC 双签（涉 F-01..F-19）
   3. tools/freeze/refresh-lock.sh
   4. tools/gate/gate.sh 全通过
```

---

## 9. 本阶段未做的事（明确声明）

**未生成 proto 代码**：`buf.gen.yaml` 配置已冻结但未执行；`generate.sh` 默认 dry-run，
需 `DSF_ALLOW_CODEGEN=1` + 显式 `--out` 双闸门。

**未写任何业务实现代码**：`modules/registry/` 只有规则文件，运行时由 PROJECT-010 落地；
`tools/e2e/dryrun.sh` 缺实现时报 SKIPPED 而非 PASS。

**未修改任何 `.kt` 文件**（0 个），**未改 `project.yaml`**。

**未提供调试后门**：`--skip`/`--allow`/`--force` 一律不接受；
GATE-09 断言 `skip-signature`/`insecure-module`/`bypass-check` 等形态不存在。

**未配置默认 network-secret**：`security.secret.default_allowed = false`，
CI 无 secret 时该网络测试 skip 并标注，**不得用默认值跑通**。

**未设计模态弹窗路径**：`negative-contract.yaml` 中 `ShowDialog`/`PromptUser`/
`RequireModal`/`Notify`/`Interrupt`/`Lock`/`HINT_SURFACE_DIALOG`/`OUTCOME_BLOCKED`
等全部标记为必须永远不存在。

**未设计绕过信任链方案**：客户端上报一律 `Report*`/`Submit*`，
断言类 RPC（`AssertPhase`/`ClaimIdentity`/`ForceLink`）在 `negative-contract.yaml` 中禁止。

**未设计静默写账户路径**：所有账本写入必须带 `WriteAuthorization`；
`SilentLink` 在缺席契约清单中。

**未建空目录假装有门禁**：`tools/e2e/`、`modules/registry/` 都有实际可运行脚本或
规则文件 + 明确说明"运行时属后续卡"。

**未把 R-10 标为已缓解**：跨语言独立验证未做。

**未迁移契约到 `tools/contract/`**：见 DECISION-001（后由 PROJECT-001B 裁决为保持 `proto/**`，F-21）。

---

## 10. 待 ARCH 签署（7 项）

1. CR-001 契约首次冻结
2. CR-002 `AccountReq` 上移至 framework（打破导入环）
3. CR-003 buf lint 风格豁免（6 条，附理由）
4. FIX-001 `record_version` 排除出身份派生
5. DECISION-001 契约源位置保持 `proto/**`
6. DECISION-002 `buf.yaml` 位于仓库根（buf v2 限制）
7. DECISION-003 lint 豁免策略

另需法务对 ADR-014 给出 L-01..L-12 书面答复。

> 以上 7 项已由 PROJECT-001B 处理：1–7 均已裁定（详见 `reports/PROJECT-001B.md`）。
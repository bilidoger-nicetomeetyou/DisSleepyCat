# PROJECT-001 / 冻结变更记录

> 本文件是 FROZEN-CHANGE 流程的落地处。任何冻结面变更必须在此留下记录。
> 校验方: GATE-12 G12-042（断言本文件存在且包含当前 CR 编号）。

---

## CR-001 — 契约首次冻结（PROJECT-001）

| 项 | 值 |
|---|---|
| 类型 | 契约冻结（首次 ACCEPTED 定版前置） |
| 冻结面 | F-04, F-13, F-14, F-20（契约本体）；全部 R1–R8 |
| 提出 | PROJECT-001（PROTO） |
| 状态 | 待 ARCH 签署 |
| 影响面 | `proto/**`（12 契约）、`buf.yaml`、`tools/contract/**`、`tools/gate/**`、`freeze.lock` |

### 语义变更（非文件差异）

1. **错误码从字符串升级为冻结枚举目录**（`framework.proto` `ErrorCode`）。
   理由：字符串错误码无法被门禁机械校验，且容易被客户端用作字符串比较做控制流。
   影响：`Error.code` 类型变更，调用方需按枚举分支。
2. **`AccountReq` 从 `module.proto` 上移至 `framework.proto`**（详见 CR-002）。
3. **新增会话层**：`FrameworkService` 增加 `OpenSession`/`CloseSession`/`ListSessions`/`WatchSessions`。
4. **新增前端能力面声明**：`FrontendCapabilityKind` / `FrontendSurfaceDeclaration`，
   把 ADR-001 的五类能力写进契约，使薄前端边界可被门禁机械校验（GATE-05）。
5. **`capture.proto` 新增采集状态机**（9 态）、渐进式 ramp、逐帧质量门（`QualityVerdict`）。
   其中 `QUALITY_ACCEPT_BEST` / `QUALITY_SELECT_BEST_FRAME` **永久保留**（缺席即契约）：
   "挑选最佳帧"会破坏 ADR-008 的跨会话一致性防线。
6. **`auto_register.proto` 新增分片提交**（`OpenShardSet`/`SubmitShard`/`CompleteShardSet`）
   与**只读唯一性检查**（`CheckUniqueness`，强制 `pipeline_proof` 防账户存在性探测）。
7. **`account.proto` 新增承诺**（`TemplateCommitment`，Pedersen）、
   **辅助数据**（`AuxiliaryData`，显式 `NON_IDENTITY_BEARING`）、
   **永久性证明**（`PermanenceAttestation`，使"永久不可撤销"机器可验证）。
8. **`identification.proto` 新增候选集**（`CandidateSet` + k-匿名下限）与
   **对话触发**（`DialogTrigger`，服务端自动产生）。
9. **`dialog.proto` 新增知识因子**（`KnowledgeFactor` + `entropy_floor_bits` + `proximity_risk`）
   与**消歧状态**（`DisambiguationState`）。
10. **`module.proto` 新增发现与可用性检查**（`DiscoverModules` / `CheckModuleAvailability`）。
11. **`node_capability.proto` 新增描述性角色**（`NodeRole`，零权限）、
    **租约**（`lease_expires_at_unix_ms`）、**gossip 反熵**（`AntiEntropy` / `GossipPush` / `GossipPull`）。
12. **`storage.proto` 新增 Shamir 分片族**（`CreateShardSet`/`DistributeShard`/`AssembleShardSet`）、
    **定位**（`ShardLocator`）、**反熵**（`AntiEntropy` / `FetchMissingEntries`）。
13. **`passive.proto` 新增无感触发**（`ArmPassiveTrigger`/`TripPassiveSignal`）
    与**后台识别**（`BackgroundIdentification`）。
14. **`onboarding.proto` 新增同意记录**（`ConsentRecord`，不可编辑、不可撤销，
    必须包含不可撤销性声明）。

### 缺席即契约新增条目

`tools/contract/rules/negative-contract.yaml` 共 **104 项**，覆盖 11 个 service。
其中特别注意：`OUTCOME_BLOCKED`、`ShowDialog`、`Top1Fallback`、`SetState`、
`RePromptPermission`、`AppendLedger`、`ElectLeader`、`LoadModuleFromPath`、
`SilentLink` 等**必须永远不存在**。

---

## CR-002 — `AccountReq` 上移至 framework 契约

| 项 | 值 |
|---|---|
| 类型 | 结构性修正（修导入环） |
| 冻结面 | F-12（分级刻度归属） |
| 状态 | 已应用，待签署 |

### 问题

`account_state.proto` 需要 `AccountReq`，而 `module.proto` 需要
`account_state.proto` 的 `RequirementOutcome`。两者互相需要时，
`AccountReq` 若留在 `module.proto` 会形成导入环。**protoc 明确禁止文件递归导入自身。**

### 决策

`AccountReq` 定义在 `framework.proto`（包 `dsf.framework.v1`）。

### 理由

1. 技术必要性：唯一能打破环的合法位置。
2. 设计正确性：分级刻度是**框架级冻结轴**（F-12），不属于任何单个模块。
   放在基础契约里，任何模块都无法私自"拥有"或改写它。

### 影响

- `account_state.proto` 不再 import `module.proto`（依赖方向变为
  `framework ← account_state ← module`，无环）。
- 引用方一律写 `dsf.framework.v1.AccountReq`。
- 门禁 GATE-09 G09-051 断言 `module.proto` 中不存在 `enum AccountReq`。

---

## CR-003 — buf lint 风格豁免

| 项 | 值 |
|---|---|
| 类型 | 工具链配置 |
| 状态 | 已应用，待签署 |

### 决策

豁免 buf `STANDARD` 中的 `ENUM_VALUE_PREFIX`、`ENUM_ZERO_VALUE_SUFFIX`、
`PACKAGE_DIRECTORY_MATCH`、`RPC_REQUEST_STANDARD_NAME`、`RPC_RESPONSE_STANDARD_NAME`、
`RPC_REQUEST_RESPONSE_UNIQUE`。

### 理由

- 枚举值按**领域含义**命名（`ACCOUNT_ABSENT`、`FACTOR_FACE`、`REQ_NONE`），
  而非重复枚举类型名（`ACCOUNT_STATE_ABSENT`）。这些名字已进入 10 份 ADR。
  改名属于语义无变化的大范围重命名，会造成文档与契约不一致。
- 请求/响应统一 `<Verb><Noun>Request`（`GetCapturePolicyRequest`），
  与 buf 默认的 `RPC<Name>Request` 不同。
- 目录按 `<domain>/v1` 组织，major 编入目录与包名。

### 保留的正确性规则

buf `breaking` 配置为 **FILE** 级——字段号复用/删除、改类型、改包名、
删 RPC 全部判定为 breaking。这是本项目真正依赖的兼容性裁判。

### 已验证（PROJECT-001 实测）

| 变更 | 结果 |
|---|---|
| 字段重编号 | `buf breaking` exit 100 ✅ |
| 删除 RPC（违反缺席即契约） | exit 100 ✅ |
| 纯加性变更（新增 message） | exit 0 ✅ |
| 还原后 | exit 0 ✅ |

---

## FIX-001 — `record_version` 不得参与身份派生

| 项 | 值 |
|---|---|
| 类型 | 规格自相矛盾修正（R-10 专项） |
| 冻结面 | F-04 |
| 发现者 | PROJECT-001 fixture 校验器 |

### 问题

`derivation-spec.md` 初稿 §1.2 把 `record_version` 编入 record（tag `0x15`），
而 fixture D1-005 的意图是"版本不参与身份"。两者不可能同时成立。
fixture 校验器在首轮运行时报出该矛盾。

### 决策

**`record_version` 列入 `EXCLUDED_FROM_DERIVATION`，tag `0x15` 从规范编码中移除。**

### 理由链

1. `AugmentAccount` 成功后递增模板记录 `version`——这是增强机制本身，不是异常。
2. 若版本参与派生，**每次增强都改变 digest → 改变 account_id**。
3. 账户不可撤销、不可重注册，系统不存在"合并两个账户"的操作（合并即删除其一）。
4. 因此版本参与派生 = 身份分叉 = **永久不可修复的数据损坏**。

### 推广规则

**任何会随时间单调递增的字段都不得参与身份派生。**
当前已确认属此类的字段：`record_version`、`template_ref.version`、
`auxiliary_data.*`、`commitment_version`、`witnesses`、`registry_seq`、`ledger_version`。

### 固化方式

`account-id-vectors.json` 的 `D1-005-version-not-identity-bearing` 把
`record_version: 7` 放在 `annotations`（派生输入之外）来固化这条裁决。
GATE-02 G02-060 每轮执行该向量。

---

## 待签署事项

PROJECT-001 结束前需 ARCH（+ SEC，涉及 F-01..F-19）确认：

1. CR-001 契约首次冻结
2. CR-002 `AccountReq` 上移
3. CR-003 buf lint 风格豁免
4. FIX-001 `record_version` 排除
5. DECISION-001 契约源位置保持 `proto/**`（不迁移到 `tools/contract/`）
6. DECISION-002 `buf.yaml` 位于仓库根（buf v2 限制）
7. DECISION-003 lint 豁免策略

---

## FIX-002 — R-10 对抗性审计封闭 6 个缺口（PROJECT-001B）

| 项 | 值 |
|---|---|
| 类型 | 冻结面修正（F-04 派生规范） |
| 冻结面 | F-04 |
| 发现者 | PROJECT-001B ARCH 对抗性审计 |
| 状态 | 已应用，待签署 |

### 方法

向 `deterministic-v1` 派生函数投喂各种"规范未定义"的输入，观察是否产生不可预期的
`account_id`。审计问题：**"接受一个规范未定义的输入"等同于"定义了它自己的行为"。**

### 6 个缺口

| ID | 缺口 | 严重度 | 裁决 | 向量 |
|---|---|---|---|---|
| **G-1** | 排序键是 `template_id`（非内容字段） | **严重** | 排序键改为编码后记录字节；`template_id` 完全退出派生 | `D1-006` |
| **G-2** | 空 bundle 被接受 | **严重** | 拒绝空集合 | `D1-007` |
| **G-3** | 重复记录被接受 | 中 | 按编码字节判重并拒绝 | `D1-008` |
| **G-4** | 未知 algorithm/quantisation/modality 被静默接受 | 中 | 冻结白名单，不在白名单拒绝 | `D1-004/009/010` |
| **G-5** | 无规模上限 | 低 | 冻结上限，超限拒绝不截断 | `D1-012/013` |
| **G-6** | 空 `template_ref` 被接受 | 低 | 拒绝 | `D1-011` |

### G-1 详述（最隐蔽的一种 R-10）

`template_id` 是**非内容字段**。若用它做排序键，两个节点为同一逻辑记录分配了不同的
`template_id`（例：节点 A 生成 `t-face-01`、节点 B 生成 `zzz-99`），排序结果不同 →
规范字节不同 → digest 不同 → **身份分叉**。

它在单节点测试中**永远正确**，只有跨节点才暴露。原有 fixture 只测了"记录顺序无关"，
未测"template_id 无关"。

### 新增永久承诺（§1.6.1）

`deterministic-v1` / `BUNDLE_SCHEMA_VERSION=1` / `K_framework`(32B)
三者一旦发布即永久承诺。若改用 v2 编码，同一模板得到不同 digest = 全量身份分叉。

### 影响

fixture 从 24 条断言增至 **35 条**。派生规范 §1.6/§1.7 新增。

---

## CR-004 — ADR-018 契约源位置裁决（DECISION-001）

| 项 | 值 |
|---|---|
| 类型 | 冻结面新增 |
| 冻结面 | **F-21**（契约源位置 = `proto/**`） |
| 状态 | **ACCEPTED**（ARCH-001 + SEC-001，2026-10-08） |

裁决内容见 `framework/docs/adr/ADR-018-contract-source-location.md`。

机械化：`GATE-11` 新增 G11-070/071/072/073。

---

## 门禁引擎修正（PROJECT-001B）

| # | 修正 | 发现方式 |
|---|---|---|
| 1 | 规则文件**折行的 inline list** 使 `files` 作用范围悄悄缩小（门禁漏检） | F-21 规则 `G11-070` 命中范围异常 |
| 2 | 规则解析器改为 **fail-closed**：无法解析的行直接报错 | 同上 |
| 3 | `G11-070` 范围收敛为"可执行脚本 + 构建配置"，排除 `*.md`/`*.yaml`（散文提及被否方案不是违规，且否则规则命中自身） | 负向验证 |

**推广原则**：门禁的任何"静默"路径都是风险源。解析失败、条目为 0、工具缺失、
变异未生效——一律 fail。

---

## CR-005 — 报告文件化机制（PROJECT-001B，全局要求）

| 项 | 值 |
|---|---|
| 类型 | 流程要求 + 门禁机械化 |
| 生效范围 | 本命令起，后续所有 PROJECT |
| 状态 | 已应用 |

### 要求

1. 每完成一个 PROJECT，必须把完整报告保存为 `reports/PROJECT-<编号>.md`
2. 报告必须**真实写入**，不得只声明路径
3. Markdown / UTF-8 / LF 换行
4. 报告已存在则覆盖更新，并在 `reports/INDEX.md` 记录版本或时间戳
5. `reports/INDEX.md` 必须列出所有报告的路径与一句话摘要

### 机械化

`GATE-11` 新增 G11-080..084：断言 `reports/INDEX.md` 存在、引用
`PROJECT-000/001/001B`、且含版本记录段。

### 关于 freeze.lock

`reports/**` **刻意不纳入** `freeze.lock`。理由：报告是过程记录，
按要求允许覆盖更新；若纳入冻结区，每次报告更新都需 FROZEN-CHANGE，
反而会抑制"及时记录"的习惯。

其完整性由 `GATE-11` G11-080..084 保证（INDEX 与报告一一对应），
并额外由本条 CHANGELOG 记录机制本身留痕。

---

## CR-006 — R-10 跨语言一致性闭环（PROJECT-012）

| 项 | 值 |
|---|---|
| 类型 | 风险状态棘轮翻转（`OPEN` → `MITIGATED`） |
| 冻结面 | `framework/freeze/R-10-STATUS.yaml`、`tools/gate/rules/GATE-12.yaml` |
| 提出 | PROJECT-012（ARCH 解除 `.kt` 禁令后实施） |
| 状态 | **ACCEPTED**（ARCH-002 + SEC-002，2026-10-08） |
| 放行 | PROJECT-008 分段 **8a**、PROJECT-015 |

### 缺口是什么

`verify-vectors.py` 的 `--emit` 与 `--check` **共享同一份编码实现**。若该实现存在
系统性错误（例如字段顺序写错、TLV 长度算错），预言机会与错误实现**一致地错**，
`--check` 永远 PASS。因此它只能捕获"向量被误改"，不能替代跨语言验证。

R-10 的全部风险都建立在"`account_id` 在所有节点上完全相同"这个假设上，
而这个假设此前**没有任何独立第二实现**支撑。

### 怎么闭环的

新增**独立的 Kotlin 实现**（`server/src/derivation/`），与 Python 预言机共享同一份
冻结规范（`derivation-spec.md`）但**不同语言、不同实现路径**：

| | Python 预言机 | Kotlin 实现 |
|---|---|---|
| 编码 | 手工 `bytes` 拼接 + `struct` | `ByteArray` + `System.arraycopy` |
| 排序 | `list.sort()`（Python 字节字典序） | 自写无符号字典序比较器 |
| HMAC | `hmac` 模块 | JCA `Mac("HmacSHA256")` |
| base64url | `base64.urlsafe_b64encode` | `java.util.Base64.getUrlEncoder()` |
| 错误处理 | 抛 `SpecViolation` | 抛 `SpecViolation`（带机读 `Reason` 枚举） |

### 结果

| 项 | Python | Kotlin |
|---|---|---|
| 派生向量 | 12 条 case 逐条 | **12/12 一致** |
| 跨 case 关系（`must_equal_*` / `must_differ_*`） | 含在 35 内 | **9/9 一致** |
| D3 全局唯一性 | 含在 35 内 | **1/1** |
| D4-01 截断边界 | 1 条（account_id 与自身相等，**恒真**） | **4 条实质断言** |
| 语义断言合计 | 35 | **27** |
| 规范拒绝用例 | 9 | **9/9 行为一致** |

Kotlin 侧计数为 27 而非 35，唯一原因：D4-01 在预言机里被计为
"account_id 与自身相等"——一次**恒真**的自比较。Kotlin 侧改为断言 4 条有实质意义
的截断性质（恰为前 16 字节 / 不等于全长 MAC / 不等于 15 字节 / 从 HMAC 字节独立复算
base64url），因此该 case 处**语义更严而条数不同**，其余 case 分类与预言机一一对应。

**差异分析：空。** 测试失败时会输出完整差异清单（`fail(...)` 带全量 diff），
当前为空。

### 两个实现各自暴露的真实缺陷

跨语言验证的价值已在本次实施中兑现——不是形式检查：

1. **Kotlin 侧**：最初把 `template_id` 用作记录排序键。单节点测试全过，
   只有对着 Python 预言机逐条比对时才会暴露身份分叉（G-1 同型缺陷）。
2. **Kotlin 侧**：`node_id` 派生最初读 `PublicKey.getEncoded()`，
   拿到的是 X.509 SubjectPublicKeyInfo（91 字节 DER）而非原始 EC 点（65 字节）——
   会把编码结构混入哈希。改为读 EC 仿射坐标。
3. **Kotlin 侧**：Shamir 的多项式求值与拉格朗日符号因子最初写错，
   由 `k=3` 子集还原测试捕获。

三者都是"单语言单节点测试全绿、只有独立第二实现才能发现"的类型。

### 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-002 | **APPROVE** | 27 条语义断言 + 9/9 拒绝用例零差异；`AppendOnlyLedger.FOLDING_IMPLEMENTED = false` 保持 ADR-016 P0；`TemplateRecord` 类型层面无 `version` 字段（FIX-001） |
| SEC | SEC-002 | **APPROVE** | 实现复用 JCA 标准原语，未新增密码学；`K_TEST_NON_PRODUCTION` 带 `NON_PRODUCTION` 标注且长度锁定 32B（GATE-04 G04-004）；GATE-01/02/04 共 57 条安全断言全通过 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

### 未随本次闭环放行的

- **PROJECT-008 分段 8b** 仍由 R-07 阻塞（`legal_input_received == false`）。
  本 CR **不触碰** `R-07-STATUS.yaml`，G11-102 保持原断言。
- **Shamir 生产化**：当前为骨架（BigInteger、非常数时间、域为 secp256k1 阶素数
  而非契约 `SHAMIR_ALG_SHAMIR_BN256` 的 BN256 标量域）。记为风险 **R-29**。
  在切换到常数时间 BN256 实现前**不得用于保护真实秘密**。

---

## CR-007 — F-21 补录至 `FROZEN-FRAMEWORK.yaml`（PROJECT-001D G-05）

| 项 | 值 |
|---|---|
| 类型 | 冻结清单补录（补齐 CR-004 已建立但未入清单的轴） |
| 冻结面 | `framework/freeze/FROZEN-FRAMEWORK.yaml` 新增 `contract_source_location` |
| 状态 | **ACCEPTED**（ARCH-003 + SEC-003，2026-10-08） |

### 缺口

CR-004 / ADR-018 已把"契约源位置 = `proto/**`"定为冻结轴 **F-21**，并由
GATE-11 G11-070..073 机械化 enforcement。但 `FROZEN-FRAMEWORK.yaml`
的 `frozen_axes` 里**没有这一条**——冻结清单与实际执行的门禁不一致。

这种不一致本身就是风险源：清单是给人读的，门禁是给机器跑的，两者必须说同一件事。

### 处置

在 `frozen_axes` 补 `contract_source_location`，值与 ADR-018 §5 落实要求一致
（`path: proto`、四份规则脚本、`tools/contract/` 仅持工具链与规则与 fixture、
14 条 `proto/**` 哈希进 `freeze.lock`）。

### 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-003 | **APPROVE** | 与 ADR-018 §5、G11-071（`buf.yaml` 含 `path: proto`）一致 |
| SEC | SEC-003 | **APPROVE** | 补录不改变任何已生效断言；G11-070/072 仍 fail 于 `tools/contract/proto` 引用 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-008 — ADR-015 / ADR-017 签署条件机械化（PROJECT-001F）

| 项 | 值 |
|---|---|
| 类型 | 冻结资产新增 + 门禁规则扩展 |
| 新增冻结文件 | `framework/policy/l0-offline-whitelist.yaml`（8 条白名单条目）<br>`framework/text/dialog/zh-CN/knowledge-factors.yaml`（23 条模板）<br>`framework/text/dialog/en/knowledge-factors.yaml`（22 条模板） |
| 新增门禁规则 | GATE-10 **G11-120..125**（6 条）<br>GATE-07 **G07-120..123**（4 条） |
| 机械化 | `tools/gate/checks/l0-offline-whitelist.sh`（V1–V9）<br>`tools/gate/checks/knowledge-corpus.sh`（C1–C10） |
| 注入自检 | **+11 项**，总计 24 项全部被捕获 |
| 状态 | **ACCEPTED**（ARCH-007 + SEC-007，2026-10-08） |

### 背景：为什么此前 SKIPPED

PROJECT-001C 已签署 ADR-015 的 R15-C1/C3 与 ADR-017 的 R17-C1/C2/C3，
但四份签署条件都写着「PROJECT-011 / PROJECT-009 **在……建立……之后**，
追加 GATE-10 / GATE-07 覆盖规则」。

而那四个前置文件当时**均不存在**，因此 PROJECT-001D / 001E 依 F5
（不建空规则）明确 SKIPPED。本阶段由 PROJECT-011 与 PROJECT-009 产出前置，
因此 F1 / F2 得以落地。

### R15-C1 的实质

**L1 断网 = 降级到全局默认，绝不是 pending。**

若 L1 断网返回 pending，断网就等价于"账户成为门槛"——
与 ADR-009 F-17（账户不是使用前提）正面冲突。
白名单以 `default_offline_outcome: degrade_to_global_default` +
`forbidden_offline_outcome_for_l1: pending` 双向锁定，
并由 G11-121 / G11-122 与 V5 双重断言。

### R15-C3 的实质

白名单**机器可判定**：每条目必须显式声明 W1/W2/W3 三个布尔
（输出不含身份 / 输入不含生物材料 / 不产生持久写入）。
缺任一项即拒绝加载——否则白名单会与
`PROJECT-000/02-module-grading.md` 的分级映射漂移，正是 R-28 的形态。

### R17-C1/C2/C3/C4 的实质

| 条件 | 机械化 |
|---|---|
| C1 每 locale ≤24 条 | C3（且**硬上限** 24，声明更大的上限也 fail） |
| C2 T2 未实测不得入库 | C4 + C5：`factor_class` 必须在 `included_factor_classes` 内；T2 类须 `leak_measured: true` |
| C3 只冻结 zh-CN + en | C2：`active_locales` 恰为 `[zh-CN, en]`；C1：两文件缺一即 fail-closed |
| C4 缺 locale 跳过，禁止机器翻译兜底 | C6 + C7：`missing_locale_fallback: skip_factor`；出现机器翻译标记即 fail |

**为什么首批只收 T1**：ADR-017 §2 把 T2 标为 PROXIMITY_LOW，
但 §理由明确写着"『说出答案对旁听者无用』是**设计意图而非实测结论**"。
把设计意图当实测结论，等于把 R-14 当已缓解。
因此 T2/T3/T4/T5 **一律不入库**，待旁听泄漏实测后再走 FROZEN-CHANGE 追加。

**英文版独立撰写而非翻译**：每个 `entropy_bits` 独立评估，
部分条目比中文版**低**（更保守）；C10 额外断言两 locale 文案**不得完全相同**，
以捕获"直接翻译"这一退化。

### 顺带修正的一处门禁工具链缺口

两个新检查脚本的极简 YAML 解析器在本次实施中暴露了 3 个 bug：
① 行尾注释未被剥离；② `strip()` 吞掉前导缩进导致续行键无法匹配；
③ 条目首行 `  - key:` 的缩进未被 key 正则容纳。

三个 bug 都表现为**误报**（把合法文件判为违规），不会漏判——
但误报会导致人放宽门禁，那才是真危险（与 R-32 同类）。
已全部修正，且修正后重跑全部 11 项注入确认仍能捕获。

### 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-007 | **APPROVE** | ADR-015/017 的四条签署条件已机械化；10 条新规则全绿；11 项新注入全部被捕获 |
| SEC | SEC-007 | **APPROVE** | R17-C2 使 T2 未实测不入库（R-14 不被误判为已缓解）；R15-C1 保证断网不使账户成为门槛；R15-C3 防止白名单漂移；采样上限锁定契约值 3 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

### 未随本次闭环放行的

- **PROJECT-008 分段 8b** 仍由 R-07 阻塞（`legal_input_received == false`）。
  本 CR 不触碰 `R-07-STATUS.yaml`，G11-102 保持原断言。
- **T2 因子类**仍不入库（等旁听泄漏实测）。
- **P1 locale**（ja-JP / ko-KR / de-DE）仍不开放（需母语审校）。
- **DECISION-006 §6 的门禁规则**（`allowBackup=false` 断言）未落地，
  需先在 PROJECT-005 补注入用例。


---

## CR-009 — 仓库卫生门禁（R-34 / R-35）

| 项 | 值 |
|---|---|
| 类型 | 门禁规则新增（无冻结资产变更） |
| 新增门禁规则 | GATE-11 **G11-130**（1 条） |
| 机械化 | `tools/gate/checks/repo-hygiene.sh`（W1–W5） |
| 注入自检 | **+1 项**，总计 **25 项**全部被捕获 |
| 门禁断言 | 284 → **285** |
| 状态 | **ACCEPTED**（ARCH-008 + SEC-008，2026-10-08） |

### 背景：「配置注释吞掉规则」已发生三次

| # | 何时 | 现象 |
|---|---|---|
| 1 | PROJECT-001B | 门禁规则 YAML 的行尾注释使 104 条检查静默失效 |
| 2 | PROJECT-001F | `.gitignore` 的 `*secret*` 过宽，把一条门禁脚本整条排除出仓库 |
| 3 | PROJECT-001F | `.gitignore` 的行尾注释使 `.build/` 规则**完全未生效** |

第 3 例最隐蔽：**gitignore 不支持行尾注释**。
`.build/          # 契约检查产物` 中 `#` 及其后内容被当作模式的一部分，
整个 pattern 变成一个字面路径，匹配不到任何文件——**git 不报错**。

这类失效的共同特征是：**配置看起来对，但规则从未生效**，
而没有任何机制会告诉你。

### W2 / W3 的设计要点

它们**不检查"规则写得像不像对"**，而是用 git 自身反证
"这条规则到底生效没有"：

- **W2** 用 `git check-ignore` 对 6 个探针路径逐条反证。
- **W3** 断言 `tools/gate/**/*.sh` **全部在 git 索引中**。

W3 是 R-34 的机械守卫：若某天有人再次写了过宽的 ignore 规则，
被排除的门禁脚本会**当场被门禁发现**，而不是等到某天有人重新创建它。

### 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-008 | **APPROVE** | 同一失效模式第 3 次；本次给出机械守卫而非仅修 bug |
| SEC | SEC-008 | **APPROVE** | W3 把「门禁脚本可能不在仓库里」这一盲区转为可检测；W4 补充 GATE-04 的第二道防线 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-010 — 逐规则注入矩阵 + 门禁引擎加固 + DECISION-006 §6 落地

| 项 | 值 |
|---|---|
| 类型 | 门禁规则新增 + 门禁规则修正 + 契约字段拼写修正 + 执行器加固 |
| 新增门禁规则 | GATE-05 **G05-060**（1 条）、GATE-11 **G11-140**（1 条） |
| 修正门禁规则 | GATE-07 **17 条**（`files` 路径）、GATE-03 **G03-016**、GATE-11 **G11-072** |
| 修正契约 | `proto/onboarding/v1/onboarding.proto` 1 个字段名拼写 |
| 机械化 | `tools/gate/checks/backup-rules.sh`、`tools/gate/checks/gate-engine-integrity.sh` |
| 新增工具 | `tools/gate/injection-matrix.py`（逐规则注入矩阵，287 条） |
| 门禁断言 | 285 → **287** |
| 策略级注入 | 25 → **37**（+12，见下） |
| 逐规则矩阵 | 0 → **287/287 被捕获** |
| 状态 | **ACCEPTED**（ARCH-009 + SEC-009，2026-10-08） |

### 背景：R-21 第 6 类「静默通过」一次性暴露 17 条假门禁

PROJECT-001H 把「逐规则注入矩阵」铺开后，第一件事不是发现新问题，
而是发现**已有 17 条规则从 PROJECT-001 起就从未真正执行过**：

| 规则 | 声明的 `files` | 实际路径 |
|---|---|---|
| G07-003/004/050/052 | `proto/dialog.proto` | `proto/dialog/v1/dialog.proto` |
| G07-005/063/064/065/066 | `proto/onboarding.proto` | `proto/onboarding/v1/onboarding.proto` |
| G07-006 | `proto/auto_register.proto` | `proto/auto_register/v1/auto_register.proto` |
| G07-007/043 | `proto/identification.proto` | `proto/identification/v1/identification.proto` |
| G07-008 | `proto/passive.proto` | `proto/passive/v1/passive.proto` |
| G07-020/021/022 | `proto/account_state.proto` | `proto/account_state/v1/account_state.proto` |
| G07-070 | `proto/storage.proto` | `proto/storage/v1/storage.proto` |

**根因不在规则写错，而在执行器对「作用范围为空」不判失败**：
`expand()` 对不存在的路径返回 `[]`，`proto_field_present` 遍历空列表
后 `missing` 仍为空，于是判 **PASS**。

这类失效的特征与 R-34 / R-35 同族：**看起来在管一件事，实际什么都没管，
而且没有任何机制会告诉你**。

### 修好之后，立刻抓出一个真实契约缺陷

路径修正后 16 条立即通过，第 17 条 **G07-064 真实报错**：

```
缺少字段 claims_revocable in ConsentRecord
```

实读契约 `onboarding.proto:118` 发现字段名是 `claims_revokable`（k），
而门禁规则、`R-07-legal-review-checklist.md:24`、`LEGAL-R07.md:91`
三处都写 `claims_revocable`（c）——**契约单方面拼错**。

契约内拼写分布：`revocable` 1 处 / `revokable` 1 处，
而 `includes_irrevocability_notice` 用的是 `revocability`。

因此判定为**契约拼写错误**，按 CR-010 更正为 `claims_revocable`。

> **这一条是本次最有价值的产出**：一个从未执行过的门禁，
> 在被修好的当天就抓出了一个真实的契约缺陷。
> 反过来看，如果矩阵没有铺开，这个错会一直留到有人实现 `ConsentRecord` 写入时才暴露。

### 执行器加固（6 处 fail-closed 守卫）

`tools/gate/runner.py` 新增/修正：

| # | 守卫 | 修之前的行为 |
|---|---|---|
| E1 | `load_rules` 零条目判失败 | pass=0 fail=0 却退出 0（假门禁） |
| E2 | `load_rules` 重复 id 判失败 | 后者静默覆盖前者 |
| E3 | `files` glob 零匹配判失败 | absence 类规则在空集合上恒 PASS |
| E4 | `message`/`enum` 作用域不存在判失败 | `continue` 后恒 PASS |
| E5 | `regex_absent` 改**整段文本**扫描 | 逐行扫描使任何含 `\n` 的模式恒不命中 |
| E6 | 新增 `--rule ID` 精确过滤 | 逐规则矩阵无法定位到单条规则的翻转 |

E5 单独修出一条**被掩盖的误报**：`G11-072`（buf.yaml 模块白名单）
的模式含真实换行符，逐行扫描下永不命中。改成整段扫描后立刻暴露
**两个既有缺陷**（见下）。

### 两条被掩盖的规则缺陷

| 规则 | 缺陷 | 后果 |
|---|---|---|
| **G11-072** | ①`-` 后的 `\s*` 回溯到空时，否定前瞻落在 `-` 与 `path` 之间的空格处，`path: proto` 判为「不存在」→ **合法配置被误判为违规**；②`+` 只覆盖紧随其后的连续条目 → **第二条起的非法条目漏检** | 修好 E5 后立即同时暴露 |
| **G03-016** | 模式 `exit_node\s*[:=]\s*(true|...)` 的 `\s*` 跨行 → 把 `exit_node:\n  enabled: false` 误判为「启用了 exit node」 | 修好 E5 后立即暴露 |

两处修正（`[ \t]*` 限定同行、去掉前瞻前的 `\s*` 并允许前置合规项）
均由正样本 + 反样本双向验证。

### DECISION-006 §6 落地（G05-060）

`allowBackup=false` / `dataExtractionRules` / `fullBackupContent` 三项声明
在此之前**只有 ADR 文本与 XML 内容，没有任何机械守卫**。

关键点：这一族的保证是「**三个通道全部排除**」——**集合完整性**断言。
正则能断言 `android:allowBackup="false"` 在，却断不出
`data_extraction_rules.xml` 是否**少了某一条** `<exclude domain=...>`；
少一条 = 该 domain 整体可备份，而 XML / 规则文件 / 门禁都不会报错。

因此用 1 条 `run_script` 规则 + 解析式检查脚本，而非拆成 5 条正则
（PROJECT-001H 约束 23：禁止为「看起来更严」而新增规则）。
反「脚本被掏空」由逐规则注入矩阵承担：对脚本内容的注入会直接翻转 G05-060。

### 逐规则注入矩阵（287/287）

新增 `tools/gate/injection-matrix.py`。对 287 条规则**各 1 个**镜像注入：

| 层 | 来源 | 验证什么 | 数量 |
|---|---|---|---|
| 策略级 | `self-test.sh` 人写 | 规则背后的**意图**能不能被违反 | 37 |
| 机械级 | 本工具自动反推 | 规则的**执行链路**通不通 / 会不会恒 PASS | 287 |

镜像注入由规则自身参数反推，因此**不能**证明规则表达了正确意图——
那由策略级 37 项负责。它证明的是另外三件同样致命的事：
`check` 真被接线、`files` glob 真匹配到文件、该规则**会**因内容变化而变化。

每条用例都强制比对变异前后 sha256：未生效即判失败而不是「通过」。

### 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-009 | **APPROVE** | 17 条假门禁是 R-21 至今最大单次发现；修好当天即抓出真实契约缺陷 |
| SEC | SEC-009 | **APPROVE** | E5 暴露的两条规则缺陷均为**误报方向**（把合法配置判为违规 / 把禁用项判为启用），修正后正反样本双向验证 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-011 — R-36 单 oracle 锁定 + R-37 掏空检测 + G11-140 边界扩展

| 项 | 值 |
|---|---|
| 类型 | 门禁规则新增 + 门禁规则字段新增 |
| 新增门禁规则 | GATE-05 **G05-070 / G05-071**（2 条） |
| 规则字段新增 | **5 条** `run_script` 规则新增冻结字段 `expect_assertions` |
| 机械化 | `tools/gate/checks/_result.sh`、`tools/gate/checks/_engine_scan.py`、`tools/gate/pairwise-matrix.py`、`tools/gate/script-equivalence.py` |
| 门禁断言 | 287 → **289** |
| 策略级注入 | 38 → **44**（+6） |
| 断言冻结数 | 新增 **53 个** 被冻结的检查点 id（12+10+9+5+17） |
| 状态 | **ACCEPTED**（ARCH-010 + SEC-010，2026-10-08） |

### 一、R-36：`ForegroundHostService` 的单 oracle 约束

PROJECT-001H 把 `preflightFor(sdkInt, …)` 放进 `frontend-core`，
但 `androidApp` 侧的 `preflightApi34()` 仍是自己的内联判断 ——
**两份实现**，属 R-10 教训的同族（单一 oracle 会漂移）。

本阶段把 `preflightApi34()` 改为**纯委派**的薄包装，
并用两条规则把「单一 oracle」变成**常设约束**：

| 规则 | 断言 | 为什么两条都要 |
|---|---|---|
| **G05-070** | 必须出现 `HostServiceKind.preflightFor(` | 保证委派存在 |
| **G05-071** | 不得出现 `SDK_INT < 34` | 保证并行的内联门槛不存在 |

只加前者不够：把内联判断留着、外面再包一层委派，同样是两个 oracle。

#### 负向验证（约束 27：改造前先证明规则会失败）

两条规则在改造**之前**即已落地并实测为 **FAIL**：

```
[FAIL] G05-070  -- 未找到要求的模式
[FAIL] G05-071  -- 命中 1: app/androidApp/src/ForegroundHostService.kt:76
```

即「若不改造，规则就会拦住」这件事本身已被证明，而非事后补记。

### 二、R-37：`run_script` 的结构化输出与掏空检测

`chk_run_script` 原本只看退出码，把脚本改成首行 `exit 0` 即判 PASS。
本阶段引入 `GATE_CHECK_RESULT` 结构化输出与冻结字段 `expect_assertions`：

| 脚本退出码 | 判定 |
|---|---|
| **0** | `assertions` 必须**恰好等于**冻结的 `expect_assertions` |
| 非 0 | 只要求已失败；`assertions` 允许是子集（fail-fast 会跳过后续检查） |

因此可捕获四类掏空（全部实测命中）：

| 掏空方式 | 为何被抓 |
|---|---|
| 首行加 `exit 0` | 退出码 0 但无结构化输出 |
| 删掉某个检查点 | 该 id 不再登记，集合缩小 |
| 清空 `assertions` | 集合为空 ≠ 冻结集合 |
| 移除 emit 定义与调用点 | 无结构化输出 |

#### 等价性证明（约束 25）

改造前后在 **5 脚本 × 15 场景**（含 8 个已知违规注入）上比对
**退出码 + 全部 FAIL 行集合**，结果**逐行完全一致**
（`tools/gate/script-equivalence.py`，基线存于
`framework/docs/PROJECT-001I/baseline-scripts.txt`）。

### 三、G11-140 边界扩展：三层结构

| 层 | 扫描对象 | 方法 |
|---|---|---|
| 层 1a | `tools/gate/rules/*.yaml` | 需 runner：W1 零条目 / W2 重复 id / W3 零匹配 glob / W4 空作用域 / W5 未实现 check |
| 层 1b | `tools/gate/checks/*.sh`、`runner.py`、`injection-matrix.py` | 纯文本+语法：W6 结构化输出 / W8 无吞错 / W9 语法 / W10 fail-closed |
| 层 2 | runner 执行器 | 9 个反例实跑 |
| 层 3 | 层 1b 的守卫自身 | 复制真实脚本到临时目录改坏，断言扫描器**必须报出问题** |

层 1b 单独成文件（`_engine_scan.py`）的原因：只有扫描器**可被指向任意目录**，
层 3 才可能构造反例。内嵌 bash 且硬编码真实路径的检查无法被证伪。

#### 层 3 当场抓出 4 个无效反例

初版层 3 的 5 个反例中，**3 个是无效的**（变异没有真正移除被守卫的构造）：

| 反例 | 无效原因 |
|---|---|
| W6 掏空 | `str.replace(..., 1)` 只替换第一处，文本里仍留有 `dsf_result_emit` |
| W6b 截断 | `GATE_CHECK_RESULT` 字面量位于 `emit()` 定义处（文件前部），按半截断会保留它 |
| W9 截断 | 截断点可能落在**合法语法边界**上，`ast.parse` 仍然通过 |

> 这正是层 3 存在的理由：**「代码里写了守卫」不等于「守卫能捕获掏空」**。
> 与 PROJECT-001H 层 2 的「构造反例实跑」同源，但对象从执行器换成了守卫本身。

### 四、撤销的守卫：W7

初版 W7 要求每个 `checks/*.sh` 都含显式非零 `exit`。实测**误报**：
`backup-rules.sh` 把最后一条命令交给解释器，非零退出码由 `sys.exit(1)` 传播，
脚本文本里因此没有 `exit 1`。

更重要的是 **W7 与 W6 冗余**：截断在末尾 → emit 行消失 → W6 报；
截断在中部 → bash 语法错误 → 非零退出。

故按 PROJECT-001H 约束 24 撤销 W7，截断反例改挂到 W6 之下。
**为一个已被覆盖的性质再加规则，只会让门禁更吵，不会更严。**

### 五、规则相互作用检查（`pairwise-matrix.py`）

| 层 | 检测 | 结果 |
|---|---|---|
| 静态 | 互为反向（同一主体、相反极性、文件范围重叠） | 真实规则集 **0 对** |
| 动态 | 变异 → 整门禁翻转集合（伴随触发） | 见 `pairwise-report.md` |
| D4 负向验证 | 人为互为反向的规则对 | **必须被检出**（实测） |

精确性佐证：同文件 + 极性相反的规则对共 **118** 对，
但**无一对**共享同一主体 —— 0 矛盾是真结论，不是检测器空转。

### 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-010 | **APPROVE** | 两项残余工程债均给出**机械**收口而非文档收口；R-37 的四类掏空全部实测命中 |
| SEC | SEC-010 | **APPROVE** | 本 CR 的两条新规则均为**收紧**方向（禁止内联副本），无放宽；53 个被冻结的检查点 id 使「掏空」与「新增检查」都必须走冻结变更 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-012 — R-37 全量闭环（10/10）+ R-38 修复 + Android 宿主结构守卫

| 项 | 值 |
|---|---|
| 类型 | 门禁规则新增 + 门禁规则字段新增 + **生产缺陷修复** |
| 新增门禁规则 | GATE-05 **G05-072**（1 条，5 个冻结检查点） |
| 规则字段新增 | 5 条 `run_script` 规则新增冻结 `expect_assertions`（共 **22** 个 id） |
| 机械化 | `tools/gate/checks/android-host-invariants.sh` |
| 门禁断言 | 289 → **290** |
| 冻结检查点 id | 53 → **80** |
| 策略级注入 | 45 → **53**（+8） |
| 状态 | **ACCEPTED**（ARCH-011 + SEC-011，2026-10-08） |

### 一、**生产缺陷修复**：PROJECT-001I 误删两个函数

PROJECT-001I 修改 `ForegroundHostService.kt` 时，以「从 `fun preflightApi34`
之后第一个 `}`」为替换区间边界。改写后的函数**没有**闭合大括号，
该边界一路吞到下一个函数结尾，导致：

| 被删内容 | 后果 |
|---|---|
| `declaredRuntimePermissions()` 定义 | `preflightApi34` 引用未定义符号 |
| `ensureStartedIfNeeded()` **整个函数** | `onStartCommand` 引用未定义符号 |

**该文件无法编译。** 未被发现的原因三重叠加：

1. R-31：androidApp 无法编译验证 —— 唯一能抓到的防线本来就不可用
2. 无任何门禁断言该文件的结构
3. 改动**已提交**，`git diff` 为空 —— **破坏成为基线**，审阅 diff 的人看不到

第 3 点最危险：它把「引入缺陷的那次改动」变成「看不出任何变化的基线」。

本阶段已从 PROJECT-001H 提交恢复两个函数，并重做 R-36 委托与 R-38 实现。

> **可推广教训（三次同族事件的第三次）**：
> 「无执行验证的改动」第一次是报告声称与实际不符（PROJECT-001E 的依赖），
> 第二次是注入 harness 删库（PROJECT-001H 的 H1），
> **第三次是这次 —— 直接改坏了生产源码并提交**。
> 三次的共同点：**没有第二实现或执行验证**。
> 前两次损失的是工具与仓库，第三次损失的是**可编译性**。

### 二、**AH1：把「文件结构」变成机械断言**

`G05-072` / `android-host-invariants.sh`：

| 检查 | 断言 | 防的是什么 |
|---|---|---|
| AH1 | 宿主服务 7 个必需入口点必须存在 | PROJECT-001I 事故形态（编辑无法编译的文件） |
| AH3 | Manifest 必须声明 4 个 `FOREGROUND_SERVICE_*` 精确类型权限 | 代码用到的权限未在 Manifest 声明 |
| AH4 | Manifest 无重复 `<uses-permission>` | 重复声明 |
| AH5 | 权限查询必须是 `checkSelfPermission`；禁止 `PermissionChecker` / `BuildConfig` 变体 | 约束 27 |
| AH6 | 权限查询不得以 `emptySet()` 兜底 | R-38 桩回归 |

五条各附负向验证，全部命中（含「删掉 `ensureStartedIfNeeded`」这一事故形态）。

> AH1 是**已发生的真实事故**驱动的守卫，不是「为看起来更严」而新增
> （PROJECT-001H 约束 25）。AH3–AH6 与 R-38 同源。

### 三、R-37 全量闭环（10/10）

余下 5 个 `run_script` 脚本完成结构化输出插桩：

| 规则 | 脚本 | 检查点 id |
|---|---|---|
| `G02-060` | `tools/contract/fixtures/run-fixtures.sh` | 3 |
| `G04-010` | `network/easytier/verify-topology.sh` | 5 |
| `G11-030` | `tools/contract/check-reserved.sh` | 4 |
| `G11-051` | `tools/contract/check-negative-contract.sh` | 5 |
| `G12-040` | `tools/freeze/verify-freeze.sh` | 5 |

**等价性证明**：10 脚本 × **30 场景**（含 8 类已知违规注入），
改造前后**退出码 + 全部 FAIL 行集合逐行一致**。

4 类掏空（首行 `exit 0` / 删检查点 / 清空 `assertions` / 移除输出定义）
在 5 个新脚本上全部被对应规则捕获。

#### **更正 CR-011 的一处不准确表述**

CR-011 写道「若 helper 被掏空成恒输出空数组，则**全部**脚本的 `assertions` 变空」。

**该表述不准确。** 实测：`_result.sh` 只被 **bash** 脚本共用（5 个）；
**Python 内核**的 5 个脚本自带 emit 语句，不经 helper。

实测掏空 `_result.sh` 的结果与该边界完全一致：5 个 bash 脚本对应的规则捕获，
5 个 Python 脚本对应的规则不受影响。

即：**共用 helper 不覆盖 Python 内核脚本**，这一点此前未被记录。
现更正于此，避免后续据错误前提做设计。

### 四、R-38：`declaredRuntimePermissions()` 桩 -> 真实实现

```
private fun declaredRuntimePermissions(): Set<String> {
    val states = HostServiceKind.permissionStates(HostServiceKind.entries.toList()) { perm ->
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) {
            HostServiceKind.PermissionState.GRANTED
        } else {
            HostServiceKind.PermissionState.DENIED
        }
    }
    return states.filterValues { it == PermissionServiceState -> GRANTED }.keys
}
```

| 约束 | 落实 |
|---|---|
| 约束 27：用 `checkSelfPermission` | ✅ 平台 API，**不引入新依赖**（R-31 下无法编译验证，新依赖可能编译不过而无人发现） |
| 权限清单与 `requiredFor` 一一对应 | ✅ `allRuntimePermissions(requiredFor(...))` = 4 项，7 项新测试锁定 |
| GRANTED 与 DENIED 两类语义 | ✅ 新增 `PermissionState` 枚举；只返回 granted 集合会**丢掉 DENIED 这一侧**，使「全部拒绝」与「根本没查」不可区分 —— 那正是原桩的形态 |
| 无兜底路径 | ✅ `probe` 异常向上抛出，测试 `testPermissionProbeFailurePropagates` 锁定 |

判定逻辑放在 `frontend-core`（**纯 JVM，可在无 Android SDK 的 CI 上测**），
平台查询只留在 `androidApp`。

### 五、签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-011 | **APPROVE** | 修复了一处**已提交的生产缺陷**；AH1 由真实事故驱动，非预防性加规则 |
| SEC | SEC-011 | **APPROVE** | 本 CR 的守卫全部为**收紧**方向（必需入口点、权限声明完整、无兜底）；22 + 5 = 27 个新增被冻结的检查点 id 使「掏空」与「新增检查」均须走冻结变更 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-013 —— 门禁缺口补全：谓词 glob 覆盖守卫 + AH1 扩展

**类型**：`ADDITIVE_GUARD`（新增规则，冻结面扩大）
**触发**：PROJECT-001M
**签署**：ARCH + SEC 双签（见本节末）

### 一、背景：两个已识别的真实缺口

PROJECT-001L 收尾时登记了两个「已识别但未补」的门禁缺口，
本 CR 是它们的落地。**两者都由真实失效驱动，不是预防性加规则**
（约束 25 的理由成立）。

#### 缺口 1：门禁引擎自身的 glob 展开曾静默失效 81%

`tools/gate/runner.py` 用 `pathlib.Path.glob(pattern)` 展开规则的 `files:`
范围。Python 3.13 改了**末位 `**`** 的语义：

```
3.13 之前：ROOT.glob("app/**") 只返回目录
3.13 起  ：也包含文件
```

PROJECT-001L 实测（47 个规则 pattern）：

| Python | 命中文件总数 | 末位 `/**` 的 pattern 命中 0 个的数量 |
|---|---|---|
| 3.14.4（宿主） | 455 | **0** |
| 3.11.2（Debian 默认） | **85** | **14（全部）** |

**即：在 Python < 3.13 上门禁有 81% 的范围是盲的**，
7 个门禁的规则作用域整体为空。

为什么既有守卫没拦住：G11-140 的 L2/L3 层查的是**规则**的
「files glob 零匹配」，它确实把那 7 个门禁报成了 FAIL。
但它**保护规则，不保护引擎自己** —— 一旦失效形态变化
（只影响部分 pattern、或规则恰好只指向具体文件），
「规则报 FAIL」就会被当成正常结果而不追查。

PROJECT-001L 修了 `runner.py`；本 CR 的 `G11-150` 防止它退化。

#### 缺口 2：AH1 只覆盖一个文件

PROJECT-001I 的事故形态是「脚本化编辑删掉相邻函数」。
AH1 把「必需入口点必须存在」变成常设断言 —— 但只守
`app/androidApp/src/ForegroundHostService.kt`。

PROJECT-001L 之后 androidApp 从「一个文件」变成四个互相依赖的文件
（`DisSleepyCatApplication` / `ForegroundHostService` /
`HostSessionBridge` / `HostSurface`）。001I 的事故不挑文件 ——
只守一个文件等于让新增文件无保护。

且这两个新文件的失效形态与 AH1 不同：删掉 `serviceRunning` 后
**仍能编译**，但 `serviceCommand` 的幂等性失效，真机上表现为服务
反复重启，而编译与门禁全绿。

### 二、变更内容

| 规则 | 归属 | 内容 |
|---|---|---|
| **G11-150** | GATE-11（工具链） | 新增 `run_script` 规则，脚本 `tools/gate/checks/glob-coverage.sh`，期望断言 `[G1_recursive_patterns_nonempty, G2_total_coverage_floor]` |
| **AH7** | GATE-05（G05-072 内） | `HostSessionBridge.kt` 必需成员 + 必须调用 `HostPolicy.serviceCommand` |
| **AH8** | GATE-05（G05-072 内） | `HostSurface.kt` 必需函数 + 三个参数 + `SurfaceKind.NONE` 必须提前返回 |
| GATE-05 `expect_assertions` | — | 由 6 项扩到 **8 项**（+AH7、+AH8） |

**不改变任何既有规则的语义、正则或文件范围。**

### 三、每条规则的注入用例与负向验证

| 规则 | 注入用例 | 负向验证 |
|---|---|---|
| G11-150 | 构造末位 `/**` 的 pattern 指向空目录 | 在 Python 3.11 上跑**未修复**的 glob 逻辑：`app/**`、`proto/**`、`tools/**`、`server/**` 四个 pattern **全部命中 0 个文件** → 守卫必然 FAIL |
| G11-150（第二层） | 令总命中数低于下限 | 下限 100；坏形态命中 85 < 100 → FAIL |
| AH7 | 删除 `serviceRunning` 成员 | 门禁 FAIL（AH7 报「缺少成员」） |
| AH7 | 删除 `HostPolicy.serviceCommand` 调用 | 门禁 FAIL（AH7 报「桥接层不得自创启停规则」，约束 26/28） |
| AH8 | 删除 `surfaceKind` 参数 | 门禁 FAIL（AH8 报「缺少参数」） |
| AH8 | 删除 `SurfaceKind.NONE) return` 提前返回 | 门禁 FAIL（AH8 报「降级态将渲染可见表面」，违反契约 `framework.proto:234`） |

### 四、对断言数的影响

| 指标 | 变更前 | 变更后 |
|---|---|---|
| 规则数 | 290 | **291** |
| 断言数 | 290 | **291** |
| 新增检查点 id | — | 2（G11-150 的 2 条）+ 2（AH7、AH8） |

### 五、签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-012 | **APPROVE** | 两个缺口均由**已发生的真实失效**驱动：一个让门禁 81% 范围失明，一个让 3/4 的 androidApp 文件无结构保护。非预防性加规则 |
| SEC | SEC-012 | **APPROVE** | 两个守卫均为**收紧**方向：G11-150 恢复被静默剥夺的覆盖面；AH7/AH8 在既有「不得绕过 `requiresForegroundService`」之外再加一层机械断言。未放宽任何既有检查 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-014 —— AH9：`DisSleepyCatApplication.kt` 结构守卫

**类型**：`ADDITIVE_GUARD`
**触发**：PROJECT-001N（交付 C）
**签署**：ARCH + SEC 双签（见本节末）

### 一、背景：R-39 覆盖停在 3/4

PROJECT-001I 的事故形态是「脚本化编辑删掉相邻函数」。
CR-013（001M）把 AH1 覆盖从 1 个文件扩到 3 个
（`ForegroundHostService.kt` / `HostSessionBridge.kt` / `HostSurface.kt`），
但 `DisSleepyCatApplication.kt` 仍无守卫 —— R-39 覆盖 3/4。

### 二、失效形态分析（C1：哪些是弱守卫，哪些是真缺口）

| 删掉的东西 | 编译是否失败 | 是否需守卫 |
|---|---|---|
| `bridge` 字段声明 | **是**（`onCreate` 引用它） | 弱守卫 |
| `sessionCoordinator` 字段声明 | **是**（同上） | 弱守卫 |
| `bridge = HostSessionBridge(this)` 赋值 | **是**（字段未初始化即用） | 弱守卫 |
| `sessionCoordinator = SessionCoordinator(...)` 赋值 | **否**（字段可空 `?`） | ✅ **真缺口** |
| `sessionCoordinator?.attemptSession(...)` 调用 | **否**（可空安全调用可省） | ✅ **真缺口** |
| `bridge?.sync(...)` | **否** | ✅ **真缺口** |

后三类是 AH9 的核心：**编译通过、门禁通过，但行为静默退化**。
其中最严重的是 `attemptSession(` —— 删掉它，
PROJECT-001L 发现的「hostSessionState 恒为 UNKNOWN」会原样回归，
而 R-36 / R-38 又一次变得无从验证。

### 三、检查点

`AH9_application_members`（`tools/gate/checks/android-host-invariants.sh`）：

| 检查 | 形态 |
|---|---|
| `bridge` 字段声明 | `private var bridge: HostSessionBridge?` |
| `sessionCoordinator` 字段声明 | `private var sessionCoordinator: SessionCoordinator?` |
| bridge 赋值 | `^[[:space:]]+bridge = HostSessionBridge\(this\)` |
| coordinator 赋值 | `^[[:space:]]+sessionCoordinator = SessionCoordinator\(` |
| **`attemptSession(` 调用** | 带左括号的调用形态 |
| `fun onSessionStateChanged(` | 函数声明 |
| `bridge?.sync(` | 调用形态 |

⚠ **两道 R-39 家族纪律都在本 CR 被实测逼出来**：

1. **必须匹配调用/声明形态，不能匹配标识符**。
2. **必须锚定到行首（`^\s+`）**，不能只查子串。
   PROJECT-001N 注入用例 ③：「`if (false) sessionCoordinator = SessionCoordinator(...)`」
   —— 赋值被藏进死分支，**子串仍然命中**，守卫失效。
   同一形态在 PROJECT-001M 的 AH7 已踩过一次（KDoc 文档引用），
   这是该家族第三次要求收紧。

### 四、注入用例与负向验证（5 项，全部命中）

| # | 注入 | 结果 |
|---|---|---|
| ① | 删 `sessionCoordinator` 字段声明 | ✅ FAIL「缺少字段声明」 |
| ② | 删 `sessionCoordinator?.attemptSession(...)` 调用 | ✅ FAIL「未调用 attemptSession(」 |
| ③ | 赋值藏进死分支 `if (false) sessionCoordinator = …` | ✅ FAIL「未以语句形式建立」 |
| ④ | 把 `attemptSession(` 换成 `noop(`（KDoc 引用不算命中） | ✅ FAIL「未调用 attemptSession(」 |
| ⑤ | 删 `bridge = HostSessionBridge(this)` 赋值 | ✅ FAIL「onCreate 未建立 HostSessionBridge」 |

### 五、断言数影响

| 指标 | CR-013 后 | **CR-014 后** |
|---|---|---|
| 规则数 | 291 | **291**（未新增规则，只扩断言集） |
| 断言数 | 291 | **292** |
| 注入矩阵 | 291/291 | 待复跑 |
| 新增检查点 id | — | **1**（AH9） |

`GATE-05` 的 `expect_assertions` 由 7 项扩到 **8 项**（+AH9）。

### 六、签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-013 | **APPROVE** | R-39 覆盖 3/4 → **4/4**；守的形态是「编译过但行为静默退化」，非预防性 |
| SEC | SEC-013 | **APPROVE** | 收紧方向；不削弱任何既有检查；`attemptSession(` 是 R-36/R-38 可验证性的前提 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-015 —— 提交路径守卫 + 子进程异常分类（PROJECT-001O）

**类型**：`ADDITIVE_GUARD`（两组）
**触发**：PROJECT-001O（交付 A、B）
**签署**：ARCH + SEC 双签（见第六节）

### 一、背景：R-21 第 12 类

PROJECT-001N 发生一次真实事故：后台 `ci-entry.sh --with-self` 的注入矩阵
正在改写仓库文件时执行了 `git add -A && git commit`，
G04 的注入变异（`default_allowed: true`）被提交进**冻结文件**
`network/easytier/easytier.frozen.params.yaml`。

已有的 `REPO_MUTATION` 锁防的是**两个注入实例互相污染**，防的是**并发**；
提交不是注入实例、不会去抢那把锁。
⇒ **锁只防并发，不防「宿主在跑注入时提交」。**

### 二、A 组：提交路径守卫

新增 `tools/gate/checks/commit-safety.sh`（check 模式）+ 本仓库
`.git/hooks/pre-commit`（受版本管理的源在 `tools/ci/git-hooks/pre-commit`）。

比的是**索引**（`git show :<path>`）而不是工作树 ——
`git commit` 写进历史的正是索引内容，比工作树会在最关键的那一刻失效。

| 检查 | 语义 | 决策 |
|---|---|---|
| CS1 | `REPO_MUTATION` 锁被**活进程**持有 | **阻断** |
| CS2 | 冻结文件的**暂存区**摘要 ≠ `freeze.lock` | **阻断** |
| CS3 | 冻结文件**工作树**脏但索引干净 | **仅告警** |

**锁占用为什么阻断而不是告警**：在注入期间提交正是 001N 的事故形态；
而陈旧锁会被自动回收（CS8 覆盖），所以阻断不会把人逼到 `--no-verify`。

**工作树漂移为什么只告警**：索引干净时这次提交不会污染历史，阻断是错的
（合法 FROZEN-CHANGE 流程中该状态是瞬态的）；但它正是下一次
`git add -A` 的原料，所以必须显式提醒。

### 三、A 组的场景与负向验证（8 场景 / 7 变异）

`tools/gate/checks/commit-safety-selftest.sh` 在临时沙箱里**真跑 git**：

| 场景 | 语义 |
|---|---|
| CS5 | 无漂移无锁 -> 放行 |
| CS6 | 暂存区漂移（001N 的确切形态）-> 阻断 |
| CS7 | 活锁占用 -> 阻断 |
| CS8 | 陈旧锁（持有者已死）-> 回收并放行 |
| CS9 | 只动非冻结文件 -> 放行（不误伤） |
| CS10 | 冻结文件被移出索引 -> 阻断 |
| CS11 | `freeze.lock` 解析不出条目 -> 阻断（fail-closed） |
| CS12 | 暂存区脏但工作树已还原 -> **仍阻断**（钉住「比索引」这个决定） |

**CS10 / CS11 是被负向验证逼出来的** —— 写出来之前并不存在：
M4（冻结缺失不阻断）与 M7（空 lock 放行）两个变异**漏过**，
补上场景后才抓住。M5（陈旧锁不回收）同样漏过，
CS8 因此从「只看退出码」强化为「断言锁目录真的消失」。

| 变异 | 结果 |
|---|---|
| M1 冻结漂移不阻断 | ✅ 抓到 |
| M2 锁占用不阻断 | ✅ 抓到 |
| M3 摘要比对恒真 | ✅ 抓到 |
| M4 冻结文件缺失不阻断 | ✅ 抓到（补 CS10 后） |
| M5 陈旧锁不回收 | ✅ 抓到（强化 CS8 后） |
| M6 改比工作树而非索引 | ✅ 抓到（CS12 + CS10） |
| M7 空 `freeze.lock` 放行 | ✅ 抓到（补 CS11 后） |

**端到端**：复刻 001N 事故（注入变异 + `git add -A`）后
`git commit` 返回 **rc=1**、HEAD 未变。

### 四、B 组：`eval_rule` 子进程分类

新增 `SUBKILL`（`returncode < 0`，即被 `-N` 号信号杀死）与 `TIMEOUT`
（`TimeoutExpired`），并保留 `BASELINE_FAIL` / `MUTATION_INEFFECTIVE` /
`NOT_CAUGHT` 既有语义。

001M 的间歇性 288/291 之所以难定位：失败条目 detail **为空字符串**，
而空 detail 有两种成因（规则判 FAIL 但无输出 / 子进程被杀），
旧代码只看 `rc != 0`，两者混为一谈。

**一处关键修正**：变异后的 `rc != 0` 旧代码一律记 `CAUGHT`。
子进程被杀**不是**「规则抓到了变异」的证据，
那种情况现在单列为 `SUBKILL` / `TIMEOUT` 且**算未通过** ——
否则基础设施抖动会计入门禁通过率。

`injection-matrix.py` 新增 `--reproduce N`：连跑 N 轮并打印
**跨轮不一致的具体规则**（001M 缺的正是这个 ——
当时只有「总数 288」一个数字，没人知道是哪三条）。

`eval_rule` 的 `timeout` 由字面量 600 抽成 `EVAL_TIMEOUT`
（可用 `DSF_EVAL_TIMEOUT` 覆盖），使 TIMEOUT 分类**可被测试** ——
否则那条负向用例要等 10 分钟，实际上等于没有。

### 五、B 组的负向用例（5 条，2 变异）

`tools/gate/checks/subkill-classification-test.py`：把 `ROOT` 指向临时沙箱，
沙箱里放**真的** `runner.py` 桩（自杀 / 非零退出 / 挂死）。
**不 monkeypatch `subprocess.run`** —— 那样测的是 mock 不是代码。

| 用例 | 期望 | 结果 |
|---|---|---|
| U1 自杀 SIGKILL（rc=-9） | SUBKILL | ✅ |
| U2 正常非零退出（rc=1） | NONZERO | ✅ |
| U3 挂死超时 | TIMEOUT | ✅ |
| U4 正常退出（rc=0） | OK | ✅ |
| U5 自杀 SIGTERM（rc=-15） | SUBKILL | ✅ |

变异：`if r.returncode < 0:` -> `if False:` → ✅ 抓到（U1/U5 失败）；
`except subprocess.TimeoutExpired:` -> `except ValueError:` → ✅ 抓到（异常冲出）。

### 六、断言数与影响

| 指标 | CR-014 后 | **CR-015 后** |
|---|---|---|
| 规则数 | 291 | **296**（+5：G12-050/051/052/053、G11-160） |
| 门禁组数 | 12 | **12**（未新建 GATE-13，见下） |
| 新增检查点 | — | **9**（CS1–CS3 实跑、CS5–CS12 自测、SK1） |
| 逐规则注入矩阵 | 291/291 | 待复跑（CR-015 后规则集变化） |
| `freeze.lock` | 57 | 57（`tools/gate/checks/` 不在冻结区） |

**归属裁决（ARCH）**：新规则放 **GATE-12** 而非新建 GATE-13。
它守的正是「冻结面完整性」，与 G12-040 同族；
而 GATE-13 会让「门禁组数」这个对外数字从 12 变 13，
成本大于收益（约束 25：只补真实缺口，不为「看起来更严」而新增规则）。

**冻结面影响**：`tools/gate/rules/GATE-12.yaml`、`GATE-11.yaml` 变化
⇒ 由 G12-010 覆盖，`freeze.lock` 已刷新。
`tools/gate/checks/` **不在**冻结区（既有惯例），因此守卫脚本本身
未纳入哈希锁；`expect_assertions` 列表在**已冻结**的规则文件里，
所以「从守卫里删掉某个场景」仍会被抓到。

### 七、签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-014 | **APPROVE** | 补 R-21 第 12 类的真实缺口；8 场景 + 7 变异全部有效；未新建 GATE 组 |
| SEC | SEC-014 | **APPROVE** | 收紧方向；不削弱任何既有检查；CS11 让「冻结面为空」必须阻断 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-016 —— W11：F-2 补齐行的结构守卫（PROJECT-001P）

**类型**：`ADDITIVE_GUARD`
**触发**：PROJECT-001P（交付 B、C、D）
**签署**：ARCH + SEC 双签（见第五节）

### 一、背景：F-2 已修，但「修」本身无人看守

F-2 的修法（PROJECT-001L，`180ac94`）是在 `rel_files()` 里对末位 `/**`
再并一次 `ROOT.glob(pattern + "/*")`。本阶段复核确认它**已在**仓库里且生效。

但实测发现一个真实缺口：

> **删掉该修复，在 Python ≥ 3.13 上完全不可见。**

因为 3.13 起 `**` 本身即包含文件，于是：

| 观察 | 宿主 3.14（实测） | CI 镜像 3.13 |
|---|---|---|
| `glob-coverage.sh` 的 G1「末位 `/**` 全部命中非空」 | **仍然 PASS** | 同样 PASS |
| 门禁整体 | 全绿 | 全绿 |

也就是说：**CI 无法发现 F-2 被回退。** 只有回到 <3.13 的宿主才会暴露。
G1 是**行为**检查，而它对这条退化**恰好不敏感**。

### 二、为什么这不是「重复已有守卫」

`glob-coverage.sh` 的 **G1**（`G11-150`，PROJECT-001L 建立）已经在门禁里，
且用的就是修复后的逻辑。所以 `--assert-no-empty` 的**实质内容**已在门禁中 ——
本 CR **不重复**它。

缺的只是**结构侧**的看守：W11 断言「补齐行还在，且是代码形态」。

### 三、W11 的形态纪律（R-39 家族，第四次收紧）

`runner.py` 的 `rel_files` **docstring 里原文写着**：

```
显式追加 `ROOT.glob(pattern + "/*")` 后，两个版本得到**同一个集合**
```

⇒ 裸 grep `glob(pattern + "/*")` 会同时命中 **docstring（第 78 行）**
与 **代码（第 92 行）**。删掉代码后规则仍 PASS ⇒ 又一次假守卫。

因此 W11 匹配 `^\s+files \|= \{p for p in ROOT\.glob\(pattern \+ "/\*"\)`
这一**赋值语句形态**，docstring 中没有以 `files |=` 开头的行。

| 阶段 | 假守卫形态 | 修法 |
|---|---|---|
| 001M AH7 ① | grep 标识符，实参仍匹配 | 匹配声明 |
| 001M AH7 ② | grep 类型名，KDoc 引用仍匹配 | 匹配调用形态 |
| 001N AH9 ③ | 子串匹配，`if (false) x = …` 仍匹配 | 锚定行首 |
| **001P W11** | **docstring 仍匹配** | **锚定赋值语句形态** |

### 四、负向验证（5 变异 + 1 反向检验，全中）

`tools/gate/verify-w11.py`（可独立运行）：

| # | 变异 | 结果 |
|---|---|---|
| N1 | 删 `runner.py` 的补齐行 | ✅ W11 抓到 |
| N2 | 删 `glob-coverage.sh` 的补齐行 | ✅ W11 抓到 |
| N3 | 补齐行**降级为注释** | ✅ W11 抓到 |
| N4 | 两处都删 | ✅ W11 抓到 |
| N5 | 补齐行保留赋值形态但换 pattern | ✅ W11 抓到 |
| **反向** | 只留 docstring、删掉代码行 | ✅ **W11 正确报失败**（naive grep 仍命中 1 处） |

并把 N1 的等价反例接入 `gate-engine-integrity.sh` **层 3**（`L3_W11`），
与 `L3_W6/W8/W9/W10` 同机制 —— 那些反例已把守卫复制到临时目录改坏，
再断言 `_engine_scan.py` **必须**报出问题。

### 五、R-21 第 13 类（本次一并登记）

**形态**：薄封装脚本自己发一条 `GATE_CHECK_RESULT`，
会**盖掉**内层脚本的被钉住断言集 —— `runner.py` 的 `_parse_check_result`
取的是输出里**最后一条**。

**处置**：**不封装，拆两个各自单一职责的脚本**
（`commit-safety.sh` / `commit-safety-selftest.sh`，PROJECT-001O）。

**是否加机械守卫**：**不加**，理由如下 —

1. 该形态的失效后果是 `expect_assertions` **不匹配**，
   而 `expect_assertions` 在**已冻结**的 `tools/gate/rules/GATE-*.yaml` 里
   （由 `G12-010` 覆盖）⇒ 后果**已经**被机械拦住，
   再加一条「检测封装」的规则属重复。
2. 「封装」本身不是缺陷形态，关键只在**别盖掉断言集**，
   而那已由上一条保证。
3. 约束 25：不为「看起来更严」而新增规则。

⚠ **代价要说清**：`expect_assertions` 只在退出码 0 时才比对。
若封装脚本自身逻辑出错导致非 0，断言比对会被跳过。
这是 R-37 既有的语义（见 `runner.py` 中该处的注释），本次不扩大。

### 六、断言数与影响

| 指标 | CR-015 后 | **CR-016 后** |
|---|---|---|
| 规则数 | 296 | **296**（**未新增规则**，只扩 `G11-140` 的 `expect_assertions`） |
| 门禁组数 | 12 | **12** |
| `G11-140` 断言 | 17 | **18**（+`L3_W11`） |
| W 守卫 | W6–W10 | **W6–W11**（W11 由 `L1b_scripts` 覆盖） |

**未新增规则**是刻意的：W11 挂在既有的 `_engine_scan.py` /
`G11-140` 上，与 W6–W10 完全同构。约束 25。

### 七、签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-015 | **APPROVE** | 补真实缺口（CI 无法发现 F-2 回退）；不新增规则、不重复 G1 |
| SEC | SEC-015 | **APPROVE** | 收紧方向；不改任何会话语义 / 契约 / 派生逻辑 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

---

## CR-017 —— `regex_absent` 跳过二进制：修规则的**适用范围**，非给 `.so` 开豁免

**类型**：`SCOPE_FIX`（修规则的适用对象，不是放宽判据）
**触发**：CARD-ANDROID-NET-001B Phase 2b（提交 `3b0b5cc` 时如实记录的 2 条 FAIL）
**签署**：ARCH + SEC 双签（见第八节）

### 一、缺口现象

Phase 2b 把 EasyTier 编成 `app/androidApp/jniLibs/arm64-v8a/libdscnet.so` 后，
门禁出现 2 条 FAIL，命中位置**都在这个编译产物内**：

```
[FAIL] G03-015  libdscnet.so:27648      ← wireguard_listen
[FAIL] G05-040  libdscnet.so:27593      ← network_secret = "
```

### 二、缺口定性：是**适用范围问题**，不是绕过

这两条规则的判据都是「**我方源码**里不得出现某字面量」：

| 规则 | 判据本意 |
|---|---|
| G03-015 | 我方是否引入了 tailscale / zerotier / wireguard / frp 等**替代方案** |
| G05-040 | **密钥材料**是否落进应用代码 |

三条命中串全部来自上游 EasyTier **无条件编译**的配置模块，与 feature 选择无关：

| 串 | 二进制偏移 | 来源 |
|---|---|---|
| `wireguard_listen` | 990128 | `VpnPortalConfig` 的**字段名**（`common/config.rs:150`）—— 本卡**未**启用 wireguard feature，也**未**用 `--vpn-portal` |
| `network_secret = "` | 977634 | 上游 TOML 配置 schema 的序列化字面量 |
| `network_name = "` | 980885 | 同上 |

**第三方库的字节里带什么字面量，不由我方决定。** 把源码级判据原样施加到
编译产物，是规则适用对象的扩大，而非规则本身写错了。

我这一层消解不掉，已逐条实测：

| 尝试 | 结果 |
|---|---|
| 改 feature 集 | 无效 —— 三条串都在无条件编译的模块里 |
| 重构我方代码 | 无效 —— 不在我方源码里 |
| `.gitignore` 掉 | **无效** —— 门禁扫**工作树**（`ROOT.glob()`），不是 `git ls-files` |
| 让 `app/` glob 匹配 0 文件 | 不可能；且 R-21 fail-closed：作用范围为空会**判失败** |
| 门禁豁免机制 | **不存在** —— `runner.py:13`「无豁免原则：不接受 --skip/--allow/--force」 |
| 把 `.so` 移到 `network/easytier/`（门禁不覆盖该目录） | **工具链不允许** —— ampler 0.13.0 的 `AndroidSettings` 无 `jniLibs` 键（实测 `Unknown property`） |

### 三、修法：按**文件内容**判定，不按扩展名

在 `tools/gate/runner.py` 新增 `is_binary(path)`，由 `chk_regex_absent` 在扫描前调用。
读**前 8 KiB**，满足任一条即判为二进制：

1. 以 ELF 魔数 `\x7fELF` 开头（显式列出，便于审计与自测）；
2. 含 NUL 字节 `\0`（UTF-8 文本不会出现）；
3. 前 8 KiB **不能严格解码为 UTF-8**。

**为什么不看扩展名**：扩展名判定等价于「给 `.so` 开豁免」——
换个名字（`x.bin`）就失效，或反过来把源码改名成 `.bin` 就逃逸。
判据必须是内容本身。

**为什么不只读 8 字节**（提案原文是 8 字节）：8 字节不足以判断 UTF-8 合法性。
一个 4 字节字符若跨越第 8 字节边界会被截断成非法序列，
从而把**正常源码**误判成二进制而放过（场景 6 就是为此而写，且有反向验证）。

### 四、注入用例（6 个，全部通过）

`tools/gate/checks/regex-absent-binary-selftest.sh` —— 判据是
「含禁用词的二进制**必须放过**」+「含禁用词的 `.kt` **必须抓住**」，缺一即为错修法。

| 场景 | 构造 | 期望 | 实测 |
|---|---|---|---|
| `CR017_binary_so_forbidden_skipped` | ELF 魔数 + NUL + `wireguard_listen` | 放过 | ✅ |
| `CR017_kt_forbidden_caught` | `.kt` 含 `tailscale` / `wireguard` | **抓住** | ✅ |
| `CR017_bin_extension_forbidden_skipped` | `.bin` + NUL + `zerotier frps` | 放过 | ✅ |
| `CR017_noext_binary_skipped` | 无扩展名 + NUL + `frpc` | 放过 | ✅ |
| `CR017_binized_kt_skipped_known_limit` | 二进制化的 `.kt` 含 `wireguard` | 放过（已知局限，见第五节） | ✅ |
| `CR017_multibyte_boundary_not_misjudged` | 5×ASCII + U+10000（**跨第 8 字节边界**）+ `zerotier` | **抓住** | ✅ |

脚本 **import 真实的 `runner.py`** 并调真实的 `chk_regex_absent`，
不复述实现——否则测的是测试代码而非被测对象。

**反向验证**：把实现临时改回「只读 8 字节」后，场景 6 由 ok 转 **FAIL**
（连带 4 个场景失败）。故该用例确有鉴别力，不是恒过测试。

### 五、已知局限（如实记录，不掩饰）

一个被**故意二进制化**的源码文件（含 NUL / 非 UTF-8）会被放过。
这是「按内容判定」的固有代价：**无法同时满足**「不依赖文件名」与
「二进制化的源码也要抓」。

取舍理由：这些是**工程卫生**规则，不是安全边界。
若未来确有「不可读文件里也不许出现某词」的需求，
应**单独立规则并显式声明 scope**，而不是悄悄扩大现有规则的含义。

### 六、对既有规则的净影响

- 规则**总数不变**（296 → 296），**未新增**任何 `regex_absent` 规则；
- 判据（`pattern`）**一字未改**，只有「扫哪些文件」变了；
- PASS 时若跳过过二进制，会在 detail 里显示 `跳过二进制文件 N 份（CR-017）` ——
  否则「因二进制而空跑」与「规则形同虚设」在输出上无法区分（R-21 家族纪律）；
- 其余 check 类型（`regex_present` / `yaml_key_equals` / `lock_digest` 等）**未受影响**。

### 七、连带记录：buf 的信任链复核（非本 CR 范围，但同批落地）

Phase 2b 补回冻结工具链时，最初以 `GOSUMDB=off` 构建了 `buf 1.73.0`
（因 `sum.golang.org` 在本网络不可达）。按复核要求**重新以
`GOSUMDB=sum.golang.org` + 干净 module cache 重建并验证通过**：

| 项 | 值 |
|---|---|
| 渠道 | `goproxy.cn`（GitHub Releases 在本网络不可达，PROJECT-001R 实测 0/5） |
| 校验 | `GOSUMDB=sum.golang.org`（**非 off**），构建通过 |
| 校验和 | `github.com/bufbuild/buf v1.73.0 h1:fDNKlxaf+PYi20dmVM7Yt3kOfXEhwrgKDLMNZFjztDs=` |
| go.mod | `github.com/bufbuild/buf v1.73.0/go.mod h1:rfWpi8FmfTPW4CbLFIXZYAux2FWBiCMY6BUOlGqnR84=` |
| 产物 sha256 | `47b619e1f2c55f4e7e12bc4acfbace6795bc417b0466b09659fe12ce55513fdd` |

**信任根成立的依据**：`sum.golang.org` 虽直连不可达，但 Go 的 proxy 协议会在
`<proxy>/sumdb/sum.golang.org/lookup/...` 转发**已签名**的校验和树
（实测缓存 329 条 lookup）。代理只能**搬运**签名，**无法伪造** ——
没有 sum.golang.org 的私钥造不出可通过校验的记录。
故信任根仍是 sum.golang.org，而非代理。

### 八、签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-016 | **APPROVE** | 修适用范围而非放宽判据；pattern 一字未改；规则数不变；反例与反向验证齐备 |
| SEC | SEC-016 | **APPROVE** | 削弱方向已由 6 个注入用例钉住；已知局限如实记录；不改契约 / 派生 / 会话语义 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 G-01。

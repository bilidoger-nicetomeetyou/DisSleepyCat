# ADR 索引 — DisSleepyCat 框架

状态图例：`DRAFT`（待决策）→ `ACCEPTED`（已双签，进入冻结区）→ `SUPERSEDED`（被新 ADR 取代，**不得删除**）。

**ACCEPTED 的 ADR 进入冻结面**：修改必须新增 ADR 替代，并将原 ADR 标 `SUPERSEDED`，
不得直接编辑其决策段。签署记录见各文件末尾。

## 已签署（ACCEPTED）

| ADR | 标题 | 冻结面 | 签署 | 主要门禁 |
|---|---|---|---|---|
| [ADR-001](ADR-001-frontend-backend-split.md) | 前后端分离与薄前端 | F-01, F-09 | ARCH-001 ✔ SEC-001 ✔ | GATE-05 |
| [ADR-002](ADR-002-passive-pipeline.md) | 无感识别管道 | F-08, F-09 | ARCH-001 ✔ SEC-001 ✔ | GATE-06 |
| [ADR-003](ADR-003-peer-node-model.md) | 分布式节点模型 | 对等语义 | ARCH-001 ✔ SEC-001 ✔ | GATE-08 |
| [ADR-004](ADR-004-easytier-network.md) | EasyTier 网络底座 | F-10, F-11 | ARCH-001 ✔ SEC-001 ✔ | GATE-03/04 |
| [ADR-005](ADR-005-trust-chain.md) | 安全框架与信任链 | F-01..F-03, F-07 | ARCH-001 ✔ SEC-001 ✔ | GATE-01 |
| [ADR-006](ADR-006-account-uniqueness.md) | 账户唯一性与不可撤销 | F-04..F-06, F-19 | ARCH-001 ✔ SEC-001 ✔ | GATE-02 |
| [ADR-007](ADR-007-dialog-cross-verification.md) | 对话交叉验证 | F-15, F-16 | ARCH-001 ✔ SEC-001 ✔ | GATE-07 |
| [ADR-008](ADR-008-progressive-onboarding.md) | 渐进式无感注册 | F-18, F-08 | ARCH-001 ✔ SEC-001 ✔ | GATE-07/06 |
| [ADR-009](ADR-009-module-grading-account-independent.md) | 模块分级与账户非门槛 | F-12, F-16, F-17 | ARCH-001 ✔ SEC-001 ✔ | GATE-07/10 |
| [ADR-010](ADR-010-module-loading.md) | 模块加载机制 | F-13, F-14, F-20 | ARCH-001 ✔ SEC-001 ✔ | GATE-09/11 |
| [ADR-018](ADR-018-contract-source-location.md) | 契约源位置裁决（DECISION-001） | **F-21** | ARCH-001 ✔ SEC-001 ✔ | GATE-11 |

## 待决策（DRAFT）

| ADR | 标题 | 阻塞原因 | ARCH 建议 |
|---|---|---|---|
| [ADR-014](ADR-014-deidentification-key-destruction.md) | 去标识化 + 密钥销毁出口 | **R-07 法务未答复 L-01..L-12** | 有条件 ACCEPT，**不可在法务答复前签署** |
| [ADR-015](ADR-015-offline-l0-whitelist.md) | 断网 L0 本地降级白名单 | 无外部依赖 | **建议 ACCEPT**（3 条附加条件） |
| [ADR-016](ADR-016-ledger-checkpoint-folding.md) | 账本 checkpoint 折叠 | 无外部依赖 | **建议 ACCEPT + 分阶段**（P0 只做 SegmentCheckpoint） |
| [ADR-017](ADR-017-knowledge-factor-text-corpus.md) | 知识因子冻结文案库 | 需母语审校资源 | **建议 ACCEPT + 首批规模上限** |

## 预留编号

| 编号 | 主题 | 触发时机 |
|---|---|---|
| ADR-011 | 模型与阈值策略冻结（`ScorePolicy` 版本化） | PROJECT-006 前 |
| ADR-012 | 分布式账本冲突解决与见证策略细则（含能力租约） | PROJECT-012 前 |
| ADR-013 | 密钥轮换与凭据吊销（**设备级，非账户级**） | PROJECT-003 前 |
| ADR-019+ | 由后续演进占用；不得复用已占用编号 | — |

## 通用约定

- 每篇 ADR 结构固定为：**背景 / 决策（冻结条款）/ 理由 / 替代方案（被拒及原因）/ 影响 / 冻结与验证 / 关联**。
- 每篇 ADR 的"被拒替代方案"必须包含至少一条**安全捷径方案**并说明为何拒绝。
- ADR 不写实现细节，只写不可变语义。实现选择留给任务卡。
- 签署记录含 ARCH + SEC 双签；SEC 审查证据引用具体门禁编号与断言数。

## 计数器签名（治理追踪）

各 ADR 的 SEC 签署基于**机械安全审查证据**（对应门禁断言全通过）。
人类安全负责人的复核签字作为追踪项，见
`framework/docs/PROJECT-001B/03-risk-and-gates.md` §7 治理追踪项 G-01。

> 该追踪项**不阻塞冻结生效**：门禁已提供与人工复核同等的机械约束，
> 且计数器签名只确认结论、不引入新语义。但应尽早补签以完成治理闭环。
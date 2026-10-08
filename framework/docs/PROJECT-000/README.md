# PROJECT-000 — 固定框架启动（Framework Freeze Bootstrap）

| 项 | 值 |
|---|---|
| 项目 | PROJECT-000 |
| 阶段 | 固定框架冻结（第 0 阶段） |
| 状态 | DELIVERED — 待 ARCH 签署 |
| 交付类型 | 文档 + 接口契约草案（**零业务实现代码**） |
| 冻结基线 | `framework/freeze/FROZEN-FRAMEWORK.yaml` + `framework/freeze/freeze.lock` |
| 契约根 | `proto/`（12 个契约，1 主 + 11 依赖） |
| ADR | `framework/docs/adr/`（ADR-001 … ADR-010） |

---

## 1. 执行摘要

本阶段只做一件事：**把框架的"不可变边界"钉死，把"可扩展面"留出，把"接口"写成可冻结/可版本化/可签名的契约**，不写任何业务实现。

五条核心结论：

1. **前后端分离是硬边界，不是风格偏好。** Android 端被压缩为五类能力（显示、交互、采集、权限、前台服务）。前端 allowlist 写进冻结清单，并由静态门禁强制（ADR-001）。前端持有加密密封件的**搬运能力**，不持有**解释能力**。
2. **无感识别管道是单向五级、不可跳级。** 采集 → 传输 → 服务端推理 → 生物模板 → 账户。每一级都有输入/输出契约与 trace 贯通，任何"端侧直接出模板"的捷径都被契约层堵死（ADR-002）。
3. **没有中心。** 每个安装都是对等服务端节点，差异只通过 capability 表达；能力所有权唯一性由 witness ledger 仲裁，而非 last-write-wins（ADR-003）。
4. **网络底座唯一：EasyTier。** `10.144.144.0/24`、mTLS、加密隧道、NAT 穿透、**禁止默认 network-secret**。所有参数在 `network/easytier/easytier.frozen.params.yaml` 冻结（ADR-004）。
5. **不可撤销性反向抬高了注册质量门槛。** 因为账户"永久不可撤销、不可重注册"（ADR-006），低质量模板一旦写入就无法通过重注册修复，所以注册阈值必须**高且冻结**（ADR-008）。这是本轮推导出的最重要的一处非显然结论。

同时确立两条"缺席即契约"的负向约束，它们比正向约束更难被绕过：

- `account.proto` **没有** Create / Delete / Revoke / Unlink。
- `storage.proto` **没有** Update / Delete / Truncate / Tombstone。
- `dialog.proto` **没有** "show dialog" RPC；`auto_register.proto` **没有** Commit/Register RPC。

要绕开这些，就只能改契约 major 版本，而那需要并行迁移窗口与 ARCH 签署。

---

## 2. 12 条固定约束 → 落点矩阵

| # | 固定约束 | 落点 | 门禁 |
|---|---|---|---|
| 1 | 前后端分离，Android 只做显示/交互/采集/权限/前台服务 | ADR-001 | GATE-05 |
| 2 | 无感识别管道：采集→传输→推理→模板→账户 | ADR-002 | GATE-06 |
| 3 | 分布式节点模型：每装即服务端节点，对等，能力可注册 | ADR-003 | GATE-08 |
| 4 | 网络层固定 EasyTier：10.144.144.0/24、NAT 穿透、加密隧道、mTLS | ADR-004 | GATE-03 / GATE-04 |
| 5 | 安全框架：TEE/StrongBox 身份、模板加密、防重放、不可撤销、不可重注册 | ADR-005 | GATE-01 / GATE-02 |
| 6 | 模块加载：ModuleManifest + ModuleRegistry，模块可增减，接口冻结 | ADR-010 | GATE-09 |
| 7 | 账户唯一：模板→账户，每人唯一，分布式保存，永久不可撤销/不可重注册 | ADR-006 | GATE-02 / GATE-07 |
| 8 | 硬件不绑定账户 | ADR-005 + ADR-006（A5） | GATE-07 |
| 9 | 人脸不确定 → 对话交叉验证（人脸+声纹+知识+行为+活体，多轮消歧） | ADR-007 | GATE-07 |
| 10 | 首次启动只告知摄像头/麦克风并申请权限，之后全流程无感 | ADR-008 + `onboarding.proto` | GATE-07 |
| 11 | 账户不是使用前提；L0 无账户 / L1 降级 / L2 需账户 / L2+ 需实时验证 | ADR-009 | GATE-10 |
| 12 | 受限模块提示不得模态、不得打断 | ADR-009 + `account_state.proto` S3 | GATE-07 |

---

## 3. 交付物索引

```
framework/docs/PROJECT-000/README.md                  本文件（执行摘要 + 矩阵）
framework/docs/PROJECT-000/01-framework-boundary.md  固定框架边界：不可变 / 可扩展 / 冻结方式
framework/docs/PROJECT-000/02-module-grading.md      模块分级标准与 account_req 映射
framework/docs/PROJECT-000/03-easytier-topology.md   EasyTier 多设备测试拓扑与参数冻结清单
framework/docs/PROJECT-000/04-task-cards.md          任务卡拆分（PROJECT-001 … PROJECT-016）
framework/docs/PROJECT-000/05-risk-and-gates.md      风险登记册 + 门禁清单
framework/docs/PROJECT-000/06-repo-layout.md         文件树与仓库结构

framework/docs/adr/README.md                         ADR 索引与状态
framework/docs/adr/ADR-001-frontend-backend-split.md
framework/docs/adr/ADR-002-passive-pipeline.md
framework/docs/adr/ADR-003-peer-node-model.md
framework/docs/adr/ADR-004-easytier-network.md
framework/docs/adr/ADR-005-trust-chain.md
framework/docs/adr/ADR-006-account-uniqueness.md
framework/docs/adr/ADR-007-dialog-cross-verification.md
framework/docs/adr/ADR-008-progressive-onboarding.md
framework/docs/adr/ADR-009-module-grading-account-independent.md
framework/docs/adr/ADR-010-module-loading.md

proto/framework/v1/framework.proto                  基础契约（所有契约的公共 import）
proto/onboarding/v1/onboarding.proto
proto/capture/v1/capture.proto
proto/auto_register/v1/auto_register.proto
proto/account/v1/account.proto
proto/account_state/v1/account_state.proto
proto/identification/v1/identification.proto
proto/dialog/v1/dialog.proto
proto/module/v1/module.proto
proto/node_capability/v1/node_capability.proto
proto/storage/v1/storage.proto
proto/passive/v1/passive.proto

framework/freeze/FROZEN-FRAMEWORK.yaml              冻结清单（不可变轴 / 可扩展轴）
framework/freeze/freeze.lock                        文件哈希锁定（工具生成）
network/easytier/easytier.frozen.params.yaml        网络参数冻结值
tools/freeze/verify-freeze.sh                       冻结校验脚本（PROJECT-016 落地）
tools/gate/gate.sh                                  门禁流水线（PROJECT-016 落地）
```

---

## 4. 冻结方式（How freezing works）

三层叠加，单层都可绕过，三层同时存在才构成冻结：

| 层 | 机制 | 绕过代价 |
|---|---|---|
| L1 契约层 | proto `reserved` 保留字段号；破坏性变更必须新 major 包并行迁移 | 需要旧包与新包同时在线 |
| L2 哈希层 | `freeze.lock` 记录冻结文件的 sha256；CI 比对 | 需要篡改校验脚本本身（code review 可见） |
| L3 流程层 | 变更冻结文件必须提 `FROZEN-CHANGE` 记录 + ARCH 签署 | 需要流程越权 |

**为什么用"缺席即契约"**：API 的存在性本身就是一种能力声明。`account.proto` 里没有 `DeleteAccount`，就不存在"前端偷偷调删除"这条路径，也不需要在文档里写"请勿调用删除"。契约的**空缺**比注释更难被绕过，因为它是被编译器强制的。

---

## 5. 本阶段明确不做的事（Negative scope）

- 不实现任何推理、匹配、模板算法。
- 不实现账户业务逻辑（只有派生与幂等规则）。
- 不引入 Gradle/模块化改造（Kotlin Toolchain `module.yaml` 变更归 PROJECT-001/002）。
- 不生成 proto 代码（归 PROJECT-001，需先冻结 protoc/buf 版本）。
- 不写 EasyTier 二进制配置以外的部署脚本（归 PROJECT-004）。
- **不设计任何绕过安全框架的路径**，包括"调试后门"、"仅本地测试用明文模板"、"用默认 network-secret 快速联调"。最后一条即使只用于测试也禁止：测试密钥也必须走 PROJECT-004 的 per-deployment 生成流程。

---

## 6. 验收自检

| 验收标准 | 结论 |
|---|---|
| 覆盖全部 12 条固定约束 | 是，见 §2 矩阵 |
| 每个 ADR 有决策/理由/替代方案/影响 | 是，10 个 ADR 均含四段 |
| 每个接口有消息定义和服务定义 | 是，12 个契约均含 `message` 与 `service` |
| 每个任务卡可独立分配给 Agent | 是，16 张卡各自有 ID/背景/目标/接口/安全要求/验收/测试命令/禁止事项 |
| 风险可追踪，门禁可执行 | 是，风险 R-01…R-18 带 owner 角色与门禁号；门禁 GATE-01…GATE-12 带命令 |
| 不包含业务实现代码 | 是，本阶段仅新增 `.md` / `.proto` / `.yaml` / `.sh`（校验脚本占位） |
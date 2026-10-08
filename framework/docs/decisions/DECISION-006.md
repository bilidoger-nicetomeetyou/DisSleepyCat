# DECISION-006 应用备份策略最终裁决（D-01）

| 项 | 值 |
|---|---|
| 状态 | **ACCEPTED** |
| 裁决日期 | 2026-10-08 |
| 裁决人 | ARCH-005（总架构 Agent），授权来源 PROJECT-001F |
| 关联 | PROJECT-001E §2.3 待决项 1/2；ADR-005 §决策 1；ADR-006 F-05 |
| 影响 | `app/androidApp/src/AndroidManifest.xml`、`app/androidApp/res/xml/**` |
| 新增风险 | **R-33**（设备迁移通道的残余面） |

---

## 1. 问题

`app/androidApp/src/AndroidManifest.xml` 当前为 `android:allowBackup="true"`。

PROJECT-001E 将其列为待决项，因为它与两条已 ACCEPTED 的约束冲突：

| 约束 | 出处 | 冲突点 |
|---|---|---|
| 私钥材料永不出安全域 | ADR-005 §决策 1（`kek_binding: tee`，`private_key_export: forbidden`） | 系统备份会把应用私有目录（含密钥句柄、密封件、会话状态）导出 |
| 分布式保存 / 永久不可撤销 / 不可重注册 | ADR-006 F-05、FROZEN `account_irreversibility` | 账本与密封件的副本落在设备外的服务器，等于**账户数据的异地副本**由第三方托管 |

**必须裁决，不能继续搁置**：备份策略是安全模型的一部分，不是实现细节。

---

## 2. 裁决

> **D-01：`android:allowBackup` 由 `true` 改为 `false`，
> 并落地 `android:dataExtractionRules`（API 31+）显式禁止云备份与设备迁移。**

即**双保险**：`allowBackup=false` 是主防线；`dataExtractionRules` 是副防线——
即使日后有人把 `allowBackup` 改回 `true`，规则仍在。

### 2.1 `dataExtractionRules` 的实质

| 通道 | 值 | 理由 |
|---|---|---|
| `cloud-backup` | `disableIfNoEncryptionCapabilities: true` + **排除全部** | 不允许账户数据出设备 |
| `device-transfer` | **排除全部** | 见 §4.2 —— 这是 D-01 的**残余风险 R-33** |
| `device-root`（API 34+ 新增） | **排除全部** | 与上面同理 |

`exclude` 列出 `domain` 逐项排除，而不是依赖 `allowBackup` 兜底——
这样规则本身是可审计的，且在 `allowBackup` 被误改时仍然生效。

---

## 3. 理由

### 3.1 主理由：备份会把"账户副本"交给设备外的服务器

`allowBackup=true` 的直接后果是：应用私有目录进入 Google（或厂商）
备份通道。其中包含：

| 对象 | 泄露后果 |
|---|---|
| 密封件（`SealedBlob`：wrapped DEK + 密文 + AAD） | 与备份中的密钥材料组合即等于模板明文 |
| 账本条目（`AppendOnlyLedger` 的 payload digest、见证凭证） | 可用于跨设备关联同一 `account_id`（R-08 的变体） |
| 会话状态、capability 租约 | 能力快照泄漏 |

这三类都落在 ADR-005「私钥材料永不出安全域」与 ADR-006「分布式保存」的边界上。

### 3.2 「不可撤销」的语义要求数据不被复制到不可控位置

ADR-006 F-05 的技术基础是 append-only + 去标识化出口（R-07 段 8b）。
若账户数据可被系统备份到设备外，那么：

- 「不可重注册」依赖的 `account_id` 索引就有了**设备外的额外副本**；
- R-07 的去标识化（L-04/L-05 尚未答复）将更难保证——因为多了一份不在
  技术出口范围内的副本。

即：**备份能力会扩大 R-07 的处置面**，而 R-07 尚未关闭。

### 3.3 与 ADR-001（薄前端）一致

前端不应持有需要备份保护的状态。若某天确实需要保存用户偏好，
那是 L0/L1 的模块数据，走 ADR-010 的模块持久化路径，
而不是把整个应用私有目录交给系统备份。

### 3.4 替代方案为何不选

| 方案 | 内容 | 否决理由 |
|---|---|---|
| **S1 保持 true** | 依赖 `dataExtractionRules` 排除敏感目录 | 需要枚举所有敏感路径；**漏一个就失效**。而"漏"不可被门禁发现（清单在运行时不可审计）。S2 无此问题 |
| **S2 改为 false + 规则全排除** | 本裁决 | 规则冗余但**失败安全**：任一层失效，另一层仍在 |
| **S3 保持 true 且不写规则** | — | 直接冲突 ADR-005，无辩护空间 |
| **S4 保持 true 但记录为已知偏差** | 追加 ADR 承认偏差 | 「已知偏差」若无补偿控制，等于永久敞口。且 ADR-005 的 `private_key_export: forbidden` 是**枚举**，不是可协商条款 |

**S2 是唯一「失败安全」的选项**：两层独立防线，任何一层被误改都不会立即敞开。

---

## 4. 影响分析

### 4.1 正向影响

| 项 | 影响 |
|---|---|
| 账户数据面 | 不再有任何设备外副本（R-07 处置面收窄） |
| ADR-005 一致性 | `private_key_export: forbidden` 获得组件级支撑 |
| 门禁 | 可在后续卡为 `allowBackup=false` 加 GATE-05 规则（见 §6） |

### 4.2 残余风险 R-33（新增）

`android:allowBackup="false"` 的覆盖范围**依设备厂商而异**：

- Android 12+ 的 `D2D`（设备到设备传输）走**独立的迁移通道**，
  部分厂商实现**不遵循** `allowBackup`；
- 部分厂商的自带备份工具（换机助手等）读取应用私有目录，绕过平台机制。

**这不是 Android 应用能完全控制的**。因此：

| 缓解 | 措施 |
|---|---|
| 声明 | 记为 **R-33**（设备迁移通道的残余面） |
| 检测 | 后续卡可在 `onCreate` 检测 `Build` 迁移标记并降级（非模态） |
| 补偿 | 真正的补偿是**不做可备份的持久化**：密钥与账本不进应用私有目录 |

> **诚实标注**：本裁决消除了**平台声明层面**的敞口，
> 但无法消除厂商通道层面的残余面。完全闭合需要 §6 的第 2 条。

---

## 5. 落地清单

| # | 项 | 文件 |
|---|---|---|
| 1 | `android:allowBackup="false"` | `app/androidApp/src/AndroidManifest.xml` |
| 2 | `android:dataExtractionRules="@xml/data_extraction_rules"` | 同上 |
| 3 | `android:fullBackupContent="@xml/backup_rules"` | 同上（API ≤30 路径） |
| 4 | 规则：云备份 / 设备迁移 / 设备 root 全部排除 | `app/androidApp/res/xml/data_extraction_rules.xml` |
| 5 | 规则：API ≤30 备份全排除 | `app/androidApp/res/xml/backup_rules.xml` |

### 5.1 为什么同时写 `backup_rules`（API ≤30）

`dataExtractionRules` 仅 API 31+ 生效。API ≤30 走 `fullBackupContent`。
**只写前者会留下 API ≤30 的敞口**——而契约假设 minSdk ≥ 9。

---

## 6. 后续可加的门禁规则（未在本阶段落地）

| # | 规则 | 门禁 | 前置 |
|---|---|---|---|
| 1 | `allowBackup` 必须为 `false` | GATE-05 | 无（可立即加） |
| 2 | `dataExtractionRules` 必须全排除 | GATE-05 | 无（可立即加） |
| 3 | Android 私有目录不得存放长期密钥 | GATE-05 | 需先定"长期密钥"的可判定定义 |

**本阶段未落地**（F1/F2 同类纪律：门禁规则须与其前置一同落地，
且每条须有注入用例）。已登记为 PROJECT-005 后续批次。

---

## 7. 签署

| 角色 | 代号 | 结论 | 日期 |
|---|---|---|---|
| ARCH | ARCH-005 | **APPROVE** | 2026-10-08 |
| SEC | SEC-005 | **APPROVE** | 2026-10-08 |

SEC 审查依据：`allowBackup=true` 会使 ADR-005 §决策 1
（`private_key_export: forbidden`）在组件层面失效；
`dataExtractionRules` + `allowBackup=false` 是唯一「失败安全」的组合
（任一层被误改，另一层仍在）。残余面记为 R-33 并给出缓解路径。

计数器签名（人类安全负责人）：PENDING —— 见 G-01。

## 8. 变更规则

本决策进入冻结区。修改需新增 DECISION 并将本决策标 `SUPERSEDED`，
同时走 FROZEN-CHANGE（`AndroidManifest.xml` 不在 freeze.lock 覆盖范围，
但 `res/xml/**` 若后续加入则须同步）。

## 9. 关联

ADR-005（信任链）· ADR-006（账户唯一性 / F-05）· ADR-001（薄前端）· ADR-010（模块加载）·
DECISION-007 · `reports/PROJECT-017.md` §8 · `reports/PROJECT-001F.md` · 风险 R-33
# LEGAL-R07 — 法务审查问题清单

> **交付对象**：法务团队
> **提出方**：ARCH（PROJECT-001C）
> **关联风险**：R-07（不可撤销 vs 隐私删除权）
> **阻塞对象**：PROJECT-008 的 **8b 段**（去标识化实现）
> **不阻塞**：PROJECT-008 的 8a 段、PROJECT-012、其余全部卡
>
> ---
>
> ## 状态：**SUBMITTED**（2026-10-08，PROJECT-001E）
>
> | 项 | 值 |
> |---|---|
> | 提交时间 | 2026-10-08（PROJECT-001E G1） |
> | 提交方 | ARCH（总架构 Agent） |
> | 问题数 | 12（L-01..L-12） |
> | 关键问题 | **L-04**（保留索引是否仍属个人数据）、**L-05**（密钥销毁是否构成有效删除） |
> | 已答复 | **0 / 12** |
> | `R-07-STATUS.yaml` | `legal_input_received: false`（**未改动**） |
> | 门禁守卫 | GATE-12 **G11-102** 断言 `legal_input_received: false`；任何人改成 `true` 会 fail（已负向验证 N5） |
>
> ### 提交后仍然成立的约束
>
> | 约束 | 状态 |
> |---|---|
> | ADR-014 保持 DRAFT | ✅ 未变 |
> | PROJECT-008-8b 保持阻塞 | ✅ 未变 |
> | `ACCOUNT_DEIDENTIFIED` 不在 8a 枚举中出现 | ✅ 已由 `AccountSegment8aTest.testNoSegment8bContentPresent` **断言**（含"不得占用契约已分配的 id 6"） |
> | 8a 未实现任何 8b 内容 | ✅ PROJECT-001E 已完成 8a，`legal_input_received` 仍为 `false` |
>
> ### 关闭 R-07 的 8 步流程（不变）
>
> ```
> 1. LEGAL-R07 交付 L-01..L-12 逐条书面答复        <- 待法务
> 2. reports/LEGAL-R07.md 记录答复要点与结论      <- 待法务
> 3. 特别确认 L-04 与 L-05                        <- 待法务
> 4. ADR-014 依据答复转 ACCEPTED（或标记约束冲突） <- 待法务答复
> 5. 追加 FROZEN-CHANGE + ARCH/SEC 双签           <- 待第 4 步
> 6. R-07-STATUS.yaml: false -> true              <- 待第 5 步
> 7. refresh-lock.sh + gate.sh 全通过             <- 待第 6 步
> 8. 同步 GATE-12 的 R-07 断言规则（G11-102）      <- 待第 7 步
> ```
>
> ⚠ **若 L-04 要求销毁 `canonical_template_digest`**：那与约束 7（不可重注册）
> **正面冲突** —— digest 销毁后该身份可被重新注册。届时**不得**由工程单方妥协，
> 必须升级为 ARCH + 产品决策（用户明确的取舍），并新建 ADR 记录该取舍。

---

## 0. 需要法务回答的核心问题（一句话版）

本系统在技术上**不提供删除**，只提供**去标识化（销毁数据主密钥）**。
这个差异是否满足适用法域的数据主体删除权？

---

## 1. 技术现状（供评估，无需法务判断）

| 层 | 对象 | 处理 | 保留 |
|---|---|---|---|
| L1 数据主 | 模板 DEK、辅助数据密钥 | **销毁**（不可恢复） | 无 |
| L2 账本条目 | `LedgerEntry` | **保留**（append-only） | 是 |
| L3 身份索引 | `account_id`、`canonical_template_digest`、`TemplateCommitment` | **保留**（不可重分配） | 是 |

销毁 L1 后：账本条目仍在，但其密文的 DEK 已不存在 → 永久不可解密。
`account_id` 仍在 → 该身份**不能被任何人重新使用**，因为重新注册需要同一模板，
而模板已不可恢复。

**关键论证**：唯一性靠身份索引保证，不靠内容。因此"不可访问"足以满足删除权，
且不需要破坏 append-only。

**契约层证据**：
- `account.proto` 无 `DeleteAccount`/`RevokeAccount`/`UnlinkAccount`/`ResetAccount`
  （`tools/contract/rules/negative-contract.yaml`，104 项缺席契约，GATE-02 强制）
- `AccountState` 无 `REVOKED`/`DELETED`，新增终态 `ACCOUNT_DEIDENTIFIED`
- `PermanenceAttestation` 使"永久不可撤销"机器可验证
- `GetAccountDisclosure` 提供用户自查与导出

---

## 2. 必答问题（L-01..L-12）

### L-01 告知义务（最高优先级）

- [ ] 首启告知必须同时包含"不可撤销/不可重注册"与"可请求去标识化"两件事，是否可接受？
- [ ] 只说前者而略去后者，是否构成误导性告知？
- [ ] 告知必须在申请权限**之前**呈现，是否有强制顺序要求？

> 系统侧已冻结：`ConsentRecord.includes_irrevocability_notice = true`、
> `claims_revocable = false`（GATE-07 G07-063/064）。若法务要求增加第二段告知，
> 须并入**同一份**告知文档（不得新增弹窗，约束 10/12）。

### L-02 不可重注册的合法性

- [ ] "本身份永久不可被他人使用"条款，是否需要单独取得同意？
- [ ] 该条款是否构成不公平格式条款或显失公平条款？
- [ ] 是否需要在告知中明确"这不是可撤销的授权"？

> 系统侧：`account_id` 在 `ACCOUNT_DEIDENTIFIED` 后仍永久占位、不可重新分配
> （ADR-014 §4）。这是**加强**保护，不是削弱。

### L-03 数据主体访问权

- [ ] 去标识化后，主体行使访问权（GDPR Art.15）时应提供什么？
- [ ] "内容已不可解密"是否可作为完整答复？还是需要提供历史快照？
- [ ] 系统是否需要保留可供导出的"我持有哪些数据"能力？

> 系统侧：`GetAccountDisclosure` 已提供披露与导出引用。
> `DEIDENTIFIED` 状态下该接口应返回什么，需法务定义。

### L-04 保留索引是否仍属个人数据（**核心争议点**）

- [ ] 去标识化后保留的 `account_id`、`canonical_template_digest`、
      `TemplateCommitment`、账本条目骨架，是否仍构成个人数据？
- [ ] 若构成，是否意味着本系统无法完全满足删除权？
- [ ] 是否需要额外去标识化处理（例如 digest 本身也销毁）？

> **技术冲突点**：销毁 digest 会导致"该身份可被重新注册"，破坏约束 7 的不可重注册性。
> 若法务答复要求销毁 digest，则约束 7 与删除权发生**正面冲突**，
> 必须升级到 ARCH + 产品决策（需要用户明确的取舍），**不得由工程单方妥协**。

### L-05 密钥销毁是否构成有效删除

- [ ] 销毁数据主密钥（DEK）后，密文不可解密——是否满足删除权的"不可访问"要求？
- [ ] 不同法域判定是否一致（EU / CN / US-CA 等）？
- [ ] 是否要求销毁证明（attestation of destruction）？形式如何？

> 系统侧：`PermanenceAttestation` + 见证签名可作为销毁证明的技术基础。
> 销毁动作需 `WriteAuthorization` + 见证法定数。

### L-06 语言与呈现

- [ ] 告知语言有何要求？是否必须提供用户语言版本？
- [ ] 关键声明是否需要视觉强调？（注意：不得因此变成模态弹窗，约束 12）
- [ ] 多语言版本不一致时的处理规则？

### L-07 生物特征数据的特别规则

- [ ] 模板是否属于"生物识别数据"这类特殊类别数据？有额外处理要求吗？
- [ ] 不可撤销性是否与该类别的处理规则冲突？
- [ ] 是否需要额外同意（explicit consent）？

### L-08 派生与二次使用

- [ ] 识别、对话消歧（声纹、知识因子）的处理是否需要单独告知？
- [ ] 声纹仅会话内使用不入库，这一处理是否满足要求？

### L-09 保留期与其它数据

- [ ] 非身份性辅助数据（活体标定、噪声画像）的保留期如何规定？
- [ ] `RETENTION_KEY_DESTROY_AT_TTL`（TTL 到期销毁密钥、保留账本）是否符合要求？

### L-10 跨部署关联

- [ ] `K_framework` 盐使跨部署不可关联——这是否构成"目的限制"的良好实践？
- [ ] 用户是否有权要求"不可被关联"？系统如何证明已满足？

### L-11 审计与监管

- [ ] 不可撤销导致"用户投诉后无法删除"时，监管如何处理？
- [ ] 是否需要保留"已受理删除请求"的记录？该记录是否又构成个人数据？

### L-12 跨境与部署形态

- [ ] 分布式节点可能跨法域部署，数据处理者/控制者如何界定？
- [ ] EasyTier 组网的 P2P 特性是否影响合规评估？

---

## 3. 系统侧当前立场汇总

| 项 | 系统行为 | 契约落点 |
|---|---|---|
| 账户删除 | **不存在**（无 Delete/Revoke/Reset/Unlink RPC） | `negative-contract.yaml`，GATE-02 |
| 身份不可重分配 | 去标识化后 `account_id` 永久占位，拒绝 augmentation | ADR-014 §4 |
| 内容销毁 | 销毁 DEK/辅助数据密钥，密文永久不可解 | ADR-014 §2 |
| 账本条目 | **保留**（append-only），零删除 | GATE-02 G02-015..018 |
| 用户可见状态 | `ACCOUNT_DEIDENTIFIED`（**不是** DELETED） | `account_state.proto` |
| 永久性证明 | `PermanenceAttestation`，机器可验证 | `account.proto` |
| 用户自查 | `GetAccountDisclosure` + 导出引用 | `account.proto` |
| 告知一致性 | 首启一次，服务端签名下发，不可撤销声明在位 | GATE-07 G07-060..066 |

---

## 4. 阻塞与解除

```
ADR-014 (DRAFT)
   │
   ├─ 需要 L-01..L-12 的书面答复
   │
   ├─ 若 L-04 答复要求销毁 digest
   │     └─> 与约束 7（不可重注册）正面冲突
   │         └─> 升级到 ARCH + 产品决策，不得由工程单方妥协
   │             └─> 需新建 ADR 记录该取舍
   │
   └─ 在答复到位前:
         ADR-014 保持 DRAFT
         ACCOUNT_DEIDENTIFIED 已在契约中预留，实现由 PROJECT-008-8b 落地
         门禁 GATE-12 G11-102 断言 legal_input_received: false（棘轮）
         不得因 R-07 扩大阻塞范围到 8a 段
```

---

## 5. 交付要求与时限

请以**逐条书面**形式回复 L-01..L-12，并对 **L-04、L-05** 给出明确结论。
若某条无法立即答复，请标注"待定"并给出期望时间。

**L-04 与 L-05 未定之前**：
- ADR-014 不得转 ACCEPTED
- PROJECT-008-8b 不得上线
- 其余全部卡不受影响（不得因等待法务而扩大阻塞）

关闭 R-07 的流程见 `framework/freeze/R-07-STATUS.yaml`（8 步）。
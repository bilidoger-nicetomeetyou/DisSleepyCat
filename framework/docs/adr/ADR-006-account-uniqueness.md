# ADR-006 账户唯一性与不可撤销

| 字段 | 值 |
|---|---|
| 状态 | **ACCEPTED**|

## 背景

约束 7：生物模板 → 账户，每人唯一，分布式保存，永久不可撤销、不可重注册。这是全系统最强、也最容易被"善意优化"破坏的约束。它同时意味着：

- **没有纠错重置机制**。写坏了就是写坏了。
- **没有中心仲裁点**。唯一性必须在分布式条件下成立。
- **模板质量门槛必须极高**，因为低质量模板写入后无法通过重注册修复（这一点直接决定了 ADR-008 的阈值取向）。

## 决策（冻结条款）

### 6.1 派生函数（F-04）

```
canonical_template_digest = SHA-256( deterministic-v1( canonical_template_bundle ) )
account_id                = base64url( HMAC-SHA256( K_framework , canonical_template_digest ) )[0 .. 16 bytes ]
```

1. `K_framework` 是**冻结的框架级常量盐**，所有节点一致；参与派生但不可从任何节点导出（由框架构建注入 + 派生代码路径不泄露）。
2. `deterministic-v1` 遵循 `framework.proto` R6：字段号序、宽度固定、UTF-8、不省略默认值、无 map 顺序依赖。
3. 截断到 128 bit：碰撞概率对本场景（家庭/团队级节点规模）足够，同时避免长度成为标识符。
4. 派生**只依赖模板内容**，不依赖时间、地点、设备、网络、账户名、用户输入。

### 6.2 唯一性与写入路径（F-05, F-06）

1. **无 Create**：账户只能由框架内部从稳定模板派生（`auto_register` 的 `REGISTER_LINKED` 阶段）。
2. **无 Delete / Revoke / Unlink / Reset**：契约中不存在，枚举值永久 `reserved 100 to 199`。
3. **幂等 upsert**：所有写入是 `ResolveAccount` + `AugmentAccount`，语义为"以 `account_id` 为键合并"。同一模板重复处理不会产生第二账户。
4. **不可重注册**：不存在"重新开始"的路径。改善只能通过 `Augment`（增加/更新证据版本）。
5. **不可撤销的推论**：不能提供"清空我的数据"按钮。数据主体的删除权诉求必须走 ADR-014（去标识化 + 密钥销毁），且该出口不影响 `account_id` 的唯一性与账本完整性。

### 6.3 分布式保存（F-19）

1. 每个账本条目：`{ledger_key, seq, entry_digest, prev_entry_digest, payload, witnesses[], authorization}`。
2. **仅 append**：无更新、无删除、无截断、无墓碑。
3. **见证门槛**：≥ 2 个不同节点凭证签名即 settled；未 settled 的条目是建议性的，读取方不得据此做出不可逆决策。
4. **Merkle 摘要** + 定期 checkpoint：副本分歧是**可证明**的，不只是"感觉不对"。
5. **冲突解决**（首个见证优先）：对同一 `ledger_key`，`seq` 最小且被 ≥2 见证的条目为基线；后续 `Augment` 条目按 `seq` 排序合并。**禁止 last-write-wins**（否则网络分区恢复会双写）。细节留 ADR-012。
6. **无静默写入**：每次写入必须带 `WriteAuthorization`（`trace_id` + 策略引擎签发的令牌 + 签名 + 有效期），没有"客户端一句话就写账本"的路径。
7. **账本完整性优先于可用性**：账本不可用时，对应账户进入 `ACCOUNT_RECONCILING`，功能按 ADR-009 降级，**不静默新建账户**。

### 6.4 硬件不绑定（F-07）

1. 账户与模板结构中无硬件字段。
2. `node_id` 只出现在审计：`AccountLedgerEntry.witnesses`、`RegisterState.sample_provenance_node_ids`（标注"仅审计"）。
3. 换设备 → 新节点承担副本 → 账户身份不变。

## 理由

- **派生函数而非中心分配**：唯一性必须在无中心条件下成立。内容派生天然幂等：同一模板永远得到同一 `account_id`。
- **HMAC 而非裸 SHA**：裸 SHA 会泄漏"模板内容相同"这一事实（可跨部署做关联分析）；HMAC 用框架盐使攻击者无法离线关联。
- **append-only 是不可撤销的技术基础**：没有删除路径，"不可撤销"才是可验证的，而不只是政策声明。
- **见证门槛 ≥ 2**：单节点签名无法区分"真实写入"与"该节点被攻陷"。
- **授权令牌 + trace**：把"写入"绑定到管道阶段，防止出现无来源的账本条目。

## 替代方案（被拒）

| 方案 | 拒绝原因 |
|---|---|
| **用户名/邮箱/手机号注册** | 引入用户可重复持有的凭据 → 可重注册、可冒用、可撤销。与约束 7 冲突。 |
| **中心数据库分配 account_id** | 单点；且中心可被篡改而无法证伪。 |
| **裸 SHA-256(模板) 作 id** | 跨部署可关联分析（隐私侧信道）。 |
| **首次写入者获胜（first-write-wins，无需见证）** | 单节点被攻陷即可创建/抢占身份。 |
| **last-write-wins（CRDT LWW）** | 分区恢复后双写，账户身份分叉。 |
| **允许删除 + 允许重新注册（"再来一次"）** | 直接违反约束 7，且会让所有质量阈值失去约束力。 |
| **账户绑定设备（硬件作为归属）** | 违反约束 8；换设备即失去账户。 |
| **模板明文放中心便于比对** | 最大泄漏面；且违反 ADR-005。 |
| **软删除（tombstone）以便"忘记"** | tombstone 本身就是"曾经存在"的记录；且是删除路径的一种。 |

## 影响

**正面**
- 唯一性可离线验证：任何节点都能独立算出 `account_id` 并核对账本。
- 无中心单点；账户不依赖任何单设备在线。
- 审计链完整可回放。

**负面 / 代价**
- 用户没有"注销"功能，这是刻意的产品级取舍，必须在首启告知中如实说明（ADR-008）。
- 无法修正写错的账户 → 阈值必须保守（ADR-008 高门槛）。
- 派生函数里 `K_framework` 的保护成为关键：泄露它会让攻击者能离线枚举/关联。需纳入密钥管理（PROJECT-003 范围）。
- 账本只增不减 → 存储随时间增长，需要归档策略（归档也必须是 append-only 的 checkpoint 压缩，且不删数据）。
- 冲突解决实现复杂，"最终一致"阶段的功能语义必须明确定义。

**风险**
- 与隐私法规的删除权冲突 → R-07，必须有 ADR-014 出口（去标识化 + 密钥销毁，不删账本）。
- `K_framework` 泄露 → R-08，需构建期注入 + 不出现在产物中的策略。
- 弱网下长时间 `RECONCILING` → 用户侧必须表现为"降级"而非"失败"（ADR-009）。
- 模板派生不稳定（跨设备编码差异导致 digest 不同）→ 必须冻结 `deterministic-v1` 并有跨节点一致性测试（PROJECT-012）。

## 冻结与验证

- 冻结面：F-04（派生函数）、F-05（无撤销）、F-06（无重注册）、F-19（append-only）、F-07（无硬件字段）。
- 验证：
  - `tools/gate/gate-account-id.sh`：从契约与代码提取派生函数，与冻结规范逐字符比对；任何改动即 fail。
  - `tools/gate/gate-no-delete-path.sh`：扫描 `account.proto`/`storage.proto`/服务端存储实现，禁止 update/delete/truncate/compact 路径。
  - `tools/gate/gate-no-hardware-binding.sh`：`Account`/`TemplateBundle` 消息字段中不得出现 `node_id`/`device_id`/`hardware`（审计字段在明确标注的独立字段中）。
  - `tools/gate/gate-witness-threshold.sh`：settled 判定阈值必须是 ≥2 且不可配置为 1。
  - 一致性测试：`deterministic-v1` 跨节点 fixture 哈希一致（PROJECT-012）。

## 关联

ADR-002 · ADR-005 · ADR-008 · ADR-009 · ADR-014（预留）· 任务卡 PROJECT-008、PROJECT-012

---

## 签署记录（PROJECT-001B）

| 角色 | 代号 | 结论 | 日期 |
|---|---|---|---|
| ARCH | ARCH-001 | **APPROVE** | 2026-10-08 |
| SEC | SEC-001 | **APPROVE** | 2026-10-08 |

- **覆盖冻结面**：F-04..F-06, F-19
- **SEC 安全审查证据**：GATE-02(34) 派生/104项缺席契约/见证≥2/fixture
- **状态**：DRAFT → **ACCEPTED**（2026-10-08）

**签署效力**：本 ADR 自签署起进入冻结区。
修改必须新增 ADR 替代本 ADR，并将本 ADR 标记 `SUPERSEDED`；**不得直接编辑决策段**。
计数器签名（人类安全负责人）见 `framework/docs/PROJECT-001B/03-risk-and-gates.md` §7 治理追踪项 G-01。

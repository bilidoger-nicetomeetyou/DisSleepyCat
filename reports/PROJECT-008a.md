# PROJECT-008a 报告：账户派生 / 幂等 upsert / 见证仲裁（分段 8a）

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER |
| 授权 | PROJECT-001E 启动 8a（U-3），2026-10-08 由 CR-006 放行 |
| 结论 | **§7 验收 5 条全部通过**；**8b 零内容** |

---

## 1. 8a 与 8b 的边界

| | 8a（本卡，**已完成**） | 8b（**未实现**，R-07 阻塞） |
|---|---|---|
| 做什么 | 从模板解析/增强 `account_id`；幂等 upsert；见证仲裁 | 去标识化、`ACCOUNT_DEIDENTIFIED` |
| 状态机 | `ACCOUNT_ABSENT`/`PROVISIONAL`/`READY`/`DEGRADED` | `ACCOUNT_DEIDENTIFIED` |
| 密钥 | 不涉及 | 数据主密钥销毁（ADR-014） |
| RPC | — | `GetAccountDisclosure` |

**本文件不含 8b 任何内容。** 这不是遗漏，是
`R-07-STATUS.yaml` 的 `legal_input_received == false` 的强制边界。

`R-07-STATUS.yaml` 本次**未被触碰**，G11-102 保持原断言。
负向验证 N5（PROJECT-001D）已证明：任何人把 `legal_input_received` 改成 `true`
而未走 8 步流程，GATE-12 会 fail——**8b 无法被静默放行**。

---

## 2. §7 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 派生与 PROJECT-012 fixture 一致 | ✅ **通过** | 12 条可派生向量逐条比对 digest + account_id |
| 2 | 幂等 upsert 重复调用不产生新账户 | ✅ **通过** | 重复 5 次：id 稳定、seq 稳定、账本条目数不变 |
| 3 | 见证仲裁 first-settled-wins，禁 last-write-wins | ✅ **通过** | 含"为什么 last-write-wins 会丢见证"的演示测试 |
| 4 | 反射断言无 Delete/Update/Truncate/Tombstone | ✅ **通过** | 13 个禁用方法名 × 3 个类 |
| 5 | 无 8b 相关内容 | ✅ **通过** | 枚举 / 方法名 / 类名 / 契约 id 四层断言 |

---

## 3. 验收 1：派生与 PROJECT-012 一致

```kotlin
@Test
fun testDerivationMatchesProject012Fixtures() {
    // 遍历 PROJECT-012 的全部 fixture
    for (doc in docs) for (case in doc.cases.filterIsInstance<FixtureCase.Ok>()) {
        val resolved = resolver.resolve(case.bundle!!)
        assertEquals(case.digestHex, hex(resolved.canonicalTemplateDigest))
        assertEquals(case.accountId, resolved.accountId)
    }
    assertTrue(checked >= 12)
}
```

**这条测试的价值**：若有人日后"顺手"在 8a 里重写一遍派生逻辑，
这里会立刻失败。

**实现方式是复用而非复制**：`AccountResolver` 直接调用
PROJECT-012 的 `AccountIdDerivation` / `DeterministicV1`。
理由：派生逻辑只有一份实现才能保证 `account_id` 在所有节点上相同——
这是 R-10 的核心教训。

### 3.1 被拒输入不得留下账户

```kotlin
@Test
fun testResolveRejectsSpecViolationAndDoesNotCreateAccount() {
    assertFailsWith<SpecViolation> { resolver.resolve(TemplateBundle(emptyList())) }
    assertEquals(0, svc.totalLedgerEntries())      // 零账本条目
    assertTrue(svc.knownAccountIds().isEmpty())     // 零账户
}
```

「接受一个规范未定义的输入」等同于「定义了它自己的行为」——
因此拒绝路径必须**不留任何痕迹**。

---

## 4. 验收 2：幂等 upsert

### 4.1 幂等的精确定义

契约 `account.proto`：`write_semantics = idempotent_upsert_by_account_id`。

幂等键是 **`(store_class, ledger_key, account_id)`**，不是 `account_id` 单独：
同一账户的模板与账户账本是两条不同的 store class，必须分别去重。

`testIdempotentUpsertIndexKeyIncludesStoreClass` 锁定该行为：
`STORE_ACCOUNT_LEDGER` 与 `STORE_CAPABILITY` 各自首次都追加，
但同一 store class 内重复（**即使 payload 不同**）必须幂等。

### 4.2 为什么去重键不能用 payload 哈希

用 payload 哈希去重会在 augment 后失效（内容变了 → 哈希变了 → 再次写入），
从而**允许**对同一账户重复写模板。

F-19 要求 append-only，因此去重键必须是**身份**（`account_id`）而不是**内容**。

### 4.3 增加见证不得触发重写

```kotlin
val (_, first) = svc.resolveAndUpsert(bundle, listOf("n1"))
val (_, second) = svc.resolveAndUpsert(bundle, listOf("n1", "n2", "n3"))
assertFalse(second.appended, "增加见证不得触发重写（会稀释见证门槛 T3）")
```

重写会让同一事实在账本里出现两次，稀释见证门槛。

---

## 5. 本阶段抓到的真实缺陷：幂等 upsert 的 seq 不稳定

### 5.1 缺陷

初版实现在幂等命中时用
`ledger.read(accountId).maxOf { it.seq }` **重算** seq。

但 `AppendOnlyLedger` 的 seq 是**按 `ledger_key` 递增**、**不区分 `store_class`** 的：

```
STORE_TEMPLATE        -> seq 0
STORE_ACCOUNT_LEDGER  -> seq 1     <- 幂等键命中，返回 1   ✓ 正确
STORE_CAPABILITY      -> seq 2
STORE_ACCOUNT_LEDGER  -> 再 upsert，重算得 max = 2         ✗ 同一个 upsert 报了不同的 seq
```

**这直接违反幂等语义**——调用方无法判断"这次是不是同一笔"。

### 5.2 修复

seq 在**写入时**记入索引，命中时原样返回：

```kotlin
private data class Indexed(val account: ResolvedAccount, val entrySeq: Long, val settled: Boolean)
private val accountIndex = HashMap<Pair<StoreClass, String>, Indexed>()
```

### 5.3 这为什么值得记

这是 PROJECT-001D 确立的方法论的又一次兑现：
**没有独立第二实现 / 第二视角时，缺陷不会暴露。**

- 单次调用看不出问题（seq 恰好等于 max）；
- 只有"同一 upsert 两次、且中间有别的 store class 写入"这一序列才会暴露。

---

## 6. 验收 3：见证仲裁

### 6.1 first-settled-wins

```
seq=0  单见证（未结算）
seq=1  双见证（已结算）   <- 基线
seq=2  双见证（已结算，更"新"）
```

基线必须是 **seq 最小的已结算条目**（seq=1）。
若取最大 seq（last-write-wins），就是 seq=2。

### 6.2 为什么禁 last-write-wins（演示测试）

```kotlin
@Test
fun testLastWriteWinsWouldBeWrongBecauseItDropsWitnesses() {
    val first = ledger.append(..., listOf("n1"), ...)     // 分区期间的单方写入，未结算
    val later = ledger.append(..., listOf("n2", "n3"), ...)
    val baseline = ledger.resolveBaseline("acct-y")!!     // = later
    // last-write-wins 会直接选 seq 最大者 => 早期分区的见证被静默丢弃
    // 但早期条目仍在账本内可见（可对账），这是与 last-write-wins 的关键差别
    assertEquals(2, ledger.read("acct-y", settledOnly = false).size)
}
```

分区恢复时两副本各自 append 会产生两个 owner、双写。
last-write-wins 会静默丢弃其中一个的见证（T5）；
first-settled-wins 让分歧**保持在账本内可见**，而不是在仲裁时消失。

### 6.3 冲突必须可观测

`ArbitrationResult.competingSeqs` 非空表示**存在真实冲突**（同一 seq 不同内容）。
这不是错误，而是必须上报的事实——静默选一个就是 last-write-wins。

```kotlin
val hasConflict: Boolean get() = competingSeqs.isNotEmpty()
```

---

## 7. 验收 4：反射断言无变异/删除表面

对 3 个类（`AccountLedgerService`、`AccountResolver`、`AppendOnlyLedger`）
断言 13 个禁用方法名全部不存在：

```
delete  remove  update  truncate  tombstone  compact
purge   erase   destroy unlink    reset      revoke
```

外加 `AppendOnlyLedger.FOLDING_IMPLEMENTED == false`（ADR-016 P0）。

**理由**：不可撤销性如果只写在政策文档里，它就只是政策。
必须在**类型层面**无路可走。

---

## 8. 验收 5：无 8b 内容（四层断言）

| 层 | 断言 |
|---|---|
| 枚举 | `AccountState.entries` 无 `ACCOUNT_DEIDENTIFIED` |
| **契约 id** | `AccountState.byId(6) == null` —— **不得占用契约已分配给 8b 的 id 6**，否则未来 8b 上线会与已发布值冲突 |
| 方法名 | `AccountLedgerService` 方法名不含 `disclosure` / `deidentif` / `destroykey` |
| 类名 | 8a 类名不含 `Deidentif` / `Disclosure` / `Destroy` |

枚举大小恰为 5（契约 6 态减去 8b 那一态）。

---

## 9. augment 不改 `account_id`（F-04/F-05 核心）

```
初始模板集合（identity anchor）→ account_id    ← 只有这里派生
augment（追加模态模板）        → 只增模板数，不改 id
```

### 9.1 理由

若 augment 改变 `account_id`，那么"账户增强"就等于"换账户"——
而账户不可撤销、不可重注册，没有任何 `merge` / `unlink` / `reset` 能把两个 id 合回去。
用户每加一个模态就换一次身份，是**永久损坏**。

### 9.2 实现

```kotlin
val anchorDigest = AccountIdDerivation.canonicalTemplateDigest(anchor)
val accountId = AccountIdDerivation.accountId(anchorDigest, frameworkKey)
```

`anchor` 是账户**首次确立**的规范集合，存于 `anchors[accountId]`。
`augment` 只用 `anchor` 派生 id，从不用当前模板集合。

### 9.3 测试

| 测试 | 断言 |
|---|---|
| `testAugmentDoesNotChangeAccountId` | id 不变，模板数 1→2 |
| `testAugmentRejectsTemplateIdCollision` | 同一 `template_id` 再加 → 抛异常（append-only 不得覆盖） |
| `testAugmentWithoutAnchorFails` | 无 anchor → 抛异常 |

### 9.4 FIX-001 的延续

`TemplateRecord` 在**类型层面**无 `version` 字段——
augment 会递增 `record_version`，若参与派生则每次增强都 fork 身份。

---

## 10. `K_framework` 的处理（约束 6）

```kotlin
init {
    if (frameworkKey.size != KEY_LENGTH) throw SpecViolation.keyLength(...)
    require(nonProductionLabel.isNotBlank()) {
        "framework key 必须带显式标注（NON_PRODUCTION 或 provider id），防止生产 salt 被硬编码后无痕通过"
    }
}
```

| 测试 | 断言 |
|---|---|
| `testResolverRejectsUnlabelledFrameworkKey` | 空标注 / 空白标注 → 拒绝构造 |
| `testResolverRejectsWrongKeyLength` | 16B / 64B → `SpecViolation` |
| `testNonProductionKeyIsTheOnlyKeyUsedInTests` | 测试 key 必带 `NON_PRODUCTION` 标注；`assertNoEmbeddedProductionKey("hardcoded-salt")` 抛异常 |

`assertNoEmbeddedProductionKey` **不是安全边界**（硬编码的东西本来就在代码里），
而是**早期失败**：让"忘记用环境注入"在第一次调用时就炸，
而不是部署后才发现。

---

## 11. R-29 约束的落地（C2）

| 措施 | 位置 |
|---|---|
| 代码类注释标注 | `ShamirSharding` 类头（PROJECT-001D） |
| 状态文件记录 | `R-10-STATUS.yaml` `residual_risks` → `- id: R-29` |
| 门禁断言 | GATE-12 **G11-109** 断言该记录在位 |
| **8a 侧额外断言** | `testShamirStillCarriesR29Warning`：反射断言 `AccountLedgerService` 字段名不含 `shard` / `secret` |

**8a 完全不使用 Shamir 分片任何真实秘密。**
最后一条断言防止后续有人把分片字段塞进账户服务。

---

## 12. 遵守的约束

| 约束 | 证据 |
|---|---|
| 不实现 8b 任何内容 | 四层断言（§8） |
| 不实现 Fold/Compact | `FOLDING_IMPLEMENTED = false` + 反射断言 |
| 不实现 Delete/Update/Truncate/Tombstone | 13 个方法名 × 3 个类 |
| 不持有 `K_framework` 生产值 | 强制标注 + 长度校验（§10） |
| 不用 `template_id` 参与派生/排序 | 复用 PROJECT-012 编码器 + `assertNoTemplateIdLeak` |
| R-29 未闭环前不保护真实秘密 | 四重记录（§11） |
| 不设计静默写账户路径 | 需见证（settled 需 ≥2 个不同节点）；`WriteAuthorization` 6 项测试仍绿 |

---

## 13. 关联

ADR-006（账户唯一性）· ADR-016（折叠 P0）· ADR-005（见证/通道绑定）·
`proto/account/v1/account.proto` · `proto/account_state/v1/account_state.proto` ·
`proto/storage/v1/storage.proto` · `framework/freeze/R-10-STATUS.yaml` ·
`framework/freeze/R-07-STATUS.yaml` · FIX-001 · FIX-002 ·
风险 R-01 / R-03 / R-29 · `reports/PROJECT-012.md` · `reports/PROJECT-001E.md`
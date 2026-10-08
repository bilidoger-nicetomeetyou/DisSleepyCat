# PROJECT-007 报告：账户注册状态机

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER / 账户生命周期 |
| 授权 | PROJECT-001G：范围限 `server/src/registration/**` |
| 依赖 | PROJECT-008a 的账户派生与幂等 upsert |
| 结论 | **验收 5 条全部通过** |

---

## 1. 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 状态机相变表完整，无死状态 | ✅ | 契约 `:47-56` **逐条**比对；14 条边；6 态无死状态 |
| 2 | 非法相变记审计后拒绝 | ✅ | `testIllegalTransitionAuditedThenRejected` |
| 3 | 8b 零内容四层断言 | ✅ | 状态枚举 / 原因枚举 / 相变表边 / 类名方法名 |
| 4 | 与 PROJECT-013 分级决策表一致 | ✅ | 逐格比对 |
| 5 | 与 PROJECT-015 干跑一致 | ✅ | 同一编码器 → 同一 `account_id` |

---

## 2. 契约相变表的逐条落地

契约 `account_state.proto:47-56`：

| from | to | 本实现 | ✓ |
|---|---|---|---|
| `ABSENT` | `PROVISIONAL` | ✅ | ✅ |
| `PROVISIONAL` | `READY \| DEGRADED \| ABSENT` | ✅ | ✅ |
| `READY` | `DEGRADED \| RECONCILING` | ✅ | ✅ |
| `DEGRADED` | `READY \| RECONCILING \| PROVISIONAL` | ✅ | ✅ |
| `RECONCILING` | `READY \| DEGRADED \| ABSENT` | ✅ | ✅ |
| 任意 | `DEIDENTIFIED` | ⛔ **8b 未实现** | — |
| **禁止** `READY` → `ABSENT` | F-05 账户不可撤销 | ✅ 显式列为禁止 | ✅ |

**边数 14**：契约 17 条减去 3 条 `DEIDENTIFIED` 边。
另外 `UNKNOWN -> {ABSENT, PROVISIONAL}` 2 条是本表新增（`UNKNOWN` 是初始态）。

---

## 3. 三条设计要点

### 3.1 非法相变**拒绝并记审计**，不抛异常

契约 S2：「合法相变表在下方显式冻结；非法相变一律**拒绝并记审计**。」

注意契约用的是"拒绝"而非"抛异常"。因此默认行为是返回 `false`——
因为相变事件来自**外部输入**（网络消息、反熵对账），
抛异常会让一个恶意或错误的消息打崩处理循环。

另提供 `requireTransition()` 供**服务端内部编排**使用（假定该相变必然合法，失败即抛）。

### 3.2 被拒绝的相变**不消耗** `state_version`

契约 S6：状态推送带 `state_version` 供客户端**丢弃陈旧更新**。

若被拒绝的相变也递增版本号，就会凭空产生**版本空洞**——
客户端看到 `v7 → v9` 时无法判断中间发生了什么。

因此版本号**只在被接受的相变时递增**。

### 3.3 F-05 二次守卫

`READY -> ABSENT` 既是表外边（不合法），又显式列入
`FORBIDDEN_TRANSITIONS`。`tryTransition` 内做了**双重检查**——
即使将来有人误改了相变表，该边仍必须失败。

---

## 4. 8b 零内容：四层断言

| 层 | 断言 |
|---|---|
| 1 状态枚举 | 无含 `DEIDENTIF` 的名；`byId(6) == null`（不得占用契约 id 6） |
| 2 原因枚举 | 无含 `DEIDENTIF` 的名；`byId(7) == null`（不得占用 `CAUSE_DEIDENTIFICATION` 的 id 7） |
| 3 相变表 | 恰 14 条边，**无一条**指向 8b 终态 |
| 4 类名/方法名 | 无 `Deidentif` / `Disclosure` / `Destroy`；方法名无 `deidentif`/`disclosure`/`destroykey`/`purge` |

> **独立佐证**：PROJECT-001G 的负向验证中向契约注入第二个
> `ACCOUNT_DEIDENTIFIED = 6` 时，**protoc 自身**报
> `"ACCOUNT_DEIDENTIFIED" is already defined` —— 确认契约已在 `:37` 使用该 id 6。

---

## 5. 状态 → 可用性投影

| 状态 | `AccountAvailability` | 理由 |
|---|---|---|
| `UNKNOWN` / `ABSENT` | `ABSENT` | — |
| `PROVISIONAL` | `PROVISIONAL` | 候选模板形成中 |
| `READY` | `READY` | — |
| `DEGRADED` | `DEGRADED` | 低于完整使用门槛 |
| **`RECONCILING`** | **`DEGRADED`** | 契约 `:38`：「明确**不是**面向用户的错误状态」 |

`RECONCILING -> DEGRADED` 的后果：**对账期间 L0 仍完整可用**（账户非门槛 F-17）。

投影**委托**给 PROJECT-013 的 `TierAvailability`，本类不复制决策表
（两处实现必然漂移）。

---

## 6. 与 PROJECT-008a 的协同

| 项 | 结果 |
|---|---|
| 同一 `account_id` | ✅ 共用 PROJECT-012 编码器，`testConsistentWithDryRun` 断言与干跑相同 |
| 幂等重放不改状态 | ✅ `testIdempotentReRegisterDoesNotChangeState` |
| 被拒输入不改状态 | ✅ `testRejectedBundleLeavesNoStateChange` |
| `AccountState` 对齐 | ✅ `RECONCILING` 在 8a 视图下并入 `ACCOUNT_DEGRADED` |

---

## 7. 完整生命周期

```
UNKNOWN --(TEMPLATE_LINKED)--> PROVISIONAL
PROVISIONAL --(TEMPLATE_LINKED)--> READY
READY --(QUALITY_FALLEN)--> DEGRADED
DEGRADED --(AUGMENT_IMPROVED)--> PROVISIONAL     契约允许
DEGRADED --(RECOVERY_RECOVERED)--> READY
READY --(WITNESS_CONFLICT)--> RECONCILING
RECONCILING --(REPLICA_CAUGHT_UP)--> READY
```

`testFullLifecycle` 断言正常路径**零非法相变**。

---

## 8. 未做的事

1. **未实现 8b** —— `DEIDENTIFIED` / 去标识化 / `GetAccountDisclosure`
2. **未实现服务端持久化** —— 状态为内存态；`state_version` 的持久化归后续
3. **未实现 `GetAccountState` / `WatchAccountState` 的传输层** —— 本卡只做状态机
4. **未实现与 PROJECT-011 L0 白名单的运行时联动** —— 那是 PROJECT-013 的分级判定
5. **未做真实多副本对账** —— 0 台设备

---

## 9. 关联

`proto/account_state/v1/account_state.proto`（`:27` 状态 / `:47-56` 相变表 / `:59` 原因 / `:72` `StateTransition`）·
ADR-006（账户唯一性 / F-05 不可撤销）· ADR-009（M4 `account_req` 不可变 / F-17 账户非门槛）·
`server/src/registration/AccountStateMachine.kt` · `server/src/registration/RegistrationCoordinator.kt` ·
`server/test/AccountStateMachineTest.kt` ·
`reports/PROJECT-008a.md` · `reports/PROJECT-013.md` · `reports/PROJECT-015.md` · `reports/PROJECT-001G.md`

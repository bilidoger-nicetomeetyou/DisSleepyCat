# PROJECT-015 报告：端到端干跑

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER / 集成 |
| 授权 | PROJECT-001F：范围限 `server/src/e2e/**` 与 `server/test/e2e/**` |
| 结论 | **验收 5 条全部通过** |

---

## 1. 干跑（dry-run）的范围界定

**跑完整条链路，但用合成输入，不接触真实设备与真实网络。**

| 维度 | 本干跑 | 不在范围内 | 原因 |
|---|---|---|---|
| 会话建立 | ✅ 真握手 + 真通道绑定计算 | 真 mTLS / 真 EasyTier | 无设备（PROJECT-004 SKIPPED） |
| 采集 | ✅ 真状态机 + 真质量门（合成帧） | 真相机 / 真麦克风 | 0 台设备 |
| 传输 | ✅ 真 trace 贯通 + 真有界缓冲 | 真网络 | 同上 |
| 服务端推理 | ⚠️ **合成比例** | 真模型推理 | 需真实模型与实机 |
| 生物模板派生 | ✅ 真 `deterministic-v1` | — | — |
| 账户解析 | ✅ 真 `ResolveAccount` + 真幂等 upsert | — | — |
| 见证 | ✅ 真 first-settled-wins 仲裁 | 真多副本网络 | 同上 |
| 返回 | ✅ 真分级可用性判定 | 真 RPC 传输 | — |

---

## 2. 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 全链路 dry-run 通过 | ✅ | 5 段按序 `CAPTURE → TRANSPORT → SERVER_INFERENCE → TEMPLATE → ACCOUNT`，无跳段 |
| 2 | 每步 trace_id 贯通（F-08） | ✅ | `trace-dryrun-<nodeId 尾 8 位>`；传输阶段断言 `startsWith("trace-")` |
| 3 | 降级路径不产生用户可见错误 | ✅ | `SESSION_DEGRADED` 下 `anyUserVisibleSurface == false`；契约 `framework.proto:234` |
| 4 | 无帧落盘 | ✅ | `framePersistCount == 0`；G05-010 / G05-011 绿 |
| 5 | 无账户写静默路径 | ✅ | 无同 seq 冲突 + 双见证 settled |

---

## 3. 管道级序做成类型层面（ADR-002 F-08）

```kotlin
fun enter(stage: PipelineStage) {
    val expected = cursor + 1
    if (stage.ordinalRequired != expected) {
        throw IllegalStateException("管道级序违规：期望 ${...}，实得 $stage")
    }
}
```

| 注入 | 结果 |
|---|---|
| CAPTURE → 直接 SERVER_INFERENCE（跳段） | ✅ 抛 `IllegalStateException`，状态未被污染 |
| CAPTURE → TRANSPORT → CAPTURE（回退） | ✅ 抛 `IllegalStateException` |

**为什么乱序必须 fail 而不是 warn**：

- 采集与传输先后颠倒会让帧在采集前被丢弃或错配；
- 模板先于推理会让未经确认的输入进入派生——
  而派生错误是**永久不可修复**的（R-10：账户不可撤销、不可重注册、无 merge）。

---

## 4. 只编排，不重实现

`EndToEndDryRun` 复用既有卡的**公开接口**，不复制任何逻辑：

| 环节 | 复用来源 |
|---|---|
| 握手 / 通道绑定 / 虚拟 IP | PROJECT-002 `HandshakeEngine` / `VirtualIpDeriver` |
| 会话状态映射 | PROJECT-002 `SessionStateMachine.visibilityFor` |
| 派生 | PROJECT-008-8a `AccountResolver` → PROJECT-012 `AccountIdDerivation` |
| 幂等 upsert / 见证仲裁 | PROJECT-008-8a `AccountLedgerService` |
| 预算 / 分级可用性 | PROJECT-013 `PassiveScheduler` / `TierAvailability` |

**为什么必须复用**：派生逻辑若在干跑里重写一遍，
"干跑通过"就只证明两份实现互相一致，不证明与冻结 fixture 一致。
`testDryRunUsesOnlyNonProductionKey` 用 PROJECT-012 的同一编码器交叉验证 digest 相同。

---

## 5. 帧与推理的合成模型

初版存在**建模缺陷**：

```
每份模板生成 3 帧 → 丢弃 1 帧（过曝）→ 传输 2 帧
推理产出 = transported / 3        ← 错误：2 份模板 → 6 生成 → 4 传输 → 产出 1 ≠ 2
```

**修正**：把比例变成**显式常量**，使帧数与模板数之间有可核对的关系。

```kotlin
const val FRAMES_PER_TEMPLATE = 3                    // 每份模板生成帧数
const val ACCEPTED_FRAMES_PER_TEMPLATE = 2           // 通过质量门并被传输的帧数
const val MIN_LUMA_SPREAD = 8                        // 与 PROJECT-006 QualityGate 一致

private fun synthesizeInference(frames: Int) = frames / ACCEPTED_FRAMES_PER_TEMPLATE
```

> 若不显式建模，干跑就只是在跑通一条**恒真**的路径——
> `require(inferred == templates.size)` 永远满足，因为两边同源。

---

## 6. F-09 无帧落盘：结构性保证

`captureSyntheticFrames` 只产生"传输/丢弃"两种去向，且函数内：

```kotlin
check(persistAttempts == 0) { "干跑中出现落盘意图（F-09 违规）" }
```

`persistAttempts` **没有任何递增点** —— 它恒为 0。
这不是"检查通过"，而是**类型层面不存在写入路径**。

---

## 7. 关键不变量测试

| 测试 | 断言 |
|---|---|
| `testRepeatedDryRunIsIdempotent` | 相同模板两次干跑 → 相同 `account_id`、相同 digest、**相同 seq**（幂等） |
| `testDifferentTemplatesProduceDifferentAccounts` | 不同模板 → 不同账户（一人一户） |
| `testAccountIsNotAPreconditionForL0` | 账户 ABSENT + 断链 → L0 `ALLOWED` 且**真正执行** |
| `testL1DegradesRatherThanPendingWhenOffline` | L1 + 账户 ABSENT → `DEGRADED`（**不是** `PENDING_ACCOUNT`），R15-C1 |
| `testL2IsPendingWhenAccountAbsent` | L2 + 账户 ABSENT → `PENDING_ACCOUNT` |
| `testSingleWitnessLeavesEntryUnsettled` | 单见证 → 未 settled，仲裁**不给出基线**（T3） |
| `testDryRunHasNoSegment8bContent` | 干跑类方法名不含 deidentif/disclosure/destroy/purge/delete；枚举无 `ACCOUNT_DEIDENTIFIED` |
| `testDegradedPathHasNoUserVisibleSurface` | 断链 → `SESSION_DEGRADED`，无可见表面，且**管道仍走完 5 段** |

---

## 8. 8b 与 F-19 的缺席

| 项 | 断言 |
|---|---|
| 8b 去标识化 | `AccountState.entries` 无 `ACCOUNT_DEIDENTIFIED`；`EndToEndDryRun` 方法名无 disclosure/deidentif/destroy/purge/delete |
| F-19 | 同上（delete/purge） |
| R-07 | `legal_input_received` 仍 `false`，G11-102 未动 |

---

## 9. 未做的事

1. **未做真机干跑** —— 0 台设备
2. **未做 EasyTier live** —— 无设备
3. **服务端推理为合成比例**，非真模型
4. **未做多副本见证实测** —— 单进程内模拟
5. **未覆盖 TEE / attestation** —— 需 Android 硬件

---

## 10. 关联

ADR-002（F-08 trace / F-09 无落盘）· ADR-006（账户唯一性）· ADR-009（F-16 非模态 / F-17 账户非门槛）·
ADR-015（R15-C1）· `proto/framework/v1/framework.proto`（`:234`）·
`proto/account/v1/account.proto` · `proto/passive/v1/passive.proto` ·
`server/src/e2e/DryRun.kt` · `server/test/EndToEndDryRunTest.kt` ·
`reports/PROJECT-002.md` · `reports/PROJECT-013.md` · `reports/PROJECT-001F.md`

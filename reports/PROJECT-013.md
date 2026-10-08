# PROJECT-013 报告：后台识别预算

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER / 被动感知 |
| 授权 | PROJECT-001F：范围限 `server/src/passive/**` |
| 依赖 | PROJECT-017 宿主容器已就绪 |
| 结论 | **验收 4 条全部通过** |

---

## 1. 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 账户不可用时 L0/L1 可用（F-17） | ✅ | L0 在**任何**账户状态下 `ALLOWED`；L1 缺账户 `DEGRADED` |
| 2 | 无账户时 L0 完全可用、L1 降级、L2 禁用 | ✅ | 决策表 **16 格逐格比对** |
| 3 | 后台预算不违反 R-18 | ✅ | 硬上限 3/分钟 + 单次有界 + 降级自动收窄 + 恢复丢弃优先 |
| 4 | 无模态弹窗 | ✅ | `Outcome` 枚举**无阻断取值** |

---

## 2. 分级可用性决策表

对应 `PROJECT-000/02-module-grading.md` §1：

| tier | ABSENT | PROVISIONAL | READY | DEGRADED |
|---|---|---|---|---|
| **L0** | ALLOWED | ALLOWED | ALLOWED | ALLOWED |
| **L1** | **DEGRADED** | DEGRADED | ALLOWED | ALLOWED |
| **L2** | PENDING_ACCOUNT | PENDING_ACCOUNT | ALLOWED | PENDING_ACCOUNT |
| **L2+** | PENDING_VERIFICATION | PENDING_VERIFICATION | PENDING_VERIFICATION | PENDING_VERIFICATION |

### 2.1 三条不可让步的性质

| # | 性质 | 实现 |
|---|---|---|
| 1 | **L0 永远 ALLOWED** | 账户不是使用前提（F-17）。若 L0 会因账户缺失而 pending，断网就等于系统不可用 |
| 2 | **永不返回阻断** | `Outcome` 枚举**没有**阻断取值；契约 `:90-92` 已 `reserved 100 to 199` |
| 3 | **L2+ 即使 READY 也 PENDING_VERIFICATION** | 依据必须来自**本次**实时验证，"已注册"不构成依据 |

### 2.2 L1 降级必须可声明（module-grading §4.2）

```kotlin
fun degradedBehaviorId(tier, availability) =
    if (tier == L1 && evaluate(tier, availability) == DEGRADED)
        "l1.degrade_to_global_default" else null
```

- L1 降级时**必须**给出 `degraded_behavior_id`（供宿主提示一次）
- L0 永不降级 → **永不**给出声明（否则会误报"个性化已失效"）
- 非降级态**不得**给出声明

**这直接落实 ADR-015 R15-C1**：L1 断网 = 降级到全局默认，**不是** pending。

---

## 3. 预算：方向性做成类型层面

### 3.1 硬上限（构造即校验）

契约 `passive.proto` `PassivePolicy.max_samples_per_minute` 默认 3；
ADR-015 §4.5「禁止无限期缓冲采集数据」。

```kotlin
init {
    require(maxSamplesPerMinute <= HARD_CEILING_SAMPLES_PER_MINUTE) {
        "每分钟采样数 $maxSamplesPerMinute 超过硬上限 $HARD_CEILING..."
    }
}
```

放宽需要服务端签名的新 `policy_version`（契约 `PassivePolicy.policy_signature`）。

### 3.2 客户端只能收窄，不能放宽

```kotlin
fun narrowerThan(other: Budget) = Budget(
    minSampleIntervalMs = maxOf(...),      // 间隔更久
    maxSamplesPerMinute  = minOf(...),     // 采样更少
    coarseningQuantum    = maxOf(...),     // 量化更粗
)
```

**不存在放宽方向的方法。** `isStricterOrEqual` 供断言使用。

### 3.3 R-18（弱网背压）的四道处理

| # | 措施 |
|---|---|
| 1 | `Budget` 硬上限 3/分钟（构造即校验，超限直接拒绝） |
| 2 | `SamplingGrant` 单次识别**有界**，达上限返回 `false` 而非无限累积 |
| 3 | 链路降级时预算**自动收窄**（间隔 20s→40s、采样 3→1、量化 1→2） |
| 4 | 恢复后 `discardBacklog()` —— **丢弃优于缓存**（ADR-002） |

---

## 4. 被动感知：粗化且无自由文本

契约 `PassiveSample` 注释：
```
// 仅枚举化粗粒度 token。无自由字符串、无原始音频、无图像。
```

```kotlin
fun ingest(token: String) {
    require(FREE_TEXT_PATTERN.matches(token)) {
        "粗化 token 必须是枚举化的 [a-z0-9_-]{1,24}；自由字符串、原始音频/图像一律不得进入"
    }
}
```

**这不是"建议"，是类型层面**：没有接收原始数据的入口。

### 4.1 在场默认是"不确定"而非"无人"

```kotlin
fun estimate() = when {
    tokens.isEmpty()          -> UNKNOWN
    tokens.size >= 3          -> PRESENT
    tokens.size >= 1          -> UNCERTAIN   // 证据不足绝不判 ABSENT
    else                      -> UNCERTAIN
}
```

隐私关键系统的正确默认是"不确定"——判 ABSENT 会漏判真实在场。

### 4.2 呈现攻击标记不影响身份判断

契约明文：`true` => 视作可能的呈现攻击，要求活体。**不影响身份判断。**

`requiresLivenessFactor()` 只返回"应追加活体因子"，**不改变**身份结论。

---

## 5. 三层分离的理由

```
PassivePresence      在场检测（不需要预算）
       ↓
PassiveScheduler     预算与背压（R-18）
       ↓
BackgroundRecognition  后台识别（账户非门槛）
```

**为什么分离**：在场检测只回答"有无人"，不需要预算。
把两者混在一起会让"预算耗尽"表现为"系统认为没人在场"——那是**错误的因果**。

---

## 6. 8b 与 F-19 的缺席

| 项 | 断言 |
|---|---|
| 8b 去标识化 | `AccountAvailability.entries` 无含 `DEIDENTIF` 的取值；恰 4 个 |
| F-19 | 本包无任何删除/撤销入口 |
| R-07 | `legal_input_received` 仍 `false` |

`AccountAvailability` 是**可用性投影**，**不是** `AccountState` 本身，也不复制其枚举——
前端与服务端各有自己的账户状态视图。

---

## 7. 依赖 PROJECT-017

`BackgroundRecognition.run(hostActive = ...)` 接收宿主决策，
本包**不感知 Android**。宿主决策来自 PROJECT-017 的 `HostDecision.decide`。
两侧共享同一套契约映射（`SessionState` / `PassiveLinkState`），
干跑时校验一致 —— 若两侧语义漂移，那是契约漂移。

---

## 8. 未做的事

1. **未实现真实模型推理** —— 后台识别只处理"给定宿主决策 + 账户可用性 + 预算"的编排
2. **未实现 `policy_signature` 的签名与验证** —— 只消费预算值
3. **未实现 capability 租约的续约** —— 属 PROJECT-002 后续
4. **未做真机被动感知测试** —— 0 台设备
5. **未实现 on-device 粗化** —— 本包只做粗化 token 的**接收与校验**

---

## 9. 关联

ADR-002（F-09 无落盘 / 丢弃优于缓存）· ADR-009（F-16 非模态 / F-17 账户非门槛）·
ADR-015（R15-C1 / §4 禁止项 / §4.5 缓冲上限 / §6 恢复行为）·
`proto/passive/v1/passive.proto`（`PassivePolicy` / `PassiveSample` / `PresenceEstimate` /
`BackgroundIdentification`）· `proto/account_state/v1/account_state.proto`（`:81` `RequirementOutcome`）·
`PROJECT-000/02-module-grading.md` §1 分级刻度 / §4 降级要求 ·
`framework/policy/l0-offline-whitelist.yaml` ·
`server/src/passive/RecognitionBudget.kt` · `server/src/passive/PassiveOrchestration.kt` ·
`server/test/PassiveBudgetTest.kt` · `reports/PROJECT-015.md`

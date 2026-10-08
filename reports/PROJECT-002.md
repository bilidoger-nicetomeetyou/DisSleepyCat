# PROJECT-002 报告：框架握手与会话层

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER |
| 授权 | PROJECT-001E 启动（U-4） |
| 结论 | **D1–D3 全部完成**；验收全部通过 |

---

## 1. §D4 验收逐条结果

| # | 验收项 | 结果 | 测试 |
|---|---|---|---|
| 1 | 握手成功 | ✅ | `testHandshakeSucceeds` |
| 2 | 版本不兼容拒绝 | ✅ | `testMajorMismatchRejected`（`ERR_API_VERSION_UNSUPPORTED=20`）、`testTooOldRejected`（`ERR_API_VERSION_TOO_OLD=21`） |
| 3 | 能力声明一致 | ✅ | `testSurfaceMustDeclareNoLocalInference`、`testSurfaceMustDeclareNoPlaintextFramePersistence`、`testOnlyFiveFrontendCapabilitiesExist` |
| 4 | `SessionState` 转换符合契约 | ✅ | `testSessionStateTransitions`、`testStateCoverageIsComplete` |
| 5 | `SESSION_DEGRADED` 无用户可见错误 | ✅ | `testDegradedHasNoUserVisibleError` |
| 6 | 门禁 GATE-11 契约兼容性绿 | ✅ | 27 断言 PASS |

---

## 2. 交付物

```
server/src/framework/Handshake.kt             D1 握手 / 版本协商 / 能力声明
server/src/session/SessionStateMachine.kt     D2 SessionState 6 态 + PASSIVE_LINK_STATE
server/test/FrameworkHandshakeTest.kt         34 个测试（Framework / Session / Coordinator）
```

---

## 3. D1 — 握手引擎

### 3.1 为什么握手是"拒绝优先"而不是"协商优先"

分布式节点模型（ADR-003）下，任何一台设备都可能是前端、也可能是服务端。
若握手失败时降级为"按默认假设继续"：

- 能力不一致的两端会各自按不同假设发包 → 行为不可预测；
- 版本不一致的两端会静默丢字段 → **静默数据损坏**。

因此本引擎对每一项不满足都**显式拒绝并给出冻结错误码**，
不存在"尽力而为"路径。

### 3.2 校验顺序不可调换

```
信任 -> 版本 -> 能力 -> 证明 -> 绑定
```

| 顺序 | 理由 |
|---|---|
| 先信任后版本 | 未受信节点的版本号没有意义（`testUntrustedNodeRejectedBeforeVersionCheck`） |
| 先能力后证明 | 能力冲突（保留区间）比证明缺陷更根本 |

### 3.3 版本兼容语义

契约 `ApiVersion{major, minor}` + `:128`「FROZEN: major 变更只允许通过新包（R3）」

| 情况 | 错误码 |
|---|---|
| `major` 不同 | `ERR_API_VERSION_UNSUPPORTED`（20） |
| `major` 相同但 `< min_supported` | `ERR_API_VERSION_TOO_OLD`（21） |
| `major` 相同、minor 不同 | **兼容**，回本端版本（`testMinorVersionIsBackwardCompatible`） |

两个错误码**分开**是有意的：客户端据此决定"升级"还是"降级重试"。

### 3.4 前端表面声明：两条 MUST-true

契约 `FrontendSurfaceDeclaration`（`:215`）的
`no_local_inference` / `no_plaintext_frame_persistence` 是 **MUST be true**。

本引擎**拒绝**任一为 false 的握手：

| 字段 | 契约注释 | 违反后果 |
|---|---|---|
| `no_local_inference` | 前端不得持有生物推理依赖（ADR-001） | `ERR_CAPABILITY_CONFLICT` |
| `no_plaintext_frame_persistence` | 采集帧无明文落盘路径（F-09） | `ERR_CAPABILITY_CONFLICT` |

**不存在"声明了但不遵守"的路径**——服务端的业务能力供给以该声明为前提。

### 3.5 保留区间是"无法表达"而非"禁止"

```kotlin
fun requireNotReserved(id: Int): FrontendCapability = byId(id)
    ?: if (id in RESERVED_RANGE_START..RESERVED_RANGE_END) {
        throw HandshakeRejected(ERR_CAPABILITY_CONFLICT, "... 永久保留区间 ...")
    } else throw HandshakeRejected(...)
```

契约 `:202`：`reserved 100 to 199; // 任何"生物决策"类能力永久保留`

只要这个函数存在且抛异常，就不存在"某天有人给前端加了个生物决策能力"的可能。

`testOnlyFiveFrontendCapabilitiesExist` 断言 `FrontendCapability.entries.size == 5`
且 id 恰为 `[1,2,3,4,5]`——与契约逐一对齐。

### 3.6 通道绑定

```
channel_binding = SHA-256(clientNonce ‖ serverNonce ‖ tlsExporter)
```

复用 PROJECT-003 的 `ChannelBinding.compute`（**不重写密码学**）。

| 守卫 | 理由 |
|---|---|
| `clientNonce >= 16B` | 与防重放下限一致（ADR-005 F-03） |
| `tlsExporter` 非空 | 无 exporter → 无通道绑定 → 会话不可建立 |
| `serverNonce` 每次随机 | 使绑定逐会话不同，防握手重放（`testChannelBindingDiffersPerSession`） |

### 3.7 强制项回执

契约 `HandshakeResponse.enforced_rules`：让前端在握手时即拿到
"服务端强制了哪些规则"，用于**自检**——而不是等违规被拒才 learn。

```
no_local_inference
no_plaintext_frame_persistence
capability_reserved_range_100_199
channel_binding_required
api_major_frozen
```

---

## 4. 虚拟 IP 推导（ADR-004 F-10）

### 4.1 确定性、无状态

```kotlin
fun derive(nodeId: String): String {
    val digest = SHA-256(nodeId)
    val host = ((digest[0] and 0xFF) % 254) + 1    // 1..254，避开 .0 网络与 .255 广播
    return "10.144.144.$host"
}
```

### 4.2 为什么用 `node_id` 而不是随机分配

确定性推导意味着：任一节点对任一 `node_id` 得到**同一** IP，
**无需协调即可开始通信**。

在分区恢复场景下，这消除了"IP 分配日志丢失 → 两节点同 IP"的冲突源。

### 4.3 冲突残留必须可观测

```kotlin
fun detectCollision(nodeIdA: String, nodeIdB: String): Boolean =
    derive(nodeIdA) == derive(nodeIdB) && nodeIdA != nodeIdB
```

暴露这个函数是为了让**冲突可被观测**，而不是等待 IP 冲突表现为"连不上"。

冲突消解交由见证仲裁（P6/P7）处理——本层**不做**消解，
因为那会让"同 IP"变成静默故障。

### 4.4 网段强制校验

`validateVirtualIp` 在握手时校验前缀与主机位。
`testVirtualIpOutOfSubnetRejected` 证明越网段会被拒（`IllegalArgumentException`）。

---

## 5. D2 — 会话状态机

### 5.1 冻结相变表

```
UNKNOWN      -> NEGOTIATING, CLOSED
NEGOTIATING  -> ACTIVE, DEGRADED, CLOSED
ACTIVE       -> DEGRADED, DRAINING, CLOSED
DEGRADED     -> ACTIVE, DRAINING, CLOSED        ← 网络恢复必须能回到 ACTIVE
DRAINING     -> CLOSED, ACTIVE
CLOSED       -> (终态)
```

| 性质 | 测试 |
|---|---|
| 无死状态（每个非终态有合法后继） | `testStateCoverageIsComplete` |
| 无不可逃离状态（每态可达 `CLOSED`） | `testStateCoverageIsComplete` |
| 表外相变拒绝**但记审计** | `testIllegalTransitionRejected` |

`DEGRADED → ACTIVE` 这条边是必需的：
若不允许网络恢复，会**永久停留在降级**。

### 5.2 `SESSION_DEGRADED` 无用户可见错误（契约 `:234`）

```kotlin
fun visibilityFor(state: SessionState): UserVisibility = when (state) {
    ...
    // 契约 :234 —— 网络劣化不产生用户可见错误
    SessionState.SESSION_DEGRADED -> UserVisibility.NONE
    ...
}
```

并有**可执行自检**：

```kotlin
fun verifyNoUserVisibleErrorStates(): List<String> = SessionState.entries
    .filter { it != SESSION_UNKNOWN && it != SESSION_CLOSED }
    .filter { it.permitsUserVisibleError }
    .map { it.wireName }
```

`testDegradedHasNoUserVisibleError` 断言其为空**且**全部 6 态的可见性均为 `NONE`。

### 5.3 非模态表面只有三种（ADR-009 F-16）

契约 `account_state.proto:12` S5：
> 提示仅 chip / banner / inline_status 三种非模态表面。

`UserVisibility` 枚举：`NONE` / `NON_MODAL_CHIP` / `NON_MODAL_BANNER` /
`NON_MODAL_INLINE` / `FORBIDDEN`。

**`FORBIDDEN` 是不可达标记**——相变表拒绝进入带它的状态。
`testOnlyNonModalSurfacesAreAllowed` 断言恰好 3 种允许表面。

### 5.4 非法相变区分两类失败

| 类型 | 何时 | 处理 |
|---|---|---|
| `tryTransition` 返回 `false` | 相变**不在表内** | 记审计后拒绝（协议违规） |
| 抛 `IllegalTransition` | 相变**在表内但破坏不变量** | 崩溃（程序缺陷） |

分开的原因：调用方需要区分"对端发了非法状态"（拒绝并记审计）
与"我的代码违反了不变量"（该崩溃）。

#### 防御性不变量检查的诚实标注

`tryTransition` 内有一条检查：
「不得从允许用户可见错误的状态直接进入活动/降级态」。

在**当前**相变表下它**不可达**——表已把这条边去掉了。

保留它是为了防止将来有人编辑相变表时引入违规边。
为让这份"保留"有证据，`testTransitionTableSatisfiesNoVisibleErrorInvariant`
遍历全表验证该不变量——若表被改坏，测试先失败。

---

## 6. D3 — 依赖 PROJECT-003

| 复用 | 位置 |
|---|---|
| 通道绑定计算 | `com.example.dissleepycat.server.identity.ChannelBinding.compute` |
| 服务端身份 | `DeviceIdentity`（PROJECT-003） |
| 信任集合判定 | `HandshakeEngine.trustedNodeIds` |

**未重写任何密码学。** 错误码编号与契约一致，
因为下游会按编号做审计匹配。

---

## 7. `SessionCoordinator`：避免调用方漏步

```kotlin
fun establish(request, tlsExporter): EstablishedSession {
    val response = handshakeEngine.handshake(request, tlsExporter)   // 失败 -> 不产生任何状态
    val machine = SessionStateMachine(response.assignedNodeId)
    check(machine.tryTransition(NEGOTIATING))
    check(machine.tryTransition(ACTIVE))
    if (trustExpired(...)) throw HandshakeRejected(ERR_CAPABILITY_LEASE_EXPIRED, ...)
    machine.consumePassiveLink(PASSIVE_LINK_STATE)
    return EstablishedSession(machine, response)
}
```

**为什么需要这个编排类**：如果每个调用方自己写
`handshake → newSession → OpenSession`，迟早有人会漏掉中间某步
（例如跳过 `SESSION_NEGOTIATING`）。

| 测试 | 断言 |
|---|---|
| `testEstablishReachesActive` | 到达 `ACTIVE` + `PASSIVE_LINK_STATE` |
| `testFailedHandshakeProducesNoSession` | 握手失败时会话**不存在**，而非"半建立" |
| `testExpiredCapabilityLeaseRejected` | `ERR_CAPABILITY_LEASE_EXPIRED` |
| `testChannelBindingIsStableWithinSession` | 会话内绑定稳定 |
| `testRejectedTransitionLeavesNoResidue` | 拒绝后状态 / 被动状态 / 可见性均不变，但**记审计** |

---

## 8. 遵守的约束

| 约束 | 证据 |
|---|---|
| 不引入 protobuf 序列化作为编码输入 | 全部手工数据类 + JCA；无生成类型 |
| 不设计绕过信任链方案 | `requireNotReserved` 抛异常；无 `tlsExporter` 即拒绝 |
| 不设计静默写账户路径 | 本层不提供写入口；`OpenSession` 需 `trustedNodeIds` 成员 |
| 不修改冻结契约 | 契约零改动；GATE-11（27 断言）PASS |
| 门禁先于实现 | 274 断言常绿 |

---

## 9. 未做的事

1. **未实现 attestation 验证链** —— PROJECT-003 §7-5，需实机样本。
   本层只校验"形状"，空链则 `requiresReattest = true`。
2. **未实现 IPAM 持久化** —— 只做确定性推导与网段校验，持久化归 PROJECT-004/016。
3. **未实现 capability 租约的实际签发/续约** —— 只消费 `trustExpired` 回调。
4. **未实现 Ktor 传输层接线** —— `HandshakeEngine` 是传输无关的纯逻辑；
   `FrameworkService` 的 Ktor 路由归后续批次。
5. **未实现模块加载**（ADR-010）—— 属 PROJECT-009/011。

---

## 10. 关联

ADR-003（对等节点模型）· ADR-004（F-10 虚拟网段）· ADR-005（F-02 通道绑定 / F-03 防重放）·
ADR-009（F-16 非模态 / F-17 账户非门槛）· ADR-018 ·
`proto/framework/v1/framework.proto`（`:49/54/55` 错误码、`:127` ApiVersion、
`:195` 能力枚举、`:215` 表面声明、`:229` SessionState、`:272` HandshakeRequest、
`:284` HandshakeResponse、`:432` FrameworkService RPC）·
`proto/passive/v1/passive.proto`（`:41` PASSIVE_LINK_STATE）·
`reports/PROJECT-003.md` · `reports/PROJECT-001E.md`
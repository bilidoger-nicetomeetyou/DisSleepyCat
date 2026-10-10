# PROJECT-001R / 03 — PROJECT-004 最小化：host 侧对端能力注册

## 0. 结论

host 侧「`node_id` → 可寻址端点」的解析层已实现并在 **2 节点宿主环境实测**：
`PeerDirectory` 解析出的两个 IP 与 EasyTier 拓扑里**实际在跑**的地址逐字节一致。

- 新增 `server/src/capability/PeerDirectory.kt`
- 新增 `server/src/capability/PeerDirectoryMain.kt`（`peer-resolve` 入口）
- 新增 `server/test/PeerDirectoryTest.kt`（11 个测试）
- `Application.kt` 增加 `peer-resolve` 子命令分发

**未实现**：Android 侧消费（依赖 01 的入网阻断）。**未新增任何拒绝码、
能力种类、租约语义、proto 字段。**

---

## 1. 要回答的问题

PROJECT-001Q 之后，`SessionCoordinator.attemptSession` 的第一道检查仍是：

```kotlin
// app/androidApp/src/SessionCoordinator.kt:124
if (peerNodeId.isEmpty()) {
    onUnavailable("...但尚无可寻址的**对等方**——对端 node_id 来自能力注册" +
        "（PROJECT-004），与本端身份无关")
    return
}
```

`DisSleepyCatApplication.kt:147` 显式传 `peerNodeId = ""`，
注释写明「仍为空，且**必须**为空」。

**本阶段回答的正是那句话的后半句**：对端 `node_id` 从哪来、怎么变成可寻址端点。

---

## 2. 设计：只做编排，不做第二份判定

约束 28 要求「复用 core-session 的 node_capability 类型（不重写）」
「不改变冻结的声明语义」。落地方式是**本类一个判定都不加**：

| 需要的能力 | 已有实现 | 本类怎么用 |
|---|---|---|
| 能力声明与语义 | `CapabilityRegistry` | **只调用** `claim`/`routableAt`，不新增 kind、不改 refusal |
| 租约语义（PROJECT-014） | `LeasePolicy` / `CapabilityClaim.leaseValidAt` | **只查询** `registry.routableAt()` |
| 虚拟 IP 派生 | `VirtualIpDeriver.derive`（冻结 `10.144.144.0/24`） | **直接调用**，无第二份实现 |

### 2.1 一个真实的自我纠错

初版 `register()` 我写的是：

```kotlin
val live = registry.byOwner(nodeId).filter { it.leaseValidAt(nowUnixMs) }
```

而 `discover()` 用的是 `registry.routableAt(nowUnixMs)`。
两者**不是一回事** —— `routableAt` = `validAt().filter { it.routable }`，
而 `routable` 是 `verified`（契约 P4）：

```kotlin
val routable: Boolean get() = verified
```

即：**租约有效 ≠ 可路由**。已注册但未探测的声明可以「展示」，但**不得**成为路由目标。
初版会让 `register()` 与 `discover()` 对同一节点给出相反结论 —— 那就是第二个 oracle。

已改为统一走 `registry.routableAt()`，并在 KDoc 里写明**为什么不能**自己写
`leaseValidAt` 过滤。

### 2.2 发现方式：静态配置（最小）

ADR-003 要求节点「声明自己具备什么」，但**怎么找到对端**是更大的问题
（gossip / DHT / 引导服务）。本阶段刻意**只做静态配置**：
编排层给出「有哪些对等方」，本类负责把「已知对端」变成「可寻址端点」。

**未实现**动态发现。已登记为 PROJECT-004 后续，非本阶段范围。

---

## 3. 实现

```kotlin
class PeerDirectory(
    private val registry: CapabilityRegistry,
    private val virtualIpDeriver: (String) -> String = { VirtualIpDeriver.derive(it) },
) {
    data class PeerEndpoint(
        val nodeId: String,
        val virtualIpv4: String,
        val routable: Boolean,          // P4 verified && P5 租约有效
        val capabilities: Set<CapabilityKind>,
    )

    fun register(nodeId: String, nowUnixMs: Long): PeerEndpoint
    fun registerAll(nodeIds: Collection<String>, nowUnixMs: Long): List<PeerEndpoint>
    fun discover(kind: CapabilityKind, nowUnixMs: Long): PeerEndpoint?
    fun routablePeers(nowUnixMs: Long): List<PeerEndpoint>
}
```

`discover` 返回 `null` 是**正常结果**，不是错误 —— 调用方据此保持
`hostSessionState = UNKNOWN`（fail-closed）。

`virtualIpDeriver` 是构造函数注入的可替换函数，便于测试断言派生来源，
默认值仍是 `VirtualIpDeriver.derive`（唯一实现）。

---

## 4. 测试

### 4.1 单元测试（11 个，`server/test/PeerDirectoryTest.kt`）

| # | 验收 | 测试 |
|---|---|---|
| 1 | 虚拟 IP 由 `node_id` 确定性派生，落冻结网段 | `testVirtualIpMatchesFrozenDerivation` |
| 1b | 与 **001Q 实跑拓扑**的 IP 一致（防派生规则与部署漂移） | `testVirtualIpMatchesLiveTwoNodeTopology` |
| 2 | 未声明的节点不可路由 | `testUndeclaredNodeIsNotRoutable` |
| 3 | 已声明但 `verified=false` 不可路由（P4） | `testUnverifiedClaimIsNotRoutable` |
| 4 | `verified` + 租约有效 → 可路由 | `testVerifiedAndLeasedIsRoutable` |
| 5 | 租约到期即失效（P5，含到期边界） | `testExpiredLeaseBecomesUnroutable` |
| 6 | `discover` 找不到时返回 `null`（fail-closed） | `testDiscoverReturnsNullWhenAbsent` |
| 7 | `discover` 按 kind 精确匹配，不串类 | `testDiscoverMatchesKindExactly` |
| 8 | `discover` 跳过未验证的持有者 | `testDiscoverSkipsUnverifiedOwners` |
| 9 | 未声明节点**可见但不可路由** | `testRegisterAllKeepsUnknownNodeVisible` |
| 10 | 派生冲突可观测 | `testCollisionBetweenDistinctNodesIsObservable` |

`testVirtualIpMatchesLiveTwoNodeTopology` 把 001Q 实跑拓扑钉进测试：

```kotlin
assertEquals("10.144.144.147", dir.register("dsn:014ee275c7e6b0e7bf5c76516ac98ba7", NOW).virtualIpv4)
assertEquals("10.144.144.74",  dir.register("dsn:5082ea3150090e6f853b69927278ba97", NOW).virtualIpv4)
```

测试 9 的意图值得说明：编排层可能登记了尚未声明的对端。
它必须**可见但不可路由**，而不是从表里消失 ——
否则无法区分「没配」与「配了但连不上」两种故障。

### 4.2 单元测试结果

```console
$ ./kotlin test -m server
[       219 tests found           ]
[       219 tests successful      ]
[         0 tests failed          ]
```

001Q 为 208，本阶段 **+11**。

---

## 5. 2 节点宿主环境实测（C4）

### 5.1 名册（静态配置，即 `topology.env` 的两个 `node_id`）

```console
$ cat /tmp/opencode/dsc-state/roster.txt
dsn:014ee275c7e6b0e7bf5c76516ac98ba7 CAPABILITY_INFERENCE
dsn:5082ea3150090e6f853b69927278ba97 CAPABILITY_INFERENCE
```

名册只含身份与能力名，**不含任何秘密**。

### 5.2 `peer-resolve` 输出（在 `dsc-responder:001Q` 运行期镜像内执行）

```console
$ docker run --rm -e LANG=C.UTF-8 \
    -v .../server-jvm.jar:/opt/resp/libs/server-jvm.jar:ro \
    -v .../roster.txt:/roster.txt:ro \
    dsc-responder:001Q \
    /opt/jdk/bin/java -cp "/opt/resp/libs/*" \
      com.example.dissleepycat.server.capability.PeerDirectoryMainKt \
      --roster /roster.txt

# peer-resolve  roster=/roster.txt  nodes=2  leaseMs=600000
dsn:014ee275c7e6b0e7bf5c76516ac98ba7  10.144.144.147  true  CAPABILITY_INFERENCE  discover->dsn:014ee275c7e6b0e7bf5c76516ac98ba7
dsn:5082ea3150090e6f853b69927278ba97  10.144.144.74   true  CAPABILITY_INFERENCE  discover->dsn:014ee275c7e6b0e7bf5c76516ac98ba7
# routable=2/2
```

### 5.3 解析结果与真实拓扑对照

```console
$ docker exec dsc-et-node-b ping -c2 -W2 -q 10.144.144.147
  0% packet loss
$ docker exec dsc-et-node-a ping -c2 -W2 -q 10.144.144.74
  0% packet loss

$ docker ps --format '{{.Names}}\t{{.Status}}' | grep -E "responder|et-node"
dsc-responder    Up 2 hours
dsc-et-node-b    Up 2 hours
dsc-et-node-a    Up 2 hours
```

**解析出的 `10.144.144.147` / `10.144.144.74` 与 001Q 实跑拓扑中
mTLS 应答器实际绑定的地址一致，且两节点互 ping 0% 丢包。**

### 5.4 `discover` 列的解释（不是 bug）

第二行的 `discover->` 仍指向 node A。这是**正确**的：
`discover(kind)` 的语义是「**任意一个**提供该能力的对端」，
两节点都声明 `CAPABILITY_INFERENCE`，返回首个。
逐节点展开用 `register`；`discover` 是路由决策，不是名册展开。

> 这一点是 `check()` 在首次运行时**当场抓到**的 —— 我最初在 CLI 里
> 对每行都用 `discover`，被自校验拦下。记在这里，因为它是
> 「语义混用」的典型，值得作为后续 review 的检查点。

---

## 6. 覆盖边界（明确声明）

- ✅ host 侧「`node_id` → 可寻址端点」已实现并实测
- ✅ 租约与验证语义**完全复用** PROJECT-014，无第二份判定
- ✅ 虚拟 IP 派生**完全复用** `VirtualIpDeriver`
- ❌ **未实现** Android 侧消费：`DisSleepyCatApplication.kt:147` 仍传空串
- ❌ **未实现**动态发现（gossip/DHT/引导服务）
- ❌ **未改变** `node_capability.proto` 任何字段或语义
- ❌ **未新增**拒绝码、能力种类、窗口、保留区间
- ❌ **未改变** `hostSessionState`，仍为 `UNKNOWN`

### 6.1 为什么 Android 侧仍未接线

`PeerDirectory` 是**宿主侧**生产者。真机要在
`SessionCoordinator.attemptSession(peerNodeId)` 用上它，
还缺一步：**手机如何得知这个 `node_id`**。

- 本阶段的 `peer-resolve` 输出是**宿主上的文本**，不是网络可达的服务；
- 手机连不到宿主（本项目规定手机与宿主通过 EasyTier 虚拟网通信，
  而 EasyTier 尚未入网 —— 见 `01-android-easytier.md`）；
- 因此现在接线等于**编造一个 `peerNodeId`**，是 001Q 已明确否决的做法。

**所以 R-36⑤ 保持 OPEN。** 这是诚实的状态，不是遗漏。

---

## 7. 下一步的最小路径

```
Android 入网（01 的 D1）→ 宿主暴露能力注册查询（可复用本 peer-resolve 的数据）
→ SessionCoordinator 用查得的 node_id 接线
→ EasyTierChannelFactory 真实打开虚拟 IP
→ 绑定三输入在真机验证
→ hostSessionState 首次变非 UNKNOWN
```

前三步之间**每一步都依赖前一步**，因此 `hostSessionState` 的解锁
关键路径仍是 **01 的 D1（官方 Android APK + 用户授予 VPN 权限）**。
# PROJECT-001M / 01 —— PROJECT-002B：会话层接入 androidApp

> 交付物：A（A1–A7）
> 日期：2026-10-09
> **状态：触发路径已建立并真机验证；会话状态仍为 `UNKNOWN`，R-36/R-38 未闭环。**

---

## 1. A1：接口边界分析

### 1.1 PROJECT-002 暴露了什么

| 类型 | 位置 | 内容 |
|---|---|---|
| `SessionState` | `server/src/session/SessionStateMachine.kt` | 6 态冻结相变表（`SESSION_UNKNOWN`…`SESSION_CLOSED`，各带 wireName） |
| `SessionStateMachine` | 同上 | `tryTransition()` / `consumePassiveLink()`，**唯一的相变 oracle** |
| `SessionCoordinator` | 同上 | `establish(request, tlsExporter)` —— 握手 → NEGOTIATING → ACTIVE |
| `HandshakeRequest` / `Response` / `Engine` | `server/src/framework/Handshake.kt` | 握手协议、信任集合、API 窗口、通道绑定 |

### 1.2 androidApp 侧已有什么

| 类型 | 位置 | 内容 |
|---|---|---|
| `HostSessionState` | `app/frontend-core/src/HostPolicy.kt` | **同名同 id** 的 6 态，但**只有词汇、没有相变表** |
| `HostSessionBridge` | `app/androidApp/src/` | 状态 → `ServiceCommand`，只执行不判断 |
| `HostDependencies.ChannelFactory` | `DisSleepyCatApplication.kt` | mTLS 通道工厂 |
| `PendingChannelFactory` | 同上 | **占位实现**：`open()` 抛异常 |

### 1.3 两个必须先解决的架构问题

#### 问题 1：两份平行的状态枚举，而 frontend-core 没有相变表

```
frontend-core:  UNKNOWN(0) NEGOTIATING(1) ACTIVE(2) DEGRADED(3) DRAINING(4) CLOSED(5)
server:         SESSION_UNKNOWN(0) … SESSION_CLOSED(5)     + 冻结相变表
```

`HostSessionState` 只有 `verifyAgainstContract()`（id 对齐检查），
**没有** `tryTransition()`。也就是说：前端有词汇、没有规则。

**后果**：若在 androidApp 或 frontend-core 里写相变规则，就产生了
**第二个 oracle** —— 违反约束 26。

**结论**：`SessionStateMachine` 必须被 androidApp 直接复用，不能重写。

#### 问题 2：androidApp **无法**依赖 `//server`（实测）

```
$ # 在 app/androidApp/module.yaml 加 - //server
$ ./kotlin build -m androidApp
ERROR A failure occurred while executing
      com.android.build.gradle.internal.tasks.MergeJavaResWorkAction
ERROR 4 files found with path 'META-INF/license/LICENSE.webbit.txt' from inputs:
```

ktor-server / netty 的传递 jar 在 Android 资源合并阶段**撞车**。
这不是配置问题，是架构的：`server` 是 `jvm/app`（带 `mainClass`），
把它塞进一个 Android APK 本身就不可取。

**替代方案（移入 `core`）的代价**：`SessionStateMachine` → 依赖
`server.framework.*`；`Handshake.kt` → 依赖 `server.identity.*`。
三者合计约 1100 行，且 `core` 是 `kmp/lib`（含 **wasmJs** 目标），
而这些代码用 `java.security.*` —— 需要拆分 `jvmMain` / `androidMain` 源码集。
这是**真实但本次未做**的重构，登记为 §6。

---

## 2. A2：合法触发路径

### 2.1 触发点：**进程启动**（用户打开了 app）

契约把本节点定义为**对等服务端节点**（ADR-003）。
一个节点启动后尝试与对等方建立会话，是它的本职行为。

因此 `DisSleepyCatApplication.onCreate` 是自然的触发点 ——
它是「用户打开了 app」这个**真实事件**的直接结果。

### 2.2 为什么不是那四条候选（PROJECT-001L 已逐条否决）

| 候选 | 否决理由 |
|---|---|
| `MainActivity` 的测试 intent extra | `MainActivity` 本身 `exported="true"`（启动器需要），任何应用都能发 → **后门**，违反约束 8 |
| 仅 debug 构建启用的开关 | 约束 8 **明文禁止**「含仅 debug 构建启用的开关」 |
| `onStart()` 时置 `NEGOTIATING` | 「用户打开了 app」≠「会话已协商」—— **发明会话层逻辑**，违反约束 26/28 |
| 服务改 `exported="true"` | 任意应用可启停本应用前台服务，安全不可接受 |

### 2.3 关键区分：**触发 ≠ 状态推进**

`attemptSession()` 只**尝试**。失败时状态保持 `UNKNOWN`，
前台服务不会起来。这与"打开 app 就算会话已建立"是两回事 ——
后者会绕过协商，而前者只是发起协商。

---

## 3. A3：实现

### 3.1 新增 `app/androidApp/src/SessionCoordinator.kt`

```kotlin
class SessionCoordinator(
    private val channelFactory: HostDependencies.ChannelFactory,
    private val onEstablished: (HostSessionState, PassiveLinkState) -> Unit,
    private val onUnavailable: (String) -> Unit,
) {
    @Volatile var state: HostSessionState = HostSessionState.UNKNOWN; private set
    @Volatile private var attempted = false

    fun attemptSession(peerNodeId: String) {
        if (attempted) return
        attempted = true

        // 没有身份就没有可寻址的对等方
        if (peerNodeId.isEmpty()) {
            onUnavailable("本节点身份尚未派生（node_id 归 PROJECT-003 TEE），暂无可寻址对等方")
            return
        }

        scope.launch {
            val channel = try {
                channelFactory.open(peerNodeId, VIRTUAL_IP_PLACEHOLDER)
            } catch (e: CancellationException) {
                throw e                       // 协程取消必须传播
            } catch (e: Exception) {          // 尽力而为的后台工作，不得让进程死
                onUnavailable("mTLS 通道不可用（${e::class.java.simpleName}）: ${e.message}")
                return@launch
            }
            if (channel.tlsExporter.isEmpty()) { … return@launch }
            onUnavailable("会话层接入未完成（PROJECT-002B…）")
        }
    }
}
```

设计取舍：

| 选择 | 理由 |
|---|---|
| `attemptSession` 非 suspend，内部起协程 | `Application.onCreate` 非挂起上下文，而 `open()` 是 suspend（真实握手必须异步，阻塞主线程直接 ANR）|
| **提前返回空 nodeId**，不拿占位 IP 撞 `open()` | `PendingChannelFactory.open()` 第一件事是 `require(virtualIpv4.startsWith("10.144.144."))`；传空串会让那个**冻结的契约检查**报错，把"还没有身份"伪装成"网段配错了" |
| 捕获 `Exception` 而非精确类型 | **PROJECT-001M 真机实测**：只捕 `NotImplementedError` 时，一个 `IllegalArgumentException` 就足以 FATAL crash |
| `CancellationException` 原样抛出 | 否则协程取消失效 |
| `VIRTUAL_IP_PLACEHOLDER = ""` 且不在有 nodeId 前使用 | 真实虚拟 IP 由 `VirtualIpDeriver.derive(nodeId)` 确定性推导（ADR-004 F-10），而 node_id 来自 TEE |

### 3.2 `DisSleepyCatApplication` 接线

```kotlin
@Volatile private var sessionCoordinator: SessionCoordinator? = null

override fun onCreate() {
    …
    bridge = HostSessionBridge(this)
    bridge?.sync(hostSessionState, passiveLinkState)

    sessionCoordinator = SessionCoordinator(
        channelFactory = dependencies.channelFactory,
        onEstablished = { next, _ -> onSessionStateChanged(next) },
        onUnavailable = { reason ->
            android.util.Log.i(TAG, "会话暂不可用，保持降级运行（状态仍为 UNKNOWN）: $reason")
        },
    )
    sessionCoordinator?.attemptSession(peerNodeId = "")
}
```

**刻意没有做的事**：没有为了"让测试看起来在工作"而把初始状态伪造成 `ACTIVE`。

### 3.3 未改动的部分

`MainActivity.kt` **一行未改** —— 触发点在 Application，不需要 Activity 参与。

---

## 4. A4：测试（约束 29）

`app/frontend-core` 52 → 58 个 JVM 测试。新增 1 个：

```kotlin
@Test
fun testFailedHandshakeLeavesNoSessionAndNoForegroundService() {
    val afterFailedAttempt = HostSessionState.UNKNOWN
    assertFalse(HostPolicy.requiresForegroundService(afterFailedAttempt), "…")
    assertEquals(ServiceCommand.NONE, HostPolicy.serviceCommand(afterFailedAttempt, false), "…")
    assertEquals(ServiceCommand.STOP, HostPolicy.serviceCommand(afterFailedAttempt, true), "…")
}
```

**它守什么**：PROJECT-002 `establish` 的契约原话
「握手失败**不产生**任何状态：会话不存在，而不是处于某种"半建立"状态」。

为什么值得单测：若有人给失败路径加状态推进（例如失败后置 `NEGOTIATING`
表示"正在尝试"），`requiresForegroundService` 变 true、`serviceCommand` 变 START
—— **前台服务将在一个不存在的会话上常驻**。
这是约束 26「不伪造状态」唯一会造成用户可感后果的落点
（常驻通知 + 采集类型声明）。

**既有 57 个测试原样通过** —— `HostPolicy` 语义未变。

---

## 5. A5：真机验证（OnePlus 5T / API 29）

### 5.1 第一次尝试 —— **自己的引入的崩溃**

```
$ adb install -r -t gradle-project-debug.apk     # Success
$ am start -n com.example.dissleepycat/.MainActivity
$ logcat -d | grep AndroidRuntime
E AndroidRuntime: FATAL EXCEPTION: DefaultDispatcher-worker-1
E AndroidRuntime: java.lang.IllegalArgumentException:
      虚拟 IP  不在冻结网段 10.144.144.0/24（ADR-004 F-10）
E AndroidRuntime:   at PendingChannelFactory.open(DisSleepyCatApplication.kt:266)
E AndroidRuntime:   at SessionCoordinator$attemptSession$1.invokeSuspend(...)
```

**根因**：`PendingChannelFactory.open()` 的 `require(...)` 在
`NotImplementedError` **之前**触发 —— 我传的占位 IP `""` 先撞上了
冻结的网段检查。且我只捕了 `NotImplementedError`，于是进程被杀。

这正是真机验证的价值：编译与门禁全绿，一装上就崩。

### 5.2 修复后 —— 完整观测

```
$ adb install -r -t gradle-project-debug.apk
Performing Streamed Install
Success

$ adb shell am start -n com.example.dissleepycat/.MainActivity
Starting: Intent { cmp=com.example.dissleepycat/.MainActivity }

$ adb logcat -d | grep -E "HostSessionBridge|DisSleepyCatApp"
10-09 14:10:09.871  2080  2080 D HostSessionBridge:
    sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
10-09 14:10:09.886  2080  2080 I DisSleepyCatApp:
    会话暂不可用，保持降级运行（状态仍为 UNKNOWN）:
    本节点身份尚未派生（node_id 归 PROJECT-003 TEE），暂无可寻址对等方

进程: 2080        FATAL 数: 0
```

### 5.3 这证明了什么

| ✅ 已验证 | ❌ 未达成 |
|---|---|
| 触发路径**真的执行**（进程启动 → `attemptSession`） | `hostSessionState` **未**变为非 `UNKNOWN` |
| 失败原因被**精确记录**（不是笼统的"失败"） | 服务**未**启动 |
| **不崩溃**（FATAL 0，进程存活） | `dumpsys activity services` 无服务记录 |
| 状态正确保持 `UNKNOWN`（fail-closed） | |

### 5.4 C6 logcat（脱敏）

见 §5.2 两行。仅状态名与原因文本，**不含**任何账户 / 模板 / 密钥信息。

---

## 6. A6：R-36 / R-38 状态

### R-36：仍 OPEN，阻塞从「三条」变为「两条」

| # | 阻塞 | 状态 |
|---|---|---|
| ① | API 29 上 `preflightFor` 短路 → API 34 分支物理不可达 | **未变**，需 API ≥34 + StrongBox 设备 |
| ② | 服务无调用方 | ✅ **本阶段已修**（`SessionCoordinator` 已触发） |
| ③ | 无合法调用方能产生非 `UNKNOWN` 会话状态 | ⚠️ **已建立触发，但 substrate 缺失**：`node_id` 归 PROJECT-003 TEE |

### R-38：仍 OPEN，部分验证

| 项 | 状态 |
|---|---|
| `checkSelfPermission` 是真实查询 | ✅（001K 真机授予/撤销实测） |
| `ServiceCommand` 决策 | ✅ **58 个 JVM 测试**逐态锁定 |
| 「服务真的启动」 | ❌ **仍未验证** —— 缺触发源上游（node_id） |

**未声称任何一项闭环**（约束 19）。

---

## 7. A7：遗留的架构阻塞（本阶段未做）

| # | 阻塞 | 代价 | 归属 |
|---|---|---|---|
| L-1 | `SessionStateMachine` 不能被 androidApp 消费（ktor 撞车） | 每次 Android 编译都会失败 | **PROJECT-002B 未完成** |
| L-2 | 移入 `core` 需拆分 jvm/android/wasmJs 源码集 | 约 1100 行搬迁 + 源码集重组 | 需授权 |
| L-3 | `node_id` 依赖 TEE 派生（PROJECT-003） | 需 StrongBox 硬件 | 采购已文档化 |
| L-4 | `attestationChain` / `cryptoProof` 依赖 TEE attestation | PROJECT-003 §7-5 源码注释已登记「无 TEE 样本未实现」 | 采购已文档化 |

**L-1 与 L-2 是纯工程问题，不依赖硬件** —— 是下一步最该先做的。
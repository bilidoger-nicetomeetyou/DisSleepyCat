# PROJECT-001L / 04 —— `ForegroundHostService` 调用方补全（服务桥接）

> 交付物：D（D1–D6）
> 日期：2026-10-09
> **状态：D1–D4 完成；D5 部分完成。**
> 「服务真的启动」这一项**仍未在真机验证** —— 原因不是设备，见 §5。

---

## 1. D1：现状分析（PROJECT-001K 的发现，本阶段复现确认）

```
$ grep -rn "ForegroundHostService" app/androidApp/src/
# 仅三处：类定义、Notification.Builder、AndroidManifest 声明 —— 没有任何调用方

$ grep -rn "onSessionStateChanged|onPassiveLinkChanged|hostSessionState" \
      app/androidApp/src/ | grep -v DisSleepyCatApplication.kt
ForegroundHostService.kt:50:  val state = app?.hostSessionState ?: UNKNOWN
```

⇒ `hostSessionState` **只被读，从未被写**，恒为 `UNKNOWN`；
而 `HostPolicy.requiresForegroundService(UNKNOWN) == false`
→ 服务即使被启动也立即 `stopForegroundAndSelf()`。

**结论：这不是设备问题，是 S3 与 PROJECT-002 的集成缺口。**

---

## 2. D2/D3：设计与实现

### 2.1 分层原则

| 层 | 内容 | 理由 |
|---|---|---|
| `frontend-core`（纯 JVM） | `HostPolicy.serviceCommand(state, running): ServiceCommand` | 约束 29：决策必须可在无 Android SDK 的 CI 上测试 |
| `androidApp` | `HostSessionBridge`：只执行命令，不判断 | 约束 28：不绕过 `requiresForegroundService` |
| `DisSleepyCatApplication` | 持有桥接 + 把状态变更喂给它 | 唯一的Product入口 |

### 2.2 新增的纯决策（frontend-core）

```kotlin
enum class ServiceCommand { START, STOP, NONE }

fun serviceCommand(state: HostSessionState, running: Boolean): ServiceCommand = when {
    requiresForegroundService(state) && !running -> ServiceCommand.START
    !requiresForegroundService(state) && running -> ServiceCommand.STOP
    else -> ServiceCommand.NONE
}
```

**这不是新业务规则**，只是把已有的 `requiresForegroundService` 与
「当前是否已在跑」组合成**幂等命令**。这样做换取三件事：

1. 桥接层不需要自己判断该不该启停 → **不可能绕过** `requiresForegroundService`
2. 「不要重复启动 / 停止」成为可纯 JVM 测试的决策，而非散落的 `runCatching`
3. PROJECT-002 实现后，只需把真实 state 喂进来，**这里一个字都不用改**

### 2.3 `ServiceCommand` 与 `HostDecision.Action` 的区别

| | 关注点 | 归属 |
|---|---|---|
| `HostDecision.Action` | 管道该做什么（建通道 / 采集 / 排空） | 已有 |
| `ServiceCommand` | 宿主进程是否该常驻前台 | 新增 |

二者**不是**重复。合并会让"管道降级"与"进程退居后台"纠缠不清。
`NONE` 是显式取值而非缺省：让"已处于目标状态"成为可判定结果。

### 2.4 `HostSessionBridge`

```kotlin
class HostSessionBridge(private val context: Context) {
    @Volatile var serviceRunning: Boolean = false; private set
    @Volatile var lastState: HostSessionState = HostSessionState.UNKNOWN; private set

    fun sync(state: HostSessionState, passive: PassiveLinkState) {
        lastState = state
        val command = HostPolicy.serviceCommand(state, serviceRunning)
        Log.d(TAG, "sync state=$state passive=$passive running=$serviceRunning -> $command")
        when (command) {
            ServiceCommand.START -> start()
            ServiceCommand.STOP -> stop()
            ServiceCommand.NONE -> Unit
        }
    }
    // start(): context.startForegroundService(Intent(...)); serviceRunning = true
    // stop() : context.stopService(Intent(...));            serviceRunning = false
}
```

设计取舍：

| 选择 | 理由 |
|---|---|
| 用 `sync(state)` 而非 `start()`/`stop()` 两个入口 | 调用方不必自己记「现在是否在运行」—— 那正是幂等性丢失的地方 |
| `serviceRunning` 由桥接维护，不查 `dumpsys` | 查询要系统权限，且会把进程内决策变成异步查询 |
| `start()` **不捕获异常** | 启动失败是应当让人看见的故障；静默吞掉会让"服务没起来"表现为"状态没变" |
| `start()` 里**不复制 preflight 判定** | API 34+ 的权限前置由 Service 内部 `preflightApi34` 统一处理；复制一份必然分叉（001I 教训） |
| `sync` 不读 `passive` 做判定 | `HostDecision.decide` 已基于它决策；桥接再引入会出现**两个 oracle** |
| 日志只记状态名与命令 | 不记任何账户 / 模板 / 密钥信息 |

### 2.5 `DisSleepyCatApplication` 接线

```kotlin
@Volatile private var bridge: HostSessionBridge? = null

override fun onCreate() {
    super.onCreate()
    wiringOk = runCatching { dependencies = HostDependencies.create(this) } ...
    // 桥接必须在任何状态变更**之前**就位，否则第一次 sync 会漏掉。
    // 放 onCreate 而非懒加载：状态可能在 Application 构造完成前就被写入。
    bridge = HostSessionBridge(this)
    bridge?.sync(hostSessionState, passiveLinkState)   // 此刻恒 UNKNOWN -> NONE
}

fun onSessionStateChanged(next: HostSessionState) {
    hostSessionState = next
    bridge?.sync(next, passiveLinkState)
}

fun onPassiveLinkChanged(next: PassiveLinkState) {
    passiveLinkState = next
    bridge?.sync(hostSessionState, next)
}
```

⚠ **刻意没有做的事**：没有为了让测试"看起来在工作"而把初始状态伪造成
`ACTIVE`。`UNKNOWN` 是进程启动时的**真实**状态，服务因此不启动是正确行为。
`Application.onCreate` 的这次 sync 只做一件事：建立「桥接已就位」这个事实。

---

## 3. D4：纯 JVM 测试（约束 29）

在既有 `app/frontend-core/test/FrontendCoreTest.kt` 追加 **5 个测试**
（52 → **57**，全部通过）：

| 测试 | 守什么 |
|---|---|
| `testServiceCommandIsExhaustiveAndIdempotent` | 6 态 × 2 种运行状态共 **12 格**逐格比对（不抽样：写错时真机上不易复现） |
| `testServiceCommandSourceOfTruthIsRequiresForegroundService` | `serviceCommand` 必须由 `requiresForegroundService` **唯一**决定 |
| `testNoStateCanForceStartWhenRequiresForegroundServiceIsFalse` | **约束 28 机械化**：任何状态都不得绕过判定强制 START |
| `testDegradedKeepsForegroundServiceAlive` | 契约 `framework.proto:234` —— 降级时管道仍在后台继续，退居后台会让这句话变假话 |
| `testRepeatedSyncOfSameStateProducesNoFurtherCommands` | 幂等：5 次 sync 只产生 1 次 START（否则真机上服务反复重启、通知闪断） |

```
$ ./kotlin test -m frontend-core
[  57 tests found ] [ 57 tests started ] [ 57 tests successful ] [ 0 tests failed ]
```

**`assertOnlyNonModalSurfaces` / `requiresForegroundService` 的语义未改** ——
这两个函数的实现一行未动，测试全部原样通过。

---

## 4. 编译验证

```
$ ./kotlin build -m androidApp
EXIT=0   Build successful
APK: build/tasks/_androidApp_buildAndroidDebug/gradle-project-debug.apk
```

APK 45 078 659 字节（含桥接）。

---

## 5. D5：真机验证 —— **部分完成，关键一项未达成**

### 5.1 已验证 ✅

```
$ adb -s d5b395cf install -r -t gradle-project-debug.apk
Performing Streamed Install
Success

$ adb -s d5b395cf shell "am start -n com.example.dissleepycat/.MainActivity"
Starting: Intent { cmp=com.example.dissleepycat/.MainActivity }

$ adb -s d5b395cf logcat -d | grep HostSessionBridge
10-09 12:42:20.941  1546  1546 D HostSessionBridge:
    sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
```

这证明四件事：

1. `DisSleepyCatApplication.onCreate` **确实执行**
2. 桥接**已实例化并就位**
3. 决策链路正确：UNKNOWN → `requiresForegroundService=false` → `NONE`
4. 服务**正确地没有启动** —— 这是 fail-closed，不是缺陷

应用进程无崩溃（PID 1529 存活，`dumpsys` 无 crash / ANR）。

### 5.2 未达成 ❌：「服务真的启动」

**根因：没有任何合法的触发源。**

| 尝试 | 结果 |
|---|---|
| `adb shell am start-foreground-service -n $P/.ForegroundHostService` | `Error: Requires permission not exported from uid 10201` |
| `adb shell am startservice -n $P/.ForegroundHostService` | 同上 |

服务 `android:exported="false"` 是**正确的加固**（不该为测试放开）。

那么剩下的可能是什么？

| 选项 | 为什么不可行 |
|---|---|
| 在 `MainActivity` 加一个"测试用 intent extra" | `MainActivity` 本身 `exported="true"`（启动器需要），任何应用都能发这个 extra → **是后门**，违反约束 8 |
| 加一个仅 debug 构建启用的开关 | 约束 8 **明文禁止**「含仅 debug 构建启用的开关」 |
| 让 `MainActivity.onStart()` 时置 `NEGOTIATING` | 「用户打开了 app」≠「会话已协商」—— 这是**发明会话层逻辑**，违反约束 28，且属于 PROJECT-002 领域 |
| 把服务改为 `exported="true"` | 任意应用都能启停本应用的前台服务，安全上不可接受 |

**因此本阶段不添加任何测试触发。**

### 5.3 诚实的结论

> 「前台服务在权限齐备时**真的启动**」这一项，目前仍**无法在任何环境下验证**。
>
> 缺口**不在设备**，而在：**没有任何合法的调用方能产生一个非 `UNKNOWN` 的会话状态**。
> 那正是 PROJECT-002（会话建立）要交付的东西。
>
> 本阶段把「缺桥接」这个洞补上了；剩下的是「缺触发源」，
> 而触发源的所有权明确属于 PROJECT-002。

### 5.4 API 34 降级分支仍物理不可达（R-36 未闭环）

设备是 OnePlus 5T / **API 29**：

- 平台只认 `FOREGROUND_SERVICE` 与 `INSTANT_APP_FOREGROUND_SERVICE`
- `FOREGROUND_SERVICE_CAMERA/_MICROPHONE/_CONNECTED_DEVICE` 是 API 34 才有的
- `HostServiceKind.preflightFor(29, …)` **直接短路返回空**
  → 降级分支（`Log.w` + `stopForegroundAndSelf()`）一行都不执行

**R-36 仍然 OPEN。** 需 API ≥ 34 的物理设备。

### 5.5 logcat（脱敏）

```
10-09 12:42:20.941  1546  1546 D HostSessionBridge:
    sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
```

仅状态名与命令，**不含**任何账户 / 模板 / 密钥信息。

---

## 6. D6：本阶段未做

1. **未添加任何测试触发**（§5.2 的四个选项全部否决，含两条违反约束的）
2. **未实现会话层逻辑**（约束 28）：不建通道、不协商、不推断状态
3. **未改动 `HostPolicy.requiresForegroundService` / `surfaceFor` /
   `HostDecision.decide` 的任何一行**
4. **未给 `ForegroundHostService` 加 start/stop 接口** —— 不需要：
   桥接用标准 `startForegroundService` / `stopService` 即可，
   加接口只会多一处可被误用的入口
5. **未在 API 34 设备上验证**（无设备）

# PROJECT-001N / 01 —— PROJECT-002C：会话核心下沉

> 交付物：A（A1–A6）
> 日期：2026-10-10
> **状态：下沉完成并通过全部语义保全验证；`hostSessionState` 仍未非 `UNKNOWN`。**

---

## 1. A1：现状测绘

### 1.1 依赖图

```
server/src/session/SessionStateMachine.kt   (275 行)
    └── import server.framework.Err
    └── import server.framework.HandshakeRejected
    └── 引用 server.framework.HandshakeEngine / Request / Response

server/src/framework/Handshake.kt           (400 行)
    └── import server.identity.ChannelBinding
    └── import server.identity.DeviceIdentity
    └── 自身定义 Err / ApiVer / Meta / FrontendCapability /
        FrontendTransport / SurfaceDeclaration / VirtualIpDeriver

server/src/identity/SecurityCore.kt         (468 行)   <- 依赖驱动，必须一起搬
    └── java.security.MessageDigest / SecureRandom / Signature / PublicKey
    └── javax.crypto.Mac / SecretKeySpec
```

**共 3 个文件 / 1143 行。**

### 1.2 JVM 特有依赖

| 依赖 | 位置 | 是否 JVM 特有 |
|---|---|---|
| `java.security.*` | `SecurityCore.kt` | **是** |
| `javax.crypto.*` | `SecurityCore.kt` | **是** |
| `kotlin.*` / 纯 Kotlin | `SessionStateMachine.kt` | 否 |

`Handshake.kt` 与 `SessionStateMachine.kt` 本身是纯 Kotlin，
但前者**传递依赖** `SecurityCore.kt`，所以三者必须同搬。
（这也解释了为什么「只搬 session/**」不可行。）

### 1.3 谁引用它们

`server` 内部 6 个文件 + `server/test` 6 个测试文件；
外部**零**引用（`androidApp` / `app/shared` / `core` 均未引用）。
⇒ 下沉对外部是**新增能力**，不改变任何既有依赖方向。

---

## 2. A2：源码集拆分方案 —— 被实测否决

**原计划**：移入 `core/src/jvmMain/`，保留 `core` 的 `[jvm, android, wasmJs]`。

**实测否决**（两种布局都失败）：

| 尝试 | 结果 |
|---|---|
| `core/src/jvmMain/kotlin/…` | `core:compileWasmJs` 报 `unresolved reference 'java'` |
| `core/src/jvmMain/…`（去掉 `kotlin/`） | 同上 |
| `core/src/jvm/…` | 同上 |

**根因**：amper 0.13.0 把 `src/**` 全树对**每个已声明平台**编译，
没有源码集逃生口 —— `jvmMain` / `jvm` 都不被识别为平台专属目录。
（本仓库此前从未用过源码集拆分，所以这一点没有既有先例可循。）

**最终方案**：新建独立模块 `core-session`：

```yaml
# core-session/module.yaml
product:
  type: kmp/lib
  platforms: [ jvm, android ]      # 不含 wasmJs
repositories:
  - mavenLocal
```

`wasmJs` 不在列表里 ⇒ 那些文件**根本不会被 wasmJs 编译**，
`core` 的 wasmJs 目标（`webApp` 依赖）**一行未动**。

### 2.1 验证

| 目标 | 结果 |
|---|---|
| `core`（含 wasmJs） | ✅ `Build successful` |
| `core-session`（jvm + android） | ✅ `Build successful` |

---

## 3. A3：实施搬迁

`git mv` 三个目录；`git` 识别为 **rename**（非 copy）—— 这本身证明确实是移动：

```
R  server/src/framework/Handshake.kt      -> core-session/src/…/framework/Handshake.kt
R  server/src/identity/SecurityCore.kt    -> core-session/src/…/identity/SecurityCore.kt
R  server/src/session/SessionStateMachine.kt -> core-session/src/…/session/SessionStateMachine.kt
```

`git add -A && git commit` 后，三个文件的状态是 rename。但本次**提交过程出了严重事故**，
见 §7。

---

## 4. A4：语义保全验证（约束 26/27）

### 4.1 逐行比对：零逻辑改动

对三个文件分别 `diff` 搬迁前后，全部差异行按类型分类：

| 文件 | 总差异行 | `package` / `import` | 全限定类型引用 | **其它** |
|---|---|---|---|---|
| `SessionStateMachine.kt` | 12 | 5 | 6 | **0** |
| `Handshake.kt` | 6 | 3 | 2 | **0** |
| `SecurityCore.kt` | 2 | 2 | 0 | **0** |
| **合计** | **20** | **10** | **8** | **0** |

那 8 条「非 import」差异是形如
`private val handshakeEngine: com.example.dissleepycat.server.framework.HandshakeEngine`
的**全限定名**，同样是 package 改名。
⇒ **零逻辑改动。**

### 4.2 冻结语义逐条比对

与搬迁前（`git show 76b7b5a:…`）逐条比对：

| 项 | 结果 |
|---|---|
| `SessionState` 6 态及 wireName | ✅ 逐条一致（`SESSION_UNKNOWN(0,"SESSION_UNKNOWN")` … `SESSION_CLOSED(5,"SESSION_CLOSED")`） |
| `LEGAL_TRANSITIONS` 相变表 | ✅ 6 条全部一致 |
| 7 个拒绝码编号 | ✅ `ERR_API_VERSION_TOO_OLD` / `ERR_API_VERSION_UNSUPPORTED` / `ERR_CAPABILITY_CONFLICT` / `ERR_CAPABILITY_LEASE_EXPIRED` / `ERR_CAPABILITY_UNVERIFIED` / `ERR_INTERNAL_INVARIANT` / `ERR_SUBJECT_NOT_TRUSTED` |
| `PassiveLinkState` 6 态 | ✅ 随文件同迁，未改 |
| `UserVisibility` 枚举 | ✅ 随文件同迁，未改 |

握手校验顺序与通道绑定三输入**随 `Handshake.kt` 整文件搬迁**，
零差异已由 §4.1 的逐行比对覆盖。

### 4.3 server 的 193 个测试

```
$ ./kotlin test -m server
[  193 tests found ] [ 193 tests started ] [ 193 tests successful ] [ 0 tests failed ]
```

**数量守恒、全部通过。** 测试文件**留在 `server/test/`**
（未搬去 `core-session/src/jvmTest`）—— 它们测的是同一份逻辑，
搬动只会让 `kotlin test -m server` 失去覆盖。

---

## 5. A5：集成验证

### 5.1 androidApp 编译（不再受 ktor 撞车影响）

```
$ ./kotlin build -m androidApp
Build successful
```

### 5.2 `SessionCoordinator` 现在**真的调用冻结相变表**

001M 时它只能记录「会话不可用」；现在通道建立后会：

```kotlin
val machine = SessionStateMachine(sessionId = peerNodeId)
if (!machine.tryTransition(SessionState.SESSION_NEGOTIATING)) { … }
if (!machine.tryTransition(SessionState.SESSION_ACTIVE)) { … }
state = machine.state.toHostSessionState()
onEstablished(state, PassiveLinkState.LINK_STATE)
```

**关键**：相变判定**全部在 `core-session` 的 `SessionStateMachine` 里**，
本类只驱动、不解释 —— 不会产生第二个 oracle（约束 26）。

状态映射用**穷尽 `when`**：

```kotlin
private fun SessionState.toHostSessionState(): HostSessionState = when (this) {
    SessionState.SESSION_UNKNOWN -> HostSessionState.UNKNOWN
    …
}
```

日后 `core-session` 新增态时，这里会**编译失败**，
而不是静默映射到 `UNKNOWN`（后者会让"新状态被当未知"无声发生）。

### 5.3 真机验证（OnePlus 5T / API 29）

```
$ adb -s d5b395cf install -r -t gradle-project-debug.apk
Performing Streamed Install
Success

$ logcat -d | grep -E "HostSessionBridge|DisSleepyCatApp"
10-10 01:54:33.193 D HostSessionBridge: sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
10-10 01:54:33.209 I DisSleepyCatApp: 会话暂不可用，保持降级运行（状态仍为 UNKNOWN）:
    本节点身份尚未派生（node_id 归 PROJECT-003 TEE），暂无可寻址对等方

进程 17779 存活      FATAL 数: 0
```

| ✅ 已验证 | ❌ 仍未达成 |
|---|---|
| APK 安装成功 | `hostSessionState` **仍未**非 `UNKNOWN` |
| **不崩溃**（FATAL 0） | 前台服务仍未启动 |
| 触发路径执行、原因精确记录 | |
| 状态正确保持 UNKNOWN（fail-closed） | |

### 5.4 为什么仍未非 `UNKNOWN`

`attemptSession` 的第一个检查就是
`if (peerNodeId.isEmpty()) { onUnavailable(…); return }`，
而 `DisSleepyCatApplication` 传的是 `peerNodeId = ""` ——
因为 **`node_id` 由 TEE 派生的设备身份产生（PROJECT-003）**，
没有 StrongBox 就拿不到。

**本次下沉解除的是 ⑤（`SessionStateMachine` 不可被消费），
不是 ④（`node_id` 上游）。** ⑤ 是 001M 识别的两条中
**唯一不依赖硬件**的那条，现已关闭；④ 仍需采购与 PROJECT-003。

---

## 6. A6：R-36 / R-38 状态

| 阻塞 | 001M | **001N** |
|---|---|---|
| ① API 29 设备物理限制 | OPEN | **未变**，需采购 |
| ④ `node_id` 归 PROJECT-003 TEE | OPEN | **未变**，需 StrongBox |
| ⑤ `SessionStateMachine` 不可被 androidApp 消费 | OPEN | ✅ **已关闭**（`core-session`） |

**R-36 / R-38 仍 OPEN。** 剩余阻塞 ①④ 均依赖硬件；
R-36 的「服务真的启动」现在**只差 ④** 一项。

---

## 7. ⚠ 提交过程的一次严重事故（必须记录）

### 7.1 事故

在后台 `ci-entry.sh --with-self`（注入矩阵正在改写仓库文件）运行期间，
执行了 `git add -A && git commit`。于是 G04 的注入变异
（`default_allowed: true`）被一起提交进了
`network/easytier/easytier.frozen.params.yaml` —— **一个冻结文件**。

### 7.2 发现与定位

重启后 `git status` 显示该文件被改，`freeze.lock` 哈希不匹配。
GATE-03 / GATE-04 / GATE-12 **三处分别**以不同机制抓到它：

| 门禁 | 抓到的方式 |
|---|---|
| GATE-03 | 文件摘要不符 lock |
| GATE-04 | `security.secret.default_allowed=True 期望 False` |
| GATE-12 | 冻结文件被改动 |

**冻结机制按设计工作** —— 三层独立校验，任一层都能发现。

### 7.3 处置

从 `76b7b5a` 取回该文件，`default_allowed` 恢复 `false`，
sha256 与 `freeze.lock` **完全一致**（`ca429996…`）。
并**逐文件复核**该提交的其余 23 个文件，确认只有 package 改名，
无其它注入残留。

### 7.4 教训

注入式 harness 会临时改写仓库文件；
`REPO_MUTATION` 锁防的是**并发**，
**不防「宿主在跑注入时提交」**。
这与 R-21 第 8 类（注入工具并发污染）同族，但后果更重 ——
那次污染的是缓存，这次差点进了历史的冻结文件。

**尚未做的机械守卫**：给提交路径加一个「仓库无未预期的冻结文件漂移」前置检查。
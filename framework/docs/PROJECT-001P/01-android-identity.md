# PROJECT-001P / 01 —— PROJECT-003B：Android 身份降级实现

> 交付物：A（A1–A8）
> 日期：2026-10-10
> **状态：✅ 实现完成 + 真机验证通过。R-36/R-38 阻塞 ④ 部分解除。**

---

## 1. A1：现状分析

### 1.1 `core-session` 侧已有的东西（PROJECT-001N 下沉带来的）

`DeviceIdentity`（`core-session/.../identity/SecurityCore.kt`）已经提供了**全部**所需能力：

| 成员 | 用途 |
|---|---|
| `deriveNodeId(publicKey)` | 静态方法，取 EC **仿射坐标**的未压缩点 `0x04‖X‖Y` 的 SHA-256 前 16 字节，前缀 `dsn:` |
| `maySignAccountLevel` | `= hasTee` |
| `hasTee` | 构造参数 |
| `createSoftwareIdentity()` | 软件密钥降级路径 |
| `VirtualIpDeriver.derive(nodeId)` | 冻结网段 `10.144.144.0/24` 内的确定性推导 |

⇒ **003B 主要是接线，不是重写。** 且因为 `androidApp` 依赖 `core-session`，
`node_id` 两端走**同一份代码**，不存在第二实现（约束 26）。

### 1.2 Android Keystore 与普通 TEE 的能力边界

| 能力 | 需要 | API |
|---|---|---|
| 生成 EC P-256 密钥 | `KeyGenParameterSpec` | 23+ |
| 取**公钥** | `keyStore.getCertificate(alias).publicKey` | 23+ |
| **私钥永不离开安全域** | Keystore 保证 | — |
| 声明 StrongBox | `setIsStrongBoxBacked(true)` | 28+ |
| **核验**安全级别 | `KeyInfo.getSecurityLevel()` | **31+** |

**关键分界**：能*声明* StrongBox（28+），不等于能*核验*（31+）。

### 1.3 OnePlus 5T 的实测限制

| 项 | 实测结论 |
|---|---|
| API | 29 |
| StrongBox | **无**（`setIsStrongBoxBacked(true)` 直接失败） |
| `KeyInfo.getSecurityLevel()` | **不可用**（需 API 31） |
| Android Keystore | **可用**（修好 digest 名之后，见 §4.1） |
| 普通 TEE | 骁龙 835 有，但**无法在 API 29 上核验** |

---

## 2. A2：设计

### 2.1 三级来源

```
① StrongBox 生成成功 + 可核验 -> IdentityAssurance.STRONGBOX
② Keystore 生成成功          -> IdentityAssurance.KEYSTORE_UNVERIFIED
③ 进程内软件密钥              -> IdentityAssurance.SOFTWARE_FALLBACK
```

### 2.2 决策全在纯 JVM（`IdentityPolicy`，frontend-core）

`degraded = !hasStrongBox`；`maySignAccountLevel` 仅 `STRONGBOX` 为 true。

**为什么 ② 不是 ①**：API 29 拿不到 `getSecurityLevel()`，
唯一诚实的结论是「**不知道**」。把「没核验」写成「已核验」会让
ADR-005 §5.1.4 的账户级签名禁令被一个**从未验证过**的前提解除。

fail-closed 的代价：API 29 设备永远拿不到账户级签名资格 ——
那条禁令的存在理由正是「不能冒这个风险」。

### 2.3 为什么不提供 `mayEstablishSession()`

会话建立不需要账户级签名资格，只需要「有可寻址的 `node_id`」。
那个函数对三档**一律为 true**，写成忽略参数的函数是**假装有判定** ——
比不写更糟。语义记在 KDoc，并由真机验证覆盖。

---

## 3. A3/A4：实现与集成

### 3.1 新增/修改

```
新增  app/frontend-core/src/IdentityPolicy.kt       三级枚举 + 决策
新增  app/frontend-core/test/IdentityPolicyTest.kt  9 个决策表测试
新增  app/androidApp/src/AndroidIdentityProvider.kt 三级来源 + 降级
修改  app/androidApp/src/DisSleepyCatApplication.kt 接线
修改  app/androidApp/src/SessionCoordinator.kt     真实 nodeId + 真实 virtualIp
修改  core-session/.../SecurityCore.kt              新增 keystoreBacked() 工厂
```

### 3.2 `SessionCoordinator` 的两处实质变化

**① 删掉 `VIRTUAL_IP_PLACEHOLDER = ""`**

```kotlin
val peerVirtualIpv4 = VirtualIpDeriver.derive(peerNodeId)
val channel = channelFactory.open(peerNodeId, peerVirtualIpv4)
```

对端虚拟 IP 由**对端** node_id 确定性推导，与 server 侧同一份代码。
保留一个恒为空串的公开常量，等于给「忘了推导就传空」留后门 ——
那正是 001M 真机 FATAL 的直接成因。

**② 早退理由从「我们没有身份」变成「没有对等方」**

```
本节点身份已派生（dsn:e6bd63...，virtualIpv4=10.144.144.83，degraded=true），
但尚无可寻址的**对等方**——对端 node_id 来自能力注册（PROJECT-004）
```

**阻塞点被精确地推进了一格**，而不是被绕过。

### 3.3 `peerNodeId` 仍然为空 —— 且必须为空

对端 node_id 来自能力注册/发现（PROJECT-004）。填一个编造值会让会话建立
建立在不存在的节点上，**那比停在 UNKNOWN 危险得多**。

### 3.4 私钥材料纪律（约束 26）

| 路径 | 私钥在哪 | 是否持久 |
|---|---|---|
| Keystore | 安全域内，**从不取出** | 是（Keystore 内部） |
| 软件回退 | **进程堆内**，每次启动重新生成 | **否** |

本类**不写** `SharedPreferences` / 文件 / 数据库，任何一处都不写。

**固定 alias 不是调试后门**，而是 ADR-003「每次安装 = 一个对等服务端节点」的
必要条件：每次启动换密钥，节点每次都变成新节点，无法被寻址。
固定的是**索引**，不是材料。

---

## 4. A6：真机验证（OnePlus 5T / API 29）

### 4.1 ★ 真机首跑抓到三个我自己写的真实缺陷

**① `setDigests("SHA256")` —— Keystore 要的是 `"SHA-256"`**

```
InvalidAlgorithmParameterException: java.lang.IllegalArgumentException:
Unsupported digest algorithm: SHA256
```

两条路径（StrongBox 与普通 Keystore）**都失败** → 静默退回软件密钥，
`node_id` 每次重启都变。**如果不看日志，这个缺陷会一路带到生产。**
修：`KeyProperties.DIGEST_SHA256`。

**② `runCatching{}.getOrNull()` 把根因吃掉**

日志只剩 `Keystore 不可用（IllegalStateException）` ——
而 `IllegalStateException` 恰恰是**我自己**在两条路都失败时抛的那个，
根因被自己顶掉了。改为携带原始异常 + 独立类型 `KeystoreUnavailable`。

**③ `requireP256` 会**冲出** `obtain()`**

负向验证把场宽改成 384：

```
FATAL EXCEPTION: main
java.lang.RuntimeException: Unable to create application ...
  java.lang.IllegalArgumentException: EC 曲线场宽为 256 位，期望 256
```

`obtain()` 的 KDoc 承诺「**永不抛出**」，而 `requireP256` 直接把它抛穿 ——
进程在 `Application.onCreate` 里 FATAL，**起不来**。
改为全程捕获并降级，复测：降级成功、**FATAL 0**。

> 三个缺陷有一条共同成因：**异常被吞或被顶掉，于是失败不可见。**
> 这正是「可观测的降级」比「优雅的降级」更重要的原因。

### 4.2 最终真机结果

```
$ adb install -r -t gradle-project-debug.apk
Success

$ logcat | grep DscIdentity
I DscIdentity: nodeId=dsn:e6bd63f675a27e3b12cb5e4759a9f16a
                virtualIpv4=10.144.144.83
                source=android-keystore assurance=KEYSTORE_UNVERIFIED
                degraded=true maySignAccountLevel=false
I DscIdentity: 降级说明：私钥在 Android Keystore，但 API 29 无法核验其安全级别
                （KeyInfo.getSecurityLevel 需 API 31+）；按未核验处理，不得担任账户级签名者
```

### 4.3 逐条验收

| 项 | 期望 | 实测 | |
|---|---|---|---|
| 走 Android Keystore | `source=android-keystore` | `android-keystore` | ✅ |
| 明确标记 degraded | `degraded=true` | `true` | ✅ |
| 明确标记不可账户级签署 | `maySignAccountLevel=false` | `false` | ✅ |
| `virtualIpv4` 在冻结网段 | `10.144.144.0/24` | `10.144.144.83` | ✅ |
| **不崩溃** | FATAL 0 | 0 | ✅ |
| 状态 fail-closed | `UNKNOWN` | `UNKNOWN` | ✅ |
| 无 FATAL（负向复测后） | 0 | 0 | ✅ |

### 4.4 `node_id` 稳定性（ADR-003 的核心）

连续 3 次重启：

```
第 1 次  dsn:e6bd63f675a27e3b12cb5e4759a9f16a
第 2 次  dsn:e6bd63f675a27e3b12cb5e4759a9f16a   ← 相同
第 3 次  dsn:e6bd63f675a27e3b12cb5e4759a9f16a   ← 相同
```

对照：缺陷①未修时每次都不同（软件回退）。**这条对比本身就是修复的证据。**

### 4.5 `hostSessionState` 仍为 `UNKNOWN` —— 诚实说明

```
I DisSleepyCatApp: 会话暂不可用，保持降级运行（状态仍为 UNKNOWN）:
  本节点身份已派生（dsn:e6bd63...，virtualIpv4=10.144.144.83，degraded=true），
  但尚无可寻址的**对等方**——对端 node_id 来自能力注册（PROJECT-004）
```

**没有变为非 `UNKNOWN`。** 原因不是「身份拿不到」了，而是：
`PendingChannelFactory.open()` 显式抛 `NotImplementedError`
（mTLS 通道归 PROJECT-002），且没有对等方可寻址。
A6 的验收条件是「若 mTLS 未实现：验证 nodeId 已派生、virtualIpv4 已计算、
日志显示降级」—— **三项全部达成**。

### 4.6 脱敏

日志只含 `node_id`、`virtualIpv4`、`source`、`assurance`、两个布尔值、
异常类型名与消息。**无密钥材料、无证书、无系统路径、无账号信息。**

---

## 5. A5：测试

`frontend-core` 58 → **67**（+9），全绿。

| 测试 | 锁定什么 |
|---|---|
| 三档决策表各一条 | `degraded` / `maySignAccountLevel` 的逐档取值 |
| `degradedIsExactlyNotStrongbox` | 命令要求的 `degraded = !hasStrongBox` |
| `maySignAccountLevelImpliesNotDegraded` | 不变式（单向，留给将来的第四档） |
| `convenienceEntrypointsAgreeWithDecide` | 三个入口不得各改各的 |
| `rationaleIsNeverBlank` | 降级必须有可审计的依据 |
| `api29DeviceGetsDegradedAndNoAccountSigning` | 钉住本阶段真机的**预期值** |

### 5.1 ⚠ 删掉了一条空断言

初版最后一条测试是：

```kotlin
for (a in IdentityAssurance.entries) assertTrue(a in IdentityAssurance.entries)
```

**恒为真**。本项目已为「守卫看起来写对了但实际什么都拦不住」付过三次代价
（001M AH7 两版、001N AH9、001O 的 M4/M5/M7）。写一条自己都论证不了
「守住了什么」的测试，不如不写 —— 已删除并在 KDoc 里说明为什么删。

---

## 6. A7：R-36 / R-38 状态更新

| # | 阻塞 | 001O | **001P** |
|---|---|---|---|
| ① | API 29 上 `preflightFor` 短路 → API 34 分支物理不可达 | OPEN | **未变**，需采购 |
| ④ | `node_id` 归 PROJECT-003 TEE | OPEN | ✅ **部分解除** |
| ⑤ | `SessionStateMachine` 不可被 androidApp 消费 | 已关闭 | 保持关闭 |

### 6.1 ④ 为什么是「部分」而不是「完全」

| 已解除 | 仍未解除 |
|---|---|
| 本端 `node_id` 可派生且**稳定** | **attestation 链验证**（需真实 TEE 样本） |
| `virtualIpv4` 可确定性推导 | **StrongBox 路径**（设备不支持） |
| 降级语义可观测、可审计 | **API ≥31 的安全级别核验** |
| | **mTLS 通道**（PROJECT-002，`open()` 仍显式抛） |

**R-36 / R-38 仍 OPEN**，未声称闭环（约束 19）。

---

## 7. 未做

1. **未实现 attestation 链验证**（需真实 TEE 样本，命令明确排除）
2. **未实现 StrongBox 路径**（设备不支持；代码里 `assuranceOf` 已有分支，
   API ≥31 + StrongBox 设备到位后自动生效，不需改判定逻辑）
3. **未实现 mTLS 通道**（PROJECT-002；`PendingChannelFactory` 保持显式抛异常）
4. **未做设备间 `node_id` 对拍**（需要两台设备 + 通道，属 PROJECT-004）
5. **未把 identity 写进 capability 声明** —— `DeclarativeCapabilityRegistrar`
   目前仍是声明式的；接 `degraded` 进去需要契约侧确认字段语义（PROJECT-004）
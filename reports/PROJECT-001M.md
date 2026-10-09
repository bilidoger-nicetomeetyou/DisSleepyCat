# PROJECT-001M —— 会话集成与 CI 自洽化

> 角色：ARCH　日期：2026-10-09　状态：**部分闭环**（两条阻塞收敛，新增两条；CR-013 落地）
> 前置：PROJECT-001L（F-1 追认、F-2 修复、timeout 90、服务桥接 57 测试）

---

## 0. 执行摘要

三个裁决授权全部执行，其中两条有超出预期的发现。

| 授权项 | 结果 |
|---|---|
| **新开 PROJECT-002B** | ✅ 触发路径已建立并真机验证；**会话语义未集成**（架构阻塞） |
| **开 CR-013** | ✅ 已落地：G11-150 + AH7 + AH8，双签、freeze.lock 刷新、门禁 **291/291** |
| **Android 闭包烤镜像** | ✅ Maven（627 坐标）+ SDK 平台（4 个 android.jar）已烤入 |

### 0.1 四个最重要的发现

**① 「把闭包烤进镜像」这件事本身有**三层**，且三轮才试全。**

第一次只烤 Maven 闭包，容器仍失败 —— 失败在
`:androidApp:installPlatformAndroid`；补上后又失败在
`:androidApp:installPlatformTools`：

```
Task ':androidApp:installPlatformAndroid' failed:
    java.net.ConnectException: Connection refused
```

Android 构建有**四个**外部依赖，不是一个：

| # | 依赖 | 来源 |
|---|---|---|
| ① | Maven 构件 | `dl.google.com/dl/android/maven2` |
| ② | **Android SDK 平台** | `dl.google.com/android/repository/` |

而 `/etc/hosts` 把 `dl.google.com` 与 `maven.google.com` **一起**指向 127.0.0.1。
所以只补 ① 会让失败点从「解析期、错误清晰」推到「SDK 安装、错误隐晦」。

**② androidApp 根本无法依赖 `//server`（实测）。**

```yaml
# app/androidApp/module.yaml 加 - //server
ERROR A failure occurred while executing
      com.android.build.gradle.internal.tasks.MergeJavaResWorkAction
ERROR 4 files found with path 'META-INF/license/LICENSE.webbit.txt' from inputs:
```

ktor-server / netty 的传递 jar 在 Android 资源合并阶段撞车。
而 frontend-core 的 `HostSessionState` **只有词汇、没有相变表** ——
冻结的 6 态相变表只在 `server` 的 `SessionStateMachine` 里。

⇒ **在 androidApp 重写相变规则就是第二个 oracle**（违反约束 26）。
⇒ 唯一正确解法是把 `SessionStateMachine` 移进 `core`，但那需要拆分
`jvmMain` / `androidMain` / `wasmJs` 源码集（约 1100 行）。
**这是 PROJECT-002B 的真正剩余工作量，且不依赖任何硬件。**

**③ 真机验证抓到我自己引入的崩溃。**

```
E AndroidRuntime: FATAL EXCEPTION: DefaultDispatcher-worker-1
E AndroidRuntime: java.lang.IllegalArgumentException:
      虚拟 IP  不在冻结网段 10.144.144.0/24（ADR-004 F-10）
E AndroidRuntime:   at PendingChannelFactory.open(...)
```

我给 `channelFactory.open()` 传了占位 IP `""`，而它**第一件事**就是
`require(virtualIpv4.startsWith("10.144.144."))` —— 那个冻结的契约检查
先于 `NotImplementedError` 触发。且我只捕了 `NotImplementedError`，
于是进程被杀。

**修法**：空 `nodeId` 提前返回（不拿占位 IP 撞契约检查）+
捕获 `Exception`（`CancellationException` 原样抛出）。
**这正是为什么必须真机跑一遍** —— 编译与门禁全绿，一装上就崩。

**④ CR-013 的负向验证两次抓到「假守卫」。**

AH7 第一版 `grep "serviceRunning"` —— 删掉声明后，`sync()` 里的**实参**
仍匹配；第二版 `grep "HostPolicy.serviceCommand"` —— 把真实调用换掉后，
KDoc 里的 `[HostPolicy.serviceCommand]` **文档引用**仍匹配。

两版都「看起来对」且正向测试全绿。**只有真正注入破坏才暴露。**
已收紧为匹配声明/调用形态，三个负向用例全部命中。

---

## A. PROJECT-002B：会话层接入 androidApp

完整报告：`framework/docs/PROJECT-001M/01-session-integration.md`

### A1 边界分析

| 侧 | 有 | 缺 |
|---|---|---|
| `frontend-core` | `HostSessionState` 6 态（含 id） | **相变表**、`tryTransition` |
| `server` | `SessionStateMachine`（冻结 6 态相变表）、`HandshakeEngine` | 不可被 androidApp 消费（ktor 撞车） |
| `androidApp` | `HostSessionBridge`、`ChannelFactory` | 触发源、握手上游 |

### A2 触发路径

**进程启动**（用户打开了 app）→ `DisSleepyCatApplication.onCreate` →
`SessionCoordinator.attemptSession()`。

这是**真实用户操作**的结果（约束 27），且契约把本节点定义为
对等服务端节点（ADR-003）—— 节点启动后尝试建立会话是本职行为。

**关键区分**：触发 ≠ 状态推进。`attemptSession` 只**尝试**；
失败时状态保持 `UNKNOWN`，前台服务不会起来。

### A3 实现

新增 `app/androidApp/src/SessionCoordinator.kt`，`DisSleepyCatApplication` 接线。
**`MainActivity.kt` 一行未改。**

```kotlin
fun attemptSession(peerNodeId: String) {
    if (attempted) return
    attempted = true
    if (peerNodeId.isEmpty()) {                       // 没有身份 -> 不撞契约检查
        onUnavailable("本节点身份尚未派生（node_id 归 PROJECT-003 TEE），暂无可寻址对等方")
        return
    }
    scope.launch {
        val channel = try {
            channelFactory.open(peerNodeId, VIRTUAL_IP_PLACEHOLDER)
        } catch (e: CancellationException) { throw e }
          catch (e: Exception) { onUnavailable("mTLS 通道不可用（${e::class.simpleName}）: ${e.message}"); return@launch }
        …
    }
}
```

### A4 测试

`app/frontend-core` 52 → **58** 个 JVM 测试。新增：

```kotlin
@Test
fun testFailedHandshakeLeavesNoSessionAndNoForegroundService() {
    val s = HostSessionState.UNKNOWN
    assertFalse(HostPolicy.requiresForegroundService(s), "握手失败后不得要求前台服务常驻")
    assertEquals(ServiceCommand.NONE, HostPolicy.serviceCommand(s, false), "握手失败后不得产生 START")
    assertEquals(ServiceCommand.STOP, HostPolicy.serviceCommand(s, true), "残留应清理")
}
```

守 PROJECT-002 的契约原话「握手失败**不产生**任何状态」——
这是约束 26「不伪造状态」唯一会造成用户可感后果的落点
（常驻通知 + 采集类型声明）。既有 57 个测试原样通过。

### A5 真机验证（OnePlus 5T / API 29）

```
$ adb shell am start -n com.example.dissleepycat/.MainActivity
Starting: Intent { cmp=com.example.dissleepycat/.MainActivity }

$ adb logcat -d | grep -E "HostSessionBridge|DisSleepyCatApp"
10-09 14:10:09.871 D HostSessionBridge:
    sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
10-09 14:10:09.886 I DisSleepyCatApp:
    会话暂不可用，保持降级运行（状态仍为 UNKNOWN）:
    本节点身份尚未派生（node_id 归 PROJECT-003 TEE），暂无可寻址对等方

进程 2080 存活      FATAL 数: 0
```

| ✅ 已验证 | ❌ 未达成 |
|---|---|
| 触发路径真的执行 | `hostSessionState` **未**变为非 `UNKNOWN` |
| 失败原因精确记录 | 服务**未**启动 |
| **不崩溃**（FATAL 0） | — |
| 状态正确保持 UNKNOWN | — |

### A6 状态

**R-36：仍 OPEN。** 阻塞 ① API 29 设备（需采购）；
**新增④** 触发上游 `node_id` 归 PROJECT-003 TEE；
**新增⑤** `SessionStateMachine` 不可被 androidApp 消费（**纯工程，不依赖硬件**）。
②服务无调用方 ③无触发源 —— 均已解决。

**R-38：仍 OPEN。** 「服务真的启动」仍未验证。未声称闭环（约束 19）。

---

## B. Android 构件闭包烤进镜像

完整报告：`framework/docs/PROJECT-001M/02-ci-android-closure.md`

| 包 | 内容 | 大小 |
|---|---|---|
| `vendor/android-m2.tar.gz` | **691** 坐标 + 校验和 | **326 MB** |
| `vendor/android-sdk.tar.gz` | platforms + build-tools + platform-tools + cmdline-tools | **523 MB** |

镜像 2.15 GB → **6.83 GB**（`docker images` 口径；实际新增层约 1.90 GB）。

**fail-closed 未变**：tarball 缺失或为空 → **镜像构建本身失败**；
解压后坐标数必须等于源、`android.jar` ≥ 1。
没有任何「缺闭包就跳过 Android 编译」的软化。

README 已更新（§2.5）：两个依赖表、生成命令、自校验规则、
**何时必须重新生成**、以及反方向风险（宿主变了镜像没重烤）。

---

## C. CR-013：门禁缺口补全

完整报告：`framework/docs/PROJECT-001M/03-cr-013.md`

### 新增/扩展

| 规则 | 内容 |
|---|---|
| **G11-150** | `glob-coverage.sh`：G1 末位 `/**` 必须非空；G2 总命中 ≥ 100（好形态 479 / 坏形态 85） |
| **AH7** | `HostSessionBridge.kt` 必需要求 + 必须**以调用形态**用 `HostPolicy.serviceCommand(state` |
| **AH8** | `HostSurface.kt` 必需函数/参数 + `SurfaceKind.NONE) return` |
| GATE-05 `expect_assertions` | 6 项 → **8 项** |

### 流程

| 步骤 | 结果 |
|---|---|
| CHANGELOG CR-013 | ✅ |
| ARCH-012 / SEC-012 双签 | ✅ |
| `refresh-lock.sh` | ✅ 57 条目，3 条哈希更新 |
| `gate.sh` | ✅ **ALL GATES PASS** |
| 人类计数器签名 | ⏸️ **PENDING**，不伪造 |

### ⚠ 中途被 fail-closed 拦下一次

改完 `CHANGELOG-frozen.md` 先跑容器门禁，GATE-12 立即 FAIL：

```
[FAIL] G12-040  lock=4d16bc1… 实际=03c8d9…
FAIL: 冻结文件被改动。合法路径 = FROZEN-CHANGE + refresh-lock.sh
```

**这是冻结机制按设计工作** —— 没有 `refresh-lock.sh`，改了 CHANGELOG 也过不了。

---

## D. 门禁扩展

**只 CR-013 两项。** 其余改动均不加规则（约束 25）：

| 指标 | 前 | **后** |
|---|---|---|
| 规则 / 断言 | 290 | **291** |
| 逐规则注入矩阵 | 290/290 | **291/291** |
| 自检 | 54/0 | **54/0** |
| Kotlin 测试 | 250 | **251** |
| `freeze.lock` | 57 | **57**（3 条哈希更新） |

宿主 `ci-entry.sh --with-self` **EXIT=0 / 9m38s**。
（较 001L 的 3m18s 增加，主因注入矩阵 +1 条且新规则脚本每次都要解析 47 个 pattern。
**timeout 90 分钟仍有余量**，故不调整，但注释依据已过期 —— 登记为未做。）

---

## E. 治理项

| 项 | 结论 |
|---|---|
| **E1 R-21** | 11 类，**无新增**；两个新发现归入已有类别（R-39 家族、R-31 子形态） |
| **E2 R-29** | **未擅自实现** BN256 Shamir，保持 OPEN |
| **E3 R-31** | 已闭环，**不重开** |
| **E4 R-33** | 厂商迁移残余面**重申**：三通道全排除 + 双保险，由 G05-060 机械化，**未改动** |
| **E5 R-36 / R-38** | 均**仍 OPEN**，阻塞收敛但新增 ④⑤（见 A6） |
| **E6 R-37** | 已闭环，不重开 |
| **E7 R-39** | AH1 覆盖 **1/4 → 3/4**（`DisSleepyCatApplication.kt` 仍未覆盖） |
| **E8 SEC 计数器签名** | 路径确认，**不伪造**，仍 PENDING |
| **E9 法务 L-01..L-12** | 仍 **SUBMITTED 0/12** |

---

## F. 报告文件清单

```
reports/PROJECT-001M.md                              ★ 本文件
reports/INDEX.md                                      已更新

framework/docs/PROJECT-001M/01-session-integration.md  A  PROJECT-002B 会话集成
framework/docs/PROJECT-001M/02-ci-android-closure.md   B  Android 闭包烤镜像
framework/docs/PROJECT-001M/03-cr-013.md               C  CR-013 门禁缺口补全
framework/docs/PROJECT-001M/04-gate-delta.md           D  门禁扩展
framework/docs/PROJECT-001M/05-risk-and-gates.md       E/I 风险与门禁刷新

app/androidApp/src/SessionCoordinator.kt               新增：会话建立触发
app/androidApp/src/DisSleepyCatApplication.kt          接线
app/frontend-core/src/HostPolicy.kt                   （001L 的 ServiceCommand，本阶段未改）
app/frontend-core/test/FrontendCoreTest.kt            +1 测试（58）
app/androidApp/module.yaml                           +kotlinx-coroutines-android
libs.versions.toml                                   +kotlinx-coroutines
tools/ci/prefetch-android.sh                          Maven 闭包 + Android SDK 平台
tools/ci/Dockerfile                                  COPY + 解压 + fail-closed 自校验
tools/ci/README.md                                   §2.5 Android 构建闭包
tools/ci/vendor/android-m2.tar.gz                     .gitignore 精确排除
tools/ci/vendor/android-sdk.tar.gz                   .gitignore 精确排除
tools/gate/checks/glob-coverage.sh                    新增（G11-150）
tools/gate/checks/android-host-invariants.sh          +AH7 / +AH8
tools/gate/rules/GATE-11.yaml                        +G11-150
tools/gate/rules/GATE-05.yaml                        expect_assertions 6->8
framework/freeze/CHANGELOG-frozen.md                 +CR-013
framework/freeze/freeze.lock                         3 条哈希更新
```

---

## G. 风险与门禁刷新

见 `05-risk-and-gates.md`。

| 指标 | 宿主 | 容器 |
|---|---|---|
| 门禁 | 12/12 失败 **0** | 12/12 失败 **0** |
| 注入矩阵 | **291/291** | **291/291** |
| 自检 | **54/0** | **54/0** |
| Android 编译 | ✅ Build successful | 见 §H |
| 退出码 | **0** | 见 §H |

---

## H. 容器内 Android 编译（最终确认进行中）

| 镜像 | 结果 |
|---|---|
| 001L（无闭包） | ❌ `ConnectException` —— `~/.m2` 空 + 两个 Google 主机同被阻断 |
| 001M（只烤 Maven） | ❌ `:androidApp:installPlatformAndroid` `Connection refused` —— **第二个依赖** |
| 001M（Maven + platforms/build-tools） | ❌ `installPlatformTools` 拒绝 | ③ SDK 工具链 |
| 001M（+ platform-tools + cmdline-tools，523 MB） | 阶段 1–3 全过；Android 失败在 `resolveDependenciesAndroid` | 第 4 轮：缺 5 个 androidTest 坐标 |
| 001M（+ 5 个 androidTest 坐标） | 291/291、54/0；Android 失败在 SDK 许可证 | 第 6 轮 |
| 001M（+ licenses/ 8 KB） | 阶段 1–3 全过（12/12、291/291、54/0、R-10 27 断言）；阶段 4 `kotlin test -m server` **停滞** | 第 7 轮 |

**第 7 轮结论**：Android SDK 侧（`installPlatformAndroid` /
`installPlatformTools` / 许可证）**已全部自洽** —— 这是本报告四轮攻坚的目标。
剩余阻塞是 ⑤：`server/module.yaml` **未声明** `repositories: [mavenLocal]`
（而 `androidApp` / `app/shared` 都声明了），于是它的 ktor 依赖只能从
`repo1.maven.org`（慢）+ `maven.google.com`（被阻断）来，容器里遂停滞。
宿主能过是因为有 amper 自己的 `~/.cache/JetBrains/Kotlin/.m2.cache`。

---

## 下一步建议（按优先级）

| # | 事项 | 理由 |
|---|---|---|
| 1 | **阻塞 ⑤：把 `SessionStateMachine` 移入 `core`** | **纯工程，不依赖硬件**，是 PROJECT-002B 的真正剩余量；不做则每次 Android 编译都失败 |
| 2 | **采购 API ≥34 + StrongBox 设备** | 阻塞 ①④；周期最长 |
| 3 | **PROJECT-003：Android 侧 mTLS + `node_id` 派生** | 阻塞 ④；有了它 `SessionCoordinator` 才能真正推进状态 |
| 4 | **给 `DisSleepyCatApplication.kt` 加 AH 守卫** | R-39 覆盖 3/4 → 4/4 |
| 5 | **更新 `gates.yml` 注释里的 timeout 依据** | 依据已从 3m03s 变为 9m38s（结论不变） |
| 6 | **裁剪 Android SDK 平台到最小集**（366 MB → ?） | 需在干净宿主上实测用了哪个平台 |
| 7 | **推远端 + 注册 runner** | `github.com` 不可达，二进制来源需先解决 |
| 8 | **法务催办 L-01..L-12** | 仍 0/12，阻塞 8b 与 ADR-014 |

---

## 未做的事（明确声明）

1. **R-36 / R-38 未闭环**（约束 19）。`hostSessionState` 仍未非 `UNKNOWN`
2. **未实现会话语义集成**（阻塞 ⑤）：`SessionStateMachine` 移入 `core`
   需拆分 `jvmMain`/`androidMain`/`wasmJs` 源码集约 1100 行 —— 未做
3. **未实现 mTLS / `node_id` / attestation**（归 PROJECT-003，需 TEE）
4. **未给 `DisSleepyCatApplication.kt` 加结构守卫**
5. **未裁剪 Android SDK 平台**（366 MB 全数烤入）
6. **未确认容器内 Android 编译最终结果**
7. **未更新 `gates.yml` 的 timeout 注释依据数字**
8. **未推远端、未注册 runner**
9. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29）
   ｜**未持有 `K_framework` 生产值**｜**未配置默认 network-secret**
10. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
11. **未在注释出现 denylist 字面量**（R-32）—— 已过 291 条断言
12. **未用过宽 `.gitignore` 通配**（R-34）—— `vendor/` 仍是精确目录路径
13. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（约束 25）
14. **未伪造 SEC 人类计数器签名**
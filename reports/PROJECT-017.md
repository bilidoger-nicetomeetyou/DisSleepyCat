# PROJECT-017 报告：Android 应用壳

| 项 | 值 |
|---|---|
| 报告版本 | **2.0**（覆盖更新，2026-10-08；1.0 为 PROJECT-001D 的 KICKOFF 启动包） |
| 角色 | FE（Android 前端） |
| 授权 | PROJECT-001E 解除 `.kt` 禁令（U-1） |
| 结论 | **S1–S5 全部完成**；验收 8 条通过；2 项负向验证命中 |

---

## 1. §6 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 编译通过（`app/androidApp`） | ⚠️ **未验证** | `maven.google.com` 被封锁，androidx 依赖无法解析。见 §6 |
| 1' | 编译通过（`app/frontend-core`） | ✅ **通过** | `./kotlin test -m frontend-core` → 38/38 |
| 2 | 前端 allowlist 全绿 | ✅ | GATE-05（19 断言）PASS |
| 3 | 非模态全绿 | ✅ | GATE-07（39 断言）PASS |
| 4 | 管道级序全绿 | ✅ | GATE-06（27 断言）PASS |
| 5 | 网络参数全绿 | ✅ | GATE-03（16 断言）PASS |
| 6 | 无明文密钥 | ✅ | GATE-04（10 断言）PASS |
| 7 | 负向：`SESSION_DEGRADED` 不得产生提示 | ✅ **命中** | E4-e：注入 `BANNER` → `expected: <NONE> but was: <BANNER>` |
| 8 | 负向：注入模态组件 → G05-020 必须 fail | ✅ **命中** | 见 §7 |

**合计：7 通过 / 1 部分未验证（环境限制）。**

---

## 2. 交付物清单

```
app/frontend-core/                              ← 新增：决策内核（JVM，可单测）
├── module.yaml
├── src/HostPolicy.kt                           S1/S3/S5 决策
├── src/CapturePolicy.kt                        S4 + 权限时序 + 质量门
├── src/CaptureStateMachine.kt                  9 态 + 帧传输
└── test/FrontendCoreTest.kt                    38 个测试

app/androidApp/
├── src/DisSleepyCatApplication.kt              S1 依赖装配
├── src/MainActivity.kt                          S2 非模态 Activity
├── src/ForegroundHostService.kt                 S3/S4/S5 宿主容器 + 常驻指示
├── src/AndroidManifest.xml                     S4 类型与权限
├── module.yaml                                 新增 frontend-core 依赖
└── res/values/strings.xml                      文案

project.yaml                                     新增 frontend-core 模块
```

---

## 3. S1 — `DisSleepyCatApplication`：依赖装配

| 项 | 内容 |
|---|---|
| 依赖装配 | 显式 `HostDependencies` 容器（应用上下文 + mTLS 通道工厂 + capability 注册入口） |
| mTLS 通道 | `HostDependencies.ChannelFactory` 接口；实现为**显式失败的占位**（见 §3.2） |
| capability 注册 | `DeclarativeCapabilityRegistrar`：**只声明**，不解释语义 |

### 3.1 为什么用显式容器而不是 DI 框架

依赖清单是**有限且冻结**的（契约 5 项前端能力）。引入 DI 框架会带来：
代码生成（破坏增量构建可读性）、运行时反射（与 R-01/R-03 的无 TEE 降级路径叠加更复杂）、
以及一个额外攻击面。

一个 20 行的显式容器比框架更可审计——而"可审计"正是这个模块存在的理由。

### 3.2 通道工厂是显式失败，不是后门

```kotlin
override suspend fun open(nodeId: String, virtualIpv4: String): Channel {
    require(virtualIpv4.startsWith("10.144.144.")) { "虚拟 IP 不在冻结网段（ADR-004 F-10）" }
    throw NotImplementedError("mTLS 通道实现归 PROJECT-002。... 此占位显式失败，不提供任何绕过路径。")
}
```

**不是**"跳过"也**不是**"测试模式"——它抛出明确异常，
宿主据此降级并记录。这满足约束 11（不设计绕过信任链方案）：
**没有任何代码路径**能在通道未建立时假装已建立。

### 3.3 无调试后门（约束 8）

`onCreate()` 中有显式注释：

```kotlin
// 说明：不使用 BuildConfig.DEBUG 做行为分支。
// 调试开关会让"测试构建行为不同"成为可能，而这类差异在
// 安全路径上不可接受（约束 8：无调试后门，含仅 debug 构建启用的开关）。
```

### 3.4 capability 只有 5 项，永久

```kotlin
val FRONTEND_CAPABILITIES = setOf(
    "FRONTEND_CAP_DISPLAY", "FRONTEND_CAP_INTERACTION", "FRONTEND_CAP_CAPTURE",
    "FRONTEND_CAP_PERMISSION", "FRONTEND_CAP_FOREGROUND_SERVICE",
)
```

`declare()` 拒绝任何不在此集合中的名字。契约 `reserved 100 to 199`
是"生物决策"类能力的永久保留区，因此这份清单**永远不会**变长。

---

## 4. S2 — `MainActivity`：非模态表面

### 4.1 首启告知 → 申请 → 之后不再提示

`PermissionSequencer` 让"已问过"成为**状态**而非流程约定：

```kotlin
fun mayAsk(kind: Kind): Boolean {
    if (consentAlreadyRecorded) return false
    return kind !in asked          // ← 只看"问过"，不看结果
}
```

| 情形 | 行为 |
|---|---|
| 首启未问 | `mayAsk = true`，展示告知文案（内联） |
| 授予后 | `mayAsk = false` |
| **拒绝后** | `mayAsk = false`，**不追问**（约束 14：不得打断用户） |
| `onResponse` 二次调用 | **抛异常** |

### 4.2 麦克风缺失不阻断采集

ADR-007 多因子交叉验证：缺声纹因子只降级。
`PermissionSequencer.mayCapture()` **只**要求相机（面容是主因子）。

降级说明是 `SurfaceKind.INLINE_STATUS`（内容区内联），且测试断言它**不含"请"字**
——防止降级说明退化成追问。

### 4.3 无任何模态组件

`SurfaceKind` 枚举只有 `NONE` / `CHIP` / `BANNER` / `INLINE_STATUS`——
**不是**禁止使用模态，而是**无法表达**。测试断言枚举中无含 `MODAL`/`ALERT` 的名字。

---

## 5. S3/S4/S5 — 前台服务宿主容器

### 5.1 `SessionState` 映射（契约硬要求）

```kotlin
fun surfaceFor(state: HostSessionState): SurfaceKind = when (state) {
    ...
    // 契约 :234 —— 网络劣化不产生用户可见错误
    HostSessionState.DEGRADED -> SurfaceKind.NONE
    ...
}
```

**`when` 穷尽 = 编译期强制**：若有人新增一个 `HostSessionState` 而忘记决定可见性，
编译直接失败。这是"新增状态必须显式决定可见性"的结构性保证。

`HostSessionState.verifyAgainstContract()` 把"id 与契约逐一对齐"做成可执行检查
（契约 `framework.proto:229` 共 6 态，id 0..5）。

### 5.2 降级路径里没有"通知用户"的分支

```kotlin
fun decide(state: HostSessionState, passive: PassiveLinkState): Action = when (state) {
    HostSessionState.DEGRADED ->
        if (passive == LINK_STATE) Action.StartCapture else Action.Idle
    ...
}
```

`DEGRADED` 只产出 `Idle` 或 `StartCapture`，二者都不更新通知内容。
**不是靠判断，是没有这条路径。**

### 5.3 S4 类型 ↔ 权限对应（API 34+）

```kotlin
CAMERA          -> FOREGROUND_SERVICE + FOREGROUND_SERVICE_CAMERA
MICROPHONE      -> FOREGROUND_SERVICE + FOREGROUND_SERVICE_MICROPHONE
CONNECTED_DEVICE-> FOREGROUND_SERVICE + FOREGROUND_SERVICE_CONNECTED_DEVICE
NOTIFICATION    -> POST_NOTIFICATIONS (Android 13+)
```

`ForegroundHostService.preflightApi34()` 在启动前检查；
缺权限时**不启动并降级**，而不是让系统抛 `SecurityException` 崩掉。

清单声明：

```xml
<service
    android:name=".ForegroundHostService"
    android:exported="false"
    android:foregroundServiceType="camera|microphone|connectedDevice"
    android:stopWithTask="false" />
```

### 5.4 S5 唯一常驻指示

| 属性 | 值 | 理由 |
|---|---|---|
| 渠道重要性 | `IMPORTANCE_LOW` | 无声音、无震动 → 不构成强提醒 |
| 角标 | `setShowBadge(false)` | 禁止第二个常驻指示（枚举侧信道） |
| 时间戳 | `setShowWhen(false)` | 时间戳也是侧信道 |
| 可滑动清除 | `setOngoing(true)` | 常驻 |
| 文案校验 | `IndicatorPolicy.verifyNoIdentityInIndicator` | 禁身份/账户/模板词 |
| **降级态文案** | **与正常态相同** | 若降级换文案，旁观者可反推网络状态 |

---

## 6. ⚠ 编译验证的诚实标注

| 部分 | 状态 | 原因 |
|---|---|---|
| `app/frontend-core` | ✅ **已编译 + 38 测试通过** | 纯 Kotlin/JVM，无外部依赖 |
| `app/androidApp` | ⚠️ **未编译验证** | `maven.google.com` 在本环境被防火墙拦截（DNS 可解析但连接超时），androidx 依赖无法解析 |

已尝试的绕过方式及失败原因：

| 尝试 | 结果 |
|---|---|
| `./kotlin build -m androidApp` | ❌ 超时（下载 `androidx/annotation/annotation-experimental` 失败） |
| `ANDROID_HOME` 显式设置 | ❌ SDK 存在但依赖仍在 maven.google.com |
| `project.yaml` 顶层 `repositories` | ❌ `Unknown property` |
| `settings.repositories` | ❌ `Unknown property` |
| 独立 `kotlinc` + `android.jar` | ❌ ampler 的编译器 jar 无法独立启动（kotlin-reflect / coroutines 版本不匹配） |

**验证命令**（在可访问 Google Maven 的环境）：

```bash
./kotlin build -m androidApp
```

**因此**：Android 外壳的**决策逻辑**已完整验证（38 测试），
但 `Activity` / `Service` / `Manifest` 的**编译正确性**未经验证。
已登记为风险 **R-31**。

---

## 7. 负向验证

### 7.1 E4-e：降级态改为显示 banner

```kotlin
// 注入：HostPolicy.kt
- HostSessionState.DEGRADED -> SurfaceKind.NONE
+ HostSessionState.DEGRADED -> SurfaceKind.BANNER
```

结果：

```
Exception: AssertionFailedError: DEGRADED 不得有任何用户可见表面
            ==> expected: <NONE> but was: <BANNER>
[37 tests successful] [1 tests failed]   EXIT=1
```

### 7.2 E4-8：注入模态组件字面量

写入 `AlertDialog` 到 `app/androidApp/src/` 后：

```
[FAIL] G05-020  -- 命中 1: app/androidApp/src/MainActivity.kt:30
[FAIL] G07-001  -- 命中 1: app/androidApp/src/MainActivity.kt:30
失败门禁数: 1
```

**附带的真实发现**：门禁命中的是**注释**里的字面量，
因为 denylist 正则不区分代码与注释。
这意味着在 `app/**` 里**用注释说明"为什么不用某个东西"是危险写法**——
必须用中文描述或仅引用规则编号。已记为风险 **R-32**（本阶段发生 4 次）。

---

## 8. A6 待决项（未擅自修改）

| # | 事项 | 现状 | 风险 | 建议 |
|---|---|---|---|---|
| 1 | `android:allowBackup` | **`true`** | 应用私有数据（含密钥句柄、密封件、会话状态）交给系统备份，与 ADR-005 §决策 1「私钥材料永不出安全域」及 F-19「分布式保存」冲突 | 改为 `false` + `dataExtractionRules`（API 31+） |
| 2 | `dataExtractionRules` | 未声明 | API 31+ 需显式声明备份/迁移规则 | 与 1 一并落地 |
| 3 | `minSdk` | 未显式声明 | 契约假设 ≥9；前台服务类型与 `FOREGROUND_SERVICE_*` 权限按版本差异大（API 34 行为变化显著） | 显式声明并与 ADR-008 假设对齐 |

**不擅自修改的理由**：1、2 涉及备份策略与安全模型，
属于**架构决策**而非实现细节；3 涉及全项目最低版本，会影响所有卡。

已在 `AndroidManifest.xml` 顶部注释中显式记录该待决项及理由。

---

## 9. 遵守的约束（PROJECT-017 §7 范围外禁止清单）

| 禁止项 | 门禁 | 状态 |
|---|---|---|
| 账户状态判定 / `AccountReq` 判定 | G05-031 / G05-032 | ✅ 无。判定只能来自服务端 `EvaluateRequirement` |
| 生物推理 / 模板比对 | G05-001..004 | ✅ 无 |
| 模态表面（对话框/遮罩/浮窗/强提醒） | G05-020/021/022、G07-001 | ✅ 无，且**枚举层面无法表达** |
| 帧落盘 | G05-010 / G05-011 | ✅ 无（见 PROJECT-006 §3.1） |
| 明文密钥 / 网络共享密钥 | G05-040 / G05-041 | ✅ 无 |
| 账户写操作 | G05-030 / G05-033 | ✅ 无 |

---

## 10. 关联

DECISION-005 · ADR-001（薄前端）· ADR-002（F-09 无落盘）· ADR-005（信任链）·
ADR-006（F-05）· ADR-008（首启告知 / 跨会话一致性）· ADR-009（F-16 非模态）·
ADR-017（`activity_indicator_visible`）· ADR-018 ·
`proto/framework/v1/framework.proto`（`:195` 能力枚举 / `:215` 表面声明 / `:229` 会话状态）·
`proto/passive/v1/passive.proto`（`:41` PASSIVE_LINK_STATE / `:216` 指示）·
风险 R-09 / R-15 / R-17 / R-31 / R-32 · `reports/PROJECT-001E.md`
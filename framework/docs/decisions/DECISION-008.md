# DECISION-008 minSdk 最终裁决

| 项 | 值 |
|---|---|
| 状态 | **ACCEPTED** |
| 裁决日期 | 2026-10-08 |
| 裁决人 | ARCH-009（总架构 Agent），授权来源 PROJECT-001G |
| 关联 | ADR-008（前台服务类型）/ ADR-005（F-01 StrongBox）/ ADR-010 §10.3（沙箱）/ ADR-015（断网 L0） |
| 落地 | `app/androidApp/module.yaml`（`minSdk` + `targetSdk`） |
| 同时修正 | `module.yaml` 缺 `//app/frontend-core` 依赖（见 §6） |

---

## 1. 问题

`app/androidApp/module.yaml` 从未声明 `minSdk`，因此构建工具采用默认值。
PROJECT-001E 把它列为待决项，因为它同时受四条已 ACCEPTED 的约束拉扯。

**不能继续搁置**：minSdk 决定了
① 前台服务类型能否精确声明、② StrongBox 可用性、
③ 分区存储是否生效（帧落盘的一条隐性通道）、④ 精确类型权限的处理时机。

---

## 2. 裁决

> **D-008：`minSdk = 29`（Android 10），`targetSdk = 34`（Android 14）。**

### 2.1 为什么是 29

| # | 约束 | 29 如何满足 | 低于 29 的后果 |
|---|---|---|---|
| 1 | **ADR-008 前台服务类型** | `android:foregroundServiceType` 属性**自 API 29 引入** | 无法精确声明类型 → **直接违反 ADR-010 §10.3** 的沙箱前提（模块不得自开监听端口等约束依赖宿主能精确声明服务类型） |
| 2 | **精确类型权限** | `FOREGROUND_SERVICE_CAMERA/_MICROPHONE/_CONNECTED_DEVICE` 自 **API 34** 强制；29 是能同时容纳"声明类型"与"分版本处理权限"的最低版本 | <29 无类型系统，>34 才需 preflight —— 29 是两者的交集下界 |
| 3 | **ADR-005 F-01 StrongBox** | StrongBox Keystore 自 **API 28** 引入；29 已覆盖 | 26/27 无 StrongBox → R-01（无 StrongBox 设备承载账户级签名）从"采购问题"变成"平台不可能" |
| 4 | **封堵帧落盘的隐性通道** | 分区存储（scoped storage）自 **API 29 强制** | <29 任何有存储权限的模块都能写共享存储 → F-09 的面显著扩大 |
| 5 | **隐私告知一致性** | Android 10 起权限粒度更细（位置/存储分离），与 ADR-008「只告知摄像头与麦克风」的最小告知面一致 | 旧版本上"存储"权限会诱导过度告知 |

**29 是同时满足这五条的最低值**，而非任取。

### 2.2 为什么 `targetSdk = 34`

`targetSdk` 决定**行为变更是否生效**。取 34 是因为：

- API 34 的前台服务类型强制要求已在 `ForegroundHostService.preflightApi34` 中实现
  （缺权限时**不启动并降级**，而非让系统抛 `SecurityException`）；
- API 34 的 `dataExtractionRules` 已按 DECISION-006 落地；
- 不取 34 会使这些防护**在运行时完全不生效**——
  声明了却未启用，等于没有。

---

## 3. 与"契约假设 ≥9"的偏离

### 3.1 事实核对

已实读 `proto/**/*.proto`：**契约不含任何 API level / minSdk 字段**。

因此"契约假设 ≥9"**不是契约条款**，而是 PROJECT-000 起各 ADR 注释中的工程假设。

### 3.2 兼容性影响

| 项 | 影响 |
|---|---|
| 契约（proto） | **无影响** —— 契约不声明平台版本，且契约语言与平台无关 |
| ADR-010 `framework_api` 窗口 | **无影响** —— 该窗口是框架 API 版本（`major.minor`），与 Android API level 无关 |
| 模块兼容性 | **无影响** —— 模块面向 `framework_api`，不面向 Android API level |
| 已交付代码 | **无影响** —— `frontend-core` 是纯 Kotlin/JVM；`server` 是 JVM |
| 设备覆盖 | Android 10 以下设备（API < 29）**不被支持** |

### 3.3 是否需要 ADR 更新

| ADR | 是否需更新 |
|---|---|
| ADR-005 | 否。F-01 要求 TEE/StrongBox；29 覆盖。ADR 未声明平台版本下限 |
| ADR-008 | 否。未声明平台版本 |
| ADR-010 | 否。`framework_api` 与平台版本无关 |
| ADR-015 | 否。未声明平台版本 |

**结论：无需修改任何已 ACCEPTED 的 ADR。** 本决策是**收紧**而非改变语义——
ADR 的要求在 29 上**全部可满足**，在更低的版本上反而**不可满足**。

### 3.4 是否需要 FROZEN-CHANGE

**不需要**。`app/androidApp/module.yaml` 与 `AndroidManifest.xml` 均**不在 `freeze.lock` 覆盖范围**
（refresh-lock 的 coverage 清单不含 `app/**`）。

本决策落地的两处文件均非冻结面。

---

## 4. 替代方案与否决理由

| 方案 | minSdk | 否决 / 采纳理由 |
|---|---|---|
| **A** | **29** | **采纳**。同时满足五条约束的最低值 |
| B | 28 | 仅差 1，但 28 与 29 的唯一区别就是分区存储（约束 4）。省一个版本不换取任何东西 |
| C | 26（8.0） | 无 `foregroundServiceType` → **直接违反 ADR-010 §10.3** |
| D | 24（7.0） | 同 C，且无运行时权限模型（首启告知无法成立） |
| E | 33 | 多要求 4 个版本，收窄设备面但不增加任何安全保证——29 已满足全部五条 |
| F | 维持默认（不声明） | **最坏**：默认值随工具链版本漂移，且不可审计 |

### 4.1 为什么不取更高（如 33/34）

更高版本会**收窄设备覆盖**（Android 12/13 占比仍高），但**不增加任何安全保证**——
第 2 条约束的精确类型权限由 `targetSdk = 34` 而非 `minSdk` 激活。

minSdk 决定"**能不能运行**"，targetSdk 决定"**行为怎么变**"。
把两者混为一谈会导致为了激活行为变更而抬高 minSdk——那是用设备覆盖换行为控制，
方向错了。

---

## 5. 影响分析

### 5.1 正向

| 项 | 影响 |
|---|---|
| 前台服务类型 | 可精确声明 → ADR-010 §10.3 沙箱约束有前提 |
| StrongBox | 覆盖 → R-01 回归为"采购问题"而非"平台不可能" |
| 帧落盘 | 分区存储生效 → F-09 面收窄 |
| 权限粒度 | 更细 → ADR-008 最小告知面可实现 |
| 可审计性 | 从"工具链默认"变为"显式声明 + 本决策留痕" |

### 5.2 代价

| 项 | 影响 |
|---|---|
| 设备覆盖 | Android 10 以下不支持（约占 2018 年前设备的存量） |
| 迁移 | 无数据迁移需求（项目尚未发布） |

### 5.3 残余风险

| ID | 风险 | 处置 |
|---|---|---|
| **R-36**（新增） | API 34+ `startForeground` 前置权限要求在**更晚版本**上继续加严（如 Android 15 的 `BOOT_COMPLETED` 类限制） | `preflightApi34` 已按"版本 ≥ N 才检查"的形态设计，后续版本扩展为 `preflightFor(sdkInt)` 而非新方法 |

---

## 6. 同时修正的一处缺陷（PROJECT-001E 遗留）

`DECISION-007` 与 `reports/PROJECT-001E.md` §1.2 均声称
「同时更新了 `app/androidApp/module.yaml` 使其依赖该模块」。

**实际该依赖从未落地。** `module.yaml` 的 dependencies 中没有 `//app/frontend-core`，
而 PROJECT-017 的 `MainActivity.kt` / `ForegroundHostService.kt` / `DisSleepyCatApplication.kt`
全部 import `com.example.dissleepycat.frontend.*` —— **必然编译失败**。

因 R-31（`maven.google.com` 不可达）Android 模块无法编译，**该缺陷从未被执行验证暴露**。

本次已补上 `//app/frontend-core` 依赖。

> **教训**：报告声称的改动若未被任何执行验证覆盖，就会成为事实上的假陈述。
> 与 R-10 的教训同源——**没有第二实现或执行验证的"已做"，只是"声称已做"**。

---

## 7. 签署

| 角色 | 代号 | 结论 | 日期 |
|---|---|---|---|
| ARCH | ARCH-009 | **APPROVE** | 2026-10-08 |
| SEC | SEC-009 | **APPROVE** | 2026-10-08 |

SEC 审查依据：29 是 `foregroundServiceType`（API 29 引入）、StrongBox（API 28）、
分区存储（API 29 强制）三条约束的交集下界；不取更高版本是因为精确类型权限由
`targetSdk` 而非 `minSdk` 激活。本决策**收紧**而非改变任何 ADR 语义，
四份相关 ADR 均无需更新；落地文件不在 `freeze.lock` 覆盖范围，无需 FROZEN-CHANGE。

计数器签名（人类安全负责人）：PENDING —— 见 G-01。

## 8. 变更规则

本决策进入冻结区。修改需新增 DECISION 并将本决策标 `SUPERSEDED`。

## 9. 关联

ADR-005（F-01 StrongBox）· ADR-008（首启告知 / 前台服务）· ADR-010（§10.3 沙箱）·
ADR-015（断网 L0 白名单）· ADR-017（locale）· DECISION-006（备份策略）· DECISION-007 ·
`reports/PROJECT-017.md` §8 · `reports/PROJECT-001G.md` · 风险 R-01 / R-09 / R-31 / R-36
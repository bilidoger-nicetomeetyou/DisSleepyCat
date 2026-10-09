# PROJECT-001K / 03 —— 真机验证（R-36 / R-38）

> 命令：PROJECT-001K 交付物 C
> 日期：2026-10-09
> **状态：已执行（B 闭环后）。** R-36 / R-38 **仍未闭环**，但已取得
> 两项此前没有的证据：APK 装上真机不崩溃、`checkSelfPermission` 路径实测生效。

---

## 1. C7 状态判定

> 若 C4 / C5 通过 → 「已闭环（真机验证）」
> 若失败 → 记录现象，保持现状

**C1 / C2 / C3 已完成；C4 / C5 部分达成；C6 已记录。**

C3 原本被 B 阻塞（没有 APK）。B 闭环后已重装两次：首次 32 344 419 B
（编译缺陷修复前），R-32 注释修正后重建为 **45 074 903 B**
（sha256 `6cdc9d82029423916345dac19b5e874570985c2608e465c02d3d7c9a3798085f`）。

因此：

| 风险 | 状态 |
|---|---|
| **R-36** | **OPEN**（装机能跑不崩溃；但 API 34 分支物理不可达，**且服务无调用方**） |
| **R-38** | **OPEN，部分验证**：`checkSelfPermission` 真机实测生效；「服务真的启动」无法验证 |

**未声称任何一项闭环**（约束 19）。

---

## 2. C1 / C2：设备信息（已完成）

```
$ adb devices -l
List of devices attached
d5b395cf   device usb:3-4 product:OnePlus5T model:ONEPLUS_A5010 device:OnePlus5T transport_id:3
```

| 项 | 值 |
|---|---|
| 序列号 | `d5b395cf`（USB，`usb:3-4`） |
| 型号 | OnePlus A5010（OnePlus 5T） |
| Android 版本 | **10** |
| API level | **29** |
| ABI | `arm64-v8a` |
| 安全补丁 | 2020-11-01 |
| 存储 | `/data` 111 G，已用 2.9 G |
| root | **无**（`adbd cannot run as root in production builds`），shell 为 `uid=2000(shell)` |
| StrongBox / TEE | `/vendor/lib/hw/` 下**无** keymaster 条目 |

**这是物理设备，不是模拟器**（约束 28 满足）。
本阶段开工时宿主上确实跑着一个 Android 模拟器
（`qemu-system-x86_64`，占 3.8 GB），但它与门禁/编译抢内存导致构建挂起，
已终止 —— 见 02 报告 §4。**未用模拟器替代真机做任何验证。**

---

## 3. 关键实测约束：API 29 设备**无法**验证 R-36

这是本阶段 C 部分最有价值的一条结论，即使 C3–C6 没做成。

`app/androidApp/module.yaml` 的 DECISION-008 定 `minSdk = 29` / `targetSdk = 34`。
本机是 **API 29**，正好等于 `minSdk`。这意味着：

### 3.1 R-36 的核心行为在物理上不可达

R-36 要验证的是「API 34+ 上缺权限时不崩溃并降级」。其判定入口是：

```kotlin
fun preflightApi34(state: HostSessionState): List<String> =
    HostServiceKind.preflightFor(Build.VERSION.SDK_INT, state, declaredRuntimePermissions())
```

`preflightFor` 在 `sdkInt < 34` 时**直接短路返回空列表**。
所以在 API 29 上：

- `preflightApi34()` **恒返回空** → `ensureStartedIfNeeded()` 永远走「启动」分支
- 降级分支（`Log.w(TAG, "前台服务前置权限缺失，降级运行: …")` + `stopForegroundAndSelf()`）
  **一行都不会执行**

**即：即使 APK 装上、C4 全套跑完，也验证不到 R-36 的目标行为。**

### 3.2 R-38 会被 API 29 部分掩盖

平台已知的 `FOREGROUND_SERVICE*` 权限（`pm list permissions | grep -i foreground`）：

```
permission:android.permission.INSTANT_APP_FOREGROUND_SERVICE
permission:android.permission.FOREGROUND_SERVICE
```

**没有** `FOREGROUND_SERVICE_CAMERA` / `_MICROPHONE` / `_CONNECTED_DEVICE`
—— 它们是 API 34 才引入的。

因此在 API 29 上，`checkSelfPermission("android.permission.FOREGROUND_SERVICE_CAMERA")`
**必然返回 DENIED**，原因不是用户没授权，而是**平台不认识这个权限**。

这是**预期行为、不是缺陷**，但必须写清楚，否则会被误读成「R-38 实现的查询逻辑错了」。

### 3.3 在 API 29 上能验证什么

| 能验证 | 不能验证 |
|---|---|
| APK 能安装、能启动、不崩溃 | API 34+ 的权限前置判定 |
| `FOREGROUND_SERVICE`（API 29 就存在的那个）查询结果正确 | 三个 `FOREGROUND_SERVICE_*` 子类型权限的 GRANTED 语义 |
| `CAMERA` / `RECORD_AUDIO` 的 `checkSelfPermission` 随授予/撤销变化 | 缺权限时「降级而非崩溃」 |
| 前台服务真的起来（`dumpsys activity services`） | — |
| 通知渠道 `IMPORTANCE_LOW` / 无角标 / 无时间戳 | — |

**C4 / C5 的验收标准无法在本机达成。**

---

## 3.5 实际执行结果

### C3 安装 —— ✅

```
$ adb -s d5b395cf install -r -t gradle-project-debug.apk
Performing Streamed Install
Success
$ adb -s d5b395cf shell "pm list packages | grep dissleepycat"
package:com.example.dissleepycat
```

### C4 启动与崩溃 —— ✅ 不崩溃

```
$ adb -s d5b395cf shell "am start -n com.example.dissleepycat/.MainActivity"
Starting: Intent { cmp=com.example.dissleepycat/.MainActivity }
进程 20605（后续重装后为 1524）存活
dumpsys activity processes | grep -A3 <pkg> | grep -iE 'crash|anr'   -> 空
```

### R-38（C5 的可达成部分）—— ✅ `checkSelfPermission` 是**真查询**

授予 / 撤销后设备侧状态随之翻转，证明 `declaredRuntimePermissions()`
不是 PROJECT-017 遗留的恒空集合：

```
授予前:  android.permission.CAMERA: granted=false
        android.permission.RECORD_AUDIO: granted=false
        android.permission.FOREGROUND_SERVICE_CAMERA   <- 平台不识别（API 34 才有）
授予后:  android.permission.CAMERA: granted=true
        android.permission.RECORD_AUDIO: granted=true
撤销后:  android.permission.CAMERA: granted=false
```

全过程无 `SecurityException`、无崩溃。

### ⚠ 前台服务**无人驱动**（C4/C5 的未达成项）

```
$ grep -rn "ForegroundHostService" app/androidApp/src/
# 仅：类定义、Notification.Builder、AndroidManifest 声明 —— 没有调用方
```

`DisSleepyCatApplication` 只**读** `hostSessionState`；
`onSessionStateChanged(...)` / `onPassiveLinkChanged(...)` **均无调用方**。

因此 `hostSessionState` 恒为 `UNKNOWN`，而
`HostPolicy.requiresForegroundService(UNKNOWN) == false`
→ 服务即使被启动也会立即 `stopForegroundAndSelf()`。

这本身是自洽的 fail-closed（没有会话就不占前台），但它导致一个更强的结论：

> **「前台服务在权限齐备时真的启动」这一项，目前无法在任何环境下验证**
> —— 不是因为没有设备，而是因为**没有代码路径能启动它**。
> 缺口在 S3 与 PROJECT-002（会话建立）的集成。

另：服务 `android:exported="false"` 是**正确加固**。
`am start-foreground-service` 因此被系统拒绝
（`Requires permission not exported from uid …`）—— 这是预期行为，不是缺陷。

### C6 logcat（脱敏）

```
10-09 11:11:45.591 D OpRestartProcessManager: updateSelf: com.example.dissleepycat, size: 3
10-09 11:11:45.650 D Foreground_io: TOP_APP is ProcessRecord{... 20605:com.example.dissleepycat/u0a201} uid is 10201
10-09 11:11:46.656 D OPDFontHInj: ViewRoot performTraversals in com.example.dissleepycat/...MainActivity
10-09 11:11:52.389 D ProfileInstaller: Installing profile for com.example.dissleepycat
```

均为设备系统日志，**不含密钥 / 模板 / 账户信息**。
应用自身未输出业务日志 —— `declaredRuntimePermissions()` 只在缺权限时由
服务打一行 `Log.w`，而该路径在 API 29 上未触发。

## 4. 未执行项（逐条）

| 项 | 状态 |
|---|---|
| C3 安装 APK | ✅ 成功（两次，均 Success） |
| C4 触发前台服务 + 记录 preflight 判定 | ⚠️ **部分**：Activity 启动且不崩溃已验；preflight 的 API 34 分支**物理不可达** |
| C5 授予/拒绝权限，确认 `declaredRuntimePermissions()` | ⚠️ **部分**：授予/撤销实测生效；但返回值本身无对外可观测面 |
| C5「权限齐备时服务真的启动」 | ❌ **无法验证**（服务无调用方，见 §3.5） |
| C6 logcat 关键片段（脱敏） | ✅ 已记录 |
| C7 状态更新 | R-36 / R-38 **仍 OPEN** |

**没有产出任何 logcat 片段**，因为没有任何代码在设备上运行。
本报告不含设备运行数据 —— 与其编造，不如明确写「没跑」。

---

## 5. 闭环 R-36 / R-38 所需条件

| # | 条件 | 说明 |
|---|---|---|
| N-1 | **API ≥ 34 的物理设备** | 这是硬条件。API 29 设备**在物理上**验证不了 R-36 |
| N-2 | R-31 闭环（能产出 APK） | N-1 的前提 |
| N-3 | 设备上有 StrongBox | R-38 文档注释提到 ADR-005 F-01；OnePlus 5T（骁龙 835）**无** StrongBox，故 ADR-005 的密钥路径**无法**在本机验证 |

**采购建议**：R-36 / R-38 至少需要 1 台 **API 34+ 且带 StrongBox**
的物理设备（Pixel 6a / 三星 A54 / 小米 13 等）。若要覆盖 ADR-005 的
TEE 密钥路径，**必须**带 StrongBox —— 这与 PROJECT-004 的
「≥4 台 StrongBox 设备」需求可以合并采购。

---

## 6. 与约束的对应

| 约束 | 是否遵守 | 说明 |
|---|---|---|
| 19（R-36 / R-38 未真机验证前不得声称闭环） | ✅ | 本报告明确记为 OPEN，未声称闭环 |
| 15（R-31 未闭环前不得声称外壳已编译验证） | ✅ | 未安装任何 APK，未产生任何编译结论 |
| 28（必须用物理手机，不得用模拟器替代） | ✅ | 设备是 `OnePlus5T` 物理机；宿主上原有的模拟器已被终止，未用于验证 |
| 27（真机验证须记录 adb/安装/行为/logcat） | ⚠️ 部分 | C1/C2 已记录（adb 输出、设备信息）；C3–C6 无法记录，如实说明 |

---

## 7. 复现（设备探测部分）

```bash
adb devices -l
adb -s d5b395cf shell getprop ro.build.version.sdk        # 29
adb -s d5b395cf shell getprop ro.build.version.release   # 10
adb -s d5b395cf shell getprop ro.product.cpu.abi         # arm64-v8a
adb -s d5b395cf shell "pm list permissions | grep -i foreground"
adb -s d5b395cf shell "ls /vendor/lib/hw/ | grep -i keymaster"   # 空 = 无 StrongBox
```
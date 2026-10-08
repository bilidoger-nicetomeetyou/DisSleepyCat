# PROJECT-001K / 03 —— 真机验证（R-36 / R-38）

> 命令：PROJECT-001K 交付物 C
> 日期：2026-10-09
> **状态：未执行（被 B 阻塞）。** R-36 / R-38 **均未闭环**，且**不能**声称闭环。

---

## 1. C7 状态判定

> 若 C4 / C5 通过 → 「已闭环（真机验证）」
> 若失败 → 记录现象，保持现状

**C1 / C2 已完成；C3–C6 未执行。** 原因是 C3（安装 APK）的前置条件
——B3 产出的 APK —— **不存在**：`./kotlin build -m androidApp` 至今未成功
（见 02 报告）。

因此：

| 风险 | 状态 |
|---|---|
| **R-36** | **OPEN**，且本阶段**新增一条实测约束**：现有真机是 API 29，**API 34 路径物理上不可达**（见 §3） |
| **R-38** | **OPEN**，未做任何真机验证 |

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

## 4. 未执行项（逐条）

| 项 | 状态 | 原因 |
|---|---|---|
| C3 安装 APK | 未执行 | 无 APK（B2 未成功） |
| C4 触发前台服务 + 记录 preflight 判定 | 未执行 | 同上；且即使执行也测不到 API 34 分支（§3.1） |
| C5 授予/拒绝权限，确认 `declaredRuntimePermissions()` | 未执行 | 同上 |
| C6 logcat 关键片段（脱敏） | 未执行 | 同上 |
| C7 状态更新 | 已更新为 OPEN | — |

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
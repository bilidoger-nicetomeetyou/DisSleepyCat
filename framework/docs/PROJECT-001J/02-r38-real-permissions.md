# PROJECT-001J · 02 R-38 真实权限实现

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 授权 | PROJECT-001J B：改 `ForegroundHostService.kt`（`declaredRuntimePermissions()` 真实实现）+ `AndroidManifest.xml`（权限声明） |
| 状态 | **已修复（未真机验证）** |
| 真机验证 | ❌ **未验证**（R-31 未闭环） |
| 冻结变更 | CR-012（新增 `G05-072`） |

---

## 1. **首要发现：PROJECT-001I 引入了一处生产缺陷**

在本卡准备 R-38 改动时，发现 `declaredRuntimePermissions()` **不存在**。
进一步比对发现 PROJECT-001I 提交（`9b541b8`）**从 `ForegroundHostService.kt`
删除了两个函数**：

| 被删 | 后果 |
|---|---|
| `declaredRuntimePermissions()` 定义 | `preflightApi34` 引用未定义符号 |
| `ensureStartedIfNeeded()` **整个函数** | `onStartCommand` 引用未定义符号（4 处调用） |

**该文件无法编译。**

### 1.1 事故现场

```diff
-    fun preflightApi34(state: HostSessionState): List<String> {
-        if (Build.VERSION.SDK_INT < 34) return emptyList()
-        ...
+    fun preflightApi34(state: HostSessionState): List<String> =
+        HostServiceKind.preflightFor(
+            Build.VERSION.SDK_INT, state, declaredRuntimePermissions(),
+        )
-
-    private fun declaredRuntimePermissions(): Set<String> = emptySet()
-
-    private fun ensureStartedIfNeeded(state: HostSessionState): Int {
-        if (!HostPolicy.requiresForegroundService(state)) {
-            ...
         // API 34+：缺运行时权限时**不启动**，降级而不是崩溃
         val missing = preflightApi34(state)
```

### 1.2 根因

PROJECT-001I 的替换逻辑以「从 `fun preflightApi34` 之后**第一个** `}`」为区间边界。
改写后的函数**没有**闭合大括号，于是该边界一路吞到下一个函数的结尾。

**这是脚本化文本编辑的典型失效**：用启发式边界（"下一个 `}`"）代替语法感知边界。

### 1.3 为什么三重防护都没抓到

| # | 防线 | 为什么没抓到 |
|---|---|---|
| 1 | 编译器 | R-31：`maven.google.com` 被封锁，androidApp **无法编译** —— 唯一能抓到的防线本来就不可用 |
| 2 | 门禁 | 无任何规则断言该文件的**结构**（只断言内容模式） |
| 3 | 人工审阅 diff | 改动**已提交**，`git diff` 为空 —— **破坏成为基线**，审阅者看不到任何东西 |

第 3 点最危险：它把「引入缺陷的那次改动」变成「看不出变化的基线」。
本卡的 `git diff 067c8e1 9b541b8` 至今仍能完整重现事故，
但仅看当前 HEAD 的 `git diff` 什么都看不到。

### 1.4 处置

已从 PROJECT-001H 提交（`067c8e1`）恢复两个函数，并重做 R-36 委托与 R-38 实现。
与 001H 的差异经逐行核对，**只有 3 处**：`import` / `preflightApi34` / `declaredRuntimePermissions`。

### 1.5 可推广教训（**同族第三次**）

| # | 何时 | 事件 | 损失 |
|---|---|---|---|
| 1 | PROJECT-001E | 报告声称加了 `frontend-core` 依赖，实际未加 | 文档与实际不符 |
| 2 | PROJECT-001H | 注入 harness 的 `rmtree(probe.parent)` 删光两个冻结目录 | 仓库内容 |
| 3 | **PROJECT-001I** | **脚本化编辑误删 2 个生产函数并提交** | **可编译性** |

三次的共同点：**没有第二实现或执行验证**。
前两次损失工具与仓库，第三次损失的是**生产源码的可编译性**。

> **对「无法编译验证」的代码做编辑，风险等级必须等同于生产代码。**
> 本项目此前把 androidApp 当作「反正编不了」的次要目标 —— 该认知已被证伪。

---

## 2. AH1：把「文件结构」变成机械断言

`G05-072` / `tools/gate/checks/android-host-invariants.sh`：

| 检查 | 断言 | 防的是什么 |
|---|---|---|
| **AH1** | 宿主服务 7 个必需入口点必须存在 | **PROJECT-001I 事故形态** |
| AH3 | Manifest 必须声明 4 个 `FOREGROUND_SERVICE_*` 精确类型权限 | 代码用到的权限未声明 |
| AH4 | Manifest 无重复 `<uses-permission>` | 重复声明 |
| AH5 | 权限查询必须是 `checkSelfPermission`；禁 `PermissionChecker` / `BuildConfig` 变体 | 约束 27 |
| AH6 | 权限查询不得以 `emptySet()` 兜底 | R-38 桩回归 |

### 2.1 AH1 由**已发生的真实事故**驱动

不是「为看起来更严」而新增（PROJECT-001H 约束 25）：
PROJECT-001H 曾因同一判据**撤销** W7（「为一个已被覆盖的性质再加规则，
只会让门禁更吵，不会更严」）。AH1 不同 —— 没有任何既有机制覆盖它，
且它已造成实际损失。

### 2.2 五条各附负向验证，全部命中

| 验证 | 结果 |
|---|---|
| 删掉 `ensureStartedIfNeeded`（**001I 事故形态**） | ✅ 捕获 |
| 删掉 `declaredRuntimePermissions` | ✅ 捕获 |
| 删掉 `FOREGROUND_SERVICE_CONNECTED_DEVICE` 声明 | ✅ 捕获 |
| 重复声明权限 | ✅ 捕获 |
| 改用 `PermissionChecker` 变体 | ✅ 捕获 |
| 恢复 `emptySet()` 桩 | ✅ 捕获 |

其中前两条已注册为 `self-test.sh` 的**永久回归测试**。

---

## 3. 本脚本自身的缺陷（被 PROJECT-001I 的守卫抓到）

首版 `android-host-invariants.sh` 的 AH3 **打印 `FAIL:` 却退出 0** ——
内嵌 Python 只在 `except` 分支 `sys.exit(1)`，正常失败路径只 `print` 不 `exit`。

即：**检查脚本自己犯了它要检查的那类错误**。

它被 `self-test.sh` 的「断言是**哪个编号**捕获的」守卫发现：

```
[FAIL] 删掉精确类型权限声明 -> 被捕获但**预期的断言编号未出现**: G05-072
```

> 这是 PROJECT-001I 引入该守卫的直接回报：
> 若只看退出码，本缺陷会以「注入被捕获」的面目通过 —— 而它根本没被捕获。

已修：内嵌 Python 用 `problems` 计数并以 `sys.exit(1)` 收尾；
`dsf_result_emit` 上报真实 `fail` 数而非硬编码 0。

---

## 4. B1/B2：`declaredRuntimePermissions()` 真实实现

```kotlin
private fun declaredRuntimePermissions(): Set<String> {
    val states = HostServiceKind.permissionStates(HostServiceKind.entries.toList()) { perm ->
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) {
            HostServiceKind.PermissionState.GRANTED
        } else {
            HostServiceKind.PermissionState.DENIED
        }
    }
    return states.filterValues { it == HostServiceKind.PermissionState.GRANTED }.keys
}
```

| 约束 | 落实 |
|---|---|
| 27：用 `checkSelfPermission` | ✅ 平台 API，**不引入新依赖**（见 §4.1） |
| 27：权限清单与 `requiredFor` 的 `FOREGROUND_SERVICE_*` 一一对应 | ✅ 7 项新测试锁定，见 §5 |
| 27：结果含 GRANTED 与 DENIED 两类语义 | ✅ 新增 `PermissionState` 枚举，见 §4.2 |
| 27：**无兜底路径** | ✅ `probe` 异常向上抛出，测试锁定 |
| B1：`preflightApi34` 委托形态**不变** | ✅ 仅替换 `declaredRuntimePermissions` 本体 |

### 4.1 为什么用平台 API 而非 `ContextCompat.checkSelfPermission`

约束 27 允许两者，但本卡选平台 API：

**R-31 下 androidApp 无法编译验证。** `ContextCompat` 来自 `androidx.core`，
该依赖当前**不是** androidApp 的直接依赖（由 `activity-compose` 间接带入），
而按 Kotlin Toolchain 文档「依赖的依赖默认**不**进入编译类路径」 ——
即 `ContextCompat` 可能**根本不在编译类路径上**，产生一个我无法发现的编译错误。

平台 `Context.checkSelfPermission` 自 API 23 起可用（DECISION-008 定 `minSdk = 29`），
**零新增依赖**。

> **无法编译验证的环境下，新增依赖是不可接受的风险。**

### 4.2 为什么 GRANTED / DENIED 两类语义是必需的

只返回「已授予的集合」会**丢掉 DENIED 这一侧信息**：

| 场景 | 只返回 granted 集合 | 返回两类语义 |
|---|---|---|
| 全部权限未授予 | `emptySet()` | `{FOREGROUND_SERVICE: DENIED, ...}` |
| **根本没查**（原桩） | `emptySet()` | `{...: DENIED}` 但**不可达**（无 `probe` 调用） |

两者在 `emptySet()` 下**无法区分** —— 而这正是 R-38 桩的形态：
`declaredRuntimePermissions() = emptySet()` 使 API 34+ 上
`preflightApi34` 恒返回「全部缺失」-> 前台服务**永不启动**，
且方向是 fail-closed（不崩），因此门禁全绿掩盖了它。

携带 DENIED 使「查了并拒绝」与「根本没查」在**类型上**就不同
（前者必经过 `probe`）。

### 4.3 职责切分：判定逻辑可测，平台查询留下

```
frontend-core (纯 JVM，可在无 Android SDK 的 CI 上测)
  HostServiceKind.PermissionState         GRANTED / DENIED
  HostServiceKind.allRuntimePermissions()  清单（与 Manifest 核对用）
  HostServiceKind.permissionStates()      查询 + 判定（probe 注入）
  HostServiceKind.grantedPermissions()     由上者派生
        ▲ probe 注入
        │
app/androidApp（平台查询）
  declaredRuntimePermissions() = grantedPermissions(kinds) { checkSelfPermission(it) }
```

`grantedPermissions` 由 `permissionStates` **派生**，
保证「查过的集合」与「判定使用的集合」**永远一致** —— 两个独立来源必然漂移。

---

## 5. B4：frontend-core 侧 7 项新测试

| 测试 | 锁定的不变量 |
|---|---|
| `testAllRuntimePermissionsMatchesServiceKinds` | 清单恰为 4 项 `FOREGROUND_SERVICE*`，与三种服务种类一一对应 |
| `testAllRuntimePermissionsEmptyWhenServiceNotRequired` | 不需要前台服务时清单为空 |
| `testPermissionStatesCarryBothGrantedAndDenied` | DENIED 也必须出现在结果里 |
| `testGrantedPermissionsIsDerivedSubsetOfStates` | granted 是 states 的真子集，两侧各自正确 |
| `testPermissionProbeFailurePropagates` | **查询失败必须抛出**（无兜底路径） |
| `testGrantedPermissionsDrivesPreflightFor` | `grantedPermissions` 的输出可直接喂给 `preflightFor` |
| `testPermissionListIsExactlyFourFgsPermissions` | 权限清单恰 4 项、顺序稳定、无重复 |

`frontend-core` 38 → **52**（+14：本卡 7 项权限 + PROJECT-001H/D 的 7 项版本分支）。

---

## 6. B3：Manifest 权限

`AH3` 实测结果：Manifest **已**声明全部 4 个 `FOREGROUND_SERVICE_*` 权限，
且**无重复声明** —— PROJECT-017 S4 的声明是完整的。

因此**本卡未修改 `AndroidManifest.xml`**（无需补齐）。

但此前**没有任何门禁断言**这一点。新增的 `AH3` / `AH4` 使其成为常设约束，
防止将来删减 Manifest 时无声退化。

---

## 7. B5：状态声明

| 项 | 状态 |
|---|---|
| 桩 -> 真实实现 | ✅ 已完成 |
| GRANTED/DENIED 语义 | ✅ 已完成 |
| 无兜底路径 | ✅ 已完成 |
| Manifest 一致性 | ✅ 已确认完整，并由 `AH3`/`AH4` 机械化 |
| 纯 JVM 测试覆盖 | ✅ 7 项 |
| **真机行为** | ❌ **未验证**（R-31 未闭环） |
| **R-38 状态** | **已修复（未真机验证）** |

**不声称** API 34+ 上的实际前台服务启动行为已验证 ——
那需要真机与 R-31 双重条件。

---

## 8. 遗留的命名债

`declaredRuntimePermissions` 现在**查询**平台实际授予状态，名字里的 `declared`
不再准确。保留该名是为了避免改动 `preflightApi34` 的调用形态
（PROJECT-001I A 已定，PROJECT-001J B 再次限定「不改动委托形态」）。

建议在允许改动调用形态的阶段一并重命名为 `grantedRuntimePermissions()`。

---

## 9. 关联

ADR-008（前台服务类型 / 权限粒度）· DECISION-008（`minSdk = 29`，
`Context.checkSelfPermission` 自 API 23 起可用）·
`app/androidApp/src/ForegroundHostService.kt` ·
`app/androidApp/src/AndroidManifest.xml`（未修改）·
`app/frontend-core/src/HostPolicy.kt`（`PermissionState` / `permissionStates`）·
`app/frontend-core/test/FrontendCoreTest.kt`（7 项）·
`tools/gate/checks/android-host-invariants.sh` ·
`tools/gate/rules/GATE-05.yaml`（`G05-072`）·
`tools/gate/self-test.sh`（3 项回归注入）·
`framework/freeze/CHANGELOG-frozen.md` CR-012 ·
`reports/PROJECT-001J.md` §B · 风险 R-31 / R-33 / R-36 / R-38

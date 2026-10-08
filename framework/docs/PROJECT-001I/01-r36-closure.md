# PROJECT-001I · 01 R-36 闭环（androidApp 单 oracle）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 授权 | PROJECT-001I A：允许改 `app/androidApp/src/ForegroundHostService.kt`，**改动 ≤ 10 行** |
| 实际改动 | **9 行**（原块 23 行 -> 新块 9 行） |
| 状态 | **部分缓解（结构 + 委托）**；真机行为**未验证** |
| 冻结变更 | CR-011（新增 `G05-070` / `G05-071`） |

---

## 1. 改造前的状态

PROJECT-001H 把版本化的前置检查放进 `frontend-core`：

```kotlin
HostServiceKind.preflightFor(sdkInt, state, granted): List<String>
HostServiceKind.knownGates / NEXT_UNMODELED_GATE_HINT
```

但 `androidApp` 侧仍是自己的内联实现：

```kotlin
fun preflightApi34(state: HostSessionState): List<String> {
    if (Build.VERSION.SDK_INT < 34) return emptyList()          // 第二个 oracle
    val granted = declaredRuntimePermissions()
    return HostServiceKind.missingRuntimePermissions(
        HostServiceKind.requiredFor(state), granted,
    )
}
```

**两份实现** = R-10 教训的同族问题。漂移方向具体且致命：
`frontend-core` 加了新版本门槛，`androidApp` 这份没有 ——
表现为**真机崩溃而 CI 全绿**（CI 只测得到 `frontend-core` 那份）。

---

## 2. 改造后

```kotlin
fun preflightApi34(state: HostSessionState): List<String> =
    HostServiceKind.preflightFor(
        Build.VERSION.SDK_INT, state, declaredRuntimePermissions(),
    )
```

| # | 要求 | 结果 |
|---|---|---|
| A1 | 委托 `preflightFor` | ✅ |
| A2 | 保留 `preflightApi34` 作为**薄包装**，实现**只**调用 `preflightFor` | ✅ 无任何内联判断 |
| 授权 | 改动 ≤ 10 行 | ✅ **9 行** |

`ensureStartedIfNeeded()` 的调用点**未动**，行为不变。

---

## 3. 负向验证（约束 27：改造前先证明规则会失败）

两条新规则在**改造之前**就已落地，并实测为 FAIL：

```
[FAIL] G05-070  -- 未找到要求的模式
[FAIL] G05-071  -- 命中 1: app/androidApp/src/ForegroundHostService.kt:76
```

这证明「若不改造，规则就会拦住」是**实测事实**，而非事后补记。

改造后：

```
[ok  ] G05-070
[ok  ] G05-071
```

### 3.1 两条规则缺一不可

| 只有 | 漏掉的失效 |
|---|---|
| `G05-070`（须有委派） | 把内联判断留着、外面再包一层委派 -> 仍是两个 oracle |
| `G05-071`（禁内联门槛） | 委派存在但旁边还留着 `SDK_INT < 34` -> 仍是两个 oracle |

### 3.2 两条注入（已注册进 `self-test.sh`）

| 注入 | 期望捕获 |
|---|---|
| 把 `preflightFor(` 改回 `missingRuntimePermissions(` | `G05-070` |
| 在委派前重新插入 `if (Build.VERSION.SDK_INT < 34) return emptyList()` | `G05-071` |

第二条刻意模拟「修好之后又被人加回内联判断」这一最可能的回归形态。

### 3.3 逐位等价（约束 26）

由 PROJECT-001H 的 `testPreflightForBehavesIdenticallyToApi34Gate` 保证：
遍历 **sdk 26..38 × 6 状态 = 78 个组合**，与旧表达式的输出逐一比对，全部一致。

本次改造**没有改动** `frontend-core`，因此该 78 组合测试的结论继续成立。

---

## 4. 必须显式声明：真机行为**未验证**（R-31）

`app/androidApp` **无法编译**（`maven.google.com` 被防火墙拦截，R-31）。
因此：

| 项 | 状态 |
|---|---|
| `preflightFor` 的逻辑正确性 | ✅ 已在 `frontend-core` 由 45 项 JVM 测试覆盖 |
| 委派点的**语法/类型**正确性 | ❌ **未验证**（无法编译） |
| 真机上的降级行为 | ❌ **未验证** |

**R-36 不闭环**，状态保持「部分缓解（结构 + 委托）」。

---

## 5. 顺带发现的真实缺陷（**不在本卡授权内，未修**）

`ForegroundHostService.kt` 中：

```kotlin
private fun declaredRuntimePermissions(): Set<String> = emptySet()
```

**恒返回空集**。因此在 API 34+ 上：

```
preflight 恒返回全部缺失权限（非空）
  -> ensureStartedIfNeeded 恒走降级分支
  -> **前台服务永不启动**
```

这是 PROJECT-017 S4 遗留的桩实现，fail-closed 方向（不会崩），但功能上
**API 34+ 设备上前台服务完全不工作**。

| 项 | 说明 |
|---|---|
| 是否本卡授权范围 | ❌ 否（授权仅限 `preflightApi34` 委托，≤10 行） |
| 是否已修 | ❌ **未修** |
| 登记为 | **R-38** |
| 修复前提 | 需要真实的运行时权限查询（`checkSelfPermission`），**且需要真机验证**（R-31） |

> **诚实声明**：R-36 的「委托」收口的是**架构层面的双 oracle**，
> 它**不**让功能变可用。`declaredRuntimePermissions` 仍是桩。

---

## 6. 关联

ADR-008（前台服务类型）· ADR-010 §10.3（沙箱前提）· DECISION-008（minSdk=29 / targetSdk=34）·
`app/androidApp/src/ForegroundHostService.kt`（`preflightApi34` / `declaredRuntimePermissions`）·
`app/frontend-core/src/HostPolicy.kt`（`preflightFor` / `VERSION_GATES`）·
`app/frontend-core/test/FrontendCoreTest.kt`（78 组合等价 + 6 项版本分支）·
`tools/gate/rules/GATE-05.yaml`（`G05-070` / `G05-071`）·
`tools/gate/self-test.sh`（2 项注入）·
`framework/freeze/CHANGELOG-frozen.md` CR-011 ·
`reports/PROJECT-001I.md` §A · 风险 R-31 / R-36 / R-38

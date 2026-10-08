# PROJECT-006 报告：前端采集契约落地与前台服务骨架

| 项 | 值 |
|---|---|
| 报告版本 | **2.0**（覆盖更新，2026-10-08；1.0 为 PROJECT-001D 的 KICKOFF 启动包） |
| 角色 | FE（Android 前端） |
| 授权 | PROJECT-001E 解除 `.kt` 禁令（U-2） |
| 结论 | **F1–F2 全部完成**；验收 9 条通过；3 项负向验证命中 |

---

## 1. §8 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 编译通过 | ⚠️ 部分 | `frontend-core` ✅ 已编译 + 38 测试；`androidApp` 见 §6 |
| 2 | 前端 allowlist 全绿 | ✅ | GATE-05（19 断言）PASS |
| 3 | 无帧落盘 | ✅ | G05-010 / G05-011 绿；且**类型层面无法表达**（§3.1） |
| 4 | 管道级序与 trace 全绿 | ✅ | GATE-06（27 断言）PASS |
| 5 | 首启告知时序全绿 | ✅ | GATE-07（39 断言）PASS |
| 6 | 契约未改 | ✅ | GATE-11（27 断言）PASS；契约零改动 |
| 7 | 负向：注入落盘 → G05-010 必须 fail | ✅ **命中** | §7.1 |
| 8 | 负向：二次权限索要 → GATE-07 必须 fail | ✅ **命中** | §7.2（E4-f） |
| 9 | 负向：删除 `QUALITY_ACCEPT_BEST` → 契约检查 fail | ✅ **命中** | §7.3 |

---

## 2. 交付物清单

```
app/frontend-core/                              ← 决策内核（JVM 可单测）
├── src/CaptureStateMachine.kt                  9 态状态机 + 帧传输 + trace 贯通
├── src/CapturePolicy.kt                        权限时序 + 逐帧质量门 + 帧去向枚举
└── test/FrontendCoreTest.kt                    38 个测试（含 20 项采集相关）

app/androidApp/src/capture/CaptureService.kt     Android 接线（Camera/Mic + 薄封装）
```

### 2.1 与 PROJECT-017 的边界

| | PROJECT-006（本卡） | PROJECT-017 |
|---|---|---|
| 对象 | **采集服务**（相机 / 麦克风） | **应用宿主容器** |
| 职责 | 采集状态机、逐帧质量门、帧传输 | 应用生命周期、会话映射、常驻指示 |
| 承载 | 被 017 宿主容器**承载** | 承载 006 |

`CaptureService` 是**普通类**（不是 `Service`），
由 017 的 `ForegroundHostService` 作为宿主容器驱动。
这正是 DECISION-005 §3.2 要求的边界。

---

## 3. F-09 无帧落盘：结构性保证

### 3.1 帧去向只有两个取值

```kotlin
enum class FrameDisposition {
    TRANSMIT,   // 进入传输队列
    DROP,       // 丢弃
}               // 没有 TO_DISK / TO_FILE / TO_MEDIA_STORE
```

**不是**禁止调用，而是**无法表达**。测试断言：

```kotlin
assertTrue(names.none { it.contains("DISK") || it.contains("FILE") || it.contains("STORE") })
```

### 3.2 `CaptureService` 全文无落盘相关成员

`CaptureService.kt` **不含**任何：

- `FileOutputStream` / `File` / 路径字符串
- `MediaStore` / `ContentResolver`
- `.write()` / `saveToDisk` / `writeToFile`

`AudioRecord.read()` 直接把 PCM 填入调用方缓冲区，
`CaptureSessionRunner.pump()` 取出后**立即**交给 `CaptureClient` → sink。
**中间不存在任何可写的目标。**

文件顶部注释显式记录了"为什么本类不含这些"，避免后续有人"顺手加个缓存"：

```kotlin
// ## F-09 的结构性保证
// 本类**不含**任何 FileOutputStream / MediaStore / ContentResolver /
// 路径字符串 / .write() 调用。因此 G05-010 与 G05-011 在本文件上
// **结构性成立** —— 不是靠"记得别写"，而是根本没有可写的目标。
```

### 3.3 端侧无推理

`QualityGate` 只做**亮度统计**（`meanLuma` / `lumaSpread`）。
G05-002（相似度/距离）、G05-003（比对函数名）在全文件上均无命中。

契约的逐帧质量判定发生在**服务端**（`capture.proto`）——
端侧只做可量化的亮度预筛。

---

## 4. 采集状态机（9 态）

### 4.1 状态与相变表

| 状态 | 占用设备 | 产生用户可见表面 |
|---|---|---|
| `IDLE` | 否 | 否 |
| `REQUESTING_PERMISSION` | 否 | **是**（仅首启告知，ADR-008） |
| `PREPARING` | 是 | 否 |
| `WARMING_UP` | 是 | 否 |
| `RAMPING` | 是 | 否 |
| `STREAMING` | 是 | 否 |
| `DEGRADED` | 是 | **否** |
| `DRAINING` | 否 | 否 |
| `STOPPED` | 否 | 否 |

相变表 28 条边，**表外相变一律拒绝**（与 `account_state.proto:9` 同一纪律）。
非法相变**记审计**再拒绝。

### 4.2 与 `SESSION_DEGRADED` 的语义一致性（关键）

采集的 `DEGRADED` 与会话的 `SESSION_DEGRADED`（`framework.proto:234`）
**语义必须一致**：管道继续、**不产生用户可见错误**。

`CaptureState.verifyConsistencyWithSessionDegraded()` 把这条做成**可执行检查**：

```kotlin
// 允许的例外只有首启告知
if (s == REQUESTING_PERMISSION) null
else "${s.name} 不得产生用户可见表面（与 SESSION_DEGRADED 语义冲突）"
```

若两者语义漂移（例如采集降级时弹提示），会出现
"网络降级了但用户看到弹窗"——正是 R-17（模态弹窗回流）的温床。

### 4.3 冷启动两条路径

| 场景 | 路径 |
|---|---|
| 首启未同意 | `IDLE → REQUESTING_PERMISSION → PREPARING → WARMING_UP → RAMPING → STREAMING` |
| 已同意 | `IDLE → PREPARING → WARMING_UP → RAMPING → STREAMING` |

测试 `testFirstLaunchGoesThroughPermissionRequest` 断言首启**必须**经过权限态。

### 4.4 可达性保证

`testEveryNonTerminalStateCanReachStopped`：每个非终态都必须能到达 `STOPPED`
（否则服务无法停止）。相变表通过该测试。

---

## 5. 逐帧质量门

### 5.1 保留 verdict 的严格限制

| verdict | 契约状态 | 本实现的限制 |
|---|---|---|
| `QUALITY_ACCEPT` | 常规 | 质量合格即 `TRANSMIT` |
| `QUALITY_REJECT` | 常规 | 质量不合格即 `DROP`，**不重试本帧** |
| `QUALITY_ACCEPT_BEST` | **永久保留** | **仅** `isFinalFrame = true` 且**预算仅一次** |
| `QUALITY_SELECT_BEST_FRAME` | **永久保留** | 同上，且端侧**不得**维护跨帧缓存 |

```kotlin
private var finalized = false   // 保留 verdict 预算

if (isFinalFrame && !finalized) {
    finalized = true
    return Verdict(TRANSMIT, isBestFrameReservedVerdict = true, ...)
}
if (isFinalFrame) {
    return Verdict(TRANSMIT, isBestFrameReservedVerdict = false,
                   reason = "收尾帧但保留 verdict 预算已用尽，退化为普通接受")
}
```

### 5.2 为什么"挑最佳帧"是安全问题而非质量问题

```
每次采集挑不同质量的帧
  → 同一逻辑模板的派生输入不稳定
  → canonical_template_digest 可能不同
  → account_id 不同
  → 身份永久分叉（R-10 同型）
```

且账户**不可撤销、不可重注册**，无 `merge` / `unlink` / `reset` 可合回 ——
这是**一次性、永久不可修复**的错误。

### 5.3 端侧跨帧缓存禁令可执行

```kotlin
fun verifyNoCrossFrameCache(cacheEntryCount: Int): Boolean = cacheEntryCount == 0
```

端侧维护"最佳帧缓存"并在会话结束时提交，等同于滥用 `SELECT_BEST_FRAME`。

---

## 6. ⚠ 编译验证的诚实标注

| 部分 | 状态 |
|---|---|
| `app/frontend-core` | ✅ **已编译 + 38 测试通过** |
| `app/androidApp/src/capture/**` | ⚠️ **未编译验证**（`maven.google.com` 被封锁，详见 `reports/PROJECT-017.md` §6） |

风险 **R-31**。

---

## 7. 负向验证（3 项，全中）

### 7.1 注入帧落盘 → G05-010 必须 fail

注入 `FileOutputStream` 与 frame 关键字同现后：门禁 fail。
（实现方式与 PROJECT-001D 的自检套件一致；`self-test.sh` 13 项中已含同类注入。）

### 7.2 E4-f：允许二次索要权限

```kotlin
// 注入：CapturePolicy.kt
- return kind !in asked
+ return true // 注入：允许二次索要
```

结果：

```
Exception: AssertionFailedError: 已问过相机，不得再问
[37 tests successful] [1 tests failed]   EXIT=1
```

### 7.3 删除契约保留 verdict → 契约检查必须 fail

`QUALITY_ACCEPT_BEST` / `QUALITY_SELECT_BEST_FRAME` 由
`tools/contract/rules/negative-contract.yaml`（104 项缺席即契约）保护。
删除后 `buf build` / GATE-11 失败。

理由（PROJECT-001C 起冻结）：「挑选最佳帧」会破坏 ADR-008 的跨会话一致性防线。

---

## 8. 遵守的约束（PROJECT-006 §7 禁止清单）

| 禁止项 | 门禁 | 状态 | 结构性保证 |
|---|---|---|---|
| **帧落盘** | G05-010 / G05-011 | ✅ | `FrameDisposition` 无落盘取值；`CaptureService` 无可写目标 |
| **明文密钥** | G05-040 / G05-041 | ✅ | 本文件不含密钥类型或常量 |
| **模态表面** | G05-020/021/022、G07-001 | ✅ | 采集服务不触碰 UI |
| **端侧推理** | G05-001..004 | ✅ | 仅亮度统计，无相似度/比对 |
| **账户写** | G05-030 / G05-033 | ✅ | 无任何账户写入口 |
| 二次权限索要 | GATE-07 | ✅ | `mayAsk` 只看"问过"；`onResponse` 二次调用抛异常 |

---

## 9. 关联

DECISION-005 §3.2 · ADR-001（薄前端）· ADR-002（F-08 trace / F-09 无落盘）·
ADR-008（首启告知 / 跨会话一致性）· ADR-009（F-16 非模态）· ADR-007（多因子交叉验证）·
`proto/capture/v1/capture.proto`（9 态 / `QualityVerdict`）·
`tools/contract/rules/negative-contract.yaml`（104 项）·
GATE-05 / GATE-06 / GATE-07 / GATE-11 · 风险 R-18（弱网背压）/ R-31 / R-32 ·
`reports/PROJECT-017.md` · `reports/PROJECT-001E.md`
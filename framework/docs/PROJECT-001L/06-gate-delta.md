# PROJECT-001L / 06 —— 门禁扩展

> 交付物：F（F1–F4）
> 日期：2026-10-09
> **结论：新增 0 条门禁规则。** 触发 FROZEN-CHANGE 0 次，`freeze.lock` 未刷新。

---

## 1. F1/F2：是否需要新规则

**不需要。** 本阶段全部改动落在三类，都不需要新规则：

| 改动 | 为什么不需要新规则 |
|---|---|
| `runner.py` 的 glob 修复 | 修的是**引擎自身**的跨版本正确性。现有 R-21 的「零匹配」守卫已经会在规则范围为空时报 FAIL —— 容器里正是这样发现的 |
| `frontend-core` 新增 `ServiceCommand` + 5 个测试 | **测试即守卫**，不需要门禁规则 |
| `DisSleepyCatApplication` / `HostSessionBridge` 接线 | 行为由 frontend-core 的 JVM 测试逐态锁定 |
| `gates.yml` timeout 与步骤 | 平台配置，不在门禁规则内 |

断言数与注入用例数**完全不变**：

| 指标 | 001K | **001L** | 变化 |
|---|---|---|---|
| 门禁 / 断言 | 12 / 290 | **12 / 290** | — |
| 逐规则注入矩阵 | 290/290 | **290/290** | — |
| 策略级注入 / 自检合计 | 53 / 54 | **53 / 54** | — |
| Kotlin 测试（frontend-core） | 52 | **57** | **+5**（新增桥接决策测试） |
| Kotlin 测试（server） | 193 | **193** | — |
| 测试合计 | 245 | **250** | **+5** |
| 互为反向规则对（静态层） | 0 | **0** | — |

---

## 2. 各改动的验证（约束 23 纪律）

### 2.1 `runner.py` glob 修复

| 要求 | 证据 |
|---|---|
| 修法（正例） | 宿主 3.14 **47 个 pattern 零差异** |
| 负向验证 | 3.11 上 `--assert-no-empty` 在修复前**必然命中**（14 个 pattern 全空） |
| 逐 pattern 覆盖 | 从 `rules/GATE-*.yaml` **实解析**出 47 个 pattern，逐一比对 |
| 未生效判失败 | `--assert-no-empty` 返回 1 即失败 |

⚠ `--assert-no-empty` 是**可运行的脚本**，**尚不是门禁规则**。
要纳入需新增 GATE 规则 + 注入用例，属下一步。

### 2.2 `frontend-core` 的新决策与测试

5 个新测试，其中 2 个是**负向/约束守卫**性质：

| 测试 | 性质 |
|---|---|
| `testNoStateCanForceStartWhenRequiresForegroundServiceIsFalse` | **约束 28 的机械化**：任何状态不得绕过 `requiresForegroundService` |
| `testServiceCommandSourceOfTruthIsRequiresForegroundService` | **单 oracle 守卫**：`serviceCommand` 必须由既有函数唯一决定 |
| `testServiceCommandIsExhaustiveAndIdempotent` | 穷尽 12 格 |
| `testDegradedKeepsForegroundServiceAlive` | 契约 `framework.proto:234` |
| `testRepeatedSyncOfSameStateProducesNoFurtherCommands` | 幂等 |

既有测试（原有 52 个）**全部原样通过** —— 证明 `HostPolicy` 的既有语义未被改动。

### 2.3 `gates.yml`

| 要求 | 证据 |
|---|---|
| fail-closed | 无 `continue-on-error` / `allow-failure` / `\|\| true`（已 grep 确认） |
| timeout 有依据 | 3m03s / 14m35s / 17m30s 三组实测数据（见 03 报告 §C1） |
| 环境变量显式 | `DSC_PROTOC` / `DSC_BUF` / `DSC_KOTLIN` / `JAVA_TOOL_OPTIONS` |
| YAML 合法 | `yaml.safe_load` 解析通过，5 个 step |

---

## 3. 本阶段发现但**未**修复的两个门禁相关缺口

### 3.1 `--assert-no-empty` 未纳入门禁（真实缺口）

`runner.py` 的 glob 范围曾经静默失效 81%（3.11 上 85/455），
**当时没有任何门禁能发现它** —— 是容器里跑到 7 个门禁 FAIL 才暴露的。
现有守卫覆盖的是**规则**，不覆盖**引擎**。

**这是真实缺口，本阶段不补是有意的**：补它需要新规则 + 注入用例 +
规则文件（约束 23），与 F-2 的修复混在一次改动里会让审查失焦。
建议与 §3.2 一并在 CR-013 中处理。

### 3.2 「代码坏了」与「runner 没配好」仍同为 exit 1

容器内 Android 编译失败（`~/.m2` 为空 + `dl.google.com` 被阻断）与
真正的编译错误，**退出码都是 1**。诊断步骤缓解了排查成本，
没有消除歧义。

彻底消除需要 `ci-entry.sh` 引入第三类退出码（例如 3 = 环境前置不满足），
那是**退出码契约变更**，超出本次授权范围。

---

## 4. freeze.lock 与 FROZEN-CHANGE

| 项 | 状态 |
|---|---|
| ADR | 未改 |
| 契约（proto / rules / fixtures） | 未改 |
| 门禁**规则** `tools/gate/rules/GATE-*.yaml` | **未改** |
| `CHANGELOG-frozen.md` | 未改 |
| `freeze.lock` | **57 条，未变** |
| FROZEN-CHANGE 次数 | **0** |

改动文件清单（均不在冻结覆盖内）：

```
tools/gate/runner.py               glob 修复 + 文档
tools/gate/verify-glob-fix.py       新增验证器
app/frontend-core/src/HostPolicy.kt 新增 ServiceCommand + serviceCommand
app/frontend-core/test/FrontendCoreTest.kt  +5 测试
app/androidApp/src/HostSessionBridge.kt    新增
app/androidApp/src/DisSleepyCatApplication.kt  接线
.github/workflows/gates.yml        timeout + 步骤 + env
```

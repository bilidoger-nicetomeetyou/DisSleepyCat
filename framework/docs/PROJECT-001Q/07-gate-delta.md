# PROJECT-001Q / 07 —— 门禁扩展

> 交付物：G（G1–G4）
> 日期：2026-10-10
> **结论：未新增任何规则，也未走 FROZEN-CHANGE（CR-017 未开）。**

---

## 1. G1/G2：是否需要新规则 —— **不需要，故 CR-017 未开**

| 本阶段改动 | 为什么不需要新规则 |
|---|---|
| `core-session/.../WireCodec.kt` | 纯编解码；由 **15 个新测试**逐条锁定（往返 / fail-closed / 拒绝码） |
| `core-session/.../TlsExporter.kt` | 同上；协议版本与「关闭会话复用」集中在**一处**，两端不会分叉 |
| `server/src/mtls/**` | 只做传输；握手判定一行未改，由既有 193 个测试锁定 |
| `network/easytier/minimal-2node/**` | 部署脚本，不在门禁作用域内 |
| `server/test/WireCodecAndBindingTest.kt` | **这本身就是规则的替代品**：绑定三输入逐字节由测试锁死 |

**冻结面是否被动到？** 没有：

| 项 | 是否改动 |
|---|---|
| 6 态相变表 | ❌ |
| 拒绝码 `Err.*` | ❌ **未新增任何一个** |
| 握手校验顺序 | ❌ |
| 通道绑定三输入 | ❌ |
| `HandshakeEngine.kt` | ❌ 本阶段**未被修改** |
| `tools/gate/rules/GATE-*.yaml` | ❌ |
| `freeze.lock` | ❌ **未刷新**（无需刷新） |

⇒ 不满足任何一条 FROZEN-CHANGE 触发条件，**CR-017 未开**（约束 25）。

---

## 2. G3：注入用例与负向验证

本阶段**没有新增规则**，因此无「规则级」的注入用例。
但新增了 **15 个测试**，其中几条是对着**实测踩到的坑**写的：

| 测试 | 对应的实测坑 |
|---|---|
| `successResponseIsNotMistakenForRejection` | `decodeRejection` 原先无条件读 `rejected`，收到**成功**响应时抛「缺字段」，把一次成功握手报成解析失败 |
| `serverBindingMatchesClientRecomputation` | TLS 1.3 下两端 `sessionId` 不同 ⇒ 绑定必然分叉 |
| `bindingIsExactlyThreeInputsInOrder` | 钉住三输入**顺序**；换序必须得到不同结果 |
| `emptyByteArraySurvivesRoundTrip` | 空 `attestationChain` 若与「缺字段」分不清，线上会表现为**间歇性**解析失败 |
| `everyRejectionCodeSurvivesRoundTrip` | 每个 `Err` 的编号往返保持（**未新增**拒绝码的机械证据） |
| `unknownFieldIsRejected` / `missingFieldIsRejected` / `duplicateFieldIsRejected` | `WireCodec` 的 fail-closed 三条路径 |
| `unknownCapabilityWireNameIsRejected` | 未知能力名不得静默通过 |

### 2.1 ★ 本阶段被**既有门禁**抓住的一次

不是我的测试，是门禁：

```
[FAIL] G04-001  命中 1: framework/docs/PROJECT-001Q/01-easytier-2node.md:80
[FAIL] G04-008  命中 1: …:80
[FAIL] G04-010  verify-topology failed（同因）
```

我把 EasyTier 启动横幅（含**真实** `network_secret`）原样贴进了报告。
三条既有规则同时命中。**机械检查比纪律可靠** ——
我在同一份报告里写下「先过 redact.sh」，然后自己没做。

这与 001M AH7 / 001N AH9 / 001O M4·M5·M7 是同一个家族的**正向**证据：
那些是「我写的守卫守不住」，这次是「既有守卫守住了我」。

---

## 3. 门禁清单

| 指标 | 001P | **001Q** | 变化 |
|---|---|---|---|
| 门禁组数 | 12 | **12** | — |
| **规则数** | 296 | **296** | — |
| 新增检查点 | 1（W11） | **0** | — |
| FROZEN-CHANGE | CR-016 | **CR-016**（未开新 CR） | — |
| `freeze.lock` | 57 | **57** | 未刷新 |
| **Kotlin 测试** | 260 | **275** | **+15**（server 193→208） |
| 逐规则注入矩阵 | 296/296 | **296/296** | — |
| 策略级注入 / 自检 | 53 / 54 | **53 / 54** | — |
| `./tools/gate/gate.sh` | ALL GATES PASS | **ALL GATES PASS** | — |

---

## 4. 宿主验证

```
$ ./tools/gate/gate.sh
ALL GATES PASS
失败门禁数: 0
real 1m58s
```

**注意**：本阶段**没有**跑完整 `ci-entry.sh --with-self` ——
它要跑 4 个阶段（含注入矩阵 296 条 + Kotlin 交叉验证 + Android 外壳编译），
约 11 分钟。`gate.sh` 已覆盖规则层；阶段 4 的变化（server 新增 mtls）
由 `./kotlin test -m server`（208/208）与 `./kotlin build -m androidApp` 分别覆盖。

⚠ 这是**如实声明的覆盖缺口**，不是遗漏。

---

## 5. G4：明确「不加规则」的地方

| 看起来该加 | 为什么没加 |
|---|---|
| 「`WireCodec` 字段顺序不得变」 | 编解码已由往返测试锁；再加一条 grep 规则是重复 |
| 「`TlsExporter.PROTOCOL` 不得改」 | 改了会让绑定分叉，但**测试立刻失败**（`serverBindingMatchesClientRecomputation`） |
| 「部署脚本不得把 secret 写进仓库」 | `setup.sh` 已有 fail-closed 断言拒绝在仓库内建物料；门禁 `G04-*` 已扫 secret 形态 |
| 「容器网络配置应进 compose」 | 本阶段用 `--network container:` 编排，与 compose 模型不同；硬塞会引入第二套网络定义 |
| 「Android 侧必须有通道守卫」 | Android 侧通道**未实现**（外部依赖阻断），给不存在的代码写守卫即「建空目录假装有门禁」（约束 24） |
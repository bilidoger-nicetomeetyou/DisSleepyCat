# PROJECT-001Q / 04 —— 端到端会话建立：真机结果

> 交付物：D（D1–D5）
> 日期：2026-10-10
> **结论：D1/D2 未能在真机上完成。Android 端无法加入该虚拟网 —— 据实记录，不含糊。**

---

## 1. D1：集成状态

| 环节 | 状态 |
|---|---|
| Host 侧 responder（监听 `10.144.144.147:8443`） | ✅ 已实现并实测应答 |
| 通道绑定三输入逐字节一致 | ✅ 实测通过（`02-mtls-channel.md` §4） |
| **Android 侧 `EasyTierChannelFactory`** | ❌ **未实现** |
| `SessionCoordinator` 指向 host peer | ❌ **未接线**（依赖上一条） |
| `peerNodeId` 来自 host responder | ⚠️ 有 `node_id`，但**没进到设备** |

---

## 2. D2：为什么 Android 侧**做不了**

### 2.1 直接原因

`EasyTierChannelFactory` 必须**用 EasyTier 虚拟 IP 寻址**（约束 27），
即 `open(peerNodeId, 10.144.144.147)`。
而手机**不在那张虚拟网里** —— 它没有 10.144.144.x 地址，
EasyTier 也没有在它上面运行。

### 2.2 三条独立证据（任一都足以阻断）

| # | 阻断点 | 实测 |
|---|---|---|
| ① | 官方**没有 Android CLI 构建** | v2.6.4 全部 35 个资产：`app-*-release.apk`（Tauri GUI）/ `Easytier-Magisk-*.zip` / 无 android CLI |
| ② | Magisk 路线要 root | `uid=2000(shell)`、`which su` 空、`/system/xbin/su` 不存在 |
| ③ | GUI APK 无法无头驱动 | `com.kkrainbow.easytier` 是 Tauri 应用（`MainActivity` + `TauriVpnService`），需 VpnService 授权弹窗 + 配置 UI |

### 2.3 为什么**不**绕

有两条「能跑通」的路，都被明确否决：

| 绕法 | 为什么否决 |
|---|---|
| **`adb reverse` 把设备端口转到宿主** | ① 传输**不是** EasyTier 虚拟 IP → **违反约束 27**；② `adb reverse` 是开发期通道，作为产品传输路径等同于**调试后门** → **违反约束 8** |
| 拿一个编造的 `peerNodeId` 填进去 | 会让会话建立**建立在不存在的节点上** —— 那比停在 `UNKNOWN` 危险得多（001P 已明确否决过同类做法） |

⇒ **停在 `UNKNOWN` 是正确行为**，不是失败。

---

## 3. D2：真机现状（据实）

设备：**OnePlus 5T / API 29 / 无 StrongBox**，与 001P 同一台。

001P 之后的代码**未改动 Android 侧通道部分**，因此设备上仍是：

```
$ adb -s d5b395cf shell am start -n com.example.dissleepycat/.MainActivity
$ logcat | grep DisSleepyCatApp
I DisSleepyCatApp: 会话暂不可用，保持降级运行（状态仍为 UNKNOWN）:
  本节点身份已派生（dsn:e6bd63f675a27e3b12cb5e4759a9f16a，
  virtualIpv4=10.144.144.83，degraded=true），
  但尚无可寻址的**对等方**——对端 node_id 来自能力注册（PROJECT-004）
```

| 项 | 期望 | 实测 | |
|---|---|---|---|
| `node_id` 已派生 | ✅ | `dsn:e6bd63…` | ✅ |
| `virtualIpv4` 已计算 | ✅ | `10.144.144.83` | ✅ |
| 降级已标记 | ✅ | `degraded=true` | ✅ |
| `hostSessionState` 变非 `UNKNOWN` | UNKNOWN→NEGOTIATING→ACTIVE | **UNKNOWN** | ❌ |

### 3.1 `hostSessionState` 的准确状态与原因

**仍是 `UNKNOWN`，且这是正确的。** 两道关卡各自独立地拦住了：

| 关卡 | 状态 | 原因 |
|---|---|---|
| `SessionCoordinator` 第 1 检查 | `peerNodeId.isEmpty()` 恒 true | 对端 node_id 来自能力注册（**PROJECT-004**），未实现 |
| `PendingChannelFactory.open()` | **显式抛** `NotImplementedError` | Android 侧真实通道未实现（PROJECT-002C 的 Android 半边） |

**没有任何一步产生会话状态** —— 符合约束 27 的最后一条
「若实现中任何一步失败，不产生会话状态」。

### 3.2 失败原因的精确性

失败原因不是含糊的「连不上」，而是**指名到具体关卡与具体原因**
（`peerNodeId` 为空 / 通道未实现）。这是 001L–001R 一路把
「阻塞原因精确推进」这件事做到位的延续。

---

## 4. D3/D4：状态更新与下一步

### 4.1 R-36 / R-38 —— **仍 OPEN**（不得声称闭环）

| # | 阻塞 | 001P | **001Q** |
|---|---|---|---|
| ① | API ≥34 + StrongBox 设备 | OPEN | **未变**，需采购 |
| ④ | `node_id` / attestation / StrongBox / API≥31 核验 | 部分解除 | **未变**（本阶段不涉及） |
| **⑤** | **mTLS 通道** | 未解除 | ✅ **Host 侧已解除；Android 侧仍未** |
| — | 对端能力注册（peer 发现） | 未列入 | ⚠️ **本阶段新增的显式阻塞**（PROJECT-004） |

**④ 的 mTLS 部分**：Host 侧已实现并端到端验证；
Android 侧**未**实现且在本环境**不可实现**（§2）。
⇒ 只能算**部分**再进一步，**不是**「mTLS 通道已解除」。

**R-36 / R-38 仍 OPEN**（约束 19）。

### 4.2 下一步（按依赖顺序）

```
① Android 侧 EasyTier 二进制        ← 阻断项，需上游提供 CLI 构建
      ↓
② EasyTierChannelFactory（Android）  ← 依赖 ①
      ↓
③ 通道绑定三输入在设备上逐字节验证   ← 依赖 ②
      ↓
④ 对端 node_id 注入设备             ← 依赖 PROJECT-004 的能力注册
      ↓
⑤ hostSessionState 首次变非 UNKNOWN  ← 依赖 ③④
```

**关键**：① 是**外部依赖**，本项目无法自行解决。

### 4.3 可以现在就推进的（不依赖 ①）

- PROJECT-002C 的 Android 半边**代码**可以先写（连接逻辑、导出器调用、
  报文编解码都已在 core-session），只是**无法验证**；
- 但**不建议**在无法验证时合入 —— 那正是「看起来写对了」的守卫同族风险。
  本阶段因此选择**不写**。

---

## 5. D5：本阶段在「会话」这件事上的净进展

| 项 | 进展 |
|---|---|
| 虚拟网 | ✅ 2 节点成立，虚拟 IP 由 node_id 派生 |
| 传输 | ✅ 双向 TLS + EasyTier 虚拟 IP 寻址（Host 侧） |
| 握手 | ✅ `HandshakeEngine` 原样复用，五步顺序未动 |
| 通道绑定 | ✅ **两端逐字节一致**（客户端独立重算比对通过） |
| 拒绝码 | ✅ 全部沿用，**未新增** |
| Android 侧 | ❌ **零进展**（外部依赖阻断） |
| `hostSessionState` | ❌ 仍 `UNKNOWN`（**正确**） |

**一句话**：Host 侧的「会话栈」到握手成功已全通；
真机侧**一步都没动**，因为它在等一个本项目造不出来的东西。
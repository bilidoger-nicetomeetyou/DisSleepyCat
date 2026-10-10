# PROJECT-001Q / 08 —— 风险登记册与门禁清单刷新

> 交付物：H（H1–H10）、J（J1–J4）
> 日期：2026-10-10

---

## 1. H1 / J1：R-21 —— 13 类，**无新增**

| # | 类别 | 状态 |
|---|---|---|
| 1–11 | （001A–001N 累计） | 不变 |
| 12 | 宿主在注入运行期间 `git add -A`，把变异写进冻结文件 | ✅ 001O 已加守卫 |
| 13 | 薄封装脚本自己发 `GATE_CHECK_RESULT`，盖掉内层断言集 | 🟡 已登记，刻意不加守卫（001P） |

**本阶段确认无新增。** 三次尝试都未构成新类：

| 尝试 | 为何不构成 |
|---|---|
| 「报告里泄漏 secret 被门禁抓住」 | 那不是**工具形态**的失效，是**内容**泄漏；既有 `G04-*` 已覆盖（见 §3） |
| 「`./kotlin build -m server` 不重打 `core-session-jvm.jar`」 | 是构建编排的坑，不是门禁失效形态；且**有测试**（208 个）盯着行为 |
| 「EasyTier 会把 secret 打进 stdout」 | 上游工具行为，本项目用 `redact.sh` + 门禁双层应对 |

---

## 2. H5 / J1：R-36 / R-38 —— **仍 OPEN**

| # | 阻塞 | 001P | **001Q** |
|---|---|---|---|
| ① | API ≥34 + StrongBox 设备 | OPEN | **未变**，需采购 |
| ④ | `node_id` / attestation / StrongBox / API≥31 核验 | 部分解除 | **未变** |
| ⑤ | **mTLS 通道** | 未解除 | ✅ **Host 侧已解除；Android 侧仍未** |
| — | **对端能力注册（peer 发现）** | 未列入 | ⚠️ **本阶段显式化的新阻塞项**（PROJECT-004） |

### 2.1 ⑤ 为什么只能说「Host 侧已解除」

Host 侧 responder 已实现并**端到端验证**（绑定三输入两端逐字节一致）。
Android 侧 `EasyTierChannelFactory` **未实现**且本环境**不可实现**
（官方无 Android CLI 构建 / 无 root / APK 需 VpnService 弹窗）。
把「Host 侧」省略掉就成了虚报。

### 2.2 真机 `hostSessionState` 仍是 `UNKNOWN`

失败原因**指名到具体关卡**，不是含糊的「连不上」：

| 关卡 | 原因 |
|---|---|
| `SessionCoordinator` 第 1 检查 | `peerNodeId.isEmpty()` 恒 true —— 对端 node_id 来自 PROJECT-004 |
| `PendingChannelFactory.open()` | **显式抛** `NotImplementedError` —— Android 侧通道未实现 |

**没有任何一步产生会话状态**（符合约束 27 末条）。

**R-36 / R-38 仍 OPEN**（约束 19），未声称闭环。

---

## 3. R-34 —— 本阶段被门禁正面抓住的一次

我把 EasyTier 启动横幅（含**真实** `network_secret`）原样贴进报告：

```
[FAIL] G04-001  命中 1: framework/docs/PROJECT-001Q/01-easytier-2node.md:80
[FAIL] G04-008  命中 1: …:80
[FAIL] G04-010  verify-topology failed
```

**三条既有规则同时命中。** 已脱敏为 `<REDACTED-secret>`。

这件事与 R-34（`.gitignore` 精确）、R-35（配置注释不吞规则）不同族，
但同属「**纪律靠不住，得靠机械**」这一条。本报告就是证据：
我在同一份文档里写下「先过 `redact.sh`」，然后自己没做。

---

## 4. H10：R-30 子问题 —— 见 `06-r30-subquestion.md`

---

## 5. H2–H9：其余治理项

| 项 | 结论 |
|---|---|
| **H2 R-29** | **未擅自实现** BN256；本阶段的 EC P-256 身份与 Shamir **无关** |
| **H3 R-31** | 已闭环，不重开 |
| **H4 R-33** | allowBackup 厂商迁移残余面**重申**：三通道全排除 + `allowBackup=false` 双保险，`G05-060` 机械化，**本阶段未改动** |
| **H6 R-37** | 已闭环，不重开 |
| **H7 R-39** | **4/4 覆盖保持**；本阶段**未新增** Android 侧文件 |
| **H8 SEC 计数器** | 路径确认（CR-016 计数器栏），**不伪造**，PENDING |
| **H9 法务** | 仍 **SUBMITTED 0/12**（距提交 2 天）。本阶段**未**触碰 R-07 / ADR-014 / `R-07-STATUS.yaml` |

---

## 6. J2 / J3：门禁清单与 `freeze.lock`

见 `07-gate-delta.md`。

| 指标 | 值 |
|---|---|
| 门禁组数 | **12**（未新建 GATE） |
| 规则数 | **296**（未新增规则） |
| `G11-140` 断言 | 18（未变） |
| Kotlin 测试 | **275**（server **208** + frontend-core 67） |
| `freeze.lock` | **57 条目，**未刷新**（无需刷新） |
| FROZEN-CHANGE | **未开新 CR**（CR-017 未开） |
| `./tools/gate/gate.sh` | **ALL GATES PASS**（1m58s） |

---

## 7. J4 / 本阶段未做的事

### 7.1 工程

1. **未实现 Android 侧 `EasyTierChannelFactory`**（外部依赖：官方无 Android CLI）
2. **未接线 `SessionCoordinator` 指向 host peer**（依赖上一条）
3. **未实现 attestation 链验证**（需真实 TEE 样本）
4. **未实现 StrongBox 路径 / API≥31 安全级别核验**（设备不支持）
5. **未实现对端能力注册**（PROJECT-004）
6. **未跑完整 `ci-entry.sh --with-self`**（`gate.sh` 已过；阶段 4 由
   `./kotlin test -m server` 208/208 与 `./kotlin build -m androidApp` 分别覆盖）
7. **未跑容器内的完整 `ci-entry.sh`**（宿主 `gate.sh` + 容器降压复现已覆盖两层）
8. **未把 responder 加进 `docker-compose.yml`**（编排模型不同）
9. **未引入 Bouncy Castle / Conscrypt**（会扩大 691 坐标闭包与攻击面）
10. **未测试会话复用下的导出器唯一性**（已用 `requireFreshSessions` 关闭复用）
11. **未测量 G04 各规则的内存占用曲线**（「为何恰是这三条」是推断，非实测）
12. **未推远端 / 未注册 runner**

### 7.2 硬件

13. **未采购 API ≥34 + StrongBox 设备** ⇒ R-36 ① 仍阻塞

### 7.3 约束自查

| 约束 | 是否满足 |
|---|---|
| 1 未改 fixtures / `derivation-spec.md` | ✅ 注入期间自动还原，无净变更 |
| 2 未引入 protobuf 序列化作编码输入 | ✅ 用 `key=value` + 十六进制 |
| 3 未实现 Fold/Compact | ✅ |
| 4 未实现 Delete/Update/Truncate/Tombstone | ✅ |
| 5 未实现 8b | ✅ R-07 未答复 |
| 6 未持有 `K_framework` 生产值 | ✅ |
| 7 不用 `template_id` 派生/排序 | ✅ |
| **8 未提供任何调试后门** | ✅ **未用 `adb reverse` 当传输路径**（那既是调试通道，又违反约束 27） |
| **9 未配置默认 network-secret** | ✅ 每次 setup 重新生成 48 字节；仓库外 0600；**只走环境变量**不上命令行；`default_allowed` 仍 false |
| 10/11/12 未设计模态弹窗 / 绕过信任链 / 静默写账户 | ✅ |
| 13 未改已冻结 ADR/契约/门禁规则/freeze.lock | ✅ **未开 CR-017**，因为没动到冻结面 |
| 14 R-29 未闭环前 Shamir 未保护真实秘密 | ✅ |
| 15 R-31 不重开 | ✅ |
| 16 R-32 注释无 denylist 字面量 | ✅ 已过 296 条断言 |
| 17 R-34 `.gitignore` 精确 | ✅ 未改 `.gitignore` |
| 18 R-35 配置注释不吞规则 | ✅ |
| **19 R-36/R-38 未验证前未声称闭环** | ✅ 明确「仍 OPEN」；⑤ 只说「Host 侧已解除」 |
| 20 R-37 不重开 | ✅ |
| 21 R-39 | ✅ 4/4 保持 |
| 22 门禁先于实现 | ✅ 未新增规则（无新门禁可先） |
| 23 新增/修改规则附注入 + 负向 | ✅ **未新增规则**；新增的 15 个测试是对着实测坑写的 |
| 24 未建空目录假装有门禁 | ✅ 未给不存在的 Android 通道写守卫 |
| 25 未为「看起来更严」加规则 | ✅ 列出 5 处**明确不加** |
| **26 2 节点诚实性** | ✅ 不声称 NAT 穿透（无该链路）；P2P 有 `remote_addr` 依据且限定「同宿主 bridge」；反复标注「2 节点最小拓扑」 |
| **27 mTLS 三输入逐字节一致** | ✅ 客户端独立重算并 `require` 比对通过；拒绝码全沿用；握手顺序未动；失败不产生状态 |
| **28 responder 复用 HandshakeEngine** | ✅ 未新增能力/窗口/保留区间 |
| **29 真机验证记录** | ✅ adb 输出、安装、状态、精确失败原因、脱敏 logcat（`04-first-session.md`） |
| **30 降压复现** | ✅ 与 8g 对照；记具体规则 id 与信号名（SIGKILL/9） |
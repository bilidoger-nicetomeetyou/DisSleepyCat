# PROJECT-001Q —— 会话核心落地：2 节点拓扑、mTLS 通道、间歇性定位

> 角色：ARCH　日期：2026-10-10　状态：**部分闭环**
> 前置：PROJECT-001P（Android 身份降级、CR-016 W11、R-21 第 13 类、296 规则全绿）

---

## 0. 执行摘要

| 项 | 结果 |
|---|---|
| **A：EasyTier 2 节点拓扑** | ✅ 成立，**直连 P2P**。虚拟 IP **由 node_id 派生** |
| **B：PROJECT-002C mTLS 通道** | ✅ Host 侧端到端成功，**绑定三输入两端逐字节一致** |
| **C：Host responder** | ✅ 复用 `HandshakeEngine`，**未新增任何拒绝码** |
| **D：真机会话建立** | ❌ **未完成** —— Android 无法加入虚拟网（外部依赖） |
| **E：降压复现间歇性** | ✅ **复现成功并定位根因** |
| **F：R-30 子问题** | ✅ 已回答「能删但不建议」 |
| **G：门禁扩展** | **未新增任何规则**，CR-017 未开 |

### 0.1 三件最该记住的事

**① 间歇性 288/291 定位完成 —— 就是内存压力下的 SIGKILL。**

`--memory=4g` 跑 3 轮，稳定复现 **G04-001 / G04-002 / G04-009**
三条，与 PROJECT-001M 观测到的**完全同一批规则**。
PROJECT-001O 的 `SUBKILL` 分类直接给出「信号 9（SIGKILL）」，
PROJECT-001M 那次只能靠「detail 为空」去猜。

| 配置 | 结果 |
|---|---|
| 8g（001M/001O/001P，3256 次求值） | 0 异常 |
| **4g（001Q）** | **3 条 SUBKILL ×3 轮** |

「间歇性」不是规则问题，是宿主内存压力的随机性。

**② ★ 我把真实 secret 泄漏进了自己的报告，被 GATE-04 当场抓住。**

我在报告里原样粘贴了 EasyTier 的启动横幅 —— 横幅含
`network_secret = "<明文>"`。三条既有规则同时命中：

```
[FAIL] G04-001  命中 1: framework/docs/PROJECT-001Q/01-easytier-2node.md:80
[FAIL] G04-008  命中 1: …:80
[FAIL] G04-010  verify-topology failed
```

讽刺的是，我在**同一份文档**里写下「唯一可靠防线是先过 `redact.sh`」，
然后自己没做。**机械检查比纪律可靠** —— 这是本阶段最有价值的一次教训。

**③ 两处「我以为记得对、实际记错了」的技术事实。**

| 我原先以为 | 实测 |
|---|---|
| JDK 的 `SSLSession` 有 `exportKeyingMaterial`（RFC 5705） | ❌ 反射枚举 **21 个方法，没有它** —— 那是 BouncyCastle/Conscrypt 的扩展 |
| TLS 1.3 下两端 `SSLSession.getId()` 相同 | ❌ **不同**（PSK 式会话，两端各自持有）⇒ 绑定必然分叉 |

第二条是在**端到端首跑绑定不一致**时抓到的
（`77b9cc37…` vs `1c3e048b…`）。改为 TLS 1.2 后两端一致。

---

## A. EasyTier 2 节点最小拓扑

完整报告：`framework/docs/PROJECT-001Q/01-easytier-2node.md`

### A1 环境测绘（三条独立结论）

| 项 | 实测 |
|---|---|
| 手机与宿主同 LAN | ✅ `192.0.2.108` / `192.0.2.165` |
| **GitHub 可达** | ✅ **HTTP 200**（与 001K/N 记录不同，网络状况已变） |
| 宿主建 TUN | ❌ 无 `CAP_NET_ADMIN`；`sudo` 需交互口令 → 节点改放**容器** |
| **Android 二进制** | ❌ **官方 35 个资产里没有 Android CLI** |

**Android 不可行的三条独立理由**（任一即足够）：
① 官方无 Android CLI 构建；② Magisk 路线要 root（设备无 `su`）；
③ APK 是 Tauri GUI，需 VpnService 授权弹窗。

### A2/A3/A4 实现与实测

```
节点 A  dsn:014ee275c7e6b0e7bf5c76516ac98ba7  ->  10.144.144.147
节点 B  dsn:5082ea3150090e6f853b69927278ba97  ->  10.144.144.74
双向 ping 3/3，0% 丢包
连接类型：直连 P2P
```

**P2P 判据不靠 ping 推断**，取自 EasyTier 自己的
`PeerConnInfo.remote_addr = tcp://198.51.100.3:46689`（指向对端容器地址）。

**虚拟 IP 由 `node_id` 确定性派生**，且由**真实代码路径**产出
（`DeviceIdentity.deriveNodeId`），`up.sh` 里没有第二份派生逻辑 ——
否则约束 27 的「用虚拟 IP 寻址」只是「恰好能用」。

### A5 覆盖边界（据实）

| ✅ 覆盖 | ❌ 未覆盖 |
|---|---|
| 2 节点组网、虚拟 IP 派生、双向连通、直连 P2P、mTLS 端到端握手 | ≥4 设备、**对称 NAT**、**CGNAT**、relay 回退、**Android 端**、真机↔宿主拓扑 |

**不声称 NAT 穿透成功**（本环境无该链路）；**不声称 EasyTier 全量验证**。

### ★ EasyTier 会把 secret 打进 stdout

`docker logs <容器>` 含**明文** `network_secret`。
新增 `redact.sh` 作为防线 —— 而我第一次没用它，被门禁抓住（§0.1②）。

---

## B. PROJECT-002C：mTLS 通道

完整报告：`framework/docs/PROJECT-001Q/02-mtls-channel.md`

### B2 严格分层：握手判定只有一个实现

```
ResponderClient / MtlsResponder  →  TlsExporter  →  WireCodec  →  HandshakeEngine  →  ChannelBinding
        （传输）        （导出器）      （编解码）      （唯一握手实现）    （冻结三输入）
```

`WireCodec` 与 `TlsExporter` 都放 `core-session` —— 各端各写一份就是第二个 oracle。

### B4 端到端实测：绑定三输入逐字节一致

```
客户端：channelBinding=77290f90d29c36b82deff7522f93ba17305a1983268c026f1c52b57b613e2371
服务端：binding=77290f90d29c36b8…
```

客户端**用自己的 exporter 独立重算**并 `require(contentEquals)` 比对，
不通过会直接抛 —— 所以这不是「看起来一样」。

其余观察：`assignedVirtualIpv4=10.144.144.74`（客户端自己的身份派生 IP，
由服务端算出）；`requiresReattest=true`（`attestationChain` 留空 → 如实要求重出示，
**没有放行**）；`peerCert=node-b`（双向 TLS 生效）。

### 约束 27 逐条

| 要求 | 结果 |
|---|---|
| EasyTier 虚拟 IP 寻址 | ✅ 实测连上 `10.144.144.147` |
| 绑定三输入逐字节一致 | ✅ 客户端重算比对通过 |
| 拒绝码沿用 `Err_*` | ✅ **未新增任何一个** |
| 握手顺序不改 | ✅ 一步未碰 |
| 失败不产生会话状态 | ✅ |

---

## C. Host responder

完整报告：`framework/docs/PROJECT-001Q/03-host-responder.md`

职责边界被刻意压到「解码 → 调用 → 编码」。
连 `channelBinding` 都不自己算。fail-closed 四道：
`bind_cidr` 拒绝 `0.0.0.0`；口令只走环境变量；信任集合不许为空；
信任库禁私钥条目。

**server 测试 193 → 208**（+15）。

---

## D. 真机：**未完成**（据实）

完整报告：`framework/docs/PROJECT-001Q/04-first-session.md`

`hostSessionState` **仍是 `UNKNOWN`**，两道关卡各自独立地拦住：

| 关卡 | 原因 |
|---|---|
| `SessionCoordinator` 第 1 检查 | `peerNodeId.isEmpty()` 恒 true —— 对端 node_id 来自 **PROJECT-004** |
| `PendingChannelFactory.open()` | 显式抛 —— Android 侧通道未实现 |

**两条绕法被明确否决**：

| 绕法 | 否决理由 |
|---|---|
| `adb reverse` 当传输 | ① 不是 EasyTier 虚拟 IP → 违反约束 27；② 是开发期通道，等同调试后门 → 违反约束 8 |
| 编造 `peerNodeId` | 会让会话建立在不存在的节点上 —— 比停在 UNKNOWN 危险得多 |

⇒ **停在 UNKNOWN 是正确行为，不是失败。**

---

## E. 降压复现：**定位完成**

完整报告：`framework/docs/PROJECT-001Q/05-intermittent-pressure.md`

| 配置 | 阶段 | 求值 | 结果 |
|---|---|---|---|
| `--memory=8g` | 001O/001P | 2368 | 0 异常 |
| **`--memory=4g`** | **001Q** | **888** | **3 条 SUBKILL ×3 轮** |

复现的正是 **G04-001 / G04-002 / G04-009** —— 与 PROJECT-001M 完全一致，
且 `SUBKILL` 分类直接给出**信号 9（SIGKILL）**。

**不需要改规则**：门禁如实报失败、001O 的分类让成因可见、
001P 的摘要在 CI 头部显示计数 —— 三层防线都已在位，正是在这次复现中发挥了作用。

---

## F. R-30 子问题：**能删，但不建议**

完整报告：`framework/docs/PROJECT-001Q/06-r30-subquestion.md`

去掉 `openjdk-17` 后 `ci-entry.sh --with-self` **EXIT=0**（四阶段全过）。
关键在日志：Kotlin CLI **自己从 GitHub 下载了 JDK 25**。

**仍然保留**，因为删除会引入一个**未被声明的依赖**：
`github.com` **不在** README §3.1「必须可达」清单里，
而 001K/N 的记录正是「github.com 不可达」。
「此刻可达」（实测 HTTP 200）不构成长期保证。

| | 保留 | 删除 |
|---|---|---|
| 断网时 | 正常 | **整条 CI 停摆** |
| 依赖 | §3.1 清单内 | 额外依赖未声明的 GitHub |
| 体积 | +约 300 MB | 小 |

---

## G. 门禁扩展

完整报告：`framework/docs/PROJECT-001Q/07-gate-delta.md`

**未新增任何规则，CR-017 未开。** 未动任何冻结面
（相变表 / 拒绝码 / 握手顺序 / 绑定三输入 / `HandshakeEngine.kt` /
规则文件 / `freeze.lock`）。

| 指标 | 001P | **001Q** |
|---|---|---|
| 门禁组数 / 规则数 | 12 / 296 | **12 / 296** |
| Kotlin 测试 | 260 | **275**（server 208） |
| `gate.sh` | ALL GATES PASS | **ALL GATES PASS**（1m58s） |

⚠ **如实声明的覆盖缺口**：本阶段**未**跑完整 `ci-entry.sh --with-self`
（`gate.sh` 已过；阶段 4 由 `./kotlin test -m server` 208/208 与
`./kotlin build -m androidApp` 分别覆盖）。

---

## H. 治理项

| 项 | 结论 |
|---|---|
| **H1 R-21** | **13 类，无新增**；三次尝试均不构成新类（详见 `08` §1） |
| **H2 R-29** | 未擅自实现 BN256；本阶段的 EC P-256 与 Shamir 无关 |
| **H3 R-31** | 已闭环，不重开 |
| **H4 R-33** | 厂商迁移残余面重申，未改动 |
| **H5 R-36 / R-38** | **仍 OPEN**；⑤ 只说「Host 侧已解除」；新增显式阻塞：PROJECT-004 的对端注册 |
| **H6 R-37** | 已闭环，不重开 |
| **H7 R-39** | 4/4 保持；本阶段未新增 Android 侧文件 |
| **H8 SEC 计数器** | 路径确认，**不伪造**，PENDING |
| **H9 法务** | 仍 **SUBMITTED 0/12** |
| **H10 R-30 子问题** | ✅ 已回答：能删，但不建议 |

---

## 报告文件清单

```
reports/PROJECT-001Q.md                              ★ 本文件
reports/INDEX.md                                      已更新

framework/docs/PROJECT-001Q/01-easytier-2node.md      A  2 节点拓扑 + 覆盖边界
framework/docs/PROJECT-001Q/02-mtls-channel.md        B  mTLS + 导出器
framework/docs/PROJECT-001Q/03-host-responder.md      C  responder
framework/docs/PROJECT-001Q/04-first-session.md       D  真机：未完成（据实）
framework/docs/PROJECT-001Q/05-intermittent-pressure.md  E  降压复现（定位完成）
framework/docs/PROJECT-001Q/06-r30-subquestion.md    F  R-30 子问题
framework/docs/PROJECT-001Q/07-gate-delta.md         G  门禁扩展（未新增规则）
framework/docs/PROJECT-001Q/08-risk-and-gates.md     H/J 风险与治理

core-session/src/.../framework/WireCodec.kt          握手编解码（两端同一份）
core-session/src/.../framework/TlsExporter.kt        会话导出器 + 协议版本
server/src/mtls/MtlsResponder.kt                     应答器 + 客户端
server/src/mtls/MtlsResponderMain.kt                 --print-identity/--serve/--probe
server/src/Application.kt                            子命令分发
server/test/WireCodecAndBindingTest.kt               +15 测试

network/easytier/minimal-2node/setup.sh              带外物料（fail-closed 拒绝入库）
network/easytier/minimal-2node/up.sh                 起 2 节点（幂等）
network/easytier/minimal-2node/verify.sh             据实验证
network/easytier/minimal-2node/down.sh               停止（幂等）
network/easytier/minimal-2node/redact.sh             日志脱敏
tools/ci/README.md                                   §2.2 R-30 子问题结论
```

---

## 下一步建议（按依赖顺序）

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

并行可做：

| # | 事项 | 理由 |
|---|---|---|
| 6 | **采购 API ≥34 + StrongBox** | R-36 ①；周期最长 |
| 7 | **PROJECT-003 attestation 链验证** | 需 TEE 样本；与 ① 并行 |
| 8 | 把 `SUBKILL>0` 的运维口径写进 CI 文档 | 本阶段已定位根因（内存），但**没写**成规程 |
| 9 | 推远端 + 注册 runner | 此刻 GitHub 可达，**这是重新评估 runner 下载的前提** |
| 10 | 法务催办 L-01..L-12 | 仍 0/12 |

> ★ **第 9 项的前提变了**：001Q 实测 `github.com` **可达**（HTTP 200），
> 与 001K/N 的记录相反。**应重新评估**「runner 二进制下不到」这条阻塞。

---

## 未做的事（明确声明）

1. **未实现 Android 侧 `EasyTierChannelFactory`**（外部依赖）
2. **未接线 `SessionCoordinator` 指向 host peer**
3. **未实现 attestation 链验证**（需真实 TEE 样本）
4. **未实现 StrongBox 路径 / API≥31 核验**
5. **未实现对端能力注册**（PROJECT-004）
6. **未跑完整 `ci-entry.sh --with-self`**（覆盖缺口已声明）
7. **未跑容器内完整 `ci-entry.sh`**
8. **未把 responder 加进 `docker-compose.yml`**
9. **未引入 Bouncy Castle / Conscrypt**
10. **未测会话复用下的导出器唯一性**
11. **未测量 G04 各规则的内存占用曲线**（「为何恰是这三条」是推断）
12. **未删 `openjdk-17`**（能删但不建议）
13. **未采购设备 / 未推远端 / 未注册 runner**
14. **未伪造 SEC 计数器签名**（PENDING）
15. **未实现 8b**｜**未生产化 Shamir**｜**未持有 `K_framework` 生产值**
16. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
17. **未用 `adb reverse` 等调试通道当传输**（约束 8 + 27）
18. **未提供任何调试后门**｜**未配置默认 network-secret**
    （每次 setup 重新生成 48 字节，仓库外 0600，只走环境变量）
19. **未在注释出现 denylist 字面量**（已过 296 条断言）
20. **未用过宽 `.gitignore` 通配**（本阶段未改 `.gitignore`）
21. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（**未新增任何规则**）
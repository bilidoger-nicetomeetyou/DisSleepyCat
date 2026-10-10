# PROJECT-001R —— 解锁 Android 入网与 CI 远端化

| 项 | 值 |
|---|---|
| 阶段 | PROJECT-001R |
| 角色 | ARCH（总架构 Agent） |
| 状态 | **部分闭环** |
| 日期 | 2026-10-10 |
| 规则数 | 296 → **296**（**未新增**，CR-017 未开） |
| `freeze.lock` | 57 → **57**（**未刷新**） |
| Kotlin 测试 | 275 → **286**（server 208 → **219**，+11） |
| 门禁 | **ALL GATES PASS**（12/12 rc=0） |

---

## 0. 执行摘要

本阶段四项授权，**一项完成、三项受阻**，受阻原因全部精确定位到可执行的外部依赖。

| 授权 | 结果 | 一句话 |
|---|---|---|
| **A** Android 侧 EasyTier | **三路径全不可行** | 决定性事实：**设备上根本不存在 `/dev/net/tun`** |
| **B** CI runner 远端化 | **不可执行** | `github.com` **0/5 超时**；且**无凭据** |
| **C** PROJECT-004 最小化 | ✅ **完成** | `PeerDirectory` 落地，解析 IP 与实跑拓扑**逐字节一致** |
| **D** SUBKILL 口径 | ✅ **完成** | `tools/ci/README.md` §7.7 |
| **E** 文档同步 | ✅ **完成** | INDEX 从「截至 001O」重刷至 001R |
| **F** 门禁扩展 | ✅ **判定无需** | 无真实缺口；逐项自问记录在 06 |

**没有伪造任何成功**：Android 未入网、CI 未远端化、
`hostSessionState` 仍为 `UNKNOWN`。三处都在报告中显式声明。

---

## 1. A —— Android 侧 EasyTier：三条路径

### 1.1 决定性事实

```console
$ adb -s d5b395cf shell "ls -la /dev/net/tun; id"
ls: /dev/net/tun: No such file or directory
uid=2000(shell) gid=2000(shell) groups=2000(shell),...
```

Android 上取得 TUN fd 只有两条合法途径：**root** 或 **VpnService**。
`adb shell` 是 uid 2000，两者都不具备。

> **该事实的效力独立于编译是否成功**：即便交叉编译完美，
> 产物在设备上也必然无法创建虚拟接口。

### 1.2 逐路径结论

| 路径 | 结论 | 精确理由 |
|---|---|---|
| ① 交叉编译 | **不可行** | ① 设备无 `/dev/net/tun`，uid 2000 无法建接口（与编译成败无关）；② 可信源码渠道全不可达（`codeload` / `raw.githubusercontent` 均不可达），仅第三方镜像可用 ⇒ **构成信任链绕过**（约束 11） |
| ② Magisk | **不可行** | 设备**无 root**（无 `su`、无 `magisk`）。且 root 是该路径**充要前提**，非仅安装门槛 |
| ③ 替代入口 | **不予采纳** | `--vpn-portal` 撞同一 VpnService/root 阻断；**`--socks5` 技术可行已实测**，但属未授权传输偏离 |

### 1.3 工具链与源码可达性（实测）

```
Rust 工具链：sh.rustup.rs 200 / static.rust-lang.org 200   → 可获取
Android NDK：dl.google.com 200（宿主未被 /etc/hosts 覆盖） → 可获取
EasyTier 源码：github.com / codeload / raw.githubusercontent 全部不可达
              ghproxy.net / gitclone.com / gitee 镜像 200    → 仅第三方可用
```

**工具链不是阻断点，源码信任与设备能力才是。**

### 1.4 我没有执行 `cargo build` —— 并说明理由

约束 26 要求「不伪造任何编译成功或运行的结论」。因此明确记录：

**本阶段没有跑过编译。** 两条独立理由，任一条都足以终止投入：

1. **决定性且与源码无关**：§1.1 已证明设备无 tun。编译成功也不改变任何结论。
2. **信任链**：可信源码渠道不可达，只剩第三方代理。从未经校验的代理取源码
   编译成可执行文件并部署到设备，落在约束 11 上。
   且无可信的校验和可比对（`api.github.com` 不提供源码 tarball 摘要）。

若需要，可单独执行编译以**独立验证工具链路径**，
但那不产生可运行的节点。

### 1.5 `--socks5` 实测（技术可行，但不予采纳）

第一次（`--no-tun` 节点）：
```
curl: (97) cannot complete SOCKS5 connection to 10.144.144.147. (6)
```
SOCKS5 错误码 6 = *not allowed by ruleset*（无虚拟源地址）。

第二次（**带** tun，`--ipv4 10.144.144.200`）：
```
$ docker exec et-socks ip -4 -o addr show tun0
  tun0: 10.144.144.200/24
$ curl --socks5-hostname 127.0.0.1:11080 https://10.144.144.147:8443/
curl: (56) OpenSSL SSL_read: ... tlsv13 alert certificate required
```

**这是正证据**：错误来自 mTLS 应答器索要客户端证书 ——
说明 TCP 已穿达虚拟网内的 `10.144.144.147:8443`，双向 TLS 已生效。

**覆盖边界**：仅到 TLS 层，**未做完整 mTLS 握手**（绑定三输入未验证）。

**不予采纳的理由与「能不能跑」无关**：
未授权的传输偏离；把测试环境权宜写进产品路径；拓扑改变与单点；
且**不解 R-36⑤**。

### 1.6 外部依赖精确清单

| # | 依赖 | 谁能提供 |
|---|---|---|
| **D1** | **官方 EasyTier Android APK（v2.6.4 已存在）**，需用户手动授予 VPN 权限 | 上游/自行分发 —— **关键路径** |
| **D2** | **root 设备** | 采购 —— ★ **可与 R-36① 合并采购** |
| D3 | 上游提供 Android 端 `easytier-core` 构建 | 上游（001Q 的 D1–D5） |
| D4 | 自研 `VpnService` 壳 | 本项目，工作量大 |
| D5 | （不建议）SOCKS5 降级传输 | 本项目，须单独立项授权 |

> **D2 + R-36① 可合并采购**：一台同时具备 root 与 API≥34/StrongBox 的设备
> 一次解两个阻塞，周期最长的一条被合并。这是本阶段对排期最有价值的建议。

---

## 2. B —— CI runner 远端化

### 2.1 四类独立实测证据

| 判据 | 结果 |
|---|---|
| `curl https://github.com` | **0/5 超时** |
| `git clone https://github.com/octocat/Hello-World.git` | **失败**（133416 ms 后放弃） |
| `curl -L .../actions/runner/releases/download/v2.311.0/...tar.gz` | **超时/失败** |
| **对照组** `curl https://api.github.com` | **3/3 = 200** |

对照组稳定 200，主组 0/5 ⇒ **不是整体断网，也不是 DNS 失败**
（`getent hosts` 两条均正常解析）。

### 2.2 分层诊断：TCP 通，TLS 不通

```console
$ bash -c 'cat < /dev/null > /dev/tcp/github.com/443'
通
$ openssl s_client -connect github.com:443 -servername github.com -brief
（无输出，握手不完成）
$ curl -v https://github.com/
*   Trying 20.205.243.166:443...
（之后无进展，45s 超时）
```

**SNI/TLS 层阻断**特征。`/dev/tcp` 的「通」不可信 ——
它只证明 SYN 有应答，后续握手被静默丢弃。

### 2.3 更正 001Q 的记录

001Q 报告写着「★ GitHub 实测**可达**（HTTP 200，与 001K/N 记录相反）」。
本阶段 **0/5 无法复现**。

处理方式**不是删除**，而是**保留原记录 + 追加更正**（001Q 那次观测真实发生过，
删掉等于篡改历史）。

> **由此得到一条纪律：单次连通性观测不构成状态变更。**
> 001Q 基于一次 200 就重估阻塞，是过早结论。
> 本阶段以 5 次连测 + 对照组 + clone + 下载共四类证据才下结论。

### 2.4 第二重阻断：即便可达也做不成

1. **无远端仓库凭据**：`git remote -v` 无输出，无 GitHub token
2. **runner 注册需 API 下发的注册令牌**，需仓库级权限
3. **需与 Actions 控制面持续长连接**，而本环境 TLS 不通

⇒ **B2/B3 状态是「未执行（前置条件不成立）」，不是「尝试后失败」。**

### 2.5 诚实性声明

未注册 runner、未 push、未触发 workflow、未观察到任何 CI 运行。
**不得**据本报告声称「CI 已远端化」。

---

## 3. C —— PROJECT-004 最小化（唯一完成项）

### 3.1 交付

| 文件 | 内容 |
|---|---|
| `server/src/capability/PeerDirectory.kt` | 对端解析（**只编排，不判定**） |
| `server/src/capability/PeerDirectoryMain.kt` | `peer-resolve` 入口（**无监听面**） |
| `server/test/PeerDirectoryTest.kt` | **11 个测试** |
| `server/src/Application.kt` | +3 行子命令分发 |

### 3.2 不重写任何东西

| 需要 | 已有实现 | 本类怎么用 |
|---|---|---|
| 能力声明与语义 | `CapabilityRegistry` | **只调用**，不新增 kind、不改 refusal |
| 租约语义（PROJECT-014） | `LeasePolicy` / `routableAt` | **只查询** |
| 虚拟 IP 派生 | `VirtualIpDeriver.derive` | **直接调用** |

### 3.3 自查抓到的两个自己的错

**① 制造了第二个 oracle（已修）**

初版 `register()` 用 `registry.byOwner().filter { it.leaseValidAt() }`，
而 `discover()` 用 `registry.routableAt()`。两者**不是一回事**：

```kotlin
val routable: Boolean get() = verified   // 契约 P4
```

**租约有效 ≠ 可路由** —— 已注册但未探测的声明可「展示」，
但不得成为路由目标。初版会让两个方法对同一节点给出**相反结论**。
已统一走 `routableAt()`，并在 KDoc 写明**为什么不能**自己写过滤。

**② CLI 把「名册展开」误用 `discover`（被自校验抓到）**

首跑报错：
```
IllegalStateException: discover ?????????dsn:014ee275... != dsn:5082ea31...
```

`discover(kind)` 的语义是「**任意一个**提供该能力的对端」。
两节点都声明 `CAPABILITY_INFERENCE`，第二行自然返回首个 ——
**这是正确行为**，是我的 harness 混用了两种操作。
已改为逐行用 `register`，`discover` 只在其真正用途上使用。

### 3.4 2 节点宿主环境实测

```console
# peer-resolve  roster=/roster.txt  nodes=2  leaseMs=600000
dsn:014ee275c7e6b0e7bf5c76516ac98ba7  10.144.144.147  true  CAPABILITY_INFERENCE  discover->dsn:014ee275...
dsn:5082ea3150090e6f853b69927278ba97  10.144.144.74   true  CAPABILITY_INFERENCE  discover->dsn:014ee275...
# routable=2/2

$ docker exec dsc-et-node-b ping -c2 -W2 -q 10.144.144.147   → 0% packet loss
$ docker exec dsc-et-node-a ping -c2 -W2 -q 10.144.144.74    → 0% packet loss
```

**解析出的 IP 与 001Q 实跑拓扑中 mTLS 应答器实际绑定的地址逐字节一致，
且两节点互 ping 0% 丢包。**

### 3.5 测试

`server` **208 → 219**（+11），`frontend-core` 67，总计 **286/286**。

其中 `testVirtualIpMatchesLiveTwoNodeTopology` 把 001Q 实跑拓扑的 IP
钉进断言 —— 派生规则一旦漂移立即失败。**这比一条静态正则更强。**

### 3.6 覆盖边界

- ✅ host 侧「`node_id` → 可寻址端点」已实现并实测
- ❌ **Android 侧未接线**：`DisSleepyCatApplication.kt:147` 仍传空串
- ❌ 动态发现（gossip/DHT）未实现
- ❌ `node_capability.proto` 未改；未新增拒绝码/能力种类/租约语义
- ❌ `hostSessionState` **仍 UNKNOWN**

**为什么 Android 侧不接线**：手机连不到宿主（须经 EasyTier 虚拟网，
而 EasyTier 尚未入网）。现在接线等于**编造 `peerNodeId`** ——
001Q 已明确否决。**故 R-36⑤ 保持 OPEN。这是诚实状态，不是遗漏。**

---

## 4. D —— SUBKILL 运维口径

**一句话口径：`SUBKILL > 0` ⇒ 先查宿主内存，不要改规则。**

001Q 用 3 轮 × 888 次求值把间歇性定死：规则集合**完全相同**，
只有 `--memory` 从 8g 降到 4g，SUBKILL 从 0 变成每轮 3 条（信号 9）。

> 4g 下**始终**紧张 ⇒ **每轮确定失败**；
> 8g 下**偶有**紧张 ⇒ 表现为**间歇**（最易被误判成规则缺陷）。

排查四步（先分信号 → 看是否集中 → 查 `dmesg` 的 `Killed process` →
**提到 8g 必须归零**），以及**两条明确禁止**：
不得改规则/放宽判据，不得加「已知失败」白名单。

落地：`tools/ci/README.md` §7.7 + `04-subkill-ops.md`。

---

## 5. E —— 文档同步

`reports/INDEX.md` 标题从「关键数字（截至 **PROJECT-001O**）」重刷至 **001R**。

- 原标题与内容脱节（001Q 写入的 275 测试被当作「001O 当时的数字」）
- 逐行更正：**Kotlin 286**（server 219）、**git 35 commits**（原 36 有误）、
  **CR-017 未开**、**freeze.lock 未刷新**
- **删掉「~340 文件」** —— 那个数字没有可靠来源，属「看起来有数据其实没有」
- 未闭环表**新增 3 行**：PROJECT-004 host 侧 ✅ / Android 入网阻断 OPEN /
  CI 远端化 OPEN
- R-36 阻塞④⑤**拆分为可独立推进的项**

对 001Q 的错误记录：**保留 + 追加更正**，不删除。

---

## 6. F —— 门禁扩展

**CR-017 未开。规则 296 → 296，`freeze.lock` 57 → 57。**

逐项自问「有没有真实缺口」的结论：

| 问 | 答 |
|---|---|
| `PeerDirectory` 有规则缺口吗？ | **无** —— 不含判定逻辑；行为由 11 测试锁定（含拓扑回归） |
| `peer-resolve` 有缺口吗？ | **无** —— 不开端口、不写状态、不发连接，**无监听面** |
| Android 三路径有缺口吗？ | **无** —— Android 侧**一行代码都没写** |
| `ci/README.md` 两处改动有缺口吗？ | **无** —— 非规则文件 |

**没有新规则就是没有新规则，不包装成正收益。**

---

## 7. G —— 治理项

| 项 | 处理 |
|---|---|
| R-21 | **13 类，无新增**。第 13 类「薄封装盖掉断言集」**刻意不加守卫**的立场仍成立 —— `PeerDirectory` 只做编排、规则数不变，正是该立场的验证 |
| R-29 | **未擅自实现 BN256**；Shamir 未用于保护真实秘密 |
| R-31 | ✅ 已闭环，**未重开** |
| R-32 | ✅ 新文件 KDoc 通过；注释中无 denylist 字面量 |
| R-33 | ✅ **重申** `allowBackup` 厂商迁移残余面 OPEN（DECISION-006 §4.2）；本阶段未触及 `app/**` |
| R-34 | ✅ `.gitignore` **未新增任何条目**；物料继续在 `/tmp/opencode/dsc-state/` |
| R-35 | ✅ 规则文件未改，配置注释未吞规则 |
| R-36 | **仍 OPEN**。子项状态刷新；**新增合并采购建议** |
| R-37 | ✅ 已闭环，**未重开** |
| R-38 | **仍 OPEN**。本阶段未触及其任何验证面 |
| R-39 | ✅ 覆盖 **4/4** 保持 |
| R-30 | ✅ 子问题已关闭（001Q），**未重开**。001R 实测反证了「不删 openjdk-17」的决定 —— 若依赖 GitHub，整条 CI 会当场停摆 |
| R-07 | ✅ **未获法务输入前未放行 8b** |
| SEC 人类计数器签名 | **PENDING**，路径确认，**未伪造** |
| 法务 L-01..L-12 | **仍为 SUBMITTED 0/12** |

---

## 8. 报告文件清单

```
reports/PROJECT-001R.md
framework/docs/PROJECT-001R/01-android-easytier.md
framework/docs/PROJECT-001R/02-ci-remote.md
framework/docs/PROJECT-001R/03-peer-registration.md
framework/docs/PROJECT-001R/04-subkill-ops.md
framework/docs/PROJECT-001R/05-doc-sync.md
framework/docs/PROJECT-001R/06-gate-delta.md
framework/docs/PROJECT-001R/07-risk-and-gates.md
reports/INDEX.md
tools/ci/README.md
server/src/capability/PeerDirectory.kt
server/src/capability/PeerDirectoryMain.kt
server/test/PeerDirectoryTest.kt
server/src/Application.kt
```

---

## 9. 风险与门禁刷新

| 项 | 001Q | 001R |
|---|---|---|
| 规则数 | 296 | **296**（未新增） |
| `freeze.lock` | 57 | **57**（未刷新，GATE-12 PASS） |
| CR-017 | 未开 | **未开** |
| R-21 | 13 类 | **13 类**（无新增） |
| R-36 | OPEN（④ 部分解除） | **仍 OPEN**（④ 仍待 Android 侧；⑤ host 侧已落地） |
| R-38 | OPEN | **仍 OPEN** |
| R-30 | 子问题已答 | **未重开** |
| 门禁 | ALL GATES PASS | **ALL GATES PASS** |
| Kotlin | 275 | **286** |

**新登记阻塞项**：`B-CI-REMOTE`（四项条件均需外部解除）、
`B-ANDROID-NET`（关键路径 D1）。

---

## 10. 下一步建议

按周期长短并行：

| # | 事项 | 周期 | 归属 |
|---|---|---|---|
| 1 | **采购 API≥34 + StrongBox 设备，若规格可调则加 root** —— 一次解 R-36① 与 Android 入网 | **最长** | 采购 |
| 2 | 安装官方 EasyTier Android APK（v2.6.4 已有）+ 授予 VPN 权限 | 短 | 人工操作 |
| 3 | ② 入网后接线 `SessionCoordinator`，`peer-resolve` 结果改为网络可达 | 中 | ARCH |
| 4 | PROJECT-003 attestation 链验证（需 TEE 样本） | 中 | PROJECT-003 |
| 5 | 提供 GitHub 凭据 + 网络恢复 → CI 远端化 | 中 | 外部 |
| 6 | 法务催办 L-01..L-12（0/12 已很久） | — | 法务 |
| 7 | 跑一次完整 `ci-entry.sh --with-self`（**本阶段与 001Q 都只跑了 `gate.sh`**，是已声明的覆盖缺口） | 短 | ARCH |

**关键路径**：1 → 2 → 3 → `hostSessionState` 首次变非 `UNKNOWN` → R-36/R-38。

---

## 11. 本阶段未做的事（完整清单）

见 `07-risk-and-gates.md` §7（18 项）。要点：

- 未让 Android 设备入网
- **未执行** `cargo build`（理由已在 §1.4 写明）
- 未从第三方镜像取源码
- 未注册 runner / 未 push / 未触发 workflow
- 未把 `hostSessionState` 写成非 `UNKNOWN`
- 未接线 Android 侧 `peerNodeId`
- 未采纳 SOCKS5 传输
- 未新增/修改任何门禁规则；未刷新 `freeze.lock`
- 未改 `fixtures/*.json` / `derivation-spec.md`
- 未引入 protobuf 序列化作为编码输入
- 未实现 Fold/Compact、Delete/Update/Truncate/Tombstone、8b
- 未实现 BN256；未让 Shamir 保护真实秘密
- 未提供任何调试后门（含 `adb reverse` 当传输）
- 未配置默认 network-secret
- 未设计模态弹窗路径 / 绕过信任链方案 / 静默写账户路径
- 未建空目录假装有门禁
- 未重开 R-30 / R-31 / R-37

---

## 12. 诚实性声明

- **未伪造 Android 入网成功** —— 三条路径逐条给出不可行/不予采纳的精确理由
- **未伪造 CI 远端跑通** —— 四类实测证据 + 「未执行」而非「尝试失败」
- **未声称 R-36 / R-38 闭环** —— 真机 `hostSessionState` 仍 `UNKNOWN`
- **未把未执行的编译写成已编译** —— §1.4 显式说明未跑 `cargo build` 及理由
- **未把技术可行说成已采纳** —— SOCKS5 明确标为「技术可行但不予采纳」
- **未编造 `peerNodeId`** —— Android 侧保持空串并说明原因
- **未删除 001Q 的错误记录** —— 保留 + 追加更正
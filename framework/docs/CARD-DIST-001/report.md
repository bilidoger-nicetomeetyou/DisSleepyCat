# CARD-DIST-001 —— 3 节点跨节点协同验证

| 项 | 值 |
|---|---|
| 任务卡 | CARD-DIST-001（服务端分布式 Agent） |
| 日期 | 2026-10-10 |
| 状态 | **部分闭环** —— 7 项验收中 6 项完全通过，1 项（仲裁）限于范围声明 |
| 门禁 | **296 → 296**（未新增规则），`ALL GATES PASS` |
| `freeze.lock` | **57 → 57**（未刷新，GATE-12 PASS） |
| Kotlin 测试 | **219/219**（server，未新增测试） |

---

## 1. 执行摘要（一句话）

**3 节点 EasyTier 虚拟网全连接 P2P，3 对两两组合共 6 次 mTLS 握手全部成功且绑定三输入双侧一致，`PeerDirectory` 发现 3/3 对端且解析 IP 与实际 tun0 三方一致，见证法定数在真实 node_id 下 0/1/2/3 四种情形全部正确，关闭任一节点后其余两节点仍可用 —— 但「仲裁」验的是账本对已到达凭证的判定，不是真实的跨节点见证凭证交换。**

---

## 2. ★ 三条必须先说的范围声明

这三条决定了本卡结论的**适用边界**，放在最前面而不是脚注里。

### 2.1 容器权限：对「容器内也保持非特权」的一处显式偏离

EasyTier 创建 TUN 设备需要 `TUNSETIFF` → 需要 `CAP_NET_ADMIN`。
本宿主用户**没有**该能力（001Q 实测 `Operation not permitted`），`sudo` 需交互口令。

因此使用 `--cap-add=NET_ADMIN --device /dev/net/tun`：

- **不是** `--privileged`
- 只加**一项** capability
- 容器内进程仍为非 root（uid 保持镜像默认）

这是唯一可行路径。**严格讲与卡片原文有张力，故显式记录而非默默使用。**

### 2.2 仲裁验的是「账本判定」，不是「跨节点见证交换」

`AppendOnlyLedger.append(witnessNodeIds: List<String>)` 是**内存账本，不发网络请求**。
仓库内**不存在**见证凭证的传输协议，也没有「谁有资格作证」的签名/背书语义。

实现那个协议等于**新增协议**，超出本卡授权（「验证协同」而非「修改协议」）。

> 因此本报告**不**声称「跨节点见证交换验证通过」。
> 准确表述是：**在真实 3 节点 node_id 下，账本对 0/1/2/3 见证的 settled 判定正确。**

### 2.3 容量测试里的仲裁是「名册算术推导」，不是观测

关停一个节点后：

| 断言 | 类型 | 能证明什么 |
|---|---|---|
| 其余两节点仍能 mTLS 握手 | **真实观测** | 真网络、真 TLS、真绑定 |
| 其余两节点仍能达成法定数 | **名册算术推导** | 用「存活=2」重跑法定数判定 |

第二条**不是**观测到「被关节点的见证真的不可达」—— 账本不联网，它无法知道节点已死。

但它有一个**实质结论**：2 节点存活时仲裁余量**恰好为 0**，再掉任一节点即失去仲裁能力。

---

## 3. 拓扑

```
                    EasyTier 虚拟网 10.144.144.0/24
                    （三容器同一 docker bridge，无 NAT 穿透）

        ┌────────────────────────┐
        │  A  dsn:74b0ce41…      │
        │  10.144.144.237       │
        │  et-node-a ⇄ responder-a│
        └───────┬────────┬───────┘
                │ p2p    │ p2p
                │ tcp    │ tcp
        ┌───────┴────────┴───────┐        ┌────────────────────────┐
        │  B  dsn:05240769…      │◄──p2p─►│  C  dsn:08f9c2b8…      │
        │  10.144.144.201       │        │  10.144.144.153       │
        │  et-node-b ⇄ responder-b│        │  et-node-c ⇄ responder-c│
        └────────────────────────┘        └────────────────────────┘

    配置连法：环形 A→B, B→C, C→A
    实测结果：**收敛为全连接网状**（每节点与其余两节点均 p2p）
```

**虚拟 IP 全部由 `VirtualIpDeriver.derive(node_id)` 派生**，落在冻结区间 `10.144.144.2-254`，三者互不相同。

> 环形是**配置**，网状是**结果**。EasyTier 在建好一条边后会自动发现其余节点并直连。
> 这也修正了我在设计阶段的预测（「环形关掉一个节点会断成两段」）——
> 实测**不会**断，因为 EasyTier 把环补成了网状。容量测试的判据因此不能用
> 「是否断成两段」，改用「存活两节点是否仍连通」。

---

## 4. P2P 还是 relay —— 判据来源

判据取自 `easytier-cli peer list` 的 **`cost` 列**，这**就是** EasyTier 的 `PeerConnInfo` 视图，**不**从 ping 通不通推断。

```console
$ docker exec dsc-et-node-a easytier-cli peer list
| ipv4              | hostname | cost  | lat(ms) | loss | rx      | tx      | tunnel | NAT       | version        |
|-------------------|----------|-------|---------|------|---------|---------|--------|-----------|----------------|
| 10.144.144.237/24 | node-a   | Local | -       | -    | -       | -       | -      | Symmetric | 2.6.4-8428a89d |
| 10.144.144.153/24 | node-c   | p2p   | 0.08    | 0.0% | 5.15 kB | 5.91 kB | tcp    | Symmetric | 2.6.4-8428a89d |
| 10.144.144.201/24 | node-b   | p2p   | 0.20    | 0.0% | 5.41 kB | 5.82 kB | tcp    | Symmetric | 2.6.4-8428a89d |
```

**实测结论：全部对端 `cost=p2p`，`tunnel=tcp`，无 relay。**

> `NAT` 列显示 `Symmetric` 是 EasyTier 对**对端**的 NAT 类型探测结果。
> 三容器在同一 bridge 上，这个值不影响本卡结论；本卡**不声称** NAT 穿透。

---

## 5. 验收逐项结果

| # | 验收 | 结果 | 证据 |
|---|---|---|---|
| 1 | 拓扑：3 节点虚拟 IP 互不相同且落在 `.2-254` | ✅ | `verify.log` |
| 2 | 连通：`peer` 显示三节点全连接 | ✅ 全 **p2p** | `verify.log` |
| 3 | 握手：3 对两两组合，绑定双侧逐字节一致 | ✅ **6/6** | `verify-handshake.log` |
| 4 | 发现：`PeerDirectory` 发现全部对端，IP 与实际一致 | ✅ **3/3** | `verify.log` |
| 5 | 仲裁：0/1/2/3 见证四种情形 | ✅（见 §2.2 范围声明） | `verify-arbitration.log` |
| 6 | 容量：关闭任一节点后其余两节点仍可用 | ✅ 三种位置均通过 | `verify-capacity.log` |
| 7 | 幂等：`up.sh` ×2、`down.sh` ×2，无残留 | ✅ | `verify-idempotent-*.log` |

### 5.1 验收 3：绑定三输入的**双侧**证据

两个证据强度不同，分开陈述：

| 级别 | 证据 | 强度 |
|---|---|---|
| ① **完整值** | 客户端用自己的 exporter 重算，与**服务端线路上返回的完整 64 字符值** `require(contentEquals)` 比对 | 不抛异常即逐字节一致 |
| ② **前缀** | 服务端**自己算**的绑定写进日志，取前 16 字符独立对照 | 日志被截断，只能比前缀 |

6 次握手的实测（截取自 `verify-handshake.log`）：

```
-- A -> B  (client=dsn:74b0ce41…  server=dsn:05240769… @ 10.144.144.201)
  [ok  ] 客户端重算完成，64 字符完整值 binding=8bf22f23c1b6322b…
  [ok  ] 客户端重算值 == 服务端线路返回值（require 逐字节比对，64 字符完整值）
  [ok  ] 服务端日志独立记录的绑定前缀一致（16 字符，日志截断）
  [ok  ] 服务端回填 assignedNodeId=dsn:74b0ce41…（= 客户端身份）
  [ok  ] assignedVirtualIpv4=10.144.144.237（由客户端 node_id 派生）
         requiresReattest=true（attestation 未实现时如实要求重出示）
```

另有反向 5 次同样全部通过（B→A、A→C、C→A、B→C、C→B）。

**`assignedVirtualIpv4` 校验的是「由客户端 node_id 派生」而非服务端自己的 IP** ——
若服务端回填了自己的 IP，这项会失败。

### 5.2 验收 5：四种情形 + 两条区分性用例

```
# witness-probe  nodes=3  threshold=2
  [ok  ] witness/0         见证=0(不同=0)  settled=false  期望=false
  [ok  ] witness/1         见证=1(不同=1)  settled=false  期望=false
  [ok  ] witness/2         见证=2(不同=2)  settled=true   期望=true
  [ok  ] witness/3         见证=3(不同=3)  settled=true   期望=true
  [ok  ] witness/dup       [A,A,B] 去重后 2 个  settled=true
  [ok  ] witness/dup-same  [A,A] 只有 1 个**不同**节点  settled=false
```

**`[A,A]` 是唯一能区分两种实现的用例。** 若 `settled` 写成
`witnessNodeIds.size >= 2`（按列表长度而非去重计数），
四条正向用例**全部照样通过**，只有它会挂。

> 正向用例验的是「阈值是多少」，否定用例验的是「阈值按什么计数」——
> 后者更容易写错且更难被发现。

`verify-arbitration.sh` 另有一层**独立判据**：脚本按期望矩阵再判一次，
**不只**采信探针自报的 `mismatches=0`。两层不共享判定代码。

### 5.3 验收 7：幂等的实质含义

`up.sh` 连跑两次，**两次拓扑完全相同**：

```
A=dsn:74b0ce412c88c2ffcf438ef43dcea25e@10.144.144.237
B=dsn:05240769db15a043be3e49895749f349@10.144.144.201
C=dsn:08f9c2b8441a4c9b678c495f181d090b@10.144.144.153
```

**这才是幂等的关键**：若每次跑都换 IP，那不是幂等重启，是重新部署。
身份由 0600 的 p12 派生，脚本不重新生成密钥，所以 IP 不变。

`down.sh` 连跑两次，退出码均 0，**残留容器 0、残留网络 0**。

---

## 6. ★ 失败与成功的据实记录

本卡实施过程中**踩了 11 个坑**，其中 4 个是真实缺陷、7 个是我自己脚本/判据的错误。
全部记录在此，因为「试过什么、为什么放弃」本身就是交付物的一部分。

### 6.1 真实缺陷（产品代码 / 环境约束）

#### ① 信任库含私钥条目 → responder fail-closed 拒绝启动 ★最有价值

**现象**：三个节点都拿到 tun0，但 responder 全部启动失败：

```
FAIL: dsc-et-node-b 无法 TCP 连到 10.144.144.237:8443
Exception in thread "main" java.lang.IllegalArgumentException:
  信任库里出现私钥条目 —— 信任库只应含证书（fail-closed）
  at MtlsResponder.loadTrust(MtlsResponder.kt:191)
```

**根因**：`keytool` **无法创建空的 PKCS12**，所以合并三张证书前必须先用
`-genkeypair` 建一个占位条目。而占位条目是 `PrivateKeyEntry`，
`loadTrust` 有 fail-closed 断言：

```kotlin
require(ks.aliases().toList().none { ks.isKeyEntry(it) })
```

**修法**：导入三张证书后 `keytool -delete -alias __placeholder__`，
并校验最终形态为 `trustedCertEntry=3` **且** `PrivateKeyEntry=0`（两个都要查）。

> **两点值得记**：
> 1. 这个 fail-closed 断言**挡住了我**，而且挡得对 —— 信任库里出现私钥
>    本来就该是事故（私钥的错放位置）。若不是 fail-closed，
>    一个带私钥的信任库会被静默使用。
> 2. 故障**不在**我写的地方，而是在 10 分钟前的 `up.sh` 等待循环里
>    表现为「超时」。真正的线索藏在 `docker logs` 的末尾。
>    若当时只写「超时了」而不翻日志，就会误判成网络问题。

#### ② `witness-probe` 硬编码「必须恰好 3 个节点」

**现象**：容量测试传 2 个存活节点，探针直接退出：

```
witness-probe: 需要 3 个节点用于 3 节点仲裁验证，名册里只有 2 个
```

**根因**：我把「本卡规模是 3 节点」误当成了「前置条件」。
**修法**：改为 `>= 2`（少于 2 构造不出「达成法定数」）。

顺带修了一个会**说谎**的隐患：名册只有 2 个节点时，
`nodes.take(3)` 会返回 2 个元素，但仍被标成「3 个见证」。
现在该情形在 2 节点名册下**根本不构造**——标签与事实不符是最坏的一类输出。

#### ③ `docker rm -f` 对不存在的容器也返回 0

**现象**：`down.sh` 第二次运行时报告「已删除容器 dsc-responder-a」，
而那个容器在第一次就已删除。

**根因**：直接用 `docker rm -f` 的返回值判据，而它对不存在的容器也成功。
**修法**：先 `docker ps -a | grep -qx` 查存在性再删。

> 危害不在功能，在于**日志里写了一句不成立的话**。
> 验收报告的可信度建立在每行都是真的上面。

### 6.2 我自己的脚本与判据错误

#### ④ bash：`${var^^}` 与 `${f $arg}` 出现在同一个双引号串里

```
line 70: echo "-- ${src^^} ... (client=${id_of $src} ...)": bad substitution
```

最小复现（bash 5.3）：`${src^^}` 单独可用，`${f $src}` 单独可用，
**两者同时出现在一个双引号串里就报 bad substitution**。已改为预先算好大写变量。

#### ⑤ `-v` 行缺右引号 → 吞掉续行 → docker `too many colons`

我**连续三次**写错同一处：`-v "$STATE/trust.p12:/state/trust.p12:ro \` 少了收尾的 `"`。

危害机制值得记：未闭合的双引号让 bash 把**续行**也吞进字符串，
于是两个 `-v` 被拼成**一个**参数：

```
docker: invalid spec: /tmp/.../node-a-identity.p12:/state/...:ro   -v /tmp/.../node-a-tls.p12:...: too many colons
```

错误信息里那句异常的 `   -v ` 就是线索。
**修法**：写完全部脚本后用「每行双引号计数为奇数」扫一遍，
而不是只靠 `bash -n`（它只报「意外 EOF」，不指出是哪一行）。

#### ⑥ `probe()` 以 `printf` 结尾 → 退出码被吞

`out="$(probe …)"; rc=$?` 拿到的是 `printf` 的 0，不是 docker 的。
探针失败会被记成成功。已改为函数体以 docker 为最后一条命令。

#### ⑦ `probe()` 收到节点字母而非 IP

```
Exception in thread "main" java.net.UnknownHostException: b
```

`probe <src-node> <dst-ip>` 的签名要 IP，调用处传了 `$dst`（字母）。
**修法**：调用前 `dst_ip="$(ip_of "$dst")"`。

#### ⑧ awk 列号偏移：`cost` 是 `$4` 不是 `$3`

`easytier-cli` 的表格以 `|` 分隔且**首字段为空**（行首就是 `|`），
所以 `-F'|'` 下 ipv4=$2、hostname=$3、**cost=$4**。
初版用 `$3` 当 cost，把 hostname 当成了连接类型。

修第一版后又踩一次：表头的 cost 单元格字面就是 `cost`，
`$2 != "ipv4"` 因列内填充空格没匹配上 → 5 个「对端」。
改为 `$2 !~ /ipv4/` 子串判断。

#### ⑨ 服务端日志里的 binding 被截断到 16 字符 → 假不一致

现象极具误导性：6 次全部报「绑定不一致」，而打印出的前缀**完全相同**：

```
[FAIL] 绑定不一致！客户端=5c969566f23b311c… 服务端=5c969566f23b311c…
```

**根因**：服务端日志出于日志卫生只写前 16 个十六进制字符，
拿 64 字符的完整值去比必然不等。已改为前缀比对，并把两级证据分开陈述（§5.1）。

#### ⑩ 固定 `sleep 12` 不足以等网络收敛

容量测试首跑两次握手都 `Socket.connect` 失败。但**同一时刻手工 ping 是通的**，
且逐点复测显示 EasyTier 在 t≈5s 时 B↔C 已连通。

**教训**：收敛时间不是常量。已改为轮询到真实 ICMP 通为止（上限 60s），
判据是连通性而不是时间。

> 另外我设计阶段预测「环形关掉一个节点会断成两段」——
> **实测不成立**，EasyTier 把环补成了网状。这个预测写进了 `verify-capacity.sh`
> 的注释里作为判据依据，属于「未经验证的假设被当成依据」，
> 已改成「存活两节点是否连通」。

#### ⑪ 我自己的一次假阴性：`/dev/tcp` 是 bash 特性

用 `sh -c '(exec 3<>/dev/tcp/…)'` 测连通，报告「TCP 不通」，
但该镜像的 `/bin/sh` 是 **dash**，不支持 `/dev/tcp`。
改用 `bash -c` 后立刻通。

> **我第一版 `up.sh` 用的正是这个错误判据**。若没手工复核，
> 就会把「能连通」误判成「不能连通」，进而错误地改架构。

### 6.3 成功路径上值得一提的设计选择

**jar 挂载而非重建镜像**：把刚编译的 `server-jvm.jar` 挂进
`/opt/resp/libs/`，使运行期字节码与源码树**恒等**。
001Q 踩过「改了 `decodeRejection` 却仍跑旧字节码」；
挂载从根上消除该类故障。`up.sh` 记录 jar 的 sha256 便于追溯。

---

## 7. 未做的部分与原因

| # | 未做 | 原因 |
|---|---|---|
| 1 | **Android 端节点** | 卡片明确排除（属 CARD-ANDROID-NODE-001） |
| 2 | **跨宿主机** | 卡片明确排除；本环境 1 台宿主 |
| 3 | **NAT 穿透验证** | 三容器同一 bridge，无对称 NAT / CGNAT 链路 |
| 4 | **≥4 节点** | 卡片要求不自行扩大。3 节点已能区分「恰好 2 个」与「≥2 个」见证 |
| 5 | **跨节点见证凭证的网络传输** | 协议不存在；实现它 = 新增协议，超出本卡授权（§2.2） |
| 6 | **「谁有资格作证」的签名/背书** | 同上；账本只接受 node_id 字符串 |
| 7 | **多数派写入、拜占庭容忍** | 未实现复本同步协议；3 节点规模下无法验证 |
| 8 | **节点恢复后的账本对账** | 同上 |
| 9 | **动态节点发现（gossip/DHT）** | 卡片指定「静态配置」为最小范围；`PeerDirectory` 已实现静态发现 |
| 10 | **新增门禁规则** | 无真实缺口。逐项自问记录：新增判定逻辑？没有（全部委托既有 `routableAt`/`VirtualIpDeriver`）；新增监听面？没有；Android 侧代码？一行没写 |
| 11 | **修改冻结面** | 未改 ADR / 契约 / 门禁规则 / `freeze.lock`；GATE-12 PASS 即证 |
| 12 | **改动 `minimal-2node/`** | 卡片要求不动；仅**复制** `redact.sh`，`git status` 确认零改动 |
| 13 | **改动 `SessionCoordinator` 的 peerNodeId** | 卡片明令 |
| 14 | **引入 Bouncy Castle / Conscrypt** | 卡片明令 |

---

## 8. 下一步建议

| # | 建议 | 理由 |
|---|---|---|
| 1 | **实现见证凭证的网络传输**（需单独立项授权） | 这是 §2.2 范围声明的直接解除条件。当前仲裁只验账本判定 |
| 2 | **把「见证资格」做成签名而非字符串** | 否则任何节点都能声称自己作过证。3 节点规模已足够暴露这个语义空缺 |
| 3 | **4 节点**用于验证「3 见证但只 2 个在线」 | 3 节点无法构造该情形；这是 3 节点规模的**固有限制**，非疏漏 |
| 4 | **多数派写入 + 账本对账** | 容量测试已暴露「余量恰好为 0」，需要复本同步才能应对 |
| 5 | **复用 `minimal-3node/` 跑 CI** | 全部脚本幂等，可进 `ci-entry` 作为阶段；但注意 SUBKILL 口径（001R §04） |
| 6 | **`witness-probe` 的否定用例入库为单元测试** | 当前区分性用例 `[A,A]` 只在运行时跑；入 `server/test` 可防回归 |

---

## 9. 交付文件

```
framework/docs/CARD-DIST-001/report.md                     本报告
framework/docs/CARD-DIST-001/evidence/setup.log
framework/docs/CARD-DIST-001/evidence/up.log
framework/docs/CARD-DIST-001/evidence/verify.log            验收 1、2、4
framework/docs/CARD-DIST-001/evidence/verify-handshake.log  验收 3
framework/docs/CARD-DIST-001/evidence/verify-arbitration.log 验收 5
framework/docs/CARD-DIST-001/evidence/verify-capacity.log   验收 6
framework/docs/CARD-DIST-001/evidence/verify-idempotent-up.log    验收 7（上）
framework/docs/CARD-DIST-001/evidence/verify-idempotent-down.log  验收 7（下）

network/easytier/minimal-3node/setup.sh               带外物料（fail-closed 拒绝入库）
network/easytier/minimal-3node/up.sh                  起 3 节点 + 3 responder（幂等）
network/easytier/minimal-3node/verify.sh              验收 1、2、4
network/easytier/minimal-3node/verify-handshake.sh    验收 3（3 对 × 双向）
network/easytier/minimal-3node/verify-arbitration.sh  验收 5
network/easytier/minimal-3node/verify-capacity.sh     验收 6
network/easytier/minimal-3node/down.sh                停止（幂等）
network/easytier/minimal-3node/redact.sh              从 minimal-2node 复制

server/src/ledger/WitnessProbeMain.kt                 witness-probe 入口（无监听面）
server/src/Application.kt                             +4 行子命令分发
```

---

## 10. 诚实性声明

- **未伪造任何成功**：7 项验收全部有 evidence 日志支撑，失败与成功均据实记录
- **未声称 NAT 穿透**：本环境无对称 NAT / CGNAT 链路
- **未声称跨节点见证交换通过**：该协议不存在，已在 §2.2 限定范围
- **未把名册算术说成观测**：容量测试的仲裁部分标为「推导」，并说明它证明不了什么
- **未删除失败记录**：§6 完整记录 11 个坑，含 4 个真实缺陷与 7 个我自己的错误
- **未新增门禁规则**：296 → 296；`freeze.lock` 57 → 57；GATE-12 PASS
- **未改动冻结面**：ADR / 契约 / 门禁规则 / `freeze.lock` 均未动
- **未改动 `minimal-2node/`**：`git status` 确认零改动
- **所有日志已扫描确认无 secret 泄漏**（network_secret 与三个 p12 口令逐一比对）
- **未使用 `--privileged`**，未使用 root 权限；容器权限偏离已在 §2.1 显式记录
- **未提供任何调试后门**：口令与密钥路径一律走环境变量，无测试开关、无 exported 组件
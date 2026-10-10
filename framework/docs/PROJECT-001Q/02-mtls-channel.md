# PROJECT-001Q / 02 —— PROJECT-002C：mTLS 通道实现

> 交付物：B（B1–B5）
> 日期：2026-10-10
> **状态：✅ 端到端握手成功，通道绑定三输入两端逐字节一致。**

---

## 1. B1：现状与需求

`SessionCoordinator` 需要的 `ChannelFactory.open(nodeId, virtualIpv4)` 必须给出：

| 能力 | 001Q 前的状态 |
|---|---|
| 连到对端虚拟 IP | ❌ |
| TLS 会话导出器 | ❌ |
| 握手 | ✅ `core-session` 的 `HandshakeEngine` 早已具备 |
| `PendingChannelFactory.open()` | **显式抛** `NotImplementedError`（不是后门，是显式失败） |

⇒ 缺的只是**传输**与**导出器**，握手判定一行都不用重写。

---

## 2. B2：设计

### 2.1 分层（严格分层，握手判定只有一个实现）

```
ResponderClient (server/mtls)   ─┐
                                 ├─→ TlsExporter  ── 导出器（两端同一份代码）
MtlsResponder  (server/mtls)    ─┘
                    ↓
              WireCodec (core-session)  ← 编解码（两端同一份代码）
                    ↓
              HandshakeEngine (core-session)  ← **唯一**握手实现
                    ↓
              ChannelBinding (core-session)  ← 三输入绑定（冻结）
```

### 2.2 约束 27 逐条对照

| 要求 | 实现 | 证据 |
|---|---|---|
| 用 EasyTier 虚拟 IP 寻址 | ✅ 对端地址 = `VirtualIpDeriver.derive(peerNodeId)`，落在 `10.144.144.0/24` | 端到端实测连上 `10.144.144.147` |
| 绑定 = SHA-256(clientNonce‖serverNonce‖tlsExporter)，**逐字节一致** | ✅ 客户端**独立重算**并与服务端返回值比对，不一致直接抛 | 见 §4 |
| 拒绝码与既有 `Err_*` 一致 | ✅ 复用 `HandshakeEngine`，本项目**未新增**任何拒绝码 | `WireCodecAndBindingTest.everyRejectionCodeSurvivesRoundTrip` |
| 握手顺序 信任→版本→能力→证明→绑定 **不改** | ✅ 一步都没碰；本项目只做传输 | 测试逐条锁定 |
| 任一步失败**不产生会话状态** | ✅ 失败抛 `HandshakeRejected`，`SessionCoordinator` 不推进相变表 | 沿用 001N 既有逻辑 |

---

## 3. B3：实现

| 文件 | 作用 |
|---|---|
| `core-session/.../framework/WireCodec.kt` | 握手报文编解码（`key=value` + 十六进制字节数组） |
| `core-session/.../framework/TlsExporter.kt` | 会话导出器 + 协议版本 + 关闭会话复用 |
| `server/src/mtls/MtlsResponder.kt` | 应答器 + 客户端 `exchange()` |
| `server/src/mtls/MtlsResponderMain.kt` | `--print-identity` / `--serve` / `--probe` |

### 3.1 为什么编解码放 core-session

各端各写一份编解码就是**第二个 oracle**：字段顺序或字节编码稍有分叉，
表现是「握手莫名失败」，极难定位。

### 3.2 为什么不引入 protobuf

约束「不引入 protobuf 序列化作为编码输入」。用 `key=value` + 十六进制：
解析与断言都简单，代价是 2 倍体积 —— 握手只在会话建立时发生一次。

**未知字段一律拒绝**（fail-closed）：宁可版本不匹配时报错，
也不要静默忽略 —— 静默忽略会让「新增字段」变成「旧端看不见」。

---

## 4. ★ B4：端到端实测（通道绑定逐字节）

### 4.1 客户端输出

```
v=1
acceptedMajor=1 / acceptedMinor=0
minMajor=1 / minMinor=0
serverNonce=bc74abe824f12bb230bd3181fedb89e0fce748240103897f
channelBinding=77290f90d29c36b82deff7522f93ba17305a1983268c026f1c52b57b613e2371
assignedNodeId=dsn:5082ea3150090e6f853b69927278ba97
assignedVirtualIpv4=10.144.144.74
requiresReattest=true
enforcedRules=no_local_inference,no_plaintext_frame_persistence,
               capability_reserved_range_100_199,channel_binding_required,
               api_major_frozen
```

### 4.2 服务端日志（脱敏后）

```
[mtls-responder] 握手成功 origin=dsn:5082ea31... trace=001q-probe
                  assigned=10.144.144.74 requiresReattest=true
                  binding=77290f90d29c36b8…
                  peerCert=CN=dsc-minimal-2node-node-b-tls,OU=PROJECT-001Q
```

### 4.3 判定

| 项 | 值 |
|---|---|
| 客户端重算的绑定 | `77290f90d29c36b8…e2371` |
| 服务端返回的绑定 | `77290f90d29c36b8…e2371` |
| 客户端的 `require(contentEquals)` | **通过**（否则会抛「通道绑定不一致」） |

**这不是「看起来一样」，是客户端用自己的 exporter 重算后逐字节比对通过。**

### 4.4 双向 TLS 与其它观察

- `peerCert` = node-b 的证书 ⇒ `client_auth: true` 生效
- `assignedVirtualIpv4=10.144.144.74` = **客户端自己的**身份派生 IP（服务端算的）
- `requiresReattest=true`：`attestationChain` 留空 ⇒ 如实要求重出示，
  **没有**放行（001Q 不实现 attestation）

---

## 5. ★ 导出器：JDK 没有 RFC 5705（我原先记错了）

**实测**（JDK 26）：`javax.net.ssl.SSLSession` 反射枚举共 **21 个方法，
不含 `exportKeyingMaterial`** —— 那是 Bouncy Castle / Conscrypt 的扩展，
不是标准库。

因此实现**等效**导出器：

```
exporter = SHA-256( LABEL ‖ 0x00 ‖ len(sessionId) ‖ len(serverCertDer) )
```

| 输入 | 服务端取自 | 客户端取自 |
|---|---|---|
| `sessionId` | `session.getId()` | `session.getId()` |
| `serverCertDer` | `getLocalCertificates()[0]` | `getPeerCertificates()[0]` |

### 5.1 ★ TLS 1.3 下两端 sessionId **不同** —— 实测抓到的真问题

端到端首跑绑定直接不一致（`77b9cc37…` vs `1c3e048b…`）。
诊断输出（只打**输入指纹**，不打导出器本身）：

```
[tls-exporter/client] sessionId=73a4a553…6405b certSha=eb3c2853305c02fe len=495
[tls-exporter/server] sessionId=1a3a9f0e…6310 certSha=eb3c2853305c02fe len=495
```

| | 证书 | sessionId |
|---|---|---|
| 是否相同 | ✅ 相同 | ❌ **不同** |

根因：TLS 1.3 用 PSK 式会话，两端各自持有会话对象，`getId()` 不共享。
**TLS 1.2 下该值由服务端生成、客户端从 ServerHello 收到**，是共享的。

⇒ 固定 `TlsExporter.PROTOCOL = "TLSv1.2"`，并把这个前提写进代码注释
（两端共同前提散落两处必然分叉，而分叉表现为「偶发算出两个不同绑定」）。

### 5.2 与真实生产实现的差距（如实记录）

严格 RFC 5705 需 Bouncy Castle 的 `TlsExporter` 或 Conscrypt。
本仓库**不**引入该依赖（会扩大 691 坐标闭包与攻击面）。
换实现时 `TlsExporter.kt` 是**唯一**需要改的文件。

---

## 6. B4：测试（`WireCodecAndBindingTest`，15 个）

```
$ ./kotlin test -m server
[ 208 tests found ] [ 208 tests successful ] [ 0 tests failed ]
```
（193 → **208**，+15）

| 组 | 覆盖 |
|---|---|
| 往返 | 请求/响应逐字段相等；空数组与「缺字段」可区分 |
| fail-closed | 未知字段 / 缺字段 / 重复字段 / 未知能力 wireName 全部拒绝 |
| 拒绝码 | **每个** `Err` 的编号往返保持；成功响应不被误判为拒绝 |
| 通道绑定 | 三输入顺序固定；换序结果不同；空 exporter 拒；**服务端返回值 == 客户端重算值** |
| 契约 | 虚拟 IP 由 originNodeId 派生且在冻结网段；空 attestation → `requiresReattest`（**不**放行） |

### 6.1 两条测试直接对应实测踩到的坑

| 测试 | 对应的坑 |
|---|---|
| `successResponseIsNotMistakenForRejection` | `decodeRejection` 原先无条件读 `rejected`，收到**成功**响应时抛「缺字段」，把成功报成解析失败 |
| `serverBindingMatchesClientRecomputation` | TLS 1.3 下两端 sessionId 不同 ⇒ 绑定必然分叉 |

---

## 7. B5：未做

1. **未替换 Android 侧 `PendingChannelFactory`** —— 手机无法加入该虚拟网
   （见 `01-easytier-2node.md` §1.3 的三条理由）。详见 `04-first-session.md`。
2. **未引入 Bouncy Castle / Conscrypt**（理由见 §5.2）
3. **未实现 attestation 链验证**（需真实 TEE 样本，命令明确排除）
4. **未做会话复用下的导出器唯一性测试** —— 已用
   `requireFreshSessions` 关闭复用；补测试需专门构造复用场景
5. **未把 responder 加进 `docker-compose.yml`** —— 本阶段用
   `docker run --network container:<node>` 直接编排，与既有 compose 无关

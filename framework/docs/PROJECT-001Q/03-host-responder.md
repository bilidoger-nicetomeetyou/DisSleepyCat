# PROJECT-001Q / 03 —— Host 侧对端 responder

> 交付物：C（C1–C3）
> 日期：2026-10-10

---

## 1. C1：设计

**最小 responder：收到握手 → 调 `HandshakeEngine` → 回响应。零业务逻辑。**

| 约束 | 落实 |
|---|---|
| 复用 `core-session` 的 `HandshakeEngine`（**不重写**） | ✅ 本项目**未新增任何握手判定**；`HandshakeEngine` 文件在 001N 之后**未被本阶段修改** |
| 不新增能力 | ✅ 测试固定用 `FrontendCapability.entries.first()`，不自行扩充 |
| 不改窗口 | ✅ `ApiVer` 直接取 `HandshakeEngine.SERVER_API`，未自定义 |
| 不改保留区间 | ✅ `requireNotReserved` 仍由引擎执行 |

### 1.1 为什么它必须薄

任何 responder 里的「顺手加一条校验」都是第二个 oracle。
本类的职责边界被刻意压到：**解码 → 调用 → 编码**。
连 `channelBinding` 都不自己算 —— 那是 `ChannelBinding.compute` 的事。

---

## 2. C2：实现

```
server/src/mtls/MtlsResponder.kt      应答器 + 客户端 exchange()
server/src/mtls/MtlsResponderMain.kt  --print-identity / --serve / --probe
server/src/Application.kt             子命令分发（mtls-responder）
```

### 2.1 绑地址的 fail-closed

```kotlin
require(bindIp.startsWith("10.144.144.")) {
    "契约服务只允许绑定虚拟网段 10.144.144.0/24（冻结参数 application_layer.bind_cidr）"
}
```

冻结参数 `application_layer.bind_cidr` 对 `0.0.0.0` 是 **forbidden** ——
契约服务暴露到虚拟网之外就是冻结破坏。这条检查让「顺手绑 0.0.0.0」
在第一行就失败。

### 2.2 口令与路径一律走环境变量

冻结参数 `security.secret.distribution` 明文写着
「**禁止命令行传参**（shell history）」。
因此 `DSC_MTLS_IDENTITY_PW` / `DSC_MTLS_TLS_PW` / 路径全部经环境变量，
缺任何一个即报错退出。

### 2.3 信任集合不许为空

```kotlin
require(trusted.isNotEmpty()) {
    "DSC_MTLS_TRUSTED_NODE_IDS 不能为空 —— 空信任集合会让**任何**节点被拒"
}
```

空集合是**配置错误**，不是可用的默认值 ——
它会让服务永远不可用，且失败形态（全部被拒）与「密钥不对」难区分。

### 2.4 信任库与身份库**分开**

```kotlin
require(ks.aliases().toList().none { ks.isKeyEntry(it) }) {
    "信任库里出现私钥条目 —— 信任库只应含证书（fail-closed）"
}
```

双向 TLS 下服务端要**信任对端证书**。若拿自己的 p12 当信任库就只信自己，
对端证书必然校验失败，而报错是笼统的 handshake failure。
2 节点最小拓扑没有第三方 CA，因此信任库 = 两节点证书的并集。

### 2.5 编排

```bash
# 在 node A 的 netns 里起（因为 tun0 只存在于那里）
docker run -d --name dsc-responder --network container:dsc-et-node-a ...
```

用 `--network container:<node>` 而不是自定义 bridge ——
契约服务必须看到 `tun0` 才能绑定对端虚拟 IP。

### 2.6 未加进 `docker-compose.yml`

命令授权了「在 `docker-compose.yml` 中新增该服务」，但**未做**：
本阶段的编排是「EasyTier 节点容器 + 共享其 netns 的 responder」，
与既有 compose 的网络模型不同，硬塞进去反而要引入第二套网络定义。
理由见 `02-mtls-channel.md` §7。

---

## 3. C3：与 core-session 单测的兼容性

```
$ ./kotlin test -m server
[ 208 tests found ] [ 208 tests successful ] [ 0 tests failed ]
```

- 既有 **193** 个测试**全部原样通过**（会话核心在 001N 下沉后测试仍留在 server/）
- 新增 **15** 个（`WireCodecAndBindingTest`），覆盖编解码与绑定

⚠ 一条实现期的坑：**`./kotlin build -m server` 会编译 core-session，
但不会重新打包 `core-session-jvm.jar`**。把旧 jar 打进镜像后，
客户端跑的是**旧字节码**，症状是「改了代码但行为没变」。
必须 `./kotlin build -m core-session` 后再取 jar。

（001Q 实测踩到：改完 `decodeRejection` 后仍报旧的「缺字段 'rejected'」，
排查半天才发现 jar 是旧的。）

---

## 4. 与冻结面的关系

| 项 | 是否改动 |
|---|---|
| 6 态相变表 | ❌ 未改（001N 下沉后原样） |
| 拒绝码 `Err.*` | ❌ **未新增任何一个** |
| 握手校验顺序 | ❌ 未改 |
| 通道绑定三输入 | ❌ 未改（`ChannelBinding.compute` 原样） |
| 能力枚举 / 保留区间 | ❌ 未改 |
| `HandshakeEngine.kt` 本阶段是否被改 | ❌ **未改** |
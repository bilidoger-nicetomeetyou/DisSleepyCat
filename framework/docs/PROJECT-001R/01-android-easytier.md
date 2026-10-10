# PROJECT-001R / 01 — Android 侧 EasyTier：三条路径逐条评估

> 本文件所有结论均来自本阶段实测命令输出。**没有实测的一律标注「未执行」**。

## 0. 一句话结论

**三条路径全部不可行**，但阻断点各不相同：

| 路径 | 结论 | 决定性阻断点 |
|---|---|---|
| ① 交叉编译 `easytier-core` | 不可行 | 设备上**根本不存在 `/dev/net/tun`** |
| ② Magisk 模块 | 不可行 | 设备**无 root** |
| ③ 替代入口 | 技术可行，**但不予采纳** | 非技术阻断 —— 是授权问题（见 §3.3） |

真正的硬阻断是**设备侧**，不是编译侧。这一点决定了后面所有判断。

---

## 1. 先确立决定性事实：设备上没有 tun

```console
$ adb -s d5b395cf shell "ls -la /dev/net/tun; id"
ls: /dev/net/tun: No such file or directory
uid=2000(shell) gid=2000(shell) groups=2000(shell),1004(input),1007(log),
     1011(adb),1015(sdcard_rw),1028(sdcard_rw),3003(inet),3006(net_bw_stats),...
```

设备架构：

```console
$ adb -s d5b395cf shell "uname -m; getprop ro.product.cpu.abi"
aarch64
arm64-v8a
```

**这条事实的推论（关键）**：

Android 上取得一个 TUN 文件描述符只有两条合法途径：

1. **root** —— 直接 `open("/dev/net/tun", O_RDWR)` 并 `TUNSETIFF`；
2. **VpnService** —— App 调用 `VpnService.Builder().establish()`，
   由系统 `system_server` 代为创建并通过 Binder 返回 ParcelFileDescriptor。

`/dev/net/tun` 在 Android 上**对应用沙箱刻意不可见**。
因此**任何**通过 `adb shell`（uid 2000）启动的裸命令行二进制，
**无论编译得多完美，都无法创建虚拟网接口**。

> 推论：本条的效力**独立于**路径①的编译是否成功。
> 即使 §2 的编译成功，跑起来也只会得到一个没有虚拟接口的空节点。

---

## 2. 路径①：交叉编译 `easytier-core`（aarch64-linux-android）

### 2.1 工具链可达性（实测）

```console
$ for t in cargo rustc rustup; do command -v $t || echo "无"; done
cargo    无
rustc    无
rustup   无

$ curl -o /dev/null -w "%{http_code}" https://sh.rustup.rs
200
$ curl -o /dev/null -w "%{http_code}" https://static.rust-lang.org/dist/channel-rust-stable.toml
200

$ curl -o /dev/null -w "%{http_code}" https://dl.google.com/android/repository/repository2-3.xml
200
$ ls ~/Android/Sdk/ndk
ndk/: 不存在
```

结论：**Rust 工具链与 Android NDK 都可获取**（宿主未被 CI 镜像里的
`/etc/hosts` 阻断覆盖）。工具链**不是**阻断点。

### 2.2 源码获取（实测）

```console
codeload.github.com            : 不可达
raw.githubusercontent.com       : 不可达
github.com                     : 不可达（见 02-ci-remote.md，5/5 超时）
gitee 镜像                      : 200
ghproxy 类 (ghproxy.net)       : 200
gitclone 镜像 (gitclone.com)   : 200
hub.fastgit                    : 不可达
```

### 2.3 为什么**未执行** `cargo build --target aarch64-linux-android`

**这里必须说清楚：本阶段没有跑过编译。** 理由有两条，任一条都足以终止投入：

**理由一（决定性，且与源码无关）**：§1 已证明设备上不存在 `/dev/net/tun`。
即便源码、工具链、编译全部成功，产物在设备上也**必然无法建立虚拟接口**。
也就是说，编译这一步**不改变任何结论**。

**理由二（信任链）**：可用的源码途径只剩第三方镜像
（`ghproxy.net` / `gitclone.com` / `gitee`）。
从**未经校验的第三方代理**取源码再编译成可执行文件并部署到设备，
是对信任链的绕过 —— 落在约束 11「不设计绕过信任链方案」上。
我也没有权威的校验和可比对：`api.github.com` 虽可达（200），
但不提供源码 tarball 的可靠摘要。

> 若需要，我可以单独执行编译以**独立验证工具链路径**是否可用
> （例如为将来「有 root 的设备」预验证构建流程）。
> 但那需要先解决源码信任问题，且**不能**在本设备上产生可运行的节点。
> 本阶段判断该投入产出比不成立，故不做。

### 2.4 路径① 结论

**不可行。** 精确理由：设备无 `/dev/net/tun` 且 `adb shell` 为 uid 2000，
裸二进制无法创建虚拟接口（与编译成功与否无关）；
且可信源码渠道不可达，仅第三方镜像可用，涉及信任链绕过。

---

## 3. 路径②：Magisk 模块

### 3.1 实测

```console
$ adb -s d5b395cf shell "which su magisk 2>/dev/null; id"
uid=2000(shell) gid=2000(shell) groups=2000(shell),...
```

`which su` 与 `which magisk` **均无输出**，`id` 显示普通 shell 权限，
SELinux 上下文 `context=u:r:shell:s0`。

### 3.2 结论

**不可行。** 精确理由：**设备无 root**（无 `su`、无 Magisk）。
Magisk 模块的安装与加载本身要求 root，这条路在设备现状下无从下手。

> 补充：即使刷入 Magisk，Magisk 模块方式启动的 easytier 仍需要
> `/dev/net/tun` + `CAP_NET_ADMIN`；Magisk 授予的正是这两样。
> 所以「有 root」是这条路径的**充要前提**，而不是仅仅一个安装门槛。

---

## 4. 路径③：替代入口

EasyTier 2.6.4 实际提供的两个替代入口（`--help` 实测）：

```
--vpn-portal <VPN_PORTAL>   url that defines the vpn portal, allow other vpn
                            clients to connect. example: wg://0.0.0.0:11010/...
--socks5 <SOCKS5>           enable socks5 server, allow socks5 client to access
                            virtual network. format: <port>
```

### 4.1 `--vpn-portal wg://...` —— 不可行

语义是**宿主做 WireGuard 服务端，其他设备作为 WireGuard 客户端接入**。
手机端仍然需要一个 WireGuard 实现。在 Android 上：
官方 WireGuard app 走 **VpnService**（需用户点同意弹窗 + 前台服务），
或 root。**与 §1 同一个阻断**，换个协议不解决问题。

### 4.2 `--socks5 <port>` —— 技术可行，但不予采纳

**实测过程与证据：**

**第一次尝试**（SOCKS 节点带 `--no-tun`）：

```
socks5_proxy = "socks5://0.0.0.0:11080"
$ curl --socks5-hostname 127.0.0.1:11080 https://10.144.144.147:8443/
curl: (97) cannot complete SOCKS5 connection to 10.144.144.147. (6)
```

SOCKS5 错误码 6 = *connection not allowed by ruleset*。
该节点开了 `--no-tun`，**没有虚拟源地址**，EasyTier 拒绝代发。

**第二次尝试**（SOCKS 节点**带** tun 与虚拟 IP `--ipv4 10.144.144.200`）：

```
$ docker exec et-socks ip -4 -o addr show tun0
  socks 节点 tun0: 10.144.144.200/24

$ curl --socks5-hostname 127.0.0.1:11080 https://10.144.144.147:8443/
curl: (56) OpenSSL SSL_read: OpenSSL/3.5.5: error:0A00045C:
        SSL routines::tlsv13 alert certificate required
```

**这个结果是「正证据」而非失败**：错误来自 **mTLS 应答器本身**，
它在校验客户端证书。说明：

1. TCP 连接已**穿过 SOCKS5 到达**虚拟网内的 `10.144.144.147:8443`；
2. 双向 TLS 已生效（服务端在索要客户端证书）。

也就是说，**SOCKS5 路线在传输层是通的**。

**覆盖边界（必须说清楚）**：以上只证明了 TCP 可达 + TLS 握手开始。
**未做完整 mTLS 握手**（即未验证绑定值三输入逐字节一致）——
我的 Java 客户端不支持 SOCKS5 代理，未为其加 SOCKS 支持。

### 4.3 为什么不采纳

SOCKS5 技术上通，但**不予采纳**，理由与「能不能跑」无关：

1. **未授权的传输偏离**。产品传输路径是「EasyTier 虚拟 IP 直连」。
   改成 TCP-over-SOCKS5 是换了传输形态，不在本阶段授权范围内。
2. **把测试环境的权宜之计写进产品路径**。真实部署中两端都在
   EasyTier 上，不需要代理；只有这台特定设备因缺 `/dev/net/tun` 才需要。
3. **拓扑改变与单点**。宿主必须在线且暴露端口；mTLS 保护的是
   载荷，SOCKS5 自身无完整性保护，但代理可见连接元数据。
4. **它不解 R-36⑤**。绑定三输入的验证仍需真机在虚拟网内直连完成，
   走代理并不改变 `hostSessionState` 首次变非 `UNKNOWN` 的前提。

> 如果后续要正式评估 SOCKS5 作为**受限环境降级路径**，
> 应当单独立项、显式授权，并补齐完整 mTLS 握手验证与代理行为审计。
> 本阶段只把它**记录为已验证可行的备选**，不落地。

---

## 5. 三条路径汇总

| 路径 | 结论 | 精确理由 |
|---|---|---|
| ① 交叉编译 | 不可行 | 设备无 `/dev/net/tun`，uid 2000 无法建虚拟接口（与编译成败无关）；可信源码渠道不可达 |
| ② Magisk | 不可行 | 设备无 root（无 `su`/`magisk`）；且 root 是该路径充要前提 |
| ③ 替代入口 | 不予采纳 | `--vpn-portal` 撞同一 VpnService/root 阻断；`--socks5` 技术通但属未授权传输偏离 |

**明确声明：本阶段未使 Android 设备入网。** 没有任何方式让该手机
成为 `10.144.144.0/24` 上的一个真实节点。

---

## 6. 外部依赖精确清单

若要让这台设备（或同类无 root 设备）真正入网，按代价从低到高：

| # | 依赖 | 谁能提供 | 备注 |
|---|---|---|---|
| D1 | **官方 EasyTier Android APK（v2.6.4 已存在）** | 上游/自行分发 | 安装后**需用户手动授予 VPN 权限**（系统弹窗）。这是唯一无需 root 的正规路径 |
| D2 | **root 设备**（Magisk 或已解锁 bootloader） | 采购 | 使路径②成立；root 设备的采购同时可能缓解 R-36①（需 API≥34 + StrongBox） |
| D3 | **上游提供 Android 端 `easytier-core` 构建** | 上游 EasyTier | 即 001Q 记录的 D1–D5 阻断点。有了它仍需 D1 的 app 壳来提供 tun fd |
| D4 | 自行实现 `VpnService` 壳 + 上游 core 构建 | 本项目 | 工作量大，且涉及安全关键组件自研 |
| D5 | （**不建议**）SOCKS5 降级传输 | 本项目 | 技术可行已验证，但属产品传输路径变更，须单独立项授权 |

> D2 与 R-36①（API≥34 + StrongBox 采购）**可以合并采购**，
> 是一条设备同时解两个阻塞的路线。已在 `07-risk-and-gates.md` 记录。
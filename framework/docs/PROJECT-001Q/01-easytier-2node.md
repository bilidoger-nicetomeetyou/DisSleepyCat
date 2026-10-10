# PROJECT-001Q / 01 —— EasyTier 2 节点最小拓扑

> 交付物：A（A1–A6）
> 日期：2026-10-10
> **结论：2 节点拓扑**成立**（直连 P2P）。本阶段**不是** PROJECT-004 全量。**

---

## 1. A1：环境测绘

### 1.1 可行性三问

| 项 | 实测 | 影响 |
|---|---|---|
| 手机与宿主是否同一 LAN | ✅ 手机 `192.0.2.108`，宿主 `192.0.2.165`（同 `192.0.2.0/24`） | 本可做真机+宿主 |
| 宿主能否建 TUN | ❌ 无 `CAP_NET_ADMIN`：`rust tun error Operation not permitted (os error 1)`；`sudo` 需交互口令 | 宿主不能直接当节点 |
| docker 能否建 TUN | ✅ `--cap-add=NET_ADMIN --device /dev/net/tun` 实测得到 `tun0 10.144.144.250/24` | **两个节点都放容器** |

### 1.2 easytier-core 二进制

**关键发现：GitHub 实际可达**（`curl https://github.com` → **HTTP 200**），
与 PROJECT-001K/N 记录的「github.com 不可达」不同 —— 网络状况已变。

下载 `easytier-linux-x86_64-v2.6.4.zip` → `easytier-core 2.6.4-8428a89d`。

### 1.3 ★ Android 端二进制**不存在**（三条独立理由）

| 路线 | 结果 |
|---|---|
| Android CLI 构建 | ❌ 官方 v2.6.4 的**全部 35 个**资产里没有任何 android CLI 包 —— 只有 `app-*-release.apk`（Tauri GUI）与 `Easytier-Magisk-*.zip` |
| Magisk 模块 | ❌ 需要 root。设备实测 `uid=2000(shell)`、`which su` 无输出、`/system/xbin/su` 不存在 |
| GUI APK 无头驱动 | ❌ `com.kkrainbow.easytier` 是 Tauri 应用（`MainActivity` + `MainForegroundService` + `TauriVpnService`），需 VpnService 授权弹窗 + 配置 UI |

⇒ **Android 端 EasyTier 在本环境不可行**，据实降级（见 A5）。

---

## 2. A2：设计

| 项 | 值 | 依据 |
|---|---|---|
| 网络名 | `dsc-<12 hex>`，**每次 setup 重新生成** | 固定共享网络名会让无关部署「看起来」在同一张网 |
| network-secret | `openssl rand -base64 48`（48 字节 ≥ 冻结下限 32） | `min_entropy_bytes: 32` |
| secret 传递 | `ET_NETWORK_SECRET` **环境变量** | 冻结参数明文「禁止命令行传参（shell history）」 |
| 物料位置 | 仓库外，`${XDG_STATE_HOME}/dsc-minimal-2node`，目录 0700 / 文件 0600 | `distribution: out-of-band-manual` |
| 虚拟网段 | `10.144.144.0/24`，节点取 `.147` / `.74` | `ipv4_pool` / `virtual_ipv4_assignable` |
| MTU / keepalive | 1380 / 25s | `transport` 冻结值 |

### 2.1 虚拟 IP **由 node_id 确定性派生**

```
节点 A  dsn:014ee275c7e6b0e7bf5c76516ac98ba7  ->  10.144.144.147
节点 B  dsn:5082ea3150090e6f853b69927278ba97  ->  10.144.144.74
```

`node_id` 由**真实代码路径**产出（`server` 的 `mtls-responder --print-identity`
→ `DeviceIdentity.deriveNodeId`），`up.sh` 里**没有第二份派生逻辑**。
这样约束 27 的「用 EasyTier 虚拟 IP 作为寻址」才真正被验证 ——
若 IP 与 node_id 无关，通道那条链路就只是「恰好能用」。

---

## 3. A3：脚本

```
network/easytier/minimal-2node/
  setup.sh    带外物料（网络名/secret/身份/TLS/信任库），fail-closed 拒绝入库
  up.sh       起 2 节点（幂等）
  verify.sh   验证（据实）
  down.sh     停止（幂等）
  redact.sh   日志脱敏
```

### 3.1 ★ EasyTier 会把 secret 打进 stdout

实测启动横幅：

```
network_name = "dsc-ebda6336cb9f"
network_secret = "<REDACTED-secret>"
```

即 **`docker logs <容器>` 含明文 secret**。这不是本项目能配置掉的
（easytier 自身行为），唯一可靠防线是：任何落盘或贴进报告的日志先过
`redact.sh`。

### 3.1.1 ★ 我自己踩了一次，被 GATE-04 当场抓住

本报告初版把上面那段横幅**原样**贴了出来（含真实 secret）。
`./tools/gate/gate.sh` 立刻报：

```
[FAIL] G04-001  命中 1: framework/docs/PROJECT-001Q/01-easytier-2node.md:80
[FAIL] G04-008  命中 1: framework/docs/PROJECT-001Q/01-easytier-2node.md:80
```

**这正是它存在的意义。** 我在 §3.1 写下「唯一可靠防线是先过 redact.sh」，
然后自己没做 —— 而**机械检查比纪律可靠**。
已把该行改为 `<REDACTED-secret>`。

（G04-010 `verify-topology` 同轮报 FAIL，是同一行引起的另一处检查。）

### 3.2 实施中踩到的 6 个真问题（全部据实记录）

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | `setup.sh` 生成完 secret 就静默中止 | `keytool` 不在 PATH，输出被 `>/dev/null 2>&1` 吞掉 | 显式解析 `KEYTOOL`/`JAVA_HOME`；失败时打印 stderr |
| 2 | `keytool` 报 `Illegal value: bc:c=ca` | JDK 26 只收 `key:value` 语法 | 改 `-ext bc=ca:true` |
| 3 | `keytool` 成功却被判失败 | 我用「输出非空」当判据，而 keytool 往 stderr 打进度 | 改判**退出码** |
| 4 | `FAIL:  不在冻结可分配区间`（`$ip` 为空） | `read -r A B` 只吃**第一行**，而函数输出两行 | 改单行输出（`paste -sd' '`） |
| 5 | 两节点各拿到 tun0 但 ping 100% 丢包 | docker bridge 不转发二层广播，EasyTier 自动发现不生效 | 显式 `--peers tcp://<对方容器名>:11010` |
| 6 | `verify.sh` 误报「node_id 形态异常」 | node_id 含 `:`，用冒号切字段切错 | 改用 `\|` 分隔 |

另有一处 `Picked up JAVA_TOOL_OPTIONS` 横幅打在 **stdout**，
`2>/dev/null | tail -2` 会切错行 —— 改为按形态过滤。

---

## 4. A4：实测

```
$ ./network/easytier/minimal-2node/verify.sh

== 1. 虚拟 IP 是否由 node_id 确定性派生
  [ok  ] 节点 A 虚拟 IP 10.144.144.147 在冻结网段内
  [ok  ] 节点 A node_id 形态 dsn:014ee275c7e6b0e7bf5c76516ac98ba7
  [ok  ] 节点 B 虚拟 IP 10.144.144.74 在冻结网段内
  [ok  ] 节点 B node_id 形态 dsn:5082ea3150090e6f853b69927278ba97
== 2. 两端 tun0 地址
  [ok  ] dsc-et-node-a tun0=10.144.144.147/24
  [ok  ] dsc-et-node-b tun0=10.144.144.74/24
== 3. 双向连通
  [ok  ] A -> B 10.144.144.74 可达
  [ok  ] B -> A 10.144.144.147 可达
== 4. 连接类型（P2P 直连 vs relay）
  [ok  ] 直连（P2P）remote_addr=tcp://198.51.100.3:46689 —— 对端桥接/虚拟地址，非中继

PASS: 2 节点最小拓扑验证通过
```

### 4.1 P2P 判据（不靠 ping 推断）

ping 通只说明**可达**，不说明**路径**。判据取自 EasyTier 自己的
`PeerConnInfo.remote_addr`：

```
remote_addr: Some(Url { url: "tcp://198.51.100.3:46689" })
resolved_remote_addr: Some(Url { url: "tcp://198.51.100.3:46689" })
```

指向**对端容器**的地址（198.51.100.3 是 docker bridge 上 node-b 的地址），
而非经第三方中继 ⇒ **直连**。

### 4.2 ⚠ 这个「直连」**不代表**验证了 NAT 穿透

两节点在**同一台宿主**的 docker bridge 上，走的是同机 TCP。
本环境**没有**对称 NAT 链路，也**没有** CGNAT 链路，
因此 **NAT 打洞能力完全未被验证**。

---

## 5. A5：覆盖边界（据实声明）

### 5.1 ✅ 本阶段覆盖

- EasyTier 2 节点组网（`10.144.144.0/24` 冻结网段）
- 虚拟 IP **由 node_id 确定性派生**，且落在冻结可分配区间
- 双向连通（3/3，0% 丢包）
- 连接类型：**直连（P2P）**
- mTLS 契约通道端到端握手（见 `02-mtls-channel.md`）

### 5.2 ❌ 本阶段**未**覆盖

| 项 | 原因 |
|---|---|
| ≥4 设备拓扑 | 环境只有 1 台物理机 |
| **对称 NAT 打洞** | 无对称 NAT 链路 |
| **CGNAT** | 无 CGNAT 链路 |
| relay 回退路径 | 未触发（直连成功，回退未走到） |
| **Android 端 EasyTier** | 官方无 Android CLI；APK 是 Tauri GUI；设备无 root |
| 真机 ↔ 宿主 拓扑 | 同上（手机无法加入该虚拟网） |

### 5.3 措辞纪律

| **不得**声称 | 本报告的措辞 |
|---|---|
| 「P2P 直连成功」 | ✅ 有实测依据（`remote_addr`），**可以**说，但必须限定为「同宿主 docker bridge 内」 |
| 「NAT 穿透成功」 | ❌ **从未**说，也**不会**说 |
| 「EasyTier 全量验证」 | ❌ 反复标注「2 节点最小拓扑」 |

---

## 6. 产物与清理

```bash
export DSC_STATE=~/.local/state/dsc-minimal-2node
./network/easytier/minimal-2node/setup.sh     # 带外物料
./network/easytier/minimal-2node/up.sh        # 起 2 节点
./network/easytier/minimal-2node/verify.sh    # 据实验证
./network/easytier/minimal-2node/down.sh      # 停
rm -rf "$DSC_STATE"                           # 物料（含 secret，需手动删）
```

`setup.sh` **拒绝**在仓库内建物料（fail-closed）；
`down.sh` 保留物料（secret 需人工确认后再删）。
# CARD-ANDROID-NET-001C 报告

**卡**：CARD-ANDROID-NET-001C — 用 Android 模拟器（x86_64）完成 001B 的 R1–R7
**角色**：Android 网络接入 Agent
**前置**：CARD-ANDROID-NET-001B（Q 已闭环）
**日期**：2026-10-15

---

## 1. 结论

**R1–R7 全部通过。** 模拟器经 `VpnService` + 内嵌 easytier 成为 EasyTier 虚拟网的
完整节点，与 docker 节点**双向 ICMP 0% 丢包**。

但达到这个结论的过程中，**001B 的 Q 阶段存在 8 处从未被证伪的缺陷**（因为 R1 被
物理手机环境阻断，`DscVpnService` 一次都没有真正运行过）。其中 5 处是致命的：缺
`INTERNET` 权限、JNI 绑定从未生效、`peer` 配置形态错误、服务被系统杀死、
入口控件被挤出屏幕。详见 §6。

一句话教训：**未被运行过的代码不会被证伪**。001B 交付时"编译成功、符号齐全、
APK 内产物一致"这些结论全部为真，但没有一条能覆盖"它真的能跑起来"。

---

## 2. 方案 C 落地情况

| 裁决项 | 落地 |
|---|---|
| 编 x86_64-linux-android 的 `.so` | ✅ `app/androidApp/jniLibs/x86_64/libdscnet.so` |
| 装 x86_64 + google_apis（可 root）镜像 | ✅ `system-images;android-37.0;google_apis;x86_64` |
| 授权走 appops | ✅ `appops set <pkg> ACTIVATE_VPN allow`，回读 `ACTIVATE_VPN: allow` |
| abiFilters 放宽（算本卡子任务） | ✅ `[ arm64-v8a, x86_64 ]` |

R1 的 appops 路径**一次生效**，未触发 `input tap` 兜底。

---

## 3. 前置探测（P6.1–P6.4）

证据：`evidence/2c-0-precondition.log`

### P6.1 内存压力

```
              total   used   free  shared  buff/cache  available
Mem:           14Gi   8.9Gi  3.1Gi   1.6Gi       5.0Gi      5.9Gi
Swap:         4.0Gi   3.1Gi  898Mi
```

内存偏紧（Swap 仅余 898Mi），但**无需降级**：本卡只用 1 个 docker 节点 +
1 个模拟器（AVD 内存保持默认 2G，未人为压低以免验证失真）。

宿主占用 Top2 是两个 java 进程（2.0GiB / 1.9GiB），实为 **Android Studio 与
Kotlin CLI daemon** —— 属用户 IDE 工具链，**未擅自终止**。CARD-DIST-001 的
3 节点拓扑本卡未启用（卡片允许降级）。

### P6.2 / P6.3 镜像与 AVD

`sdkmanager` 可达（`dl.google.com` 200），镜像安装成功。

既有 2 个 AVD（`Medium_Phone_API_37.0`、`Pixel_10_Pro_XL`）用的是
`google_apis_playstore` —— Play Store 版**不可 root**，故新建：

```
abi.type=x86_64
image.sysdir.1=system-images/android-37.0/google_apis/x86_64/
tag.id=google_apis
target=android-37.0
```

设备确认：`ro.build.display.id = sdk_gphone64_x86_64-userdebug` ⇒ `adb root`
可用（uid=0）。**root 仅用于 `appops` 与带外物料投放，未用于绕过任何产品路径**。

### P6.4 NDK 工具链

```
x86_64-linux-android21-clang   ✅ 可执行
x86_64-linux-android29-clang   ✅ 可执行
rustup target: x86_64-linux-android（已装）
```

---

## 4. Q2：x86_64 编译 + 多 ABI

### 4.1 构建脚本扩展

`tools/android-net/build-easytier-android.sh` 改为按 target 循环，默认两个都编：

```bash
build-easytier-android.sh                 # arm64 + x86_64
build-easytier-android.sh --target x86_64
build-easytier-android.sh --target arm64
```

交叉 linker 按 `<rust-target><API>-clang` 逐 target 解析（cargo 不会自己找；
留空会得到 `linker not found`）。特征集不变：`tun,smoltcp,aes-gcm`。

### 4.2 产物

| ABI | 大小 | sha256 | 架构标注 |
|---|---|---|---|
| `arm64-v8a` | 7,617,944 | `aa933280fba2e849455dacae004589dbf0b0eb4a6a0414863cafc9967edecb14` | ELF 64-bit LSB shared object, ARM aarch64, for Android 21 |
| `x86_64` | 8,160,024 | `6168c37268a080a5140d9eb8361595faea874f87911aeff11a83360449be6b1e` | ELF 64-bit LSB shared object, x86-64, for Android 21, NDK r27d |

两者均：`NEEDED = [libdl.so] [liblog.so] [libm.so] [libc.so]`，
导出 **7 个 JNI 符号** + **9 个 C ABI 符号**。

⚠ **与 001B 的偏差（诚实记录）**：
1. **arm64 产物的 sha256 变了**（原 `456dc4e4…`）。原因是 §6 的 JNI 绑定修复对
   两个 ABI 都适用，必须一起重编。这不是 ABI 变更，是同一缺陷的修复。
2. **新增 `liblog.so` 依赖**（001B 为 `libdl+libm+libc` 三项）。来源是新增的
   `__android_log_print` 诊断与 panic hook。`liblog.so` 是 Android 平台自带库，
   非第三方依赖，但确实是一项依赖增量，在此明确记录。

### 4.3 abiFilters

```diff
-    abiFilters: [ arm64-v8a ]
+    abiFilters: [ arm64-v8a, x86_64 ]
```

**001B 为什么只做 arm64**：001B 的验证目标是**物理手机**（OnePlus 5T / arm64），
当时只存在这一条真实设备路径，单 ABI 是与验证目标一致的最小选择。

**001C 为什么放宽**：(a) 验证目标换成 x86_64 模拟器，单 ABI 会直接装不上；
(b) production APK 本就应支持多架构 —— 单 ABI 包在 armeabi-v7a / x86 设备上会
在 `System.loadLibrary` 抛 `UnsatisfiedLinkError`，拖到运行期才炸。这是**可预期的
扩展，不是返工**。

两份 `.so` 由同一脚本、同一 crate 版本（sha256 校验通过）、同一 feature 集编译，
差别**仅在 `--target`**，故行为一致性可归因。

### 4.4 APK 内确认

```
7617944  lib/arm64-v8a/libdscnet.so
8160024  lib/x86_64/libdscnet.so
```

两份均与仓库产物**逐字节一致**（`cmp` 校验）。

---

## 5. R1–R7 逐条实测

证据：`2c-4-final-verify.log`、`2c-5-ping-final.log`、`2c-6-logcat.log`、
`2c-7-shipped-verify.log`

### R1 — VPN 授权 ✅

```
appops ACTIVATE_VPN = ACTIVATE_VPN: allow
框架侧: Vpn: Established by com.example.dissleepycat on tun0
```

### R2 — 模拟器获得 10.144.144.x ✅

```
tun0: <POINTOPOINT,UP,LOWER_UP> mtu 1380
    inet 10.144.144.13/32 scope global tun0
```

### R3 — 与 VirtualIpDeriver.derive(node_id) 一致 ✅

| 来源 | 值 |
|---|---|
| `DscIdentity` 日志 | `nodeId=dsn:08adb15313180032fc68df64387ac414 virtualIpv4=10.144.144.13` |
| `DscVpnService` 日志 | `派生虚拟 IP=10.144.144.13` |
| 实际配到 `tun0` | `10.144.144.13/32` |

三处**同一值**。Android 侧未重写 `VirtualIpDeriver` / `SessionStateMachine`。

### R4 — 双向可达 ✅

```
docker(10.144.144.201) → 模拟器(10.144.144.13)
  3 packets transmitted, 3 received, 0% packet loss
  rtt min/avg/max/mdev = 0.649/0.823/0.980/0.135 ms

模拟器 → docker(10.144.144.201)
  3 packets transmitted, 3 received, 0% packet loss
  rtt min/avg/max/mdev = 0.496/0.765/0.941/0.196 ms
```

`tun0` 收发计数同步增长（RX 504B/6pkt、TX 1000B/14pkt），确认数据面真实通。

### R5 — peer list 看到模拟器 ✅

```
| ipv4              | hostname     | cost  | lat(ms) | loss | rx      | tx      | tunnel | version |
| 10.144.144.201/24 | dsc-2c-entry | Local | -       | -    | -       | -       | -      | 2.6.4   |
| 10.144.144.13/24  | dsc-android  | p2p   | 1.64    | 0.0% | 2.65 kB | 2.74 kB | tcp    | 2.0.3   |
```

### R6 — cost 取值 ✅

**`cost = p2p`（非 relay）**，`tunnel = tcp`，`loss = 0.0%`。

附带确认了 **2.0.3 ⇄ 2.6.4 跨版本互通**（Android 侧 2.0.3 / 入口节点侧 2.6.4）。

### R7 — logcat 关键片段 ✅

`evidence/2c-6-logcat.log`（已过 `redact.sh`）。

---

## 6. 过程中发现并修复的缺陷

这是本卡最有价值的产出。**001B 的 8 处缺陷全部因"R1 从未跑通"而未暴露。**

### 6.1 致命缺陷（阻断 R1–R7）

| # | 缺陷 | 实测症状 | 修法 |
|---|---|---|---|
| 1 | **Manifest 缺 `INTERNET` 权限** | STUN `PermissionDenied`；`error_msg = "failed to add listener udp://[::]:0"`；实例在拨号前退出 | 补 `INTERNET` + `ACCESS_NETWORK_STATE`（均为 normal 权限，安装即授予） |
| 2 | **JNI 绑定从未生效** | `UnsatisfiedLinkError: No implementation found for ...EasyTierJni.version() (tried Java_com_example_dissleepycat_EasyTierJni_version)` | shim 增加 JNI 修饰名薄适配层（**自写**，不引第三方 JNI 库） |
| 3 | **Android 上 JNI 函数无法 `extern "C"` 链接** | `dlopen failed: cannot locate symbol "GetStringUTFChars"` | 改走 `JNIEnv*` 函数表；结构体**由 NDK 的 `jni.h` 机械生成** |
| 4 | **`peer` 配置形态错误** | `rc=-2`（TOML 解析失败） | `PeerConfig` 是带具名字段的 struct ⇒ 必须写成 `peer = [{ uri = "..." }]`，不能写字符串 |
| 5 | **`startForegroundService` 但从不 `startForeground`** | `ActivityManager: Context.startForegroundService() did not then call Service.startForeground()` ⇒ 服务被系统杀 | 改用 `startService()`（调用点在前台 Activity；`VpnService` 由框架赋予特权 adj） |

### 6.2 非致命但阻断操作

| # | 缺陷 | 症状 | 修法 |
|---|---|---|---|
| 6 | **入口控件被挤出屏幕**（001B 自引入） | `HostSurface` 根布局 `fillMaxSize()`，放在其后的 `VpnNetControl` 永不可见 | 改 `Box` 叠加 + `align(BottomCenter)`，给控件加 `modifier` 参数 |
| 7 | **权限时序器死锁**（**既有缺陷**，非本卡引入） | `asked += k` 在 launch **前**预占位 + 回调 `if (!hasAsked(k))` 守卫 ⇒ `onResponse` **永不执行** ⇒ 首启告知永不消失 | 用独立 `recorded` 集合做幂等保护，不动 `PermissionSequencer` 语义 |
| 8 | **`jstr()` use-after-free**（本卡自引入后修正） | 先 `ReleaseStringUTFChars` 再返回 `&str` ⇒ 读已释放内存 ⇒ TOML 全是垃圾字符，且 `lastError()` 返回空（像"没有原因"） | 改为返回拥有所有权的 `String`，先拷贝再归还 |

### 6.3 上游 EasyTier 2.0.3 的一个竞态（需规避）

`src/launcher.rs` 的 Android poller：

```rust
let mut old_tun_fd = arc_tun_fd.read().unwrap().clone();  // ← 从**当前值**初始化
loop {
    sleep(1s);
    let tun_fd = arc_tun_fd.read().unwrap().clone();
    if tun_fd != old_tun_fd && tun_fd.is_some() { setup_nic_ctx_for_android(...) }
}
```

它把 `old_tun_fd` **初始化成当时的值**而非 `None`。而 `NetworkInstance::start()`
只是 spawn 一个线程就立刻返回，Kotlin 侧几乎必然在 poller 第一次运行**之前**调用
`set_tun_fd`：

```
poller 首读 → old_tun_fd = Some(130)
之后每轮    → tun_fd == old_tun_fd，永不触发
```

**后果极具迷惑性**：控制面一切正常（peer list 有 `p2p`、cost 正常、握手成功），
但数据面完全不通（`tun0` 收发计数恒为 0），ICMP 100% 丢包。

**规避方式**（shim 内）：先写 `0`、等 1.3s、再写真实 fd，强制制造一次必然可观测
的状态跃迁。对两种初始态都成立。代价是启动多约 1.2s。

修复后实测 `GlobalCtxEvent::TunDeviceReady("tunfd_130")` 出现，`tun0` 计数开始
增长，双向 ICMP 0% 丢包。

### 6.4 诊断手段本身的两个坑（记录以免重犯）

1. **Android 上 app 进程的 stdout/stderr 不进 logcat**（实测 `System.out` /
   `System.err` 全空）。这意味着 tokio 任务里的 panic 是**完全静默**的 ——
   JoinSet 吞掉任务失败，既不产生 `GlobalCtxEvent` 也不留痕迹。修法：装
   `std::panic::set_hook` 转发到 logcat。
2. **只扫最后 N 条事件会误判**。`TunDeviceError` 若发生在启动后 ~1s，早于后续
   几十条事件，只看尾部会得出"poller 没跑"的错误结论。必须扫全量。

---

## 7. 入口 peer 设计

**拓扑（全部在宿主机内部，不经 WiFi LAN、不用云 VPS、不用官方 shared node）**：

```
模拟器 app (10.0.2.15, NAT)
   │  虚拟 IP 10.144.144.13
   └─ TCP 拨号 tcp://10.0.2.2:11010
        │  10.0.2.2 = Android 模拟器 NAT 中宿主 loopback 的别名
        ↓
宿主已发布端口 127.0.0.1:11010
        ↓
docker bridge dsc-2c (198.51.100.0/24)
   └─ dsc-2c-entry (198.51.100.2)  easytier-core 监听 tcp://0.0.0.0:11010
        └─ tun0 = 10.144.144.201/24
```

- 容器 `--cap-add=NET_ADMIN --device /dev/net/tun`，持有**真实 tun** 与虚拟 IP。
- 物理路径全程宿主机内部：模拟器 NAT → 宿主回环 → docker bridge。
- 带外物料 0600、仓库外：`net_name` / `net_secret` / `peers` 三键。
- `/data/local/tmp` 已清理；APK 内不含 secret。

**本卡用 2 节点（1 docker + 1 模拟器）验证，不是 CARD-DIST-001 的 3 节点拓扑。**

---

## 8. EasyTier peer id 实测（下一张卡输入）

| 标识 | 模拟器侧 | 入口节点侧 |
|---|---|---|
| 我们的 `node_id` | `dsn:08adb15313180032fc68df64387ac414` | （我们不使用） |
| EasyTier `peer_id` | `2593181670` | `3087343676` |
| 虚拟 IP | `10.144.144.13` | `10.144.144.201` |

`peer_id` 是**每次启动重新生成**的十进制随机数（本次两轮实测分别为
`1875694286` / `2510918376` / `2593181670`）。

⇒ **两者不是同一标识体系，无法互相推导。** EasyTier 的 `RoutePeerInfo` 里另有
`ipv4_addr` 字段才是稳定的地址标识。下一张卡要做 peer id ↔ node_id 映射时，
建议以**虚拟 IP**（`10.144.144.13`）为桥，因为虚拟 IP 由 `VirtualIpDeriver`
确定性派生，而 `peer_id` 不可复现。

---

## 9. 未做的部分与原因

| 项 | 原因 |
|---|---|
| 物理手机（OnePlus 5T）验证 | 卡片明确排除；001B 的 R1 阻断本卡不处理 |
| CARD-DIST-001 的 3 节点拓扑 | 卡片允许降级为 2 节点；且宿主内存偏紧 |
| `SessionCoordinator` 业务接线 | 卡片非目标 |
| peer id ↔ node_id 映射 | 卡片非目标；实测值已记于 §8 |
| 关闭宿主大 java 进程释放内存 | 属用户 IDE 工具链，不擅自终止 |

---

## 10. 下一步建议

1. **优先修 001B 报告的诚实性缺口**：001B 报告称"JNI shim 已实现并验证符号齐全"，
   但实际**从未绑定成功**。建议在 001B 报告加勘误，或在本卡报告中交叉引用（本卡
   §6.1 #2 已记录）。
2. **上游竞态应回报**：`run_routine_for_android` 的 `old_tun_fd` 初始化是明确的
   缺陷，建议向上游提 issue（正确写法是初始化为 `None`）。当前 shim 的规避手段
   依赖"poller tick 为 1s"这一实现细节，上游若改间隔需重新评估。
3. **补一条 CI 冒烟**：至少做到"装到设备上 + 点一次按钮 + `logcat` 出现
   `TunDeviceReady`"。本卡 8 个缺陷中至少 6 个会被这一条冒烟立刻捕获。
4. 下一张卡做 peer id 映射时，按 §8 以虚拟 IP 为桥。

---

## 11. 门禁与测试

```
门禁：12 个 GATE 全部 rc=0 → ALL GATES PASS
Kotlin：server 219/219、frontend-core 67/67，合计 286/286
```

未新增门禁规则，未修改任何已冻结面。

---

## 12. 证据清单

| 文件 | 内容 |
|---|---|
| `2c-0-precondition.log` | P6.1–P6.4 前置探测 |
| `2c-1-deploy.log` | APK 安装、带外物料投放、appops 授权 |
| `2c-2-verify.log` | 早期 R2/R3/R5（**修复前**状态，保留作过程记录） |
| `2c-3-ping.log` | 早期 R4（**修复前** 100% 丢包，保留作过程记录） |
| `2c-4-final-verify.log` | R1/R2/R3/R5/R6 + 路由表 |
| `2c-5-ping-final.log` | R4 双向 ICMP 复测 |
| `2c-6-logcat.log` | R7 关键 logcat（已脱敏） |
| `2c-7-shipped-verify.log` | **最终产物**（清理诊断代码后重编）的 R1–R7 复测 |
| `2c-8-build-abi.log` | 双 ABI 产物属性、APK 内容、abiFilters、peer id 实测 |

全部文件已过 `network/easytier/minimal-3node/redact.sh`；
明文 secret 扫描：**0 处**（仓库内 `tools/ app/ framework/` 亦为 0）。

---

## 13. 诚实性声明

- 本报告所有结论均来自上列证据文件的**实测输出**，无未实测即写下的结论。
- §6 列出的 8 处缺陷均为**实测发现**，附有具体的错误日志原文。
- §4.2 的两处偏差（arm64 产物哈希变化、新增 `liblog.so` 依赖）为真实增量，
  未作淡化。
- 未使用云 VPS、未使用 EasyTier 官方 shared node、未使用第三方镜像取源码、
  未使用官方 EasyTier APK、未使用 `adb reverse`、未使用 `LAN` 直连。
- 模拟器 root 仅用于 `appops` 授权与带外物料投放，**未用于绕过任何产品路径**
  （`DscVpnService` 始终 `exported=false`）。
- 未修改任何已冻结面；`CR-017` 的门禁修复在 001B 已闭环，本卡未再触碰。
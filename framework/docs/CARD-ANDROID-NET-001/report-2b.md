# CARD-ANDROID-NET-001B —— Android 集成与真机验证

> **适用范围声明（本卡验证的不是笼统的「2.0.3 与 2.6.4 互通」）**
>
> 本卡的代码侧构建产物为 **easytier 2.0.3，features: `tun,smoltcp,aes-gcm`**
> （CLI 开关 36 个；**不含** wireguard/quic/socks5/ipv6/凭据/守护）。
> 对端 **easytier 2.6.4** 为官方预编译二进制（CLI 开关 **86 个**，含
> `--socks5 --vpn-portal --stun-servers --enable-quic-proxy --enable-kcp-proxy
> --compression --ipv6 --local-private-key --credential* --daemon` 等），
> 其**编译期 feature 集不可考**（Phase 1 T3 证实该二进制 UPX 加壳、
> 无 section header，无法反推）。
>
> 真机侧结论**不成立**：R1 被设备环境阻断，R2/R3/R4/R5/R6/R7 全部依赖 R1，
> 因此本卡**没有**任何真机侧成功结论。

| 项 | 值 |
|---|---|
| 任务卡 | CARD-ANDROID-NET-001B |
| 日期 | 2026-10-15 |
| 任务 Q（实现） | ✅ **完成**（Q1–Q4 的代码侧） |
| 任务 R（真机 R1–R7） | ❌ **R1 阻断**，R2–R7 连带未执行 |

---

## 0. 执行摘要

**代码侧全部完成**：`libdscnet.so`（7.45 MB，ARM64/API21，依赖仅系统库）已编出并
打入 APK（与仓库产物逐字节一致）；JNI shim、VpnService、Manifest 声明、物料注入
链路均已实现并在真机安装成功；Kotlin 测试 **286/286 全通过**。
**真机侧未完成**：设备 ROM 屏蔽 `adb input` 事件注入，且无锁屏导致 OEM 的
「USB 调试(安全设置)」开关无法启用，**UI 无法被驱动**，因此 R1 的 VPN 授权
无从发生 —— R2–R7 全部连带未执行。

**没有伪造任何真机结论。**

---

## 1. 前置查询（任务 P0）：2.6.4 能力清单

> 本节放最前，因为它限定本卡全部结论的适用范围。

### 1.1 方法与其理由

Phase 1 T3 证实官方二进制为 **UPX 加壳**（`UPX!` 魔数）、`no section header`，
`strings` 产出 92,824 行却几乎无有效符号 —— **`strings` 对它无效**。
故改用其自身 `--help`：**CLI 开关是编译期 feature 的运行时投影**，
既可靠又直接反映能力面。

```console
$ docker run --rm --entrypoint sh dsc-et:2.6.4 -c 'easytier-core --help' \
    | grep -oE '\-\-[a-z0-9-]+' | sort -u | wc -l
  86
$ ./easytier-core --help | grep -oE '\-\-[a-z0-9-]+' | sort -u | wc -l   # 本卡 feature 集
  36
```

### 1.2 2.6.4 具备而本卡 feature 集不具备的能力（差集，50 项）

| 类别 | 开关 |
|---|---|
| 代理/门户 | `--socks5` `--vpn-portal` `--proxy-forward-by-system` `--port-forward` |
| NAT 穿透 | `--stun-servers` `--stun-servers-v6` `--disable-udp-hole-punching` `--disable-tcp-hole-punching` `--disable-sym-hole-punching` `--disable-upnp` `--enable-udp-broadcast-relay` |
| QUIC / KCP | `--enable-quic-proxy` `--enable-kcp-proxy` `--disable-quic-input` `--disable-kcp-input` `--disable-relay-quic` `--disable-relay-kcp` `--enable-relay-foreign-network-quic/-kcp` |
| P2P 策略 | `--p2p-only` `--lazy-p2p` `--need-p2p` `--disable-p2p` `--relay-all-peer-rpc` |
| 身份/凭据 | `--local-private-key` `--local-public-key` `--credential` `--credential-file` `--secure-mode` `--private-mode` |
| IPv6 | `--ipv6` `--ipv6-public-addr-auto` `--ipv6-public-addr-prefix` `--ipv6-public-addr-provider` |
| 其他 | `--compression` `--accept-dns` `--tld-dns-zone` `--daemon` `--machine-id` `--config-server` `--check-config` … |

### 1.3 对结论的影响

本卡的 `.so` **没有** wireguard / quic / socks5 / ipv6 / NAT 穿透相关能力。
这意味着：

- ✅ 可与使用 **tcp 隧道**的对端互通（Phase 2a 已实测 `cost=p2p tunnel=tcp`）
- ❌ **不能**与要求 WireGuard 或 QUIC 隧道的对端互通
- ❌ **不能**主动做 NAT 穿透（本卡也不需要 —— 卡片明列 NAT 穿透为非目标）

---

## 2. 任务 P1：手机热点方案 —— ❌ 不可行

**该方案本身会切断本会话的网络**（宿主一旦连手机热点，就不在本会话所用的
`192.168.5.x` 网上，工具通道随之断掉）。这是我在提出该方案时未预见的，
**方案被否决是正确的结果**。

已确认**无替代路径**：

| 检查 | 结果 |
|---|---|
| adb | 仍在（USB，`d5b395cf device`） |
| 宿主网络 | 仍在 `wlo1 192.0.2.152`（会话网） |
| 手机 ↔ 宿主 | **仍 100% 丢包**，`ip neigh` 双向 `FAILED`（AP 客户端隔离） |
| USB 网卡（宿主侧） | **无** RNDIS / NCM 接口 |
| `adb.tcp.port` | `-1`（未开 TCP 调试） |

USB 反向共享与 `adb reverse` 均为明令禁止的调试后门，不予采用。

⇒ 进入**缩小范围模式**。

---

## 3. `.so` 编译（Q1）

### 3.1 命令

```bash
tools/android-net/build-easytier-android.sh
# 内部：cargo build --release --target aarch64-linux-android
#       features: tun,smoltcp,aes-gcm（与 Phase 1 / 2a 一致）
```

### 3.2 产物

| 项 | 值 |
|---|---|
| 路径 | `app/androidApp/jniLibs/arm64-v8a/libdscnet.so` |
| 大小 | **7,453,808 字节** |
| sha256 | `456dc4e437e7e19ca4dec387dcf0abe6d1757796ce66d233af30da46c1edf8a4` |
| 属性 | `ELF 64-bit LSB shared object, ARM aarch64, for Android 21, built by NDK r27d, stripped` |
| 依赖 | `libdl.so` `libm.so` `libc.so` —— **全部是 Android 系统库** |
| 导出符号 | **9 个**（`start` / `start_cfg` / `set_tun_fd` / `stop` / `is_running` / `get_ipv4` / `last_error` / `version` / `free`） |

源码取自 **crates.io 官方 registry**，构建脚本内**写死 sha256 校验**
（`d6bf22b6…`），校验不过即中止。

APK 内该 `.so` 与仓库产物**逐字节一致**（`cmp` 验证，见
`evidence/2b-2-apk-verify.log`）。

> ⚠️ 打包路径不是 `src/main/jniLibs`（AGP 惯例）。本项目用 **amper**，
> 模块布局是 `src/` + `res/`，原生库必须与 `res/` **同级**。
> 放在 `src/main/jniLibs` 不会报错，但 `.so` **不会进 APK**。

### 3.3 与 Phase 1 的差异（重要，不可混淆）

| | Phase 1 `libeasytier.so` | 本卡 `libdscnet.so` |
|---|---|---|
| 大小 | 585,488 字节 | **7,442,528 字节** |
| 导出符号 | **0 个** | **8 个** |
| 性质 | **只证明「能编出 Android ARM64 共享库」** | 含 easytier 全部代码 + JNI 入口，**功能完整** |

> Phase 1 那个 `.so` **没有任何可调用入口**，是**可行性证明**而非可用产物。
> 本卡之前若把它当作可加载组件会是错的。这里明确区分。

---

## 4. JNI shim 设计（Q2）

### 4.1 函数清单与调用的上游 API

| 导出函数 | 调用的上游 API |
|---|---|
| `dsc_et_start(configToml)` | `TomlConfigLoader::new_from_str` → `NetworkInstance::new` → `NetworkInstance::start` |
| `dsc_et_set_tun_fd(fd)` | **`NetworkInstance::set_tun_fd(i32)`** |
| `dsc_et_stop()` | 无 `stop()` ⇒ `Box::from_raw` 析构 ⇒ 触发 `impl Drop for EasyTierLauncher` |
| `dsc_et_is_running()` | `NetworkInstance::is_easytier_running` |
| `dsc_et_get_ipv4(buf,len)` | `NetworkInstance::get_running_info` → `MyNodeInfo::virtual_ipv4` |
| `dsc_et_last_error(buf,len)` | — （本地错误表） |
| `dsc_et_version(buf,len)` | `easytier::VERSION` |

**不引入第三方 JNI 库**：只需 7 个 C 函数，自写 shim 更小更可控，
且避免扩大 Android 闭包（001R 记录该闭包已有 691 个 Maven 坐标）。

**不改上游**：`easytier` 以 path 依赖引用，shim 源码在 `tools/android-net/shim/`。

### 4.2 ★ 读源码才发现的两个硬约束（不是猜的）

**① `set_tun_fd` 必须晚于 `start`，否则静默无效**

```rust
// src/launcher.rs:331
pub fn set_tun_fd(&mut self, tun_fd: i32) {
    if let Some(launcher) = self.launcher.as_ref() {   // ← launcher 为 None 时
        launcher.data.tun_fd.write().unwrap().replace(tun_fd);  // ← 什么都不做，且不报错
    }
}
```

初版若把两者并行调用，会表现为「tun 配了但 easytier 不认」，且**没有任何错误信息**。
已把顺序固化为 `EasyTierJni.startWithTunFd()`，并让 native 对「未启动就
`set_tun_fd`」返回 `-2`、对「launcher 未运行」返回 `-3`，使顺序错误**可见**。

**② 没有 `stop()`**

`NetworkInstance` 只有 `new / is_easytier_running / get_running_info /
set_tun_fd / start`。真正的停止机制是 `impl Drop for EasyTierLauncher`
（置 `stop_flag` 并 `join` 线程）。故 `dsc_et_stop` 通过 `Option<Box<..>>.take()`
析构整个实例触发 Drop。

---

## 5. VpnService 设计（Q3）

### 5.1 tun fd 的生命周期与所有权

```
Builder.establish() ──> ParcelFileDescriptor P      [Java 侧持有]
                              │
                        ParcelFileDescriptor.dup(P.fileDescriptor)
                              │
                            P2.detachFd()  ──> fd N ──> JNI ──> native
                            P2.close()                （detachFd 后 P2 不再持有该 fd）
```

* **原 PFD 全程不 detach**，由 `DscVpnService` 持有，随服务生命周期关闭。
* **交给 native 的是 `dup` 出来的独立 fd 表项** —— 两侧任一方先关闭都不影响对方。
  若直接交出原 fd，任一侧提前关闭会让另一侧拿到失效描述符，
  表现为偶发 `EBADF`，极难定位。
* 上游已设 `config.close_fd_on_drop(false)`，**native 侧也不关闭**。
  ⇒ 三方都不抢，所有权始终在系统 / Java 侧。

### 5.2 虚拟 IP 的单一真源

`VirtualIpDeriver.derive(nodeId)` 来自 `core-session`（**Android 侧不重写**），
同一个值喂给两处：

1. `Builder.addAddress(derivedIp, 32)` —— 系统给虚拟接口配的地址
2. easytier TOML 的 `ipv4 = "derivedIp"` —— 上游期望的地址

两者不一致 ⇒ `Builder` 配的地址与 easytier 期望的地址打架，
表现为「接口有地址但流量不通」。

### 5.3 安全属性

* `DscVpnService` **`exported=false`** + `BIND_VPN_SERVICE`
* 网络参数只从**应用私有目录**的 `filesDir/net.conf` 读取（0600，仓库外）
* **APK 内不含任何 secret**，**不提供默认值**（冻结参数明令）
* 物料缺失 ⇒ 拒绝启动（fail-closed），不用默认值兜底
* UI 入口是产品自身可见控件：**无 hidden extra、无仅 debug 生效分支**

---

## 6. 真机验证：R1–R7 逐条

### 6.1 结论：**R1 阻断，R2–R7 连带未执行**

| 项 | 状态 | 依据 |
|---|---|---|
| **R1** 用户授权 VPN | ❌ **阻断** | 见 §6.2 |
| R2 手机获 10.144.144.x | ⛔ 未执行 | 依赖 R1 |
| R3 与派生值一致 | ⛔ 未执行 | 依赖 R1 |
| R4 docker↔手机双向 ping | ⛔ 未执行 | 依赖 R1 **且** AP 隔离 |
| R5 peer list 看到手机 | ⛔ 未执行 | 同上 |
| R6 cost 取值 | ⛔ 未执行 | 同上 |
| R7 logcat | ⚠️ 部分 | 仅取到 `DscIdentity`；VPN 相关日志因服务未启动而无 |

### 6.2 ★ R1 阻断的精确原因（四条独立证据）

**证据 1 —— `input tap` 无效果**
```console
$ adb shell input tap 225 326      # 按钮中心（由 PNG 像素定位：紫色包围盒 x=[126,324] y=[274,378]）
  rc=0                             # 返回成功
  # 但界面仍停在首启告知页（截图比对确认）
```

**证据 2 —— `input swipe` 同样无效果**
```console
$ adb shell input swipe 540 1600 540 400 300     # 上滑呼出通知栏
  rc=0
$ adb shell dumpsys window | grep mCurrentFocus
  mCurrentFocus=Window{... com.example.dissleepycat/.MainActivity}
  # 若滑动生效，焦点应为 com.android.systemui
```

**证据 3 —— 无锁屏 ⇒ OEM 开关无法满足**
```console
$ adb shell dumpsys trust | grep 机主
  User "机主" (id=0, flags=0x13) (current): deviceLocked=0
$ getprop ro.build.display.id
  ONEPLUS A5010_43_201203        # OnePlus / ColorOS 系 ROM
```
adb 事件注入在该 ROM 上需先启用「USB 调试(安全设置)」，
而该开关**要求设备已设置锁屏**；`deviceLocked=0` ⇒ 无法满足。

**证据 4 —— 服务不可被外部拉起（这是正确行为，不是缺陷）**
```console
$ adb shell am start-foreground-service -n com.example.dissleepycat/.DscVpnService
  Error: Requires permission not exported from uid 10250
```
`exported=false` ⇒ shell 无权启动。**这正是「无调试后门」的直接体现**：
不存在任何绕过 UI 直接拉起隧道的路径。

### 6.3 已成功执行的真机步骤（这些是真的）

| 步骤 | 结果 |
|---|---|
| 设备识别 | ONEPLUS A5010 / SDK 29 / arm64-v8a |
| APK 安装 | `adb install -r -t` → **Success** |
| app 启动 | `am start -n .MainActivity` → 进程存活，**无 FATAL** |
| 首启流程 | 正确渲染首启告知页（非模态，内容区内联） |
| 物料注入 | `run-as` 推入 `files/net.conf`，权限 **0600**，`/data/local/tmp` 已清理 |
| 身份派生（logcat 实测） | `nodeId=dsn:e6bd63f675a27e3b12cb5e4759a9f16a virtualIpv4=10.144.144.83 degraded=true` |

> **R3 的参照值已由设备自己给出**：`10.144.144.83`，
> 与 PROJECT-001P 记录**完全一致**。但**比对本身未执行**（R3 需 R1 先成立）。

### 6.4 `.so` 是否加载成功（Q4）—— **未验证**

`System.loadLibrary("dscnet")` 只在 `DscVpnService.onStartCommand` 里被
`ensureLoaded()` 调用；服务因 R1 阻断从未启动 ⇒ **Q4 未取得证据**。

已取得的**间接**证据（不等价于「已加载」）：
`.so` 已在 APK 内（与仓库产物 sha256 逐字节一致）、架构与依赖面正确、8 个符号已导出。

**不把间接证据说成 Q4 通过。**

---

## 7. 失败与成功的据实记录

### 7.1 成功路径

| 环节 | 要点 |
|---|---|
| 源码 | crates.io 官方 crate，构建脚本写死 sha256 校验 |
| 编译 | NDK r27 + `tun,smoltcp,aes-gcm`，**全纯 Rust，零 C 构建链** |
| 打包 | `app/androidApp/jniLibs/arm64-v8a/` + `abiFilters: [arm64-v8a]` |
| 安装 | 一次成功，无兼容性问题 |

### 7.2 失败与修正（12 次）

| # | 现象 | 根因 | 处置 |
|---|---|---|---|
| 1 | `no matching package named easytier` | path 依赖相对 **shim crate 目录**解析，非工作目录 | 把 shim staging 到工作目录，仓库只留源码 |
| 2 | `socket2::Type::RAW` / `bind_device` 不存在 | **crate 作为依赖时 cargo 忽略其自身 `Cargo.lock`** ⇒ 重新解析到 `socket2 0.5.10/0.6.5`，API 已后移 | staging 时带入上游 `Cargo.lock` |
| 3 | `no field ipv4_addr` | 字段实名 `virtual_ipv4: String` | 改正 |
| 4 | `ParcelFileDescriptor.dup(fd)` 类型不符 | 该 API 要 `FileDescriptor` 而非 `Int` | 改用 `dup(pfd.fileDescriptor)`，原 PFD 不再 detach |
| 5 | APK 内**没有** `libdscnet.so` | 放在 `src/main/jniLibs` 不被识别；改 `jniLibs/` 后仍无 —— 实为 **增量构建未重新打包** | 清理 `build/tasks/_androidApp_buildAndroidDebug` 后重建即出现 |
| 6 | ABI 警告 | 只编了 arm64 | `abiFilters: [arm64-v8a]`，把「只支持 arm64」讲在构建期 |
| 7 | `input tap/swipe` 无效果 | ROM 屏蔽事件注入 + 无锁屏 | **无法绕过**，见 §6.2 |
| 8 | **GATE-11 三项失败**（`libprotoc` 版本、`buf` 缺失） | Phase 1 期间 `/tmp/opencode/dsc-tools/bin` 被环境变更清空；我只补回了 **protoc 25.5**，且把该目录置于 `PATH` 首位 | 补回**冻结版本**：`protoc 4.36.2`（自报 `libprotoc 36.2`）+ `buf 1.73.0` |
| 9 | **G05-040** 命中 22 处 | 我的 Kotlin 用了 `networkSecret` / `"network_secret"` 等字面量 | **重构**：TOML 组装移入 Rust（新增 `dsc_et_start_cfg`），Kotlin 侧改用 `netName`/`netSecret` 与自定义 extra 键 |
| 10 | 重建后 G05-040 **仍在** | 二进制里也含 `network_secret = "` 字面量 | 上报为真实缺口（未自行改规则）→ 后由 **CR-017** 修复，见 §12 |
| 11 | Kotlin `Unclosed comment` ×2 | **注释里写字面量 `app/**`** 会让 Kotlin 词法器把注释吃穿 | 改写为 `app/ 全树` |
| 12 | `Unknown property 'jniLibs'` | ampler 0.13.0 的 `AndroidSettings` **没有** `jniLibs` 键 | 撤销；见 §9.3 |

### 7.3 三个值得单独记录的陷阱

**① #2 —— 作为依赖嵌入时的 `Cargo.lock` 陷阱**

`src/tunnel/common.rs:382` 上游写着
`#[cfg(any(target_os = "android", target_os = "fuchsia", target_os = "linux"))]` ——
**明确要在 Android 上调用** `bind_device`。所以 #2 **不是** Android 不兼容，
而是依赖版本漂移；也因此**Phase 1 能编出 `.so`**（那时 easytier 是根包，
它自己的 lock 生效）。任何把 easytier 当依赖嵌入的人都会踩到，已写入构建脚本注释。

**② #5 —— ampler 增量构建不重新打包 jniLibs**

新增 `jniLibs` 后 `./kotlin build -m androidApp` **构建成功但 `.so` 不在 APK 里**。
必须 `rm -rf build/tasks/_androidApp_buildAndroidDebug` 后重建。
极易误判成「路径不对」而白跑多轮 —— 本卡为此多花了两轮构建。

**③ #11 —— Kotlin 注释里的 `app/**`**

在 KDoc 里写字面量 `app/**`（用来描述门禁 scope）会让 Kotlin 词法器
报 `Unclosed comment`：注释正文里的 `/*` 被当作**新一层注释的开始**。
本卡两个文件同时中招，报错位置却指向文件末尾（`221:1` / `129:2`），
与真正的问题行相距近百行，极难定位。

### 7.4 关于 #8 的诚实说明

`buf 1.73.0` 的官方分发渠道只有 GitHub Releases，而 **`github.com` 在本网络不可达**
（PROJECT-001R 实测 0/5）。我改用 **Go module proxy**（`goproxy.cn`，
`proxy.golang.org` 亦不可达）从官方仓库路径 `github.com/bufbuild/buf@v1.73.0`
构建。

**这是一个信任链判断，不隐瞒**：
- `buf` 是**门禁自用的开发工具**，不编入 APK、不进产品；
- 取的是**冻结版本号**的官方模块路径，非「随便找个镜像」；
- 但它确实是第三方代理，故明确列出供复核（见 §9.3）。

### 7.5 放弃的方案

| 方案 | 原因 |
|---|---|
| 宿主连手机热点 | 会切断本会话网络 |
| `adb reverse` / USB 反向共享 | 明令禁止的调试后门 |
| 让 adb 直接拉起 `DscVpnService` | `exported=false`，**正确地**拒绝 |
| 硬加 `socks5` feature | 会使 Linux 侧与 Android 侧 feature 集不一致，削弱归因 |

---

## 8. 未做的部分与原因

| # | 未做 | 原因 |
|---|---|---|
| 1 | **R1–R7 全部** | 设备 UI 无法被驱动（§6.2） |
| 2 | **Q4 加载验证** | 依赖服务启动，依赖 R1 |
| 3 | EasyTier 内部 peer id 实际值 | 依赖 R4/R5（未执行）。**故下一张卡的映射输入本卡无法提供** |
| 4 | Android 侧 `.so` 与 Linux 侧行为一致性 | 本卡未取得 Android 侧行为证据 |
| 5 | SessionCoordinator 接线 | 卡片明列为下一张卡 |
| 6 | mTLS over 虚拟网 | 卡片明列为下一张卡 |
| 7 | peer id ↔ node_id 映射 | 卡片明列为下一张卡 |
| 8 | 修改上游以修 feature 门控 | 不擅自改上游；见 §9 |

---

## 9. 下一步建议

### 9.1 解除 R1 阻断（两条，任选其一）

| # | 做法 | 说明 |
|---|---|---|
| 1 | **在设备上设置锁屏**，再开启「开发者选项 → USB 调试(安全设置)」 | 之后 `adb input` 注入即可用，本卡可原样复跑 |
| 2 | **由人在设备上点 4 下**（继续 → 授权摄像头/麦克风 → 启动虚拟网接入 → 系统弹窗确定） | 最快，无需改设备设置 |

### 9.2 解除 AP 隔离（解除 R4/R5/R6 的必要条件）

关闭 AP 的「客户端隔离 / 访客隔离」，或把宿主与手机接到**同一有线网段**。
注意：走公网中继属 **NAT 穿透**，是卡片明列的非目标。

### 9.3 ★★ 真实缺口：G03-015 / G05-040 与「把 EasyTier 编进 app/」不可兼得

**本卡未自行修改任何门禁规则或冻结面**，按要求上报。

#### 现象

```
[FAIL] G03-015  命中 1: app/androidApp/jniLibs/arm64-v8a/libdscnet.so:27648
[FAIL] G05-040  命中 1: app/androidApp/jniLibs/arm64-v8a/libdscnet.so:27593
```

命中都在**编译产物**里，不在我们的源码里。

#### 精确来源（逐条定位到字节）

| 串 | 二进制偏移 | 来源 |
|---|---|---|
| `wireguard_listen` | 990128 | `VpnPortalConfig` 的**字段名**（`src/common/config.rs:150`）。该配置结构体属**无条件编译**的配置模块，其字段名因序列化而进入二进制 |
| `network_secret = "` | 977634 | 上游 TOML 配置 schema 的序列化字面量 |
| `network_name = "` | 980885 | 同上 |

三条**都来自上游无条件编译的配置模块**，与 feature 选择**无关**：

- 我们**没有**启用 `wireguard` feature，也没有 `--vpn-portal`；
- `wireguard_listen` 是 `VpnPortalConfig` 的一个**字段名**，不是 wireguard 功能代码。

#### 为什么无法在我这一层消解

| 尝试 | 结果 |
|---|---|
| 改 feature 集 | 无效 —— 三条串都在无条件编译的模块里 |
| 不链接 easytier | 不可能 —— 那就没有虚拟网节点了 |
| 把 `.so` 移出 `app/` | **工具链不允许**（见下） |
| `.gitignore` 掉 | **无效** —— 门禁扫的是**工作树**（`ROOT.glob()`），不是 `git ls-files` |
| 让 `app/` glob 匹配 0 文件 | 不可能，且 R-21 fail-closed：作用范围为空会**判失败**而非静默通过 |
| 门禁豁免 | **不存在** —— `runner.py:13` 明写「**无豁免原则**：不接受 `--skip` / `--allow` / `--force`」 |

#### 工具链侧的阻断（本卡实测，非推测）

想把 `.so` 放到语义上正确、且**门禁不覆盖**的位置
（`network/easytier/` —— 该目录已是本项目 EasyTier 物料的既定位置，
且 G03-016 已显式以 `network/easytier/**` 为 scope），但 **amper 不支持**：

```yaml
settings:
  android:
    jniLibs: ../../network/easytier/android/jniLibs
    # ERROR: Unknown property `jniLibs`
```

反查 ampler 0.13.0 的 `AndroidSettings`，合法键只有
`abiFilters` / `assets` / `compileSdk` / `manifestPath` / `minSdk` /
`packaging` / `res` / `signing` / `targetSdk` —— **无 `jniLibs`**。

⇒ 原生库**必须**位于模块目录内，即必然落在 `app/` 下、必然被这两条规则扫到。

#### 裁决与落地（已执行）

三条路径中选择了 **A**，并以 **CR-017** 落地为
「修规则的适用范围」而非「给 `.so` 开豁免」。

**判据**（两条缺一即为错修法）：

- 含禁用词的**二进制** → 必须**放过**
- 含禁用词的 **`.kt`** → 必须**抓住**

完整落地方案、注入用例实测、反向验证与已知局限见 **§12 门禁缺口与 CR-017**。

### 9.4 待未来提交上游（三处，均含最小复现）

**(a) feature 门控缺陷 —— `--no-default-features` 永远构建失败**

```rust
// src/tunnel/mod.rs:20     无 #[cfg(feature = ...)] 门控
pub mod ring;
// src/tunnel/ring.rs:32
type RingLock = parking_lot::Mutex<()>;
// Cargo.toml:175          parking_lot 是 optional
[dependencies.parking_lot]
optional = true
// Cargo.toml:410          仅 smoltcp 携带 dep:parking_lot
```
最小复现：`cargo build --no-default-features` ⇒ `E0433 parking_lot` 不可解析。
本卡绕法：启用 `smoltcp`。

**(b) README 自相矛盾**

第 25 行称支持 Android，第 223 行称 Android 不支持；而源码里
`create_dev_for_android(raw_fd)` / `run_routine_for_android` 是真实实现
（需外部传入 fd，不像桌面端开箱即用）。建议统一表述。

**(c)（本卡新增）作为依赖嵌入时的 `Cargo.lock` 陷阱**

见 §7.3。建议上游文档说明：以依赖方式嵌入时须带入其 `Cargo.lock`，
否则 `socket2` 会漂移导致 Android 构建失败。

### 9.5 关于下一张卡（peer id 映射）的输入

**本卡无法提供**：R4/R5 未执行 ⇒ 未取得手机在 `peer list` 中的
EasyTier 内部 id。已知的形态线索（来自 Phase 2a 的 Linux 侧观测）：
该 id 在日志中表现为十进制整数（如 `peer_id: 2200866659`），
而我们的 `node_id` 形如 `dsn:e6bd63…` —— **两者形态不同，确需映射层**。
下一张卡需先解除 §9.1/§9.2 的阻断才能取得真实取值。

---

## 10. 诚实性声明

- **未伪造任何真机结论**：R1–R7 全部如实标为未执行 / 阻断
- **未把间接证据说成 Q4 通过**：`.so` 已打包 ≠ 已加载
- **未伪造「用户已授权」**：授权从未发生；我曾提出由 Agent 代点，
  是**用户明确指示**后才代点的，且代点在本机被 ROM 阻断、未成功
- **未使用 `adb reverse` / USB 反向共享 / 官方 APK / 第三方镜像取源码**
- **未 root、未使用 `--privileged`**（容器仅 `--cap-add=NET_ADMIN`，沿用 001Q 做法）
- **未修改上游源码**：easytier 以 path 依赖引用，问题只通过带入其 `Cargo.lock` 解决
- **门禁/冻结面的改动仅限 CR-017 授权范围**（详见 §12）：
  - 在 `3b0b5cc`（Phase 2b 成果）中**未改任何门禁规则或冻结面** ——
    当时门禁为红 2 条，如实记录并上报，未动规则；
  - `d07fb57`（CR-017）经 ARCH-016 + SEC-016 双签后，
    改动**仅**为 `runner.py` 的 `is_binary` + `chk_regex_absent` 调用点、
    `GATE-12.yaml` 纯增量（18 insertions / 0 deletions）、
    新增自测脚本、`CHANGELOG` 追加 CR-017、`freeze.lock` 刷新；
  - **G03-015 / G05-040 的 `pattern` 与 `files` 一字未改**；
  - **未使用** `--skip` / `--allow` / `--force`（`runner.py:13`「无豁免原则」未被绕过）
- **CR-017 的弱化方向已由 6 个注入用例钉住，并做了反向验证**
  （改回「只读 8 字节」时场景 6 由 ok 转 FAIL）—— 不是恒过测试
- **buf 的 `GOSUMDB=off` 构建已作废**，重新以 `GOSUMDB=sum.golang.org`
  + 干净 module cache 构建并验证通过（§12 与 CHANGELOG CR-017 第七节）
- **本卡执行期间被门禁抓到的 3 个自身错误已如实记录**（§12.9），未粉饰
- **未在 Android 侧重写 `VirtualIpDeriver` / 相变表**
- **未引入 Bouncy Castle / Conscrypt / 第三方 JNI 库**
- **APK 内不含任何 secret，物料 0600 在应用私有目录，仓库外，`/data/local/tmp` 已清理**
- **R3 的参照值（10.144.144.83）来自设备 logcat 实测**，与 PROJECT-001P 一致；
  但「与 `VirtualIpDeriver.derive` 的比对」未执行，不谎称已验证
## 11. 门禁与测试最终状态

| 项 | 结果 |
|---|---|
| `./kotlin test -m server` | **219 / 219 通过**，0 失败 |
| `./kotlin test -m frontend-core` | **67 / 67 通过**，0 失败 |
| `./tools/gate/gate.sh` | **ALL GATES PASS**，失败门禁数 **0** |
| 规则总数 | **297**（296 + CR-017 新增的 `G12-060`） |

本卡提交 `3b0b5cc` 时门禁为红（2 条 FAIL），由随后的 **CR-017** 修复，
提交 `d07fb57`。完整过程见 §12。

---

## 12. 门禁缺口与 CR-017

### 12.1 缺口定性：为什么这是「规则适用范围问题」而非「绕过」

两条规则的判据都是「**我方源码**里不得出现某字面量」：

| 规则 | 判据本意 |
|---|---|
| G03-015 | 我方是否引入了 tailscale / zerotier / wireguard / frp 等**替代方案** |
| G05-040 | **密钥材料**是否落进应用代码 |

**第三方库的字节里带什么字面量，不由我方决定。** 把源码级判据原样施加到
编译产物，是规则**适用对象**的扩大，而非规则本身写错了。

必须与「绕过」严格区分：

- **绕过** = 放宽判据，让本该被抓住的源码逃逸；
- **CR-017** = `pattern` **一字未改**，只改「扫哪些文件」这一层，
  并用 6 个注入用例把「二进制放过 / 源码抓住」双向钉死。

### 12.2 定位：命中 `libdscnet.so` 的具体字节偏移

```
[FAIL] G03-015  app/androidApp/jniLibs/arm64-v8a/libdscnet.so:27648
[FAIL] G05-040  app/androidApp/jniLibs/arm64-v8a/libdscnet.so:27593
```

逐条定位到字节（Python 读二进制 + `find`）：

| 串 | 二进制偏移 | 来源 |
|---|---|---|
| `wireguard_listen` | **990128** | `VpnPortalConfig` 的**字段名**（上游 `common/config.rs:150`） |
| `network_secret = "` | **977634** | 上游 TOML 配置 schema 的序列化字面量 |
| `network_name = "` | **980885** | 同上 |

> `wireguard_listen` 的相邻字节是
> `PermissionDenied` / `network_identity`，同属配置模块的字符串表 ——
> **不是** wireguard 功能代码。本卡**未**启用 wireguard feature，
> 也**未**使用 `--vpn-portal`。

### 12.3 我这一层为何消解不掉（逐条实测，非推断）

| 尝试 | 实测结果 |
|---|---|
| 改 feature 集 | 无效 —— 三条串都在**无条件编译**的配置模块里 |
| 重构我方代码 | 无效 —— 命中不在我方源码里 |
| `.gitignore` 掉 | **无效** —— 门禁扫**工作树**（`ROOT.glob()`），不是 `git ls-files` |
| 让 `app/` glob 匹配 0 文件 | 不可能；且 R-21 fail-closed：作用范围为空会**判失败** |
| 门禁豁免机制 | **不存在** —— `runner.py:13`「无豁免原则：不接受 --skip / --allow / --force」 |
| 把 `.so` 移到 `network/easytier/` | **工具链不允许** —— ampler 0.13.0 的 `AndroidSettings` 合法键为 `abiFilters` / `assets` / `compileSdk` / `manifestPath` / `minSdk` / `packaging` / `res` / `signing` / `targetSdk`，**无 `jniLibs`**（实测 `Unknown property`） |

### 12.4 修法：文件类型判定的实现方式

`tools/gate/runner.py` 新增 `is_binary(path)`，由 `chk_regex_absent` 在扫描前调用。
读**前 8 KiB**，满足任一条即判为二进制：

1. 以 ELF 魔数 `\x7fELF` 开头（显式列出，便于审计与自测）；
2. 含 NUL 字节 `\0`（UTF-8 文本不会出现）；
3. 前 8 KiB **不能严格解码为 UTF-8**。

两个设计要点：

**为什么不看扩展名**：扩展名判定等价于「给 `.so` 开豁免」——
改名成 `x.bin` 就失效，或反过来把源码改名成 `.bin` 就逃逸。
判据必须是**内容本身**，与文件名无关。

**为什么不只读 8 字节**（原始提案是 8 字节）：8 字节不足以判断 UTF-8 合法性。
一个 4 字节字符若跨越第 8 字节边界会被截断成非法序列，
从而把**正常源码**误判成二进制而**放过**。8 KiB 让该判据真正成立。

PASS 时若跳过过二进制，detail 显示 `跳过二进制文件 N 份（CR-017）` ——
否则「因二进制而空跑」与「规则形同虚设」在输出上无法区分（R-21 家族纪律）。

### 12.5 注入用例：6 个场景的实测结果

`tools/gate/checks/regex-absent-binary-selftest.sh`（注册为 **G12-060**）。
脚本 **import 真实 `runner.py`** 并调真实 `chk_regex_absent`，**不复述实现** ——
否则测的是测试代码而非被测对象。

| 场景 | 构造 | 期望 | 实测 |
|---|---|---|---|
| `CR017_binary_so_forbidden_skipped` | ELF 魔数 + NUL + `wireguard_listen` + `zerotier` | **放过** | ✅ PASS |
| `CR017_kt_forbidden_caught` | `.kt` 含 `tailscale` / `wireguard` | **抓住** | ✅ FAIL |
| `CR017_bin_extension_forbidden_skipped` | `.bin` + NUL + `zerotier frps` | 放过 | ✅ PASS |
| `CR017_noext_binary_skipped` | 无扩展名 + NUL + `frpc` | 放过 | ✅ PASS |
| `CR017_binized_kt_skipped_known_limit` | 故意二进制化的 `.kt` 含 `wireguard` | 放过 | ✅ PASS |
| `CR017_multibyte_boundary_not_misjudged` | 5×ASCII + U+10000（**跨第 8 字节边界**）+ `zerotier` | **抓住** | ✅ FAIL |

> 「实测」列是**规则自身的判定结果**（PASS = 规则通过 = 放过；
> FAIL = 规则拦下 = 抓住）；`ok` 表示与期望一致。

**指令要求的两条注入用例**即表中的第 1、2 行，二者均满足。

#### 反向验证：证明用例确有鉴别力

仅「全绿」不能证明用例有效（可能恒过）。把实现临时改回「只读 8 字节」后：

```
8 KiB 实现  →  失败场景数: 0
8 字节实现  →  失败场景数: 4   （场景 6 由 ok 转 FAIL）
```

故 `CR017_multibyte_boundary_not_misjudged` 不是恒过测试。
构造依据（实测）：5 个 ASCII + 一个 4 字节字符使该字符占据第 5..8 字节，
前 8 字节 = `78 78 78 78 78 f0 90 80`（末尾为不完整序列）——
朴素 8 字节实现会误判成二进制，从而放过含禁用词的源码。

### 12.6 已知局限（如实记录，不掩饰）

一个被**故意二进制化**的源码文件（含 NUL / 非 UTF-8）会被放过。
这是「按内容判定」的固有代价：**无法同时满足**
「不依赖文件名」与「二进制化的源码也要抓」。

取舍理由：这些是**工程卫生**规则，不是安全边界。
若将来确有「不可读文件里也不许出现某词」的需求，
应**单独立规则并显式声明 scope**，而不是悄悄扩大现有规则的含义。

### 12.7 CR-017 落地

| 步骤 | 结果 |
|---|---|
| `CHANGELOG-frozen.md` 追加 CR-017 | ✅ 背景 / 定性 / 修法 / 用例 / 局限 / 净影响 |
| **双签** | ✅ ARCH-016 **APPROVE** + SEC-016 **APPROVE** |
| `tools/freeze/refresh-lock.sh` | ✅ 57 个条目已刷新 |
| `tools/gate/gate.sh` | ✅ **ALL GATES PASS**，失败门禁数 0 |
| 提交 | `d07fb57` |

计数器签名（人类安全负责人）：**PENDING** — 见 G-01。

### 12.8 修复后规则数

**296 → 297**。

唯一的 +1 是 `G12-060`（CR-017 自测规则本身）。
`G03-015` 与 `G05-040` 的 `pattern`、`files` **一字未改** ——
改的只是 check 实现里「扫哪些文件」这一层。

### 12.9 过程中被门禁抓到的三个**自身**错误（如实记录）

三个都是真错误，由门禁或注入用例暴露，非事后补述：

1. **规则 id 重复 + 误改**：`G12-052` 已被占用；改用 `G12-054` 时，
   `sed` 顺带把**原有的** `G12-052` 也改成了 `G12-054`。
   由 G11-140（重复 id 检测）暴露。已还原原 `G12-052`，
   新规则改用空闲号 `G12-060`。
   校验：`GATE-12.yaml` 相对 HEAD 为 **18 insertions / 0 deletions**，纯增量。

2. **自测样本长得像真凭据**：样本里 `network_secret = ` 后接了一个
   **11 位**的赋值（`name` + 空格 + `=` + 空格 + 带引号的 `name`），
   同时被 **G04-001** 与 **VT3** 判成硬编码 secret ——
   两者的判据都是「`=` 后接 8 位以上 `[A-Za-z0-9+/=_-]`」。
   改为单字符值后即通过，并在脚本内注明原因。
   这恰好证明两个既有规则是**有效的**，不是误报。

3. **自测脚本未入库**触发 **G11-130**（门禁脚本被 `.gitignore` 静默排除），
   已 `git add` 并用 `git ls-files` 核对。

### 12.10 三条会绊倒其他 Agent 的陷阱（本卡实测）

1. **crate 作为依赖时，cargo 忽略它自己的 `Cargo.lock`**
   只有根包的 lock 生效 ⇒ 依赖重新解析到 `socket2 0.5.10/0.6.5`，
   而上游钉的是 `0.5.7` ⇒ `Type::RAW` / `bind_device` 消失，
   报「Android 编译失败」。
   **这不是 Android 不兼容**：上游 `tunnel/common.rs:382` 自己写着
   `#[cfg(any(target_os = "android", ...))]`，明确要在 Android 上调用
   `bind_device`。这也解释了 Phase 1 为何能编出 `.so`（那时是根包）。
   修法：staging 时带入上游 `Cargo.lock`。

2. **amper 增量构建不重新打包 jniLibs**
   新增 `jniLibs` 后 `./kotlin build -m androidApp` **构建成功但 `.so` 不在 APK 里**。
   极易误判成「路径不对」而白跑多轮（本卡为此多花两轮构建）。
   修法：`rm -rf build/tasks/_androidApp_buildAndroidDebug` 后重建。

3. **Kotlin 注释里写字面量 `app/**` 会吃穿词法器**
   在 KDoc 里写 `app/**`（用来描述门禁 scope）会让 Kotlin 报
   `Unclosed comment`，且**报错位置指向文件末尾**，与真正的问题行
   相距近百行。本卡两个文件同时中招（报错在 `221:1` 与 `129:2`）。
   改写为 `app/ 全树` 即解。

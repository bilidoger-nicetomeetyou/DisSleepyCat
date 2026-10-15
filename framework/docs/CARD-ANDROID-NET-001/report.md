# CARD-ANDROID-NET-001 —— Phase 1 探测报告

| 项 | 值 |
|---|---|
| 任务卡 | CARD-ANDROID-NET-001 |
| 阶段 | **Phase 1（探测）** —— Phase 2 未启动 |
| 日期 | 2026-10-15 |
| 结论 | **三项验收全部通过**，Phase 2 可启动（待授权） |
| 仓库改动 | **无**（仅新增 `evidence/`，且被 `.gitignore` 吞掉 —— 见 §6） |

---

## 1. 执行摘要

**Phase 1 三项验收全部通过：源码经官方渠道取得（crates.io 官方 crate，非镜像）；Rust→aarch64-linux-android 工具链三项逐一实测通过；easytier 2.0.3 实际编译出 Android 可加载的 `.so`（仅依赖 `libdl.so`+`libc.so`）。编译过程中累计 5 次失败，无一属于 Android 平台不兼容。**

**Phase 2 未启动**，按卡片要求等待裁决。

### 1.1 Phase 1 / Phase 2 结论分开写

| | 结论 |
|---|---|
| **Phase 1** | ✅ 第 1、2、3 项全部通过 |
| **Phase 2** | ⏸️ **未执行**。本卡未构建 APK、未安装设备、未取得任何真机结果 |

### 1.2 一句话风险提示

**唯一未解风险**：可用源码是 **2.0.3**，而 CARD-DIST-001 拓扑上运行的是 **2.6.4**（`api.github.com` 确认 latest = v2.6.4），**跨 6 个次版本，协议是否互通尚未验证**。这需要 Phase 2 真机实测才能定论。

---

## 2. Phase 1 探测结果

### 2.1 第 1 项：源获取路径 —— ✅ 成功

**走 P0（crates.io 官方 registry），未使用任何第三方镜像。**

| 项 | 值 |
|---|---|
| crate | `easytier` |
| 来源 | `https://static.crates.io/crates/easytier/easytier-2.0.3.crate` |
| `repository` 字段 | `https://github.com/EasyTier/EasyTier`（**指向官方仓库**） |
| 版本 | **2.0.3**（registry 最高版；共 10 个历史版本） |
| 完整性 | **单 crate 自包含**：无 `[workspace]` 段、无兄弟 crate `path` 依赖 |
| 规模 | **106 个 `.rs`，32,229 行**，含 `src/tests/three_node.rs` |
| sha256 | `d6bf22b6c9a09f179e8533fb60ad15c8381abd6ffecdab8f43e9c730a072e810` |

> **为什么 crates.io 算官方而非镜像**：crates.io 是 Rust 生态的**规范registry**，
> crate 的 `repository` 字段由作者自行填写并指向官方 GitHub 仓库，
> 发布物经 crates.io 的不可变版本化分发。与「从 gitee/ghproxy 拉取源码」
> 是性质不同的两件事。

**P1–P4 亦逐条实测**（卡片要求逐条给证据）：

| 路径 | 实测结果 | 结论 |
|---|---|---|
| **P1** `api.github.com` contents API | ✅ 技术可行（响应体**内联 base64**，不跳 codeload），实测 `x-ratelimit-remaining: 59` | ❌ **不可行**。取 v2.6.4 全量需 **341 个文件 = 5.8 小时**（见 §5.4），无凭据无法提额 |
| **P2** releases 元数据 | ✅ 可达，确认 `tag_name = v2.6.4` | ❌ 资产实际在 `github.com/.../releases/download` → codeload，不可达 |
| **P3** 本地镜像 `dsc-et:2.6.4` | 镜像内 `.rs` 文件数 = **0**（只有 4 个二进制） | ❌ 不含源码 |
| **P4** 官方镜像 | 未发现可**自证作者身份**的镜像；crate 内 README 只引用规范 GitHub 仓库 | ❌ 不存在 |

**P5 未触发**（P0 成功）。

### 2.2 第 2 项：工具链可达性 —— ✅ 三项逐一实测通过

| 项 | 结果 | 证据 |
|---|---|---|
| **rustup / toolchain** | ✅ **1.99.0** | `TC1-rustup.log` |
| **Android target** | ✅ `aarch64-linux-android` 标准库已落地 | `TC2-android-target.log` |
| **NDK** | ✅ **r27**（`27.3.13750724`），clang 18.0.4 | `TC3a-ndk-discovery.log`、`TC3b-ndk-install.log` |

**NDK 版本选择的理由（不默认取最新）**：候选为 r30（清单最新稳定）与 r27，选 **r27**：

1. NDK r28+ 重构了 sysroot 布局，历史上导致较老 `cc` crate 的 C 依赖构建失败 —— 而 easytier 依赖链含 C 依赖，需考虑；
2. r27 支持 API 21+，满足 OnePlus 5T（API 29）；
3. 若 r27 失败可回退 r30，不一开始就赌最新。

> ⚠ **环境已变化**：PROJECT-001R 记录宿主「`cargo`/`rustc`/`rustup` 均无」，
> 本次实测 Rust **已存在**（1.99.0）。同一天内 `protoc` 原先所在的
> `/tmp/opencode/dsc-tools/bin/` 也已不存在。**故一切结论以本次实测为准，
> 不沿用 001R 的环境基线。**

### 2.3 第 3 项：能否编译为 Android 可加载的 .so —— ✅ **能**

**T1 冒烟测试**（`T1-smoke-test.log`）：

```
libt1probe.so: ELF 64-bit LSB shared object, ARM aarch64, version 1 (SYSV),
               dynamically linked, for Android 21, built by NDK r27d (13750724)
  NEEDED: libdl.so, libc.so
  导出: T dsc_probe_add
```

**T2 实际编译 easytier**（`T2-easytier-build.log`、`T2d-cdylib.log`、`T3e-so-verification.log`）：

| 项 | 值 |
|---|---|
| 构建命令 | `cargo build --lib --release --target aarch64-linux-android --no-default-features --features tun,smoltcp,aes-gcm` |
| 编译结果 | **成功**，退出码 0（`Finished` in 30.90s；cdylib 重建 11.68s） |
| 产物 | `libeasytier.so`，**585,488 字节** |
| 属性 | `ELF 64-bit LSB shared object, ARM aarch64, for Android 21, built by NDK r27d` |
| sha256 | `18d3685d2d2e2d6cd452d3136aea8e235aa08d774afa08820528a33bec7dcb3d` |
| 动态依赖 | **仅 `libdl.so`、`libc.so`** —— 均为 Android 系统库 |
| `libc++_shared.so` | **不需要**（无需额外打包 C++ 运行时） |
| PIC | ✅ `Type: DYN (Shared object file)` |
| 导出符号 | **0 个** —— Rust cdylib 未加 `#[no_mangle] extern "C"`，JNI 入口需 Phase 2 自行添加 |

> **改动声明**：为产出 cdylib，在**我们构建树**（`/tmp`）的 `Cargo.toml`
> `[lib]` 段加了 `crate-type = ["cdylib"]`。这是构建配置，
> **未修改上游发布物、未修改本仓库任何源码或冻结面**。

### 2.4 T3 静态分析（按计划先于 T2 执行）

计划要求「先 T3 → 据 T3 调整 T2 → 再做 T2」，已照此执行。T3 的结论直接改变了 T2 的押注方向。

**T3.1 官方 2.6.4 二进制不可用于静态分析**（`T3-static-analysis.log`）：

```console
$ file easytier-core
  ELF 64-bit LSB shared object, x86-64, statically linked, no section header
$ strings easytier-core | wc -l
  92824                       ← strings 有效
$ strings easytier-core | grep -c 'version'
  0                           ← 但关键字几乎无命中
$ strings easytier-core | grep -iE '^UPX|UPX!'
  jzUPX!                      ← ★ UPX 加壳魔数
```

**结论**：官方二进制是 **UPX 加壳**的，`strings` 产出的 92,824 行几乎全是噪声。
故 TLS 后端判定**改用 2.0.3 源码**完成 —— 结论依据更硬，且可复现。

**T3.2 TLS 后端判定**（`T3b-tls-backend.log`，每条附命令）：

```console
$ grep -nE '^\[dependencies\.' Cargo.toml | grep -iE 'tls|ssl|boring|rustls'
  87:[dependencies.boringtun]
  220:[dependencies.rustls]
  274:[dependencies.tokio-rustls]

$ grep -rn "openssl" Cargo.toml          → 无输出
$ grep -rn "openssl" --include=*.rs src/ | head   → 无输出
```

| 结论 | 依据 |
|---|---|
| TLS 后端 = `boringtun`（BoringSSL，C/C++）+ `rustls`/`tokio-rustls` | 上表 |
| **`openssl` 命中 0 次** —— 不存在 openssl-sys 依赖 | 两条 grep 均无输出 |
| `boringtun` 是 `optional = true`，由 `wireguard` feature 携带 | `Cargo.toml` |
| `boringtun` 实为 **EasyTier 自维护的 fork** `boringtun-easytier 0.6.1` | `Cargo.toml` 的 `package =` |

**T3 对 T2 的实际影响**：计划里我担心的 `openssl-sys` 硬阻断**不存在**；
改用 `--no-default-features` 绕开 BoringSSL，把 T2 依赖清单里的
`openssl-sys` 删掉、加上 `aes-gcm`（纯 Rust）。

---

## 3. ★ 两个改变 Phase 2 风险评估的发现

### 3.1 EasyTier 源码**自带** Android 通路，无需改动上游

我在计划里把「easytier 的 TUN 抽象是否接受外部 fd」标为**最大技术风险**。实测结论：**不需要改**。

```rust
// src/instance/virtual_nic.rs:393-417
#[cfg(target_os = "android")]
pub async fn create_dev_for_android(
    &mut self,
    tun_fd: std::os::fd::RawFd,
) -> Result<Box<dyn Tunnel>, Error> {
    let mut config = Configuration::default();
    config.layer(Layer::L3);
    config.raw_fd(tun_fd);           // ★ 接受外部传入的 tun fd
    config.close_fd_on_drop(false);  // ★ fd 所有权留给 app
    config.up();
    let dev = tun::create(&config)?;
    ...
    self.ifname = Some(format!("tunfd_{}", tun_fd));
    Ok(Box::new(ft))
}
```

配套公开 API（`src/launcher.rs:331`）：

```rust
pub fn set_tun_fd(&mut self, tun_fd: i32) {
    launcher.data.tun_fd.write().unwrap().replace(tun_fd);
}
```

Android 运行时行为（`src/launcher.rs:78-110`）：`run_routine_for_android` 每 1 秒
比对 `tun_fd` 是否变化，变了就调 `setup_nic_ctx_for_android` 重建 NIC。

**这与 `VpnService.establish()` 返回的 `ParcelFileDescriptor` 正是同一类对象。**

`config.close_fd_on_drop(false)` 一行尤其关键：它表明
**fd 的所有权归 Android app（VpnService）**，EasyTier 不负责关闭 —— 职责划分正确。

### 3.2 `tun` 也是 EasyTier 的 fork

`Cargo.toml`：`[dependencies.tun] package = "tun-easytier"` v1.1.1，features `["async"]`。
提供 `raw_fd` 与 Android 支持的正是这个 fork，不是上游 rust-tun。

---

## 4. 覆盖边界（据实声明）

| ✓ 已验证 | ✗ 未验证 |
|---|---|
| 源码获取路径可用且合规 | **2.0.3 与 2.6.4 是否协议互通** |
| 工具链三项可用 | `.so` 能否在真机被 `System.loadLibrary` 成功加载 |
| easytier 2.0.3 可编译为 Android `.so` | VpnService 能否建立 tun |
| `.so` 架构/依赖面正确（仅系统库） | 手机虚拟 IP 与派生值是否一致 |
| easytier 自带 Android 通路（源码级） | docker ↔ 手机双向 ping |
| — | `easytier-cli peer list` 能否看到手机 |

**以上右列全部属于 Phase 2，本卡未跑，未做任何推断。**

---

## 5. 失败与成功的据实记录

### 5.1 五次编译失败，无一属于 Android 平台不兼容

| # | 失败信息 | 精确定位 | 性质 | 处理 |
|---|---|---|---|---|
| 1 | `linker 'aarch64-linux-android21-clang' not found` | 我的 shell 里 `$NDK` 为空 | **我自己的**作用域错误 | 显式导出 `NDK`，并在每次编译**前自检 linker 可被找到** |
| 2 | `Could not find protoc` | `build.rs:151` 的 `.unwrap()` **无条件执行**（与目标平台无关） | 构建**宿主**环境缺工具 | 从 Maven Central 取官方 `protoc 25.5` |
| 3 | `Import "google/protobuf/timestamp.proto" was not found` | Maven 的 protoc 是**不带 `include/` 的裸二进制** | 构建宿主环境缺 include | 从官方 `protobuf-java-3.25.5.jar` 取出 11 个 well-known types |
| 4 | `cannot find module or crate parking_lot` | `src/tunnel/mod.rs:20` `pub mod ring;` **无 `#[cfg(feature)]` 门控**，而 `Cargo.toml:175` `parking_lot optional = true`（仅 `smoltcp` 携带，见 `Cargo.toml:410`） | **上游 feature 门控缺陷** | 启用 `smoltcp` 供给 `parking_lot`，**不改源码** |
| 5 | `wireguard or aes-gcm feature must be enabled for encryption` | `src/peers/peer_manager.rs:211` | 上游 feature 约束 | 启用 `aes-gcm`（**纯 Rust**），而非 `wireguard`（会拉 BoringSSL） |

**第 4 条值得单独强调**：它意味着 **easytier 2.0.3 无法用 `--no-default-features` 构建**
—— `ring` 模块总被编译，但其依赖是可选的。这是上游缺陷，不是我们的用法问题。

### 5.2 特征集的选择逻辑（可解释，非试出来的）

| feature | 为什么必须 | 引入 C 构建链？ |
|---|---|---|
| `tun` | 本卡核心，`create_dev_for_android` 依赖 | 否（fork `tun-easytier`，纯 Rust） |
| `smoltcp` | **仅**为满足上游 `ring` 模块的 `parking_lot` 依赖 | 否（纯 Rust） |
| `aes-gcm` | 加密后端（替代 `wireguard`） | 否（纯 Rust） |

⇒ **整条 Android 构建不需要任何 C/C++ 编译链**，NDK 的 clang 仅用于链接。

### 5.3 放弃的方案与原因

| 方案 | 放弃原因 |
|---|---|
| 官方 EasyTier APK 作传输 | 卡片明令；且其 VpnService 只对它自己可见 |
| `adb reverse` 当传输 | 卡片明令；调试后门 + 非虚拟 IP |
| 第三方镜像取源码 | 信任链绕过（约束 11） |
| 用 contents API 取 2.6.4 全量 | 341 请求 ≈ 5.8 小时 @ 59/hr，见 §5.4 |
| 改 easytier 源码适配 Android | **不需要** —— 它自带 Android 通路（§3.1） |
| 启用 `wireguard` feature | 会拉入 BoringSSL（需 cmake + Go），非必要 |
| 用 `openssl` 方案 | T3 已证 `openssl` 命中 0 次 |

### 5.4 P1 成本核算（否定它是**算出来的**）

```console
$ GET /repos/EasyTier/EasyTier/git/trees/v2.6.4?recursive=1
  "truncated": false          ← 整棵树一次取到（1 次请求）
$ 条目总数 897   blob 696   .rs 304   Cargo.toml 10
$ 构建必需文件（.rs + .toml + .lock + .proto）= 341 个
$ x-ratelimit-remaining: 59
⇒ 341 / 59 ≈ 5.8 小时，且易触发 403，无凭据无法提额
```

**结论**：P1 不是「不实用」，是**经量化后不可行**。

### 5.5 上游文档自相矛盾（不影响结论，但如实记录）

crate 内 `README.md` 第 25 行声称「Supports MacOS/Linux/Windows/Android」，
第 223 行却称「For platforms currently unsupported by EasyTier (such as iOS, Android, etc.)」。

**源码证据支持后者更接近实情**（`create_dev_for_android` 等真实实现存在，
但 Android 通路需要外部传入 fd，不像桌面端那样开箱即用）。

---

## 6. ★ 发现的一个真实缺口（**未擅自修复**）

### 6.1 现象

`.gitignore:75` 的 `*.log` 规则**静默吞掉所有 evidence 日志**：

```console
$ git check-ignore -v framework/docs/CARD-ANDROID-NET-001/evidence/T1-smoke-test.log
  .gitignore:75:*.log   framework/docs/CARD-ANDROID-NET-001/evidence/T1-smoke-test.log
```

### 6.2 波及范围：**上一张卡的交付物其实没进仓库**

```console
$ git ls-files framework/docs/CARD-DIST-001/
  framework/docs/CARD-DIST-001/report.md        ← 只有报告

$ ls framework/docs/CARD-DIST-001/evidence/*.log | wc -l
  8                                             ← 8 份日志在磁盘上，但未入库
```

CARD-DIST-001 报告的交付清单里列了 8 份 `evidence/*.log`，
**实际一份都没提交**。我当时用 `ls`（看磁盘）验证交付，
而没有用 `git ls-files`（看仓库），所以没发现。

**这是我的交付验证失误，如实记录。**

### 6.3 为何本卡不擅自修复

| 理由 | 说明 |
|---|---|
| 卡片要求 Phase 1 **不改仓库** | 「Phase 1 是探测，不改仓库」 |
| **R-34 已登记**：`.gitignore` 规则必须精确 | 这正是 R-34 家族的问题域 |
| 修法涉及信任链判断 | 放宽 `*.log` 可能引入「把真的日志（如误落在仓库里的 secret 日志）也纳入版本控制」的风险 |

**建议的修法（待授权）**：加一条精确例外，而非放宽全局规则：

```
!framework/docs/**/evidence/*.log
```

### 6.4 现状

本卡的 20 份 evidence 日志**存在于磁盘**，但**同样不会入库**，
直到 §6.3 的修法获批。报告中所有结论均可由这些日志复现，
但日志本身当前不在版本控制内。

---

## 7. 未做的部分与原因

| # | 未做 | 原因 |
|---|---|---|
| 1 | **Phase 2 全部内容** | 卡片要求 Phase 1 通过后**由你裁决**再进入 |
| 2 | 构建 APK / 安装设备 / VPN 授权 | 同上 |
| 3 | 手机虚拟 IP 一致性验证 | 需 Phase 2 |
| 4 | docker ↔ 手机双向 ping | 需 Phase 2 |
| 5 | `easytier-cli peer list` 观察手机 | 需 Phase 2 |
| 6 | `System.loadLibrary` 真机验证 | 需 Phase 2 |
| 7 | **2.0.3 ↔ 2.6.4 协议互通验证** | 需 Phase 2 真机实测 |
| 8 | 获取 2.6.4 源码 | P0 只提供到 2.0.3；P1 量化后不可行；若互通性失败需走 **P5**（你提供离线 tarball + sha256） |
| 9 | 修改 easytier 源码 | **不需要**（自带 Android 通路） |
| 10 | 任何门禁规则 / 冻结面改动 | 未发现需改的门禁缺口；冻结面一律未动 |
| 11 | `SessionCoordinator` 的 peerNodeId 逻辑 | 卡片明令 |
| 12 | Android 侧重写 `VirtualIpDeriver` | 卡片明令；Phase 2 将走 `//core-session` 依赖 |
| 13 | 引入 Bouncy Castle / Conscrypt | 卡片明令 |
| 14 | 修复 `.gitignore` 的 `*.log` | 见 §6.3，待授权 |

---

## 8. 下一步建议

| # | 建议 | 理由 |
|---|---|---|
| 1 | **授权进入 Phase 2** | Phase 1 三项全过，前置条件已满足 |
| 2 | **优先实测 2.0.3 ↔ 2.6.4 互通性** | 本卡最大未解风险。若不通，需你提供 2.6.4 离线源码（P5） |
| 3 | 授权修 `.gitignore` 的 `*.log` | 否则本卡与 CARD-DIST-001 的证据日志都无法入库（§6） |
| 4 | 把上游 feature 门控缺陷（`ring`/`parking_lot`）**反馈给 EasyTier** | §5.1 第 4 条，真实缺陷；我们用 `smoltcp` 绕过但根因在上游 |
| 5 | Phase 2 用 **`.so` + JNI + VpnService**，不改 easytier 源码 | §3.1 已证可行 |
| 6 | Phase 2 注意 **VpnService 需用户一次性授权** | 应用层正常权限，与 root 无关；卡片特别提醒 §5 |
| 7 | 保留 `aes-gcm` 而非 `wireguard` | 省掉整条 BoringSSL C 构建链（§5.2） |

---

## 9. Phase 2 方案要点（待授权，细节待展开）

1. **构建**：复用本卡已验证的构建脚本（NDK r27 + `tun,smoltcp,aes-gcm` + `cdylib`），
   额外加一个 JNI 入口层（`extern "C"` 导出 `launcher_start` / `set_tun_fd` / `stop`）。
2. **VpnService**：`DscVpnService : VpnService`，
   `Builder().addAddress(derivedIp).addRoute("10.144.144.0/24").establish()`
   取得 tun fd，`dup` 后经 JNI 传给 native。
3. **虚拟 IP 单一真源**：`VirtualIpDeriver.derive(node_id)`（走 `//core-session`，不重写），
   同一值**同时**喂给 `VpnService.addAddress` 与 easytier 的 `ipv4` 配置 —— 两边必须一致。
4. **node_id 来源**：`AndroidIdentityProvider`（PROJECT-001P 已验证跨重启稳定），本卡不重新实现。
5. **真机验证**：按卡片四项（地址一致性、双向 ping、`peer list`、脱敏 logcat），
   并与 CARD-DIST-001 的 3 节点对接。

---

## 10. 证据文件清单

全部位于 `framework/docs/CARD-ANDROID-NET-001/evidence/`：

| 文件 | 内容 |
|---|---|
| `P0-crates-io.log` | crates.io 可达性（API 403 实为缺 UA）；CDN `static.crates.io` **200** |
| `P0b-crates-index.log` | 带 UA 重试；稀疏索引按名称长度分路径直查；`libc` 对照组 |
| `P0c-crate-contents.log` | 版本清单；`.crate` 下载与 sha256；解包内容（135 文件 / 106 `.rs`） |
| `P0d-crate-standalone.log` | 无 workspace、无兄弟 `path` 依赖（可独立构建的关键证据） |
| `P0e-deps-tls.log` | 依赖全景；TLS/平台相关；`build.rs`；Android 专用代码位置 |
| `P0f-version-compat.log` | 版本常量与协议版本检索 |
| `P1-P4-other-paths.log` | P1–P4 逐条实测 |
| `P1b-api-cost.log` | contents API 取 2.6.4 全量的**成本核算**（341 文件 / 5.8 小时） |
| `TC1-rustup.log` | 工具链 ①（并记录 001R 基线已失效） |
| `TC2-android-target.log` | 工具链 ② |
| `TC3a-ndk-discovery.log` | NDK 清单解析（不猜 URL）+ 版本选择理由 |
| `TC3b-ndk-install.log` | 工具链 ③；clang 版本与 sysroot |
| `T3-static-analysis.log` | T3.1 二进制静态分析 + UPX 加壳判定 |
| `T3b-tls-backend.log` | T3.2 TLS 后端判定（每条附命令与原始输出） |
| `T1-smoke-test.log` | T1 冒烟测试 |
| `T2-easytier-build.log` | T2 实际编译（含 5 次失败的最终态） |
| `T2b-protoc.log` | 构建期宿主工具 `protoc` 的获取与校验 |
| `T2c-wkt-protos.log` | protobuf well-known types 的补齐 |
| `T2d-cdylib.log` | cdylib 产出 |
| `T3e-so-verification.log` | `.so` 核验（架构 / 依赖面 / PIC / 符号） |

---

## 11. 诚实性声明

- **未伪造任何编译成功**：5 次失败全部记录了精确错误与定位
- **未声称 2.0.3 可与 2.6.4 互通**：未验证，明示为未解风险
- **未使用任何第三方镜像取源码**：P0 为 crates.io 官方 registry；P1–P4 均未用于取源码
- **未修改本仓库任何源码、ADR、契约、门禁规则或 freeze.lock**
- **未新增门禁规则**：未发现需新增的缺口
- **未修改 easytier 上游源码**：`cdylib` 改动只在我们自己的 `/tmp` 构建树
- **未 root、未使用 `--privileged`、未使用官方 APK、未使用 `adb reverse`**
- **未使用 Bouncy Castle / Conscrypt**
- **未把 Phase 2 的任何内容写成已完成**：真机相关项全部标为未验证
- **主动报告了 `.gitignore` 缺口**，包括它已使 CARD-DIST-001 的证据日志未入库这一由我造成的失误
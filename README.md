# DisSleepyCat

**面向去中心化、隐私优先应用的 Kotlin Multiplatform 框架。**

> A Kotlin Multiplatform framework for decentralized, privacy-first applications — frozen contracts, peer nodes, and an EasyTier network layer.

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-7F52FF.svg)](https://kotlinlang.org/docs/multiplatform.html)
[![Platforms](https://img.shields.io/badge/platforms-Android%20%7C%20Wasm%20%7C%20JVM-2E7D32.svg)](#仓库结构)

DisSleepyCat 把身份、信任链、采集管道、网络和模块边界写成**可冻结、可校验的契约**，
再在这些边界内实现业务模块。Android 端只做薄前端；每个安装同时是服务端节点；
设备之间通过 EasyTier 组成对等网络。

## 当前状态

框架冻结基线、12 个 proto 契约、Android 薄前端、EasyTier 接入、服务端节点骨架和门禁流水线已经落地。
**生物特征推理、匹配与模板生成算法，以及模块宿主运行时尚未实现。**

> 当前阶段是框架与端到端骨架，不是可日常使用的成品 App。
> 范围边界见 [PROJECT-000](framework/docs/PROJECT-000/README.md) 的 Negative scope。

## 核心设计

| 约束 | 落地方式 |
|---|---|
| **契约先行** | `proto/` 下 12 个契约；破坏性变更必须开新 major 包并保留并行迁移窗口 |
| **薄前端** | Android 只做显示、交互、采集、权限、前台服务；不做端侧推理或账户写 |
| **单向管道** | 采集 → 传输 → 服务端推理 → 生物模板 → 账户；不可跳级 |
| **对等节点** | 每个安装都是服务端节点；能力所有权由见证账本（witness ledger）仲裁 |
| **唯一网络底座** | EasyTier：`10.144.144.0/24`、mTLS、加密隧道、NAT 穿透、禁止默认 secret |
| **不可撤销账户** | 每人唯一，契约中不存在删除、撤销或重注册 RPC；注册阈值高且冻结 |
| **模块分级** | L0 无账户 / L1 降级 / L2 需账户 / L2+ 需实时验证 |
| **缺席即契约** | 契约里没有的能力，就没有调用路径，也不需要在文档里写“请勿调用” |

## 仓库结构

| 路径 | 作用 |
|---|---|
| `app/androidApp` | Android 薄前端：Compose 表面、权限时序、采集/前台服务、EasyTier VPN、Keystore 身份 |
| `app/frontend-core` | 设备无关的前端决策内核：采集状态机、宿主策略、身份策略（可在 JVM 单测） |
| `app/shared` | Compose Multiplatform 共享 UI |
| `app/webApp` | Kotlin/Wasm Web 端 |
| `core` | 跨平台共享核心（当前只有少量共享代码） |
| `core-session` | 会话状态机、握手、TLS exporter、wire codec、安全核心（JVM + Android） |
| `server` | Ktor 节点：账户解析、能力注册、账本、mTLS、被动编排、注册状态机 |
| `proto/` | 12 个冻结契约（framework / account / capture / dialog / module / …） |
| `framework/` | ADR、冻结清单、风险登记、任务卡与门禁 |
| `modules/registry/` | 模块注册与准入规则（运行时归 PROJECT-010） |
| `network/easytier/` | 多节点拓扑脚本与参数冻结 |
| `tools/gate/` | 门禁流水线与 CI 入口 |

## 快速开始

### 环境

- JDK 17+（CI 镜像使用 OpenJDK 17；Kotlin Toolchain 也可自举 JDK 25）
- Android SDK ——仅 Android 目标需要（minSdk 29，targetSdk 34）
- `protoc` libprotoc 36.2 与 `buf` 1.73.0 ——仅门禁需要，也可用 `DSC_PROTOC` / `DSC_BUF` 指定
- 首次构建需要网络下载 Kotlin Toolchain

### 构建与运行

```bash
./kotlin build
./kotlin test

./kotlin run -m androidApp   # 需要已连接的设备或模拟器
./kotlin run -m webApp
./kotlin run -m server
```

### 门禁

```bash
./tools/gate/ci-entry.sh             # 4 阶段合并门
./tools/gate/ci-entry.sh --with-self # 额外运行注入式自检
```

`ci-entry.sh` 只以退出码表达结果：`0` 通过，非 `0` 阻断；不提供跳过开关。
缺少冻结工具链时 fail-closed。

## 安全与隐私边界

- 设备身份密钥优先使用 **StrongBox**；不可用时回退到 TEE/Keystore，并显式记录保证等级。私钥不出安全域。
- 冻结清单明确禁止把 **MAC 地址、Android ID、设备序列号** 作为标识。
- 明文帧不落盘、不上线；采集端只允许 `TRANSMIT` 或 `DROP`。
- `android:allowBackup="false"`，关闭云备份与设备迁移。
- 账户契约没有删除、撤销、重注册 RPC；账户永久不可撤销。
- Android 权限仅覆盖摄像头、麦克风、网络、前台服务、通知和 VPN；首启一次性告知，之后不追问。

## 质量门禁

- `tools/gate/gate.sh`：12 组门禁、约 290 条断言（见 [`.github/workflows/gates.yml`](.github/workflows/gates.yml)）。
- `tools/gate/ci-entry.sh`：4 阶段——门禁全量、注入式自检、R-10 Python fixture 预言机、Kotlin 跨语言验证 + Android 外壳编译。
- 冻结文件由 [`framework/freeze/freeze.lock`](framework/freeze/freeze.lock) 做 SHA-256 锁定；改动需要 `FROZEN-CHANGE` 记录和 ARCH 签署。
- CI 不提供 `continue-on-error`、`|| true` 或跳过开关；环境不满足时直接失败，而不是“跳过当通过”。

## 文档

- [框架冻结基线（PROJECT-000）](framework/docs/PROJECT-000/README.md) — 边界、模块分级、拓扑、任务卡、风险与门禁
- [ADR 索引](framework/docs/adr/README.md) — 已签署与待决策的架构决策
- [冻结清单](framework/freeze/FROZEN-FRAMEWORK.yaml) — 不可变轴 / 可扩展轴
- [EasyTier 参数冻结](network/easytier/easytier.frozen.params.yaml)
- [第三方声明](THIRD_PARTY_NOTICES.md)

## 参与

- Bug 与功能建议：使用仓库的 Issue 模板
- 设计讨论：GitHub Discussions
- 公开 Issue 中不要包含密钥、账户数据、原始采集帧或其他敏感材料

## 许可证

- 本仓库中由本项目编写的源代码：**Apache License 2.0**，全文见 [`LICENSE`](LICENSE)。
- `app/androidApp/jniLibs/{arm64-v8a,x86_64}/libdscnet.so` 内嵌 **EasyTier 2.0.3**，按 **LGPL-3.0** 分发；许可证文本见 [`LICENSES/LGPL-3.0.txt`](LICENSES/LGPL-3.0.txt)，源码与重链接说明见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。
- 其他第三方组件与数据集遵循各自许可证。

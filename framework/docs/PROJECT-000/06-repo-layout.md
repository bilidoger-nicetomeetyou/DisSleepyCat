# 文件树与仓库结构

> 现状：Kotlin Multiplatform（Kotlin Toolchain）monorepo，已存在 `app/androidApp`、`app/shared`、`app/webApp`、`core`、`server`。
> 目标结构：在不破坏现有模块的前提下，引入 `proto/`（契约）、`framework/`（冻结面文档与清单）、`modules/`（业务模块，可增减）、`network/`、`tools/`。

---

## 1. 目标结构

```
DisSleepyCat/
├── project.yaml                     # Kotlin Toolchain 模块清单（改需 PROJECT-001/002）
├── libs.versions.toml
├── README.md
│
├── proto/                           # ★ 接口契约（冻结面 F-13/F-14）
│   ├── framework/v1/framework.proto                 # 主契约：Meta/ApiVersion/CryptoProof/FrameworkService
│   ├── onboarding/v1/onboarding.proto
│   ├── capture/v1/capture.proto
│   ├── auto_register/v1/auto_register.proto
│   ├── account/v1/account.proto
│   ├── account_state/v1/account_state.proto
│   ├── identification/v1/identification.proto
│   ├── dialog/v1/dialog.proto
│   ├── module/v1/module.proto
│   ├── node_capability/v1/node_capability.proto
│   ├── storage/v1/storage.proto
│   └── passive/v1/passive.proto
│   # 未来: <domain>/v2/… 仅当冻结面破坏性变更时新建，旧包保留（ADR-010 R4）
│
├── framework/
│   ├── docs/
│   │   ├── PROJECT-000/
│   │   │   ├── README.md                    # 执行摘要 + 12 约束矩阵
│   │   │   ├── 01-framework-boundary.md     # 固定框架边界（不可变/可扩展/冻结方式）
│   │   │   ├── 02-module-grading.md         # 模块分级与 account_req 映射
│   │   │   ├── 03-easytier-topology.md      # EasyTier 拓扑与验证
│   │   │   ├── 04-task-cards.md             # 任务卡 PROJECT-001…016
│   │   │   ├── 05-risk-and-gates.md         # 风险登记册 + 门禁清单
│   │   │   └── 06-repo-layout.md            # 本文件
│   │   └── adr/
│   │       ├── README.md                    # ADR 索引与状态
│   │       └── ADR-001..010-*.md
│   └── freeze/
│       ├── FROZEN-FRAMEWORK.yaml           # 冻结轴 / 可扩展轴（机器可读）
│       └── freeze.lock                     # sha256 锁定（工具生成）
│
├── modules/                         # ★ 业务模块（可增减，L2 受约束扩展）
│   ├── registry/                     # 模块宿主运行时 + 沙箱（PROJECT-010）
│   └── <module_id>/                  # 每个业务模块一个目录，含签名 manifest
│       ├── module.yaml
│       └── manifest.signed.json       # ModuleManifest 签名产物
│
├── network/
│   └── easytier/
│       ├── easytier.frozen.params.yaml       # ★ 参数冻结唯一来源
│       ├── verify-topology.sh                # T1/T2/T3 拓扑验证
│       └── deploy.example.env                # 只含占位符；禁止真实 secret
│
├── tools/
│   ├── contract/                     # PROJECT-001: compile/generate/compat
│   ├── freeze/verify-freeze.sh       # PROJECT-016: 哈希校验
│   ├── gate/gate.sh + gate-*.sh      # PROJECT-016: 12 组门禁
│   └── e2e/dryrun.sh                # PROJECT-015: 无账户干跑
│
├── app/
│   ├── androidApp/                   # 薄前端：显示/交互/采集/权限/前台服务
│   ├── shared/                       # 共享 UI + 契约编解码（不含业务逻辑）
│   └── webApp/                       # 运维控制台（Wasm）
│
├── core/                             # 无业务的中立工具（不得含生物推理）
└── server/                           # 节点服务端运行时（Ktor）
```

---

## 2. 分层规则（目录即边界）

| 目录 | 允许 | 禁止 |
|---|---|---|
| `proto/` | 契约定义 + `reserved` | 生成产物；手写 `.kt` |
| `framework/freeze/` | 冻结清单 + 哈希 | 任何可自动改写的文件 |
| `framework/docs/` | ADR / 边界 / 分级 / 拓扑 / 任务 / 风险 | 实现方案文档（会漂移） |
| `modules/<id>/` | 业务逻辑 + 签名 manifest | 冻结面修改；直写账本；模态 UI；非 EasyTier 网络 |
| `app/androidApp/` | 显示/交互/采集/权限/前台服务 | 生物推理、账户判断、模态弹窗、帧落盘 |
| `app/shared/` | Compose UI、契约编解码、mTLS 通道 | 业务判定逻辑；账户状态分支 |
| `server/` | 节点运行时：所有服务端逻辑 | 明文密钥；默认 secret；账户删除路径 |
| `network/easytier/` | 参数冻结 + 拓扑验证 | 真实 secret；硬编码参数绕过冻结文件 |
| `tools/` | 门禁与生成脚本 | 自我豁免；默认 secret 常量 |

---

## 3. 建议的 `project.yaml` 变更（PROJECT-001/002 执行，本阶段不改）

```yaml
modules:
  - //app/androidApp      # 现: app/androidApp
  - //app/shared
  - //app/webApp
  - //core
  - //server
  # 待增（需 PROJECT-001 先落地 proto 生成）:
  # - //proto-gen          # 生成的 Kotlin 类型
  # - //modules/registry   # 模块宿主
```

> 本阶段**不修改** `project.yaml`：新模块未落地前加入会导致构建失败。

---

## 4. 命名约定

| 类型 | 约定 | 例 |
|---|---|---|
| proto 包 | `dsf.<domain>.v<major>` | `dsf.account.v1` |
| proto 文件 | `<domain>.proto`，与目录同名 | `account/account.proto` |
| proto 版本 | **major in package name**，不用文件内版本字段 | — |
| 目录 | 小写 + 下划线 | `node_capability/` |
| 任务卡 | `PROJECT-NNN` | `PROJECT-008` |
| ADR | `ADR-NNN-短横线标题` | `ADR-006-account-uniqueness.md` |
| 门禁 | `GATE-NN` / `gate-<kebab>.sh` | `GATE-07` |
| 风险 | `R-NN` | `R-10` |
| 冻结项 | `F-NN` | `F-04` |
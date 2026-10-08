# ADR-010 模块加载机制

| 字段 | 值 |
|---|---|
| 状态 | **ACCEPTED**| `module.proto`, `node_capability.proto`, 宿主运行时, `modules/**` |
| 冻结面 | F-13, F-14, F-20 |
| 门禁 | GATE-09 |

## 背景

约束 6：模块加载机制固定为 `ModuleManifest` + `ModuleRegistry`，模块可增减，接口冻结。这三个要求看似冲突——"接口冻结"要求稳定，"模块可增减"要求灵活。解法是把**接口**冻结，把**实现**开放：模块是可替换的，但模块所绑定的契约面不可变。

## 决策（冻结条款）

### 10.1 ModuleManifest（准入凭证）

1. **manifest 是进入框架的唯一入口**。没有 manifest 的代码不执行。
2. 必需字段（缺一即拒绝）：`module_id`、`version`、`framework_api`、`kind`、`account_req`、`entrypoint`、`artifact_digest`、`publisher_key_id`、`signature`、`canonicalization`、`manifest_schema_version`。
3. **签名**：`signature` 是 Ed25519 对 manifest 规范字节的签名（`canonicalization = "deterministic-v1"`，签名时排除 `signature` 字段本身）。校验时机：**注册时 + 每次加载时**（防止 TOCTOU）。
4. **API 窗口**：`framework_api` 必须落在 `[FrameworkMinApi, FrameworkMaxApi]`。窗口外的模块**拒绝，不兼容化**（不反射式改写、不忽略字段）。
5. **`module_id` 反向 DNS 命名，且移除后永不复用**（避免旧签名 artifact 被新模块冒用）。
6. `entrypoint` 是宿主可解析的描述符，不是模块自定义的加载指令（防止模块指定任意加载路径）。
7. `account_req` 注册后对该 `module_id + version` **不可变**（ADR-009 M4）。

### 10.2 ModuleRegistry（运行时可达性）

1. Registry 是**运行时权威**：模块"存在"以 registry 为准，不以文件系统/类路径为准。
2. 状态机：`MODULE_REGISTERED → MODULE_ACTIVE`，或 `MODULE_INACTIVE`（前置条件缺失）/ `MODULE_REJECTED`（签名/API/重复问题）。
3. Registry 本身是分布式状态：注册/注销记录进 append-only ledger（`storage.proto`，`STORE_MODULE`），节点间通过 `WatchModuleRegistry` 增量同步。
4. 拒绝原因以非模态方式呈现（`refusal_reasons` → host 渲染 chip）。
5. 注销是**可审计的移除**：移除模块不删除其产生的账本/模板数据（那些属于数据，不属于模块）。
6. Registry 有 `registry_version`，客户端据此判断本地视图新鲜度。

### 10.3 加载与执行约束

1. 模块在**沙箱化的宿主**内执行：只能通过冻结契约接口通信，不能反射宿主内部、不能直接访问宿主数据库、不能开自己的监听端口。
2. 模块的网络访问经宿主代理，受 ADR-004 约束（只能走 `10.144.144.0/24`，无 exit node）。
3. 模块不得声明或触发模态提示；只能通过 `ModalityHint` 请求，由 host 渲染（ADR-009）。
4. 模块不得直接写账户账本；只能通过契约 + 框架策略引擎签发的 `WriteAuthorization`（ADR-006）。
5. 模块版本共存：`ListModules` 支持多版本并存，由 host 选择（依赖解析 `dependencies[].min_version`）。

### 10.4 接口冻结规则（F-13）

| 变更类型 | 允许 | 版本动作 |
|---|---|---|
| 新增 message 字段 / 新增 rpc / 新增 enum 值 | 允许 | `framework_api.minor` +1 |
| 新增 message / 新增 service | 允许 | `minor` +1 |
| 改字段号、删字段、改类型、收紧语义 | 禁止 | 必须 `major` +1 → `v2` 并行包 |
| 改 service 方法签名 | 禁止 | 同上 |
| 改包名 | 禁止 | 同上 |
| 删除 RPC（"不再需要"） | 禁止 | 保留为 deprecated，字段号进 `reserved` |

1. `minor` 与 `major` 均在 `framework.proto.ApiVersion` 中，由 `Handshake` 协商。
2. **并行迁移窗口**：新 major 上线后，旧 major 至少保留一个完整发布周期，旧 major 只读不删。
3. 模块的 `framework_api` 落在窗口内即可运行，不做适配层重写。

## 理由

- **签名 + 加载时复验** 消除 TOCTOU：如果只在注册时验签名，模块文件可在验后被替换。
- **拒绝而非兼容化**：自动兼容化（反射填字段）会掩盖不兼容，让安全问题延后暴露在运行时。
- **`module_id` 不复用** 是签名体系的基本要求，否则旧 artifact 的有效签名会被接受。
- **接口冻结、实现开放**：把 `proto/` 冻结、把 `modules/` 开放，就同时满足"固定机制"与"模块可增减"。
- **模块无权写账本/弹模态**：模块是第三方代码，必须假设其可能恶意或疏忽。

## 替代方案（被拒）

| 方案 | 拒绝原因 |
|---|---|
| **类路径硬编码 + 编译期发现** | 模块无法增删（不装进 APK 就要发版），违反约束 6。 |
| **动态 dex/jar 下发，无签名** | 任意代码执行；不可审计。 |
| **签名只在安装时校验** | TOCTOU；验后替换可绕过。 |
| **自动兼容化旧模块（反射适配层）** | 掩盖不兼容；语义漂移难审计。 |
| **模块 ID 可复用** | 旧签名 artifact 冒用新模块身份。 |
| **模块直接访问宿主数据库** | 绕过 ADR-002/006 的写入授权路径。 |
| **模块自带 UI 页面并可自行弹窗** | 模态弹窗无法被框架门禁控制。 |
| **模块自带网络栈（不走 EasyTier）** | 破坏唯一网络底座（F-10）。 |
| **删除旧 major 包"保持整洁"** | 破坏模块可用性；违反 R4 并行迁移要求。 |
| **插件市场/远程仓库自动安装** | 引入不可控来源；且"自动"安装与无感原则混在一起难以审计。 |

## 影响

**正面**
- 模块可独立发版、增删，不动框架与前端。
- 准入可审计（谁发布、什么签名、什么 API 版本）。
- 接口稳定使模块与框架可独立演进。

**负面 / 代价**
- 沙箱化宿主是实打实的工作量（隔离、资源限制、故障隔离）。
- 签名与信任根管理（`publisher_key_id` 的准入与轮换）需要单独机制（预留 ADR-013）。
- API 窗口需要版本策略纪律，多 major 并存期间要维护多套。
- 模块不能自弹窗 → 模块 UI 自由度受限，需要 host 提供受控的表面能力集。

**风险**
- 沙箱逃逸 → 单一恶意模块即可突破 ADR-001/005。需把沙箱作为独立里程碑并做渗透测试（R-12）。
- 签名密钥泄露 → 需 key revocation（注意：**只吊销发布者密钥，不吊销账户**，保持 ADR-006 的不可撤销性）→ ADR-013。
- 多版本共存导致模块间隐式耦合（用了旧 API 行为）→ 需要兼容性测试矩阵（R-13）。

## 冻结与验证

- 冻结面：F-13（接口冻结规则）、F-14（准入与签名）、F-20（`ModuleService` 中无批量执行/无自定义加载路径）。
- 验证：
  - `tools/gate/gate-module-signature.sh`：manifest 签名校验 + 加载时复验；未签名/签名无效即 fail。
  - `tools/gate/gate-module-api-window.sh`：注册 `framework_api` 必须落在冻结窗口。
  - `tools/gate/gate-no-classpath-discovery.sh`：扫描宿主启动路径，禁止反射扫描/目录遍历发现模块。
  - `tools/gate/gate-contract-compat.sh`：proto 兼容性检查（新增允许，破坏性拒绝），对应 R1–R4。
  - 兼容性矩阵：`scripts/contract/compat-matrix.sh` 在两个 `framework_api` 版本上跑同一套模块。

## 关联

ADR-001 · ADR-003 · ADR-009 · ADR-013（预留）· 任务卡 PROJECT-010

---

## 签署记录（PROJECT-001B）

| 角色 | 代号 | 结论 | 日期 |
|---|---|---|---|
| ARCH | ARCH-001 | **APPROVE** | 2026-10-08 |
| SEC | SEC-001 | **APPROVE** | 2026-10-08 |

- **覆盖冻结面**：F-13, F-14, F-20
- **SEC 安全审查证据**：GATE-09(26)+GATE-11(14) 双验签/API窗口/契约兼容
- **状态**：DRAFT → **ACCEPTED**（2026-10-08）

**签署效力**：本 ADR 自签署起进入冻结区。
修改必须新增 ADR 替代本 ADR，并将本 ADR 标记 `SUPERSEDED`；**不得直接编辑决策段**。
计数器签名（人类安全负责人）见 `framework/docs/PROJECT-001B/03-risk-and-gates.md` §7 治理追踪项 G-01。

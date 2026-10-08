# 固定框架边界（Framework Boundary）

> 适用范围：`framework/` 与 `proto/` 下的一切产物。
> 本文的"冻结"指**语义不可变**，不是"文件不可改"。文件可改，语义不可改。

---

## 1. 三层边界模型

```
┌──────────────────────────────────────────────────────────────┐
│  L3  业务面（可自由增减，框架不感知具体业务）                    │
│      modules/*  —— 任意 ModuleManifest + 签名即可装卸            │
├──────────────────────────────────────────────────────────────┤
│  L2  扩展面（受约束扩展：必须声明、必须签名、必须过门禁）          │
│      ① 业务模块        ② 能力（capability）注册                  │
│      ③ 存储后端实现    ④ 推理/策略插件（须在冻结算法套件内）        │
│      ⑤ UI 表面（受 ModuleKind + account_req 约束）              │
├──────────────────────────────────────────────────────────────┤
│  L1  冻结面（不可变语义；变更需新 major + 并行迁移 + ARCH 签署）   │
│      ① 信任链与设备身份    ② 账户唯一性与派生函数                 │
│      ③ 账户不可撤销性      ④ 管道级序与不可跳级                   │
│      ⑤ 网络参数与网段      ⑥ 模块分级刻度与 account_req 语义      │
│      ⑦ proto 契约面（字段号 / 包名 / 服务语义）                  │
│      ⑧ 缺席即契约（不存在即禁止）                                │
└──────────────────────────────────────────────────────────────┘
```

---

## 2. 冻结面清单（不可变）

| ID | 冻结对象 | 冻结内容 | 依据 |
|---|---|---|---|
| F-01 | 设备身份 | TEE/StrongBox 生成的不可导出密钥；`node_id` 由密钥派生；禁止使用 MAC/AndroidID/序列号 | ADR-005 |
| F-02 | 信任链 | Attestation 链结构、`key-attestation-v1` 格式、`ES256`/`Ed25519` 算法集合、TLS exporter 通道绑定 | ADR-005 |
| F-03 | 防重放 | `ts ± 60s` 时间窗、`nonce ≥ 16B`、设备单调计数器、服务端滑动窗口缓存 | ADR-005 |
| F-04 | 账户派生 | `account_id = b64url(HMAC-SHA256(K_fw, canonical_template_digest))[0..16]` | ADR-006 |
| F-05 | 账户不可撤销 | 状态机中 `REVOKED`/`DELETED` 永久 `reserved 100 to 199`；契约无删除 RPC | ADR-006 |
| F-06 | 账户不可重注册 | 写入仅为按 `account_id` 的幂等 upsert；无 Create；身份分叉不可能 | ADR-006 |
| F-07 | 硬件不绑定 | `node_id` 仅出现在审计字段；模板/账户结构无硬件字段 | ADR-005 / ADR-006 |
| F-08 | 管道级序 | 采集→传输→推理→模板→账户，单向、不可跳级、trace 贯通 | ADR-002 |
| F-09 | 帧不可明文落盘 | 采集帧仅以 AEAD 密文过网；设备端无明文写路径 | ADR-002 / ADR-001 |
| F-10 | 网络底座 | 仅 EasyTier；`10.144.144.0/24`；mTLS 强制；加密隧道强制；禁用默认 network-secret | ADR-004 |
| F-11 | 网络参数 | 见 `network/easytier/easytier.frozen.params.yaml` 全部键值 | ADR-004 |
| F-12 | 模块分级刻度 | `AccountReq` 四值语义 + 数值序（0..3）；`ModuleKind` 五值 | ADR-009 / ADR-010 |
| F-13 | 模块接口冻结 | `framework_api` 主版本不变；破坏性变更走 v2 并行包 | ADR-010 |
| F-14 | 模块准入 | 必须签名 manifest；`reserved` 字段号不可复用；确定性序列化 | ADR-010 |
| F-15 | 对话交叉验证 | 五因子集合、`max_rounds = 3`、挑战 nonce 绑定、逐轮单因子 | ADR-007 |
| F-16 | 无模态原则 | 受限提示仅允许 `chip`/`banner`/`inline_status` 三种非模态表面 | ADR-009 |
| F-17 | 账户非门槛 | `EvaluateRequirement` 永不返回阻断用户的结论；降级自动且静默 | ADR-009 |
| F-18 | 一次性告知 | 首启告知文档由服务端签名下发；之后禁止任何再提示 | ADR-008 |
| F-19 | 存储语义 | 仅 append-only + witness(≥2) + Merkle；无 update/delete/truncate/tombstone | ADR-006 / ADR-005 |
| F-20 | 缺席即契约 | 8 处刻意的 RPC/字段空缺（见 §5） | 全部 ADR |

---

## 3. 可扩展面清单（受约束扩展）

| ID | 扩展点 | 准入条件 | 门禁 |
|---|---|---|---|
| E-01 | 业务模块 | 签名 manifest + `framework_api` 在兼容窗内 + 声明 `account_req` | GATE-09 |
| E-02 | 能力（capability） | `capability_id` 全局唯一；所有权冲突走 witness 仲裁 | GATE-08 |
| E-03 | 存储后端 | 仅替换 append/witness/Merkle 的**实现**；语义不得偏离 F-19 | GATE-02 |
| E-04 | 推理策略插件 | 只能在冻结算法套件与冻结阈值语义内替换；阈值变更需 POLICY 记录 | GATE-06 |
| E-05 | UI 表面 | 以 `ModuleKind.KIND_UI_SURFACE` 声明；受限提示只能走 `ModalityHint` | GATE-07 |
| E-06 | 提示本地化 | 只能通过 `Reason.localized_template_id` 引用冻结文案表；禁止自由文本 | GATE-07 |
| E-07 | 本地化语言 | 新增 locale 需签署对应 `OnboardingNotice` | GATE-07 |
| E-08 | 节点数量 | 节点数可增；网段容量固定（.2 – .254） | GATE-03 |

**扩展面禁止事项**：任何扩展都不得引入新的账户状态、新增账户写路径、新增模态表面、新增非 EasyTier 网络路径、新增客户端生物决策逻辑。

---

## 4. 冻结方式（Enforcement）

### 4.1 L1 契约层
- proto 字段删除必须写入 `reserved`；字段号永不复用、永不重编号。
- 破坏性语义变更必须新建 `dsf.<domain>.v2` 包并行服务，旧包只读不删。
- `freeze.lock` 记录 `proto/**` 与冻结清单的 sha256。

### 4.2 L2 哈希层
```
framework/freeze/freeze.lock          # <sha256>  <相对路径>
framework/freeze/FROZEN-FRAMEWORK.yaml # 冻结轴与可扩展轴的机器可读声明
```
`tools/freeze/verify-freeze.sh` 在 CI 与本地均可运行，不一致即失败。

### 4.3 L3 流程层
改动 `proto/**` 或 `FROZEN-FRAMEWORK.yaml` 的 PR 必须：
1. 附 `FROZEN-CHANGE` 记录（语义差异、影响面、迁移窗口）；
2. 由 ARCH + SEC 双签；
3. 通过 `tools/gate/gate-contract.sh` 的兼容性检查。

### 4.4 门禁总览
```
GATE-01  信任链算法集合与 attestation 格式检查
GATE-02  append-only / 无删除路径 检查
GATE-03  EasyTier 参数与网段一致性检查
GATE-04  禁止默认 network-secret 检查
GATE-05  前端 allowlist 静态扫描（前端不得出现业务逻辑/生物决策）
GATE-06  管道级序与 trace 贯通检查
GATE-07  非模态 + 非枚举 + 非打断 检查
GATE-08  节点能力唯一所有权检查
GATE-09  模块签名与 API 窗口检查
GATE-10  account_req 分级映射一致性检查
GATE-11  proto 契约兼容性 / reserved 完整性检查
GATE-12  freeze.lock 哈希一致性检查
```

---

## 5. 缺席即契约（Negative Contract）

以下空缺是**刻意的**，任何补全都是冻结破坏：

| 契约 | 刻意不存在 | 理由 |
|---|---|---|
| `account.proto` | Create / Delete / Revoke / Unlink / Reset | F-05, F-06 |
| `auto_register.proto` | Register / Commit / Promote（客户端可调用） | 注册推进只能服务端权威 |
| `storage.proto` | Update / Delete / Truncate / Tombstone / Compact | F-19 |
| `dialog.proto` | ShowDialog / PromptUser / RequireModal | F-16 |
| `account_state.proto` | SetState / ForceState（客户端可调用） | F-17 |
| `identification.proto` | Top1Fallback（不确定时静默取 top-1） | F-15 |
| `passive.proto` | 任何中断类 RPC（Notify / Interrupt / Lock） | F-16 |
| `onboarding.proto` | RePromptPermission / ShowConsentDialog | F-18 |

判断标准：**如果一个 RPC 的存在会让"绕过安全框架"变得可能，它就不该存在。**

---

## 6. 前端能力 allowlist / denylist（ADR-001 的可执行形式）

**allowlist（前端只允许这些）**

| 能力 | 具体形态 | 允许的实现位置 |
|---|---|---|
| 显示 | Compose 渲染非模态表面 | `app/shared`, `app/androidApp` |
| 交互 | 接收用户手势，转为契约调用 | 同上 |
| 采集 | Camera/Audio/IMU 传感器读取 + 帧加密 | `app/androidApp`（前台服务内） |
| 权限 | 一次性申请与上报结果 | `app/androidApp` |
| 前台服务 | 生命周期、通知、非模态状态指示 | `app/androidApp` |
| 传输 | mTLS 通道、契约编解码、帧序列化 | `app/shared` |
| 密封件搬运 | 转发 `SealedBlob` 不透明字节 | `app/shared` |

**denylist（前端出现即门禁失败）**

- 任何嵌入/相似度/模板比对代码（含依赖引入：TFLite/ONNX/face-sdk/声纹库）。
- 任何持有明文 DEK、KEK、network-secret 的字段或常量。
- 任何账户写操作调用（`Append` 带 `STORE_ACCOUNT_LEDGE`）。
- 任何模态组件：`AlertDialog`、`Dialog(`、`startActivity` 抢占、`SYSTEM_ALERT_WINDOW`、`setUrgentNotification`。
- 任何磁盘写帧路径（`FileOutputStream`/`MediaStore` 落在采集路径）。
- 任何硬编码的 `account_id` 判断或 `AccountReq` 自行判定。

**denylist 的静态扫描**：GATE-05，命中即 fail，不允许 warning 豁免。
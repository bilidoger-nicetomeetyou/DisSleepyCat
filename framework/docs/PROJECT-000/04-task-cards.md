# 任务卡拆分 — 下一阶段（PROJECT-001 … PROJECT-016）

> 规则：每张卡**可独立分配给一个 Agent**。卡内不含业务实现方案，只含必须满足的接口、安全要求、验收标准与测试命令。
> 通用禁止事项（适用于所有卡）：不写绕过安全框架的代码；不引入第二网络底座；不实现账户删除/撤销/重注册；不引入模态弹窗打断用户；不引入端侧生物推理；不使用默认 network-secret；不修改 `proto/` 的字段号或包名（新增必须走 `FROZEN-CHANGE`）。

## 角色定义

| 角色 | 代号 | 职责 |
|---|---|---|
| 契约工程 | PROTO | proto 维护、代码生成、兼容性检查 |
| 框架/服务端节点 | SERVER | 节点运行时、契约服务端实现骨架 |
| 安全与信任链 | SEC | TEE 身份、加密密封、防重放、账本安全 |
| 网络 | NET | EasyTier 底座、拓扑、参数落地 |
| Android 前端 | FE | 薄前端：显示/交互/采集/权限/前台服务 |
| 模块框架 | MOD | ModuleManifest/ModuleRegistry、沙箱宿主 |
| 门禁与质量 | QA | 静态门禁脚本、测试矩阵、CI 流水线 |
| 架构 | ARCH | 冻结面守护、ADR 评审、跨卡仲裁 |

## 依赖图

```
PROJECT-001 (PROTO)
   ├──> PROJECT-002 (SERVER+PROTO) ──┬──> PROJECT-007 (SERVER)
   │                                 ├──> PROJECT-008 (SERVER+SEC)
   │                                 ├──> PROJECT-009 (SERVER)
   │                                 ├──> PROJECT-012 (SERVER)
   │                                 └──> PROJECT-014 (SERVER)
   ├──> PROJECT-003 (SEC+NET) ───────┬──> PROJECT-004 (NET)
   │                                 └──> PROJECT-008, PROJECT-012
   ├──> PROJECT-005 (QA)
   ├──> PROJECT-006 (FE)
   ├──> PROJECT-010 (MOD)
   └──> PROJECT-011 (FE+MOD)

PROJECT-013 (FE+SERVER)  依赖 PROJECT-001, PROJECT-006
PROJECT-015 (QA)         依赖 PROJECT-002, PROJECT-004, PROJECT-006
PROJECT-016 (QA+ARCH)    依赖全部
```

---

## PROJECT-001 — proto 基线与代码生成链路（PROTO）

- **背景**：`proto/` 有 12 个契约草案但无生成链路；Kotlin Toolchain 工程尚未引入 proto 支持。
- **目标**：固定 proto 工具链版本，建立从 `proto/**` 到 Kotlin 类型的可重复生成流程，并建立兼容性检查脚本骨架。
- **接口**：全部 12 个 `.proto`；`framework.proto` 为主 import。
- **安全要求**：生成产物路径不得被提交进冻结区；`protoc`/`buf` 版本写入 `freeze.lock`；生成必须使用确定性序列化选项。
- **验收标准**：① 12 个契约全部编译通过（含 import 解析）；② 生成产物可被 `server/` 与 `app/shared` 引用；③ `gate-contract.sh` 能检出破坏性变更（改字段号/删字段/改类型）并 fail；④ `reserved` 完整性检查可用。
- **测试命令**：
  ```
  ./tools/contract/compile.sh                 # 编译全部 proto
  ./tools/contract/generate.sh               # 生成 Kotlin
  ./tools/gate/gate-contract.sh              # 兼容性 + reserved 检查
  ./kotlin build
  ```
- **禁止事项**：不得修改字段号；不得删除 `reserved`；不得把生成产物手改后提交；不得为了让编译通过而放宽契约语义。

---

## PROJECT-002 — FrameworkService 骨架与握手/版本协商（SERVER + PROTO）

- **背景**：所有节点通信需先建立可信通道与兼容版本协商（ADR-005、ADR-010）。
- **目标**：在服务端节点实现 `FrameworkService` 的 `Handshake`/`Health`/`SyncClock` 骨架，含 `channel_binding` 计算与 `ApiVersion` 窗口判定；不实现业务逻辑。
- **接口**：`framework.proto`（`FrameworkService`）。
- **安全要求**：拒绝无 attestation 的握手并返回 `requires_reattest=true`；`channel_binding = sha256(client_nonce‖server_nonce‖TLS_exporter)`；服务端口仅绑定 `10.144.144.0/24`；记录审计事件但禁止记录 payload。
- **验收标准**：① 版本窗口外握手返回明确拒绝且不进入业务处理；② `channel_binding` 可在两端独立复算一致；③ `SyncClock` 返回冻结偏差容忍值；④ 无 plaintext 监听端口。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-network-params.sh
  ./kotlin run -m server   # 手工验证 handshake
  ```
- **禁止事项**：不得在本卡实现账户/注册/识别逻辑；不得引入中心注册服务；不得绑定 `0.0.0.0`。

---

## PROJECT-003 — mTLS 通道与 TEE 设备身份（SEC + NET）

- **背景**：约束 5 要求 TEE/StrongBox 设备身份与加密模板、防重放。ADR-005 已冻结算法集合与机制。
- **目标**：实现设备身份密钥生成/派生（`node_id`）、attestation 出示与校验、`PresentCredential` 骨架、防重放（时间窗 + nonce + counter）、per-deployment secret 注入路径。
- **接口**：`framework.proto`（`PresentCredential`/`RotateCredential`/`CryptoProof`）、`storage.proto`（`SealedBlob` 骨架）。
- **安全要求**：私钥不出 TEE；算法仅 `ES256`/`Ed25519`；时间窗 ±60s；nonce ≥16B；counter 严格递增；无 StrongBox 设备必须显式标记降级且不得担任账户级签名者。
- **验收标准**：① 私钥导出路径不存在（代码级验证）；② attestation 失败握手被拒；③ 重放同一 nonce/counter 被拒；④ 无 StrongBox 设备在 capability 广告中可见降级标记。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-trust-algorithms.sh
  ./tools/gate/gate-replay-window.sh
  ./tools/gate/gate-sealed-blob.sh
  ```
- **禁止事项**：不得提供导出私钥/明文密钥的调试接口；不得加入 `--insecure`；不得把 secret 写入日志或默认值；账户不可撤销性不得因本卡妥协。

---

## PROJECT-004 — EasyTier 底座落地与多设备拓扑（NET）

- **背景**：约束 4 固定 EasyTier 底座与 `10.144.144.0/24`；ADR-004 与 `easytier.frozen.params.yaml` 已冻结参数。
- **目标**：搭建拓扑 T1/T2/T3，落地冻结参数，验证 mTLS、NAT 穿透、网内 relay、secret 轮换。
- **接口**：`network/easytier/easytier.frozen.params.yaml`、`network/easytier/verify-topology.sh`。
- **安全要求**：per-deployment secret ≥32B 随机、带外分发；禁止默认 secret（**含测试**）；禁止 exit node / 子网代理；relay 仅网内。
- **验收标准**：① T1 三设备全部通过 8 项检查；② T2 四设备含 CGNAT 与无 StrongBox 节点通过 6 项检查；③ T3 secret 轮换不影响账户可达性、旧 secret 失效；④ `gate-no-default-secret.sh` 与 `gate-network-params.sh` 通过。
- **测试命令**：
  ```
  ./network/easytier/verify-topology.sh --topology T1
  ./network/easytier/verify-topology.sh --topology T2
  ./network/easytier/verify-topology.sh --topology T3
  ./tools/gate/gate-no-default-secret.sh
  ./tools/gate/gate-network-params.sh
  ```
- **禁止事项**：不得为"临时组网"引入 Tailscale/WireGuard 直连/FRP；不得启用 exit node；不得把 secret 提交进仓库或写进测试常量；不得把网络参数硬编码在代码中绕过冻结文件。

---

## PROJECT-005 — 前端 allowlist 静态门禁扫描器（QA）

- **背景**：ADR-001 冻结薄前端边界，需要机械化的门禁而非散文约束。
- **目标**：实现 `gate-frontend-allowlist.sh`，扫描 `app/**` 命中 denylist（生物推理依赖、模态 API、帧落盘、密钥常量、账户写调用、硬编码账户判断）即 fail，无豁免。
- **接口**：`framework/docs/PROJECT-000/01-framework-boundary.md` §6 denylist；ADR-001。
- **安全要求**：门禁本身不可通过配置关闭；扫描规则变更属冻结面变更（需 `FROZEN-CHANGE`）。
- **验收标准**：① 注入任一 denylist 命中（模态/推理/落盘）均 fail；② 正常构建通过；③ 门禁在 CI 中不可跳过。
- **测试命令**：
  ```
  ./tools/gate/gate-frontend-allowlist.sh
  ./tools/gate/gate-frontend-allowlist.sh --self-test   # 注入式验证
  ```
- **禁止事项**：不得添加白名单豁免口子；不得把 denylist 关键词改为可被简单变体绕过的精确匹配（如需模糊匹配以覆盖改写）。

---

## PROJECT-006 — 采集服务契约落地与前台服务骨架（FE + PROTO）

- **背景**：管道 L0/L1 需客户端执行采集并持续上行；ADR-002 冻结服务端主导策略。
- **目标**：前端实现 `CaptureService` 客户端侧骨架（前台服务 + 摄像头/麦克风/IMU 读取 + 帧 AEAD 加密 + 流式上行 + 心跳），策略由服务端下发；无业务 UI、无弹窗、无明文落盘。
- **接口**：`capture.proto`（`GetCapturePolicy`/`OpenSession`/`StreamCapture`/`CloseSession`）。
- **安全要求**：帧仅内存内加密后即发，无落盘路径；帧 AAD 绑定 `request_id/session_id/frame_seq/modality/capture_ts`；不解密任何回传内容；权限缺失时静默不启动采集。
- **验收标准**：① 策略变更（帧率/模态/丢弃）由服务端单方面生效；② 明文帧从未写盘（代码级验证）；③ 前后台切换/亮屏仅上报元数据；④ 无任何用户可见打扰。
- **测试命令**：
  ```
  ./kotlin build -m androidApp
  ./tools/gate/gate-frontend-allowlist.sh
  ./tools/gate/gate-non-modal.sh
  ```
- **禁止事项**：不得端侧推理/匹配；不得端侧生成模板；不得落盘帧；不得为采集加确认弹窗；不得自行决定帧率策略。

---

## PROJECT-007 — 无感注册状态机骨架（SERVER）

- **背景**：ADR-008 冻结渐进式无感注册与高门槛；`auto_register.proto` 已冻结阶段语义。
- **目标**：服务端实现 `AutoRegisterService` 阶段推进引擎（`PASSIVE_OBSERVE→CANDIDATE_FORMING→TEMPLATE_STABLE→LINKED→AUGMENTING`）、质量评估骨架、原子链接到账户；阶段推进服务端权威。
- **接口**：`auto_register.proto`、`account.proto`（内部派生）。
- **安全要求**：无客户端可调用的 Commit/Register/Promote；链接为单次原子 append，失败整体回滚不留半成品账户；阈值版本化（变更走 POLICY 记录）；`sample_provenance_node_ids` 仅审计不参与派生。
- **验收标准**：① 客户端提交 phase 被忽略；② 质量不达标永不链接；③ 链接失败回滚后无残留账本条目；④ `progress` 量化下发。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-no-client-phase-assert.sh
  ./tools/gate/gate-thresholds-versioned.sh
  ```
- **禁止事项**：不得提供重新注册/重置路径；不得放宽阈值以"加速演示"；不得在质量不足时"先写后补"；不得引入模态提示。

---

## PROJECT-008 — 账户唯一性账本与幂等 upsert（SERVER + SEC）

- **背景**：ADR-006 冻结 `account_id` 派生与不可撤销/不可重注册；分布式保存需 append-only + witness。
- **目标**：实现 `AccountService`（`ResolveAccount`/`AugmentAccount`）、`account_id` 派生函数（严格按冻结公式）、append-only 账本 + Merkle + witness(≥2) 仲裁骨架。
- **接口**：`account.proto`、`storage.proto`。
- **安全要求**：派生只依赖模板内容（不依赖设备/时间/地点）；写入必须带 `WriteAuthorization`（trace + 签名令牌）；无 update/delete/truncate/tombstone；账户结构无硬件字段。
- **验收标准**：① 同一模板恒得同一 `account_id`；② 无删除/撤销/重注册代码路径；③ 未 settled 条目不被用于不可逆决策；④ 分区恢复无双写（first-witness 胜出）。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-account-id.sh
  ./tools/gate/gate-no-delete-path.sh
  ./tools/gate/gate-no-hardware-binding.sh
  ./tools/gate/gate-witness-threshold.sh
  ```
- **禁止事项**：不得加 Delete/Revoke/Reset 方法（哪怕标 deprecated）；不得把 `node_id` 写入账户字段；不得 last-write-wins；不得提供绕过 `WriteAuthorization` 的写入入口。

---

## PROJECT-009 — 对话交叉验证编排骨架（SERVER）

- **背景**：ADR-007 冻结五因子、`max_rounds=3`、挑战绑定、非模态投递。
- **目标**：服务端实现 `DialogService` 编排（`StartDialog`/`ExchangeTurns`/`AbortDialog`）+ 逐轮单因子选择 + 挑战 nonce 绑定 + 收敛判定；非模态投递通道选择。
- **接口**：`dialog.proto`、`identification.proto`。
- **安全要求**：每轮新鲜 nonce 绑定 `session/round/candidates`；`modal_blocking` 恒 false；`max_rounds=3`；未确认前响应不含 `account_id`；静默中止即时生效。
- **验收标准**：① 重放上一轮录音无效；② 3 轮未收敛返回 `UNRESOLVED`（良性）；③ 无任何阻断结论；④ 全程无模态表面。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-dialog-round.sh
  ./tools/gate/gate-no-identity-in-enumeration.sh
  ./tools/gate/gate-non-modal.sh
  ```
- **禁止事项**：不得加 `ShowDialog` 类 RPC；不得静默取 top-1 绕过消歧；不得让对话承担活体判定；不得把候选身份提前下发给客户端。

---

## PROJECT-010 — 模块加载器与沙箱宿主骨架（MOD）

- **背景**：ADR-010 冻结 `ModuleManifest` + `ModuleRegistry`，模块可增减、接口冻结、签名准入。
- **目标**：实现 manifest 解析/验签/注册/拒绝/注销、API 窗口校验、registry 分布式同步骨架、模块沙箱宿主（隔离执行 + 受控能力集）。
- **接口**：`module.proto`、`node_capability.proto`。
- **安全要求**：注册时 + 每次加载时双重验签；`module_id` 不复用；模块不得反射宿主/直连数据库/自开端口/自弹窗/直写账本；无类路径发现机制。
- **验收标准**：① 篡改 artifact 后加载被拒；② 窗口外 API 被拒且不兼容化；③ `module_id` 复用被拒；④ 模块崩溃不影响宿主；⑤ 注销不删除数据。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-module-signature.sh
  ./tools/gate/gate-module-api-window.sh
  ./tools/gate/gate-no-classpath-discovery.sh
  ```
- **禁止事项**：不得做自动兼容化；不得允许模块加载路径自定义；不得提供"跳过验签"开关；不得允许模块声明模态能力。

---

## PROJECT-011 — 账户分级评估与非模态提示（FE + MOD）

- **背景**：ADR-009 冻结模块分级与"账户不是使用门槛"；L0/L1/L2/L2+ 与 `account_req` 映射已冻结。
- **目标**：服务端实现 `AccountStateService.EvaluateRequirement`（严格按决策表）；前端/宿主实现非模态提示渲染（chip/banner/inline_status），去重与自动消失。
- **接口**：`account_state.proto`、`module.proto`（`AccountReq`）。
- **安全要求**：无 `OUTCOME_BLOCKED`；无客户端 `SetState`；提示仅三种表面；文案走冻结文案库；可忽略；无强提醒。
- **验收标准**：① 账户 `ABSENT` 时 L0/L1 完全可用；② L2/L2+ 返回 pending 而非阻断；③ 提示全部非模态且可忽略；④ 模块不自行判定状态（门禁校验）。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./kotlin build -m androidApp
  ./tools/gate/gate-non-modal.sh
  ./tools/gate/gate-no-blocked-outcome.sh
  ./tools/gate/gate-account-req-mapping.sh
  ```
- **禁止事项**：不得新增阻断结论；不得用 toast 循环骚扰替代模态；不得让模块自判账户状态；不得把提示做成需要先确认才能继续的流程。

---

## PROJECT-012 — 分布式存储与跨节点一致性（SERVER）

- **背景**：ADR-006 分布式保存要求跨节点派生一致、账本可证；ADR-003 要求副本与见证。
- **目标**：实现 `StorageService`（append/read/Seal/Unseal/Merkle/ReplicationStatus）+ 确定性序列化 `deterministic-v1` 跨实现一致性 + 副本收敛。
- **接口**：`storage.proto`。
- **安全要求**：append-only 无删除；`UnsealResponse.plaintext_returned` 恒 false；AAD 绑定 `store_class/owner/seq`；settled 阈值 ≥2 不可配为 1。
- **验收标准**：① 跨节点同模板派生 `account_id` 相等（关键验收）；② 分区/乱序/重放下 Merkle 收敛一致；③ 无删除路径；④ 无明文跨节点传输。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-no-delete-path.sh
  ./tools/gate/gate-witness-threshold.sh
  ./tools/gate/gate-sealed-blob.sh
  ```
- **禁止事项**：不得实现 delete/truncate/compact；不得让 Unseal 返回明文；不得让 settled 阈值可配置为 1；不得用 last-write-wins。

---

## PROJECT-013 — 被动感知与 L0 能力通道（FE + SERVER）

- **背景**：ADR-009 要求 L0 在无账户下可用；`passive.proto` 定义环境感知通道且不得打扰用户。
- **目标**：实现 `PassiveService`（policy 下发、采样上行、在场估计、行为特征）+ 前端传感器健康与在场状态 chip（唯一常驻指示）。
- **接口**：`passive.proto`。
- **安全要求**：不中断用户（无任何 UI 抢占/锁屏/强提醒）；仅粗粒度 token 上行（无原始音/图）；采样预算服务端上限、客户端只许更少；工作于账户 `ABSENT`。
- **验收标准**：① 无账户时 L0 能力正常；② 无任何用户可见打扰（仅 chip）；③ 原始媒体从不上行；④ 采样预算不可被客户端超出。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./kotlin build -m androidApp
  ./tools/gate/gate-non-modal.sh
  ```
- **禁止事项**：不得让被动通道采集原始音视频；不得加中断类 RPC；不得依赖账户才运行；不得在采样超限时静默扩大范围。

---

## PROJECT-014 — 节点能力注册与所有权仲裁（SERVER）

- **背景**：ADR-003 对等节点 + capability 驱动 + 唯一所有权由 witness 仲裁。
- **目标**：实现 `NodeCapabilityService`（注册/注销/查询/监听/仲裁）骨架，`Disposition` 裁决，资源画像探测。
- **接口**：`node_capability.proto`、`storage.proto`（registry 落账）。
- **安全要求**：无 `force` 覆盖；所有权 first-witness 胜出（禁止 last-write-wins）；声明需 `verified` 探测；无身份特判。
- **验收标准**：① 重复 claim 返回 `CONFLICT` 而非覆盖；② 分区恢复无双 owner；③ 未验证能力不被路由采用；④ 代码无按 `node_id` 的身份特判。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate-capability-ownership.sh
  ./tools/gate/gate-no-role-bias.sh
  ```
- **禁止事项**：不得引入 master/leader/primary 角色；不得允许 last-write-wins 覆盖所有权；不得用身份特判替代能力匹配。

---

## PROJECT-015 — 端到端干跑（无账户，L0 通路）（QA）

- **背景**：ADR-002 不可跳级使端到端联调需固定 fixture；需验证全流程在无账户下可用且无打扰。
- **目标**：在 T1 拓扑上跑通"首启告知→采集→上行→服务端处理→被动信号→L0 能力"，全程无账户、无弹窗、无明文；注入网络故障验证降级。
- **接口**：全部契约（集成测试）。
- **安全要求**：固定 fixture 而非伪造中间结果；断言无明文落盘/上网；断言全程无非模态外交互。
- **验收标准**：① 无账户全流程通过；② 断网/丢包注入下按降级策略稳定；③ 抓包无非预期明文；④ 全程零用户打断。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/e2e/dryrun.sh --topology T1 --scenario no-account
  ./tools/e2e/dryrun.sh --topology T1 --scenario fault-injection
  ```
- **禁止事项**：不得为跑通而关闭任何门禁/校验；不得使用真实用户数据；不得用"跳过账户"走后门；不得引入任何模态交互。

---

## PROJECT-016 — 门禁流水线与冻结签署（QA + ARCH）

- **背景**：冻结需三层强制（契约/哈希/流程），门禁需可执行且 CI 不可绕过。
- **目标**：把 `GATE-01..GATE-12` 接入 CI，落地 `verify-freeze.sh` 与 `gate.sh`，完成 PROJECT-000 的 ARCH 签署与 `freeze.lock` 定版。
- **接口**：`framework/freeze/`、`tools/gate/`、`framework/docs/adr/README.md`。
- **安全要求**：门禁不可通过配置/环境变量关闭；冻结文件变更需双签 + `FROZEN-CHANGE` 记录。
- **验收标准**：① 12 个门禁全部接入 CI；② 任一冻结文件被改动则 `verify-freeze` fail；③ 门禁脚本无自我豁免路径；④ ADR 全部由 DRAFT 转 ACCEPTED 并记录签署。
- **测试命令**：
  ```
  ./tools/freeze/verify-freeze.sh
  ./tools/gate/gate.sh            # 全量门禁
  ./tools/gate/gate.sh --self-test
  ```
- **禁止事项**：不得提供跳过门禁的 CI 变量；不得在门禁中为 denylist 添加豁免；不得在未双签情况下改冻结文件；不得删除失败的检查项。
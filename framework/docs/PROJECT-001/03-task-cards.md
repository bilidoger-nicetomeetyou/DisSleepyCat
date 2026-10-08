# 任务卡刷新 — PROJECT-002 … PROJECT-016

> 状态：PROJECT-001 完成后。全部卡可独立分配给一个 Agent。
> **PROJECT-001（契约冻结 + 门禁骨架）是以下全部卡的前置**，理由：
> 没有冻结契约，实现方会各自定义语义；没有门禁，"薄前端/不可删除/非模态"
> 只能靠 code review，约束会在赶工时被绕过。
>
> 通用禁止事项（适用于全部卡）：
> 不写绕过安全框架的代码；不引入第二网络底座；不实现账户删除/撤销/重注册；
> 不引入模态弹窗打断用户；不引入端侧生物推理；不使用默认 network-secret；
> 不修改 `proto/**` 的字段号或包名（新增必须走 FROZEN-CHANGE + refresh-lock.sh）。

## 角色

| 角色 | 代号 | 职责 |
|---|---|---|
| 安全与信任链 | SEC | TEE 身份、加密密封、防重放、账本安全 |
| 框架/服务端节点 | SERVER | 节点运行时、契约服务端实现 |
| 网络 | NET | EasyTier 底座、拓扑、参数落地 |
| Android 前端 | FE | 薄前端：显示/交互/采集/权限/前台服务 |
| 模块框架 | MOD | ModuleManifest/ModuleRegistry、沙箱宿主 |
| 门禁与质量 | QA | 门禁扩展、测试矩阵、CI |
| 架构 | ARCH | 冻结面守护、ADR 评审、跨卡仲裁 |
| 法务 | LEGAL | R-07 删除权出口 |

## 依赖图

```
              ┌──────────── PROJECT-001 (完成) ────────────┐
              │  契约冻结 / 工具链 / freeze.lock / 12 组门禁   │
              └───────────────────┬────────────────────────┘
                                  │
    ┌──────────────┬──────────────┼──────────────┬──────────────┐
    ▼              ▼              ▼              ▼              ▼
PROJECT-005   PROJECT-003    PROJECT-006    PROJECT-010    PROJECT-011
  QA 门禁      SEC+NET        FE 采集        MOD 加载      FE+MOD 分级
    │              │              │              │              │
    │              ▼              │              │              │
    │        PROJECT-004         │              │              │
    │         NET 拓扑            │              │              │
    │              │              │              │              │
    └──────────────┼──────────────┴──────┬───────┴──────────────┘
                   ▼                     ▼
              PROJECT-002          PROJECT-013
              SERVER 框架         FE+SERVER 被动 L0
                   │
     ┌────────┬────┴────┬──────────┬──────────┐
     ▼        ▼         ▼          ▼          ▼
PROJECT-007 PROJECT-008 PROJECT-009 PROJECT-012 PROJECT-014
 注册状态机  账户唯一性  对话消歧   分布式存储   节点能力
                ▲         (R-10 验收)
     ┌──────────┴────────────────────────┐
     ▼                                   ▼
PROJECT-015 (QA e2e 干跑)          PROJECT-016 (门禁流水线 + 签署)
```

| 波次 | 可并行 | 卡 |
|---|---|---|
| W1 | 5 张独立 | 005, 003, 006, 010, 011 |
| W2 | 3 张 | 004, 007, 009 |
| W3 | 3 张 | 008, 012, 014 |
| W4 | 2 张串行 | 015, 016 |
| — | 1 张外部 | LEGAL（R-07） |

**关键路径**：`001 → 003 → 008/012 → 016`

---

## PROJECT-002 — FrameworkService 骨架与握手/版本协商

- **背景**：所有节点通信需先建立可信通道与兼容版本协商（ADR-005、ADR-010）。契约已冻结。
- **目标**：服务端实现 `Handshake`（含 attestation 出示与 `channel_binding`）、
  `Health`、`SyncClock`、`OpenSession`/`CloseSession`/`ListSessions`/`WatchSessions`、
  `PresentCredential`、`RotateCredential` 的骨架与消息编解码。**不实现业务逻辑。**
- **接口**：`framework.proto`（`FrameworkService` 全部 9 个 rpc）；
  生成类型（PROJECT-002 首次执行 `generate.sh`，需先备好 `protoc-gen-kotlin`）。
- **安全要求**：拒绝无 attestation 握手并返回 `requires_reattest=true`；
  `channel_binding = sha256(client_nonce‖server_nonce‖TLS_exporter)`；
  服务端口仅绑 `10.144.144.0/24`（禁 `0.0.0.0`）；审计记元数据不记 payload；
  `FrontendSurfaceDeclaration` 中 `no_local_inference` /
  `no_plaintext_frame_persistence` 必须为 true 否则拒绝握手。
- **验收标准**：① 版本窗口外握手明确拒绝且不进业务处理；② `channel_binding`
  两端可独立复算一致；③ `SyncClock` 返回 60000ms；④ 无 plaintext 监听端口；
  ⑤ 声明为含生物推理能力的握手被拒。
- **测试命令**：
  ```
  ./kotlin build -m server && ./kotlin test -m server
  ./tools/gate/gate.sh GATE-01
  ./tools/gate/gate.sh GATE-11
  ```
- **禁止事项**：不实现账户/注册/识别逻辑；不引入中心注册服务；不绑 `0.0.0.0`；
  不把 `channel_binding` 写死为常量。

---

## PROJECT-003 — mTLS 通道与 TEE 设备身份

- **背景**：约束 5 要求 TEE/StrongBox 设备身份与模板加密、防重放。ADR-005 已冻结机制。
- **目标**：身份密钥生成与 `node_id` 派生、attestation 出示与校验、
  防重放三件套（ts 窗口 / nonce / counter）、凭据轮换、
  `SealedBlob` 两级信封骨架、`WriteAuthorization` 签发器骨架。
- **接口**：`framework.proto`（`PresentCredential`/`RotateCredential`/`CryptoProof`）、
  `storage.proto`（`SealedBlob`/`WriteAuthorization`）。
- **安全要求**：私钥不出 TEE；算法仅 `ES256`/`Ed25519`；ts ±60000ms；
  nonce ≥16B；counter 严格递增且服务端维护高水位与 nonce 滑动窗口；
  无 StrongBox 设备必须显式 `degraded` 标记且**不得担任账户级签名者**；
  `K_framework` 构建期注入、不进仓库、不进产物、不下发。
- **验收标准**：① 代码级不存在私钥导出路径；② attestation 失败握手被拒；
  ③ 重放同一 nonce / counter 回退被拒；④ 无 StrongBox 节点 capability 可见降级标记；
  ⑤ `UnsealResponse.plaintext_returned` 恒 false。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate.sh GATE-01
  ./tools/gate/gate.sh GATE-04
  ```
- **禁止事项**：不提供导出私钥/明文密钥的调试接口；不加 `--insecure`；
  不把 secret / salt / key 写入日志或默认值；账户不可撤销性不得因本卡妥协。

---

## PROJECT-004 — EasyTier 底座落地与多设备拓扑

- **背景**：约束 4 固定底座与网段。参数已冻结在 `network/easytier/easytier.frozen.params.yaml`。
- **目标**：搭建拓扑 T1/T2/T3，落地 15 项冻结参数，验证 mTLS、NAT 穿透、
  网内 relay、per-deployment secret 轮换。
- **接口**：`easytier.frozen.params.yaml`、`network/easytier/rules.yaml`、
  `network/easytier/verify-topology.sh`（`--topology T1|T2|T3` 与 `--mode live`）。
- **安全要求**：per-deployment secret ≥32B CSPRNG、带外人工分发；
  禁止命令行传参（shell history）；禁 exit node / 子网代理；
  relay 仅 `10.144.144.0/24`；CI 无 secret 时 skip 并标注，**不得用默认值跑通**。
- **验收标准**：① T1 全部 8 项通过；② T2 全部 6 项通过（含 CGNAT 与无 StrongBox 节点）；
  ③ T3 轮换期间账户可达性不受影响、旧 secret 失效、secret 不出现在日志/配置快照；
  ④ `verify-topology.sh --mode live` 全绿。
- **测试命令**：
  ```
  ./network/easytier/verify-topology.sh --topology T1
  ./network/easytier/verify-topology.sh --topology T2
  ./network/easytier/verify-topology.sh --topology T3
  ./tools/gate/gate.sh GATE-03
  ./tools/gate/gate.sh GATE-04
  ```
- **禁止事项**：不引入 Tailscale/ZeroTier/WireGuard 直连/FRP 临时组网；
  不启用 exit node；不提交 secret 或写进测试常量；不硬编码参数绕过冻结文件。

---

## PROJECT-005 — 前端 allowlist 门禁落地与扩展

- **背景**：GATE-05 已建立 19 条规则并在 CI 运行，但扫描器需与实际前端代码对齐。
- **目标**：把 GATE-05 规则适配真实 `app/**` 结构；补齐 PROJECT-016 需要的
  `--self-test` 注入项；确保门禁在真实代码库上不误报也不漏报。
- **接口**：`tools/gate/rules/GATE-05.yaml`（规则，进 freeze.lock）、
  `tools/gate/self-test.sh`。
- **安全要求**：门禁不可配置关闭；规则变更属冻结面变更；新增注入自检项。
- **验收标准**：① 在真实 `app/**` 上零误报；② 每条规则至少一个注入用例；
  ③ CI 不可跳过。
- **测试命令**：
  ```
  ./tools/gate/gate.sh GATE-05
  ./tools/gate/self-test.sh
  ```
- **禁止事项**：不加白名单豁免口子；不把关键词改成可被简单变体绕过的精确匹配；
  不因误报而删除规则条目（应修正规则）。

---

## PROJECT-006 — 采集契约落地与前台服务骨架

- **背景**：管道 L0/L1 需客户端执行采集并持续上行（ADR-002）。
- **目标**：前端实现 `CaptureService` 客户端侧骨架（前台服务 + 摄像头/麦克风/IMU
  读取 + 帧 AEAD 加密 + `StreamCapture` 批量上行 + 背压丢弃），
  消费服务端 `CapturePolicy`（含 `RampPlan` 与 `QualityGate`）；无业务 UI、无弹窗、无明文落盘。
- **接口**：`capture.proto`（`GetCapturePolicy`/`OpenSession`/`StreamCapture`/
  `GetCaptureState`/`CloseSession`）。
- **安全要求**：帧仅内存内加密即发、无落盘路径；`frame_aad` 五要素齐备；
  不解密任何回传内容；权限缺失时静默不启动采集；
  客户端 `QualityVerdict` 仅作服务端决策输入，**不得用于挑最佳帧**。
- **验收标准**：① 服务端单方面改策略（帧率/模态/丢弃/ramp）即刻生效；
  ② 明文帧从未写盘（代码级验证）；③ 生命周期只上报元数据；
  ④ 前后台切换零用户可见打扰；⑤ 背压下端侧队列不增长。
- **测试命令**：
  ```
  ./kotlin build -m androidApp
  ./tools/gate/gate.sh GATE-05
  ./tools/gate/gate.sh GATE-06
  ```
- **禁止事项**：不端侧推理/匹配/生成模板；不落盘帧；不为采集加确认弹窗；
  不自行决定帧率策略；不实现"挑选最佳帧"。

---

## PROJECT-007 — 无感注册状态机骨架

- **背景**：ADR-008 冻结渐进式无感注册与高门槛；契约含 6 态与分片提交。
- **目标**：服务端实现 `AutoRegisterService` 阶段推进引擎
  （`PASSIVE_OBSERVE→CANDIDATE_FORMING→TEMPLATE_STABLE→LINKED→AUGMENTING`，
  含 `STARVED` 恢复）、质量评估、分片集合生命周期
  （`OpenShardSet`/`SubmitShard`/`CompleteShardSet`）、原子链接。
- **接口**：`auto_register.proto`、`account.proto`（内部派生）。
- **安全要求**：无客户端可调用的 Commit/Register/Promote/Finalize/SetPhase；
  分片未收齐不得组装（`ERR_SHARD_SET_INCOMPLETE`）；链接为单次原子 append，
  失败整体回滚不留半成品账户；阈值版本化（走 POLICY 记录）；
  `CheckUniqueness` 只读且强制 `pipeline_proof`。
- **验收标准**：① 客户端提交 phase 被忽略；② 质量不达标永不链接；
  ③ 链接失败回滚后无残留账本条目；④ `progress` 量化下发；
  ⑤ `CheckUniqueness` 前后 `ledger_version` 不变。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate.sh GATE-06
  ./tools/gate/gate.sh GATE-07
  ```
- **禁止事项**：不提供重注册/重置路径；不放宽阈值以"加速演示"；
  不在质量不足时先写后补；不引入模态提示。

---

## PROJECT-008 — 账户唯一性账本与幂等 upsert

- **背景**：ADR-006 冻结派生与不可撤销/不可重注册；ADR-014 去标识化出口。
- **目标**：实现 `AccountService`（`ResolveAccount`/`GetAccount`/`GetAccountHistory`/
  `AugmentAccount`/`OpenCommitment`/`GetPermanenceAttestation`/`GetAccountDisclosure`）、
  `account_id` 派生（**严格按 `derivation-spec.md`**）、append-only 账本、
  见证法定数仲裁、去标识化路径。
- **接口**：`account.proto`、`storage.proto`、`tools/contract/fixtures/derivation-spec.md`。
- **安全要求**：派生只依赖模板内容（不依赖设备/时间/地点/版本）；
  写入必须带 `WriteAuthorization`；无 update/delete/truncate/tombstone；
  账户结构无硬件字段；`AugmentAccount` 必须拒绝 `ACCOUNT_DEIDENTIFIED` 账户。
- **验收标准**：① **与 fixture 向量一致（关键）**；② 无删除/撤销/重注册代码路径；
  ③ 未 settled 条目不用于不可逆决策；④ 分区恢复无双写（first-witness 胜出）；
  ⑤ 去标识化后身份不可被重新分配。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/contract/fixtures/run-fixtures.sh
  ./tools/gate/gate.sh GATE-02
  ```
- **禁止事项**：不加 Delete/Revoke/Reset（哪怕 deprecated）；`node_id` 不入账户字段；
  不用 last-write-wins；不提供绕过 `WriteAuthorization` 的写入入口。

---

## PROJECT-009 — 对话交叉验证编排骨架

- **背景**：ADR-007 冻结五因子、3 轮、挑战绑定、非模态投递；契约含知识因子与消歧状态。
- **目标**：服务端实现 `DialogService` 编排（`StartDialog`/`ExchangeTurns`/
  `GetDialogState`/`AbortDialog`）、逐轮单因子选择、nonce 绑定、收敛判定、
  `KnowledgeFactor` 熵与旁听风险评估、知识因子文案库接入。
- **接口**：`dialog.proto`、`identification.proto`（`DialogTrigger`）。
- **安全要求**：每轮新鲜 nonce 绑定 `session/round/candidate_set_digest`；
  `modal_blocking`/`requires_user_action` 恒 false；`max_rounds=3`；
  未确认前响应不含 `account_id`；熵低于 `entropy_floor_bits` 的因子被拒；
  静默中止即时生效；声纹不入库（除非达 augment 阈值）。
- **验收标准**：① 重放上一轮录音无效；② 3 轮未收敛返回 `VERDICT_UNRESOLVED`（良性）；
  ③ 无任何阻断结论；④ 全程无模态表面；⑤ 低熵知识因子被拒。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate.sh GATE-07
  ```
- **禁止事项**：不加 `ShowDialog` 类 RPC；不静默取 top-1；不让对话承担活体判定；
  不提前下发候选身份；不用机器翻译兜底文案。

---

## PROJECT-010 — 模块加载器与沙箱宿主

- **背景**：ADR-010 冻结 manifest+registry；规则已在 `modules/registry/registry-rules.yaml`。
- **目标**：实现 manifest 解析/双验签/API 窗口/注册/拒绝/注销、registry 分布式同步、
  `DiscoverModules`/`CheckModuleAvailability`、模块沙箱宿主（隔离执行 + 受控能力集）。
- **接口**：`module.proto`、`node_capability.proto`、
  `modules/registry/registry-rules.yaml`。
- **安全要求**：注册时 + 每次加载时双重验签；`module_id` 不复用；
  窗口外拒绝不兼容化；模块不得反射宿主/直连 DB/自开端口/自弹窗/直写账本/
  引入非 EasyTier 网络/端侧推理；无类路径发现。
- **验收标准**：① 篡改 artifact 后加载被拒（`MODULE_QUARANTINED`）；
  ② 窗口外 API 被拒；③ `module_id` 复用被拒；④ 模块崩溃不影响宿主；
  ⑤ 注销不删除数据；⑥ 模块无法取得 `WriteAuthorization`。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate.sh GATE-09
  ./tools/gate/gate.sh GATE-10
  ```
- **禁止事项**：不做自动兼容化；不允许模块自定义加载路径；
  不提供跳过验签开关；不允许模块声明模态能力。

---

## PROJECT-011 — 账户分级评估与非模态提示

- **背景**：ADR-009 冻结分级与"账户不是门槛"；ADR-015 断网 L0 白名单待决策。
- **目标**：服务端实现 `AccountStateService.EvaluateRequirement`（严格按决策表）；
  实现 `ACCOUNT_DEIDENTIFIED` 相变；host 实现非模态提示渲染
  （chip/banner/inline_status）+ 去重 + 自动消失；按 ADR-015 落地 L0 白名单判定。
- **接口**：`account_state.proto`、`module.proto`、`passive.proto`。
- **安全要求**：无 `OUTCOME_BLOCKED`；无客户端 `SetState`；提示仅三种表面；
  文案走冻结文案库；可忽略；无强提醒；断网不改 `AccountState`。
- **验收标准**：① 账户 `ABSENT` 时 L0/L1 完全可用；② L2/L2+ 返回 pending 而非阻断；
  ③ 提示全部非模态且可忽略；④ 模块不自行判状态；⑤ 断网时 L0 白名单能力全可用。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./kotlin build -m androidApp
  ./tools/gate/gate.sh GATE-07
  ./tools/gate/gate.sh GATE-10
  ```
- **禁止事项**：不新增阻断结论；不用 toast 循环骚扰；不让模块自判账户状态；
  不把提示做成必须先确认的流程。

---

## PROJECT-012 — 分布式存储、Shamir 分片与 R-10 跨节点一致性

- **背景**：ADR-006 分布式保存；ADR-016 checkpoint 折叠待决策；
  **R-10 是本卡的关键验收**。
- **目标**：实现 `StorageService` 全量（append/read/Seal/Unseal/VerifyMerkle）、
  **Shamir 分片族**（`CreateShardSet`/`DistributeShard`/`AssembleShardSet`，
  顺序为明文→分片→每片密封→分发）、`ShardLocator` 定位、反熵
  （`AntiEntropy`/`FetchMissingEntries`）、`deterministic-v1` 跨实现一致性。
- **接口**：`storage.proto`、`tools/contract/fixtures/*.json`。
- **安全要求**：append-only 无删除；`plaintext_returned` 恒 false；
  AAD 绑定 `store_class/owner/seq`；settled ≥2 不可配为 1；
  单分片永不可解；分片明文永不过网；组装只在单节点 TEE 内。
- **验收标准**：① **跨节点同模板派生 `account_id` 相等（R-10 关键验收）**；
  ② 分区/乱序/重放下 Merkle 收敛一致；③ 无删除路径；④ 无明文跨节点传输；
  ⑤ 少于 k 个分片无法还原；⑥ 反熵只补齐不覆盖。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/contract/fixtures/run-fixtures.sh
  ./tools/gate/gate.sh GATE-02
  ```
- **禁止事项**：不实现 delete/truncate/compact；Unseal 不返回明文；
  settled 阈值不可配为 1；不用 LWW；不把分片明文过网；
  **不在 PROJECT-012 通过前把 R-10 标为已缓解**。

---

## PROJECT-013 — 被动感知与 L0 能力通道

- **背景**：ADR-009 要求 L0 无账户可用；ADR-015 断网白名单。
- **目标**：实现 `PassiveService`（policy 下发/采样上行/在场估计/行为特征）、
  无感触发（`ArmPassiveTrigger`/`TripPassiveSignal`，服务端 arm、服务端触发）、
  后台识别预算（`ConfigureBackgroundIdentification`/`GetBackgroundBudget`）。
- **接口**：`passive.proto`。
- **安全要求**：无 UI 抢占/锁屏/强提醒；仅粗粒度 token 上行（无原始音/图）；
  采样预算服务端上限、客户端只许更少；工作于 `ACCOUNT_ABSENT`；
  断网缓冲有界且恢复后丢弃优先。
- **验收标准**：① 无账户时 L0 正常；② 零用户可见打扰（仅 chip）；
  ③ 原始媒体从不上行；④ 采样预算不可被客户端超出；⑤ 触发由服务端决定。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./kotlin build -m androidApp
  ./tools/gate/gate.sh GATE-07
  ```
- **禁止事项**：不采集原始音视频；不加中断类 RPC；不依赖账户才运行；
  不在采样超限时静默扩大范围；不把缓冲当离线推理数据。

---

## PROJECT-014 — 节点能力注册与所有权仲裁

- **背景**：ADR-003 对等节点 + capability 驱动 + 唯一所有权由 witness 仲裁。
- **目标**：实现 `NodeCapabilityService`（注册/注销/查询/监听）、
  `Disposition` 裁决、资源画像探测、租约、gossip 与反熵同步。
- **接口**：`node_capability.proto`、`storage.proto`（registry 落账）。
- **安全要求**：无 `force` 覆盖；first-witness 胜出（禁 LWW）；
  声明需 `verified` 探测；代码无按 `node_id`/`virtual_ipv4` 身份特判；
  无 master/leader/admin 概念。
- **验收标准**：① 重复 claim 返回 `CONFLICT` 而非覆盖；② 分区恢复无双 owner；
  ③ 未验证能力不被路由采用；④ 无身份特判（门禁扫描）；⑤ 租约到期后幽灵 owner 被回收。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate.sh GATE-08
  ```
- **禁止事项**：不引入 master/leader/primary/admin；不允许 LWW 覆盖所有权；
  不用身份特判替代能力匹配。

---

## PROJECT-015 — 端到端干跑（无账户，L0 通路）

- **背景**：不可跳级使联调需固定 fixture；需验证无账户下可用且无打扰。
- **目标**：在 T1 拓扑上跑通"首启告知→采集→上行→服务端处理→被动信号→L0 能力"，
  全程无账户、无弹窗、无明文；注入网络故障验证降级；把 `dryrun.sh`
  从 SKIPPED 升级为真实执行。
- **接口**：全部契约（集成测试）；`tools/e2e/rules.yaml` 的 7 条不变量。
- **安全要求**：固定 fixture 而非伪造中间结果；断言无明文落盘/上网；
  断言全程无非模态外交互；缺实现时**报 SKIPPED 不报 PASS**。
- **验收标准**：① 无账户全流程通过；② 断网/丢包注入下按降级策略稳定；
  ③ 抓包无非预期明文；④ 全程零用户打断；⑤ 7 条不变量全部有断言。
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/e2e/dryrun.sh --scenario no-account
  ./tools/e2e/dryrun.sh --scenario fault-injection
  ./tools/gate/gate.sh
  ```
- **禁止事项**：不为跑通而关闭任何门禁/校验；不使用真实用户数据；
  不走"跳过账户"后门；不引入模态交互；不把 SKIPPED 报告成 PASS。

---

## PROJECT-016 — 门禁流水线与冻结签署

- **背景**：冻结需三层强制；PROJECT-001 已建 12 组门禁与 freeze.lock，需接入 CI 并定版。
- **目标**：把 12 组门禁接入 CI；补齐 GATE-10 的 L0 白名单规则（ADR-015）
  与 GATE-07 的文案库规则（ADR-017）；完成 ARCH/SEC 签署、
  ADR 定版（ACCEPTED）、`freeze.lock` 最终定版。
- **接口**：`tools/gate/`、`framework/freeze/`、`framework/docs/adr/README.md`。
- **安全要求**：门禁不可通过配置/环境变量关闭；冻结文件变更需双签 + `FROZEN-CHANGE`。
- **验收标准**：① 12 组门禁全部接入 CI 且不可跳过；② 任一冻结文件改动则
  `verify-freeze.sh` fail；③ 门禁脚本无自我豁免路径；
  ④ 10+4 个 ADR 全部定版并记录签署；⑤ CI 无"允许失败"的门禁项。
- **测试命令**：
  ```
  ./tools/freeze/verify-freeze.sh
  ./tools/gate/gate.sh
  ./tools/gate/gate.sh --self-test
  ./tools/gate/gate.sh --list
  ```
- **禁止事项**：不提供跳过门禁的 CI 变量；不为 denylist 加豁免；
  未双签不改冻结文件；不删除失败的检查项。

---

## LEGAL-R07 — 法务审查（R-07 专项）

- **背景**：不可撤销与删除权正面冲突（R-07），ADR-014 因此阻塞。
- **目标**：对 `framework/docs/legal/R-07-legal-review-checklist.md` 的 L-01..L-12
  给出**逐条书面**答复，尤其 L-04（保留索引是否仍属个人数据）与
  L-05（密钥销毁是否构成有效删除）。
- **接口**：ADR-014、`account.proto`（`ACCOUNT_DEIDENTIFIED`/`PermanenceAttestation`）、
  `GetAccountDisclosure`。
- **安全要求**：答复不得导致契约中出现 `DELETED`/`REVOKED` 枚举值或删除 RPC；
  若要求销毁 digest（破坏不可重注册性），必须升级为 ARCH + 产品决策。
- **验收标准**：① L-01..L-12 逐条答复；② L-04/L-05 有明确结论；
  ③ ADR-014 可据此转 ACCEPTED 或明确标记为"约束冲突，需产品取舍"。
- **测试命令**：`N/A`（文档审查）；落地后 `./tools/gate/gate.sh GATE-02`。
- **禁止事项**：不得以"技术上可以绕过约束 7"作为答复；不得在未答复前放行
  去标识化实现上线。
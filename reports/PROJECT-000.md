# PROJECT-000 — 固定框架启动（Framework Freeze Bootstrap）

| 项 | 值 |
|---|---|
| 项目 | PROJECT-000 |
| 阶段 | 固定框架冻结（第 0 阶段） |
| 状态 | 已闭环 |
| 交付类型 | 文档 + 接口契约草案（**零业务实现代码**） |
| 冻结基线 | `framework/freeze/FROZEN-FRAMEWORK.yaml` + `framework/freeze/freeze.lock` |
| ADR | 10 个（ADR-001 … ADR-010） |

> **归档说明**：本报告是 PROJECT-000 当时的快照。后续阶段的实测结果以
> `reports/PROJECT-001.md` 与 `reports/PROJECT-001B.md` 为准。
> 本阶段时门禁为"计划中"（12 组门禁规则已定义但脚本未落地），实际落地见 PROJECT-001。

---

## 1. 执行摘要

本阶段只做一件事：**把框架的"不可变边界"钉死，把"可扩展面"留出，把"接口"写成可冻结/可版本化/可签名的契约**，不写任何业务实现。

五条核心结论：

1. **前后端分离是硬边界，不是风格偏好。** Android 端被压缩为五类能力（显示、交互、采集、权限、前台服务）。前端 allowlist 写进冻结清单，并由静态门禁强制（ADR-001）。前端持有加密密封件的**搬运能力**，不持有**解释能力**。
2. **无感识别管道是单向五级、不可跳级。** 采集 → 传输 → 服务端推理 → 生物模板 → 账户。每一级都有输入/输出契约与 trace 贯通，任何"端侧直接出模板"的捷径都被契约层堵死（ADR-002）。
3. **没有中心。** 每个安装都是对等服务端节点，差异只通过 capability 表达；能力所有权唯一性由 witness ledger 仲裁，而非 last-write-wins（ADR-003）。
4. **网络底座唯一：EasyTier。** `10.144.144.0/24`、mTLS、加密隧道、NAT 穿透、**禁止默认 network-secret**。所有参数在 `network/easytier/easytier.frozen.params.yaml` 冻结（ADR-004）。
5. **不可撤销性反向抬高了注册质量门槛。** 因为账户"永久不可撤销、不可重注册"（ADR-006），低质量模板一旦写入就无法通过重注册修复，所以注册阈值必须**高且冻结**（ADR-008）。这是本轮推导出的最重要的一处非显然结论。

同时确立两条"缺席即契约"的负向约束，它们比正向约束更难被绕过：

- `account.proto` **没有** Create / Delete / Revoke / Unlink。
- `storage.proto` **没有** Update / Delete / Truncate / Tombstone。
- `dialog.proto` **没有** "show dialog" RPC；`auto_register.proto` **没有** Commit/Register RPC。

要绕开这些，就只能改契约 major 版本，而那需要并行迁移窗口与 ARCH 签署。

---

## 2. 12 条固定约束 → 落点矩阵

| # | 固定约束 | 落点 | 门禁 |
|---|---|---|---|
| 1 | 前后端分离，Android 只做显示/交互/采集/权限/前台服务 | ADR-001 | GATE-05 |
| 2 | 无感识别管道：采集→传输→推理→模板→账户 | ADR-002 | GATE-06 |
| 3 | 分布式节点模型：每装即服务端节点，对等，能力可注册 | ADR-003 | GATE-08 |
| 4 | 网络层固定 EasyTier：10.144.144.0/24、NAT 穿透、加密隧道、mTLS | ADR-004 | GATE-03 / GATE-04 |
| 5 | 安全框架：TEE/StrongBox 身份、模板加密、防重放、不可撤销、不可重注册 | ADR-005 | GATE-01 / GATE-02 |
| 6 | 模块加载：ModuleManifest + ModuleRegistry，模块可增减，接口冻结 | ADR-010 | GATE-09 |
| 7 | 账户唯一：模板→账户，每人唯一，分布式保存，永久不可撤销/不可重注册 | ADR-006 | GATE-02 / GATE-07 |
| 8 | 硬件不绑定账户 | ADR-005 + ADR-006（A5） | GATE-07 |
| 9 | 人脸不确定 → 对话交叉验证（人脸+声纹+知识+行为+活体，多轮消歧） | ADR-007 | GATE-07 |
| 10 | 首次启动只告知摄像头/麦克风并申请权限，之后全流程无感 | ADR-008 + `onboarding.proto` | GATE-07 |
| 11 | 账户不是使用前提；L0 无账户 / L1 降级 / L2 需账户 / L2+ 需实时验证 | ADR-009 | GATE-10 |
| 12 | 受限模块提示不得模态、不得打断 | ADR-009 + `account_state.proto` S3 | GATE-07 |

---

## 3. 固定框架边界（摘要）

三层边界模型：

```
L3 业务面（可自由增减）        modules/*  —— 任意 ModuleManifest + 签名即可装卸
L2 扩展面（受约束扩展）        ①业务模块 ②capability ③存储后端 ④推理策略 ⑤UI表面
L1 冻结面（不可变语义）        ①信任链 ②账户派生 ③不可撤销 ④管道级序
                              ⑤网络参数 ⑥模块分级刻度 ⑦proto契约面 ⑧缺席即契约
```

**冻结面 F-01…F-20**：设备身份(F-01)、信任链(F-02)、防重放(F-03)、账户派生(F-04)、
不可撤销(F-05)、不可重注册(F-06)、硬件不绑账户(F-07)、管道级序(F-08)、
帧不可明文落盘(F-09)、网络底座(F-10)、网络参数(F-11)、模块分级刻度(F-12)、
模块接口冻结(F-13)、模块准入(F-14)、对话交叉验证(F-15)、非模态(F-16)、
账户非门槛(F-17)、一次性告知(F-18)、存储语义(F-19)、缺席即契约(F-20)。

> F-21（契约源位置）由 PROJECT-001B 的 ADR-018 新增。

**冻结方式**：三层叠加。
- L1 契约层：proto `reserved` 保留字段号；破坏性变更必须新 major 包并行迁移
- L2 哈希层：`freeze.lock` 记录冻结文件的 sha256；CI 比对
- L3 流程层：变更冻结文件必须提 `FROZEN-CHANGE` 记录 + ARCH 签署

**为什么用"缺席即契约"**：API 的存在性本身就是一种能力声明。
`account.proto` 里没有 `DeleteAccount`，就不存在"前端偷偷调删除"这条路径，
也不需要在文档里写"请勿调用删除"。契约的**空缺**比注释更难被绕过，因为它是被编译器强制的。

---

## 4. ADR 列表与关键决策

| ADR | 标题 | 状态（当前） | 冻结面 | 门禁 |
|---|---|---|---|---|
| ADR-001 | 前后端分离与薄前端 | **ACCEPTED** | F-01, F-09 | GATE-05 |
| ADR-002 | 无感识别管道 | **ACCEPTED** | F-08, F-09 | GATE-06 |
| ADR-003 | 分布式节点模型 | **ACCEPTED** | — | GATE-08 |
| ADR-004 | EasyTier 网络底座 | **ACCEPTED** | F-10, F-11 | GATE-03/04 |
| ADR-005 | 安全框架与信任链 | **ACCEPTED** | F-01…F-03, F-07 | GATE-01/02 |
| ADR-006 | 账户唯一性与不可撤销 | **ACCEPTED** | F-04…F-06, F-19 | GATE-02/07 |
| ADR-007 | 对话交叉验证 | **ACCEPTED** | F-15, F-16 | GATE-07 |
| ADR-008 | 渐进式无感注册 | **ACCEPTED** | F-18, F-08 | GATE-07 |
| ADR-009 | 模块分级与账户非门槛 | **ACCEPTED** | F-12, F-16, F-17 | GATE-07/10 |
| ADR-010 | 模块加载机制 | **ACCEPTED** | F-13, F-14, F-20 | GATE-09 |

> 签署由 PROJECT-001B 完成（ARCH + SEC 双签）。ADR-014…017 仍为 DRAFT。

### ADR-001 前后端分离与薄前端

- **决策**：前端只有显示/交互/采集/权限/前台服务 + 契约编解码/mTLS/密封件搬运。零业务逻辑、零生物材料持久化、零密钥材料。服务端是唯一权威，客户端只 `Report*` 不裁决。
- **理由**：唯一一份逻辑实现；信任边界收敛到受控节点；升级不对称（策略服务端热更、接口冻结）。
- **替代（拒）**：端侧全栈（逻辑分叉 + 安全逻辑暴露在可 root 边缘，违约束 1）；端侧"薄但可训练"（阈值漂移）；端侧缓存决策（形成账户枚举侧信道）；端侧判活体（活体必须与模板同域计算）；纯 BFF（中心单点，与对等模型冲突）。
- **影响**：+ 攻击面收敛、可静态门禁；− 断网降级、前台服务保活与能耗成一等公民、带宽成本、无 StrongBox 设备必须显式降级。

### ADR-002 无感识别管道

- **决策**：五级固定单向不可跳级，每级独立契约+审计，`trace_id` 贯通。采集策略服务端下发；帧 AEAD 密文过网、`frame_aad` 绑定 `request_id+session_id+frame_seq+modality+capture_ts`（**帧无法搬到别的模态或时槽**）；推理只回嵌入不回帧/模板；模板须跨会话稳定；L3→L4 单次原子 append。不确定必须显式输出，禁止取 top-1。
- **理由**：可审计、不可绕过（跳级需伪造需密钥参与的产物）、最小暴露、性能可控。
- **替代（拒）**：端侧生成模板（**最危险的捷径**：绕过阈值策略且污染不可撤销账户）；设备间直连比对（绕过账户唯一性）；上传原始视频；可配置 DAG（级序即安全语义）；缓存原始帧（延后决策跨场景误配）；"最近一次结果"顶替本次推理。
- **影响**：+ 可预测、可分阶段扩展；− 带宽成本、受最弱节点影响、五份版本负担、调试需 fixture（不能伪造中间结果联调）。

### ADR-003 分布式节点模型

- **决策**：同构节点（无"纯客户端"形态）；严格对等（无 master/primary/admin）；能力驱动而非身份驱动（禁 `if (nodeId == ...)`）；capability 全局唯一所有权，冲突走 witness 仲裁、**禁 LWW**；声明≠事实（用前探测 `verified`）；发现/路由在 EasyTier 内完成；账本全网复制；节点间零信任。
- **理由**：中心是单点故障也是单点审查对象；无中心即没有"集中存储所有模板"的攻击目标。
- **替代（拒）**：中心服务器；纯 P2P 无注册表（发现不可审计、冲突退化为 gossip 不确定状态）；角色化节点（角色化即身份化）；超级节点当事实中心（换个名字的中心 + 违反"账户非门槛"）；LWW（分区恢复双写）；静态配置能力（无法适应后台限制/温度/电池）。
- **影响**：+ 可用性、隐私、横向扩展；− 最终一致（`RECONCILING` 必须正常状态且不得呈现为失败）、冲突解决必须真实现、无中心无权威时钟、调试复杂度上升。脑裂需能力租约（ADR-012）。

### ADR-004 EasyTier 网络底座

- **决策**：唯一底座，禁任何替代/旁路组网。网段 `10.144.144.0/24`，`.1` 保留，`.2-.254` 分配；**冲突时拒绝上线并非模态提示，不静默改址**。mTLS 强制，无明文端口。**双层加密**：隧道 + 应用层 AEAD。NAT 穿透强制，relay 兜底**仅网内**；**禁 exit node / 子网代理**。**禁默认 network-secret**：per-deployment ≥32B CSPRNG、带外分发、禁命令行传参、禁日志/崩溃/CI 默认值/文档示例；测试与 CI 同样必须用独立 secret，无 secret 则 skip 并标注，**不得用默认值"跑通"**。
- **理由**：唯一底座 = 唯一攻击面；`/24` 覆盖 253 节点且可静态推理；禁 exit node 因系统不需要该能力，只增外流路径。
- **替代（拒）**：Tailscale/ZeroTier（外部协调控制平面）；纯 WireGuard（无 NAT 穿透自动化、无内建发现）；双层网络栈（冗余+两套密钥）；启用 exit node；跨部署共享 secret（**直接违约束**）；"先用默认 secret 联调"（默认值出现在日志/截图/CI 后长期无法区分真随机与默认）。
- **影响**：+ 组网对用户透明、排障路径唯一、爆炸半径隔离；− 依赖上游版本、relay 下吞吐下降、secret 轮换运维负担、虚拟/物理 IP 双语义排障。关键：secret 轮换不得影响账户（账户在账本里，不在网络里）。

### ADR-005 安全框架与信任链

- **决策**：TEE/StrongBox 内生成非导出密钥（`ES256`/`Ed25519` 冻结），`node_id` 由密钥派生；三级材料分离（`identity_key` 永久 / `transport_cert` 可轮换 / `ledger_key` 可轮换）；无 StrongBox 必须显式标记且**不得担任账户级签名**。信任链 `key-attestation-v1` + 挑战响应，可随时刷新；`channel_binding = sha256(client_nonce‖server_nonce‖TLS_exporter)` 防通道重放。两级信封（DEK 加密数据 → KEK 包裹 DEK → KEK 绑定 TEE 永不可导出）；AAD 绑定 `store_class+owner+seq`；**`Unseal` 永不返回明文**。防重放三层：`ts ±60s` / `nonce ≥16B` / `counter` 严格递增。**设备吊销 ≠ 账户吊销**；密钥轮换不改 `node_id` 与账户。模板/账户结构**无硬件字段**。
- **理由**：TEE 是唯一能同时满足"身份不可伪造"与"密钥不可导出"的地方；不可撤销 ⇒ **不允许任何调试模式**（`--insecure` 即永久漏洞）；防重放单层都有已知绕过；设备吊销与账户吊销分离否则"手机丢了"就账户消失。
- **替代（拒）**：软件密钥+密码（root 设备可完全伪造）；允许导出密钥做备份（失去 TEE 意义）；只用时间窗防重放；明文模板+文件系统加密（密钥管理漂移、跨设备复制后可离线爆破）；集中 CA + 吊销账户证书（**把"账户可撤销"变成诱惑**）；允许注销重注册（违约束 7）；`node_id` 作归属证明（违约束 8）；明文模板同步给其他节点；`--insecure` 后门。
- **影响**：+ 身份不可伪造、材料不出密封域、设备丢失不影响账户；− StrongBox 批量签名慢需多密钥策略、轮换流程必须写清、防重放需状态成本、调试只能靠 fixture 与观测事件（不能关校验）。

### ADR-006 账户唯一性与不可撤销

- **决策**：
  ```
  canonical_template_digest = SHA-256( deterministic-v1(canonical_template_bundle) )
  account_id = base64url( HMAC-SHA256( K_framework, canonical_template_digest ) )[0..16 bytes]
  ```
  `K_framework` 为冻结框架级盐，所有节点一致，参与派生但不可从任何节点导出。HMAC 而非裸 SHA：裸 SHA 泄漏"模板内容相同"（可跨部署关联分析）。无 Create/Delete/Revoke/Unlink/Reset；写入仅 `ResolveAccount` + `AugmentAccount`（幂等 upsert）。账本**仅 append**，settled 需 **≥2 个不同节点凭证**，**Merkle 摘要**使分歧可证明，冲突**首个见证优先**（禁 LWW），每次写入必带 `WriteAuthorization`（`trace_id` + 策略引擎签名令牌 + 有效期）。账本不可用时进入 `RECONCILING` 按 ADR-009 降级，**不静默新建账户**。
- **理由**：无中心下唯一性必须由内容派生天然保证；append-only 让"不可撤销"从政策变成可验证事实；见证门槛 ≥2 才能区分"真实写入"与"该节点被攻陷"。
- **替代（拒）**：用户名/邮箱注册（凭据可重注册可冒名可撤销）；中心分配 id（单点且不可证伪）；裸 SHA（隐私侧信道）；first-write-wins 无见证（单节点被攻陷即可抢身份）；LWW CRDT（分区恢复身份分叉）；**允许删除+重新注册**（违约束 7，且让所有质量阈值失去约束力）；账户绑设备（违约束 8）；软删除 tombstone（墓碑本身就是"曾经存在"的记录）。
- **影响**：+ 唯一性可离线验证、无中心单点、审计可回放；− 用户没有注销功能（**必须写进首启告知**）、无法修正错误故阈值必须保守、`K_framework` 保护成关键、存储只增不减需 append-only checkpoint 压缩。**隐私删除权冲突 → R-07，需 ADR-014 去标识化 + 密钥销毁出口（不删账本）**。

### ADR-007 对话交叉验证

- **决策**：触发于 `AMBIGUOUS`/`VERIFICATION_REQUIRED`；**活体失败不进入消歧**（活体是二值安全门，用"聊"过活体是设计错误）。因子集冻结为 FACE/VOICEPRINT/KNOWLEDGE/BEHAVIOR/LIVENESS；**逐轮单因子**；`max_rounds = 3` 冻结；每轮新鲜 nonce 绑定 `session+round+候选集`（录音完全无效）；`VERDICT_UNRESOLVED` 是**良性结果**按 ADR-009 降级。**契约层无打断原语**；`modal_blocking` 恒 false 且存在只为可测；投递通道被动优先；对话期间用户当前任务继续运行；`user_task_label` 使服务端优先选"无需用户动作"的因子；离开/遮挡/停说即静默中止。声纹会话内使用，不入库。
- **理由**：打断摧毁无感前提而无感是全局前提；逐轮单因子降低认知负担；挑战绑定防录音攻击；3 轮上限 = 冻结打扰预算。
- **替代（拒）**：不确定就拒绝重试；**模态弹窗请求配合（最常见错误设计）**；一次全问五因子；无限轮对话；对话承担活体判定；知识因子用手势/输入框；静态 passphrase（属于账户凭据，与"生物模板唯一账户"冲突且可分享）；持久化声纹；客户端自行决定是否对话。
- **影响**：+ 不打扰前提下利用多因子；− 延迟更高、依赖语音通道、知识因子文案是安全资产、候选集轮次间变化的收敛逻辑复杂。残余风险 R-14（知识因子被旁听者学到）。

### ADR-008 渐进式无感注册

- **决策**：一次告知、一次申请；告知文档由**服务端签名下发**，客户端不得改写/弱化，展示前校验 `content_digest`；**必须如实包含不可撤销性**（法务要求）；之后禁止任何再提示；权限被拒不重弹；**首启告知本身也不得用阻塞模态全屏**。状态机 `PASSIVE_OBSERVE → CANDIDATE_FORMING → TEMPLATE_STABLE → LINKED → (AUGMENTING)`，**服务端权威**；客户端无 Commit/Register/Promote；本服务**不产生任何 UI 事件**；`progress` 量化下发；全阶段（含 `STARVED`）持续观察；L3→L4 单次原子 append 失败整体回滚**不留半成品账户**。**高门槛**：`min_sessions ≥ 3` 且**跨不同时间段**；inter_consistency 最高（最关键）；liveness 中高；angle 中；noise 低。阈值冻结且版本化，**可以变松但只影响未来新链接**；**用户不可自行调严格度**。质量回退正常，不惩罚不通知。
- **理由**：不可撤销 → 高门槛是全项目最关键的因果链；权限是注册的**唯一**前置；服务端权威防止伪造"我注册好了"。
- **替代（拒）**：用户点"注册我"按钮（非无感，违约束 10）；首次即强制完整注册（首用光线姿态差 → 永久劣质模板）；低门槛快注册后改善（augment 无法替换）；**允许重新注册修正质量（违约束 7）**；允许用户调严格度；客户端本地判定阶段并上报；首启后再问"要开始注册吗"；权限被拒后反复弹（违约束 12）；单张照片快速建模板。
- **影响**：+ 零操作获得账户、模板质量高、同意内容可审计；− **注册可能耗时数小时到数天**，故 L0/L1 是刚需；多时段样本略增留存面；部分设备可能永远 `STARVED` → "未注册"必须是正常状态。**最严重可能缺陷：多设备同时观察同一人若派生不一致会产生两个 `account_id`** → 跨节点一致性是 PROJECT-012 关键验收。

### ADR-009 模块分级与账户非门槛

- **决策**：`AccountReq` 四值语义与**数值序 0..3 冻结**（`REQ_NONE`/`REQ_DEGRADED_ALLOWED`/`REQ_ACCOUNT_READY`/`REQ_REALTIME_VERIFICATION`）。级别由模块**声明**（注册后不可变），不是运行时协商——**协商式允许模块自行把 L1 抬成 L2，从而恢复门槛**。框架是唯一判定者。`EvaluateRequirement` **永不返回阻断结论**（**没有 `OUTCOME_BLOCKED`**）；降级自动且静默；客户端无 `SetState`。提示表面**仅三种**：`chip`/`banner`/`inline_status`；文案走冻结文案库；severity 仅 `HINT_PASSIVE`/`HINT_TRANSIENT`，**没有"高危"级别**；提示**可忽略**。L2 依赖持久状态，L2+ 依赖**事件**（`READY` 不让 L2+ 自动可用）。
- **理由**：账户非门槛是产品底线——账户需数小时到数天，任何"先注册才能用"让产品前几天完全不可用；提示可忽略性可测；缺席即契约让"能不能挡住用户"在类型层面无解。
- **替代（拒）**：首启要求注册/登录；登录门；弹窗"请先完成人脸注册"；动态协商分级；"仅本次"强制账户检查开关；模块自判账户状态；toast 无限重复；增加 `OUTCOME_BLOCKED`（**一旦存在就会被使用**）；设置页改账户状态开关。
- **影响**：+ 永远可用、集中可审计、提示可静态检查；− 每个模块都要设计降级形态、L0/L1 需明确规划、L2+ 在账户未就绪期实际不可用需诚实但非模态呈现。R-17：模态弹窗可能经"看起来不像弹窗"路径回流 → GATE-07 扫全仓含 `modules/**`。

### ADR-010 模块加载机制

- **决策**：manifest 是唯一入口（**无 manifest 不执行**）；11 项必需字段；签名 = Ed25519 over canonical bytes（排除自身字段），**注册时 + 每次加载时双重验签**（消除 TOCTOU）；`framework_api` 必须在冻结窗口内，**窗口外拒绝、不兼容化**；`module_id` **移除后永不复用**；`entrypoint` 是宿主可解析描述符而非模块自定义加载指令；registry 是运行时权威；注册/注销进 append-only ledger；注销**不删除**其产生的数据；模块在沙箱宿主内执行，只能经冻结契约通信，无反射宿主/无直连 DB/无自开端口/无自弹窗/无直写账本；模块网络经宿主代理且只能走 `10.144.144.0/24`。
- **接口冻结规则**：新增字段/rpc/enum 值 → `minor`+1；改字段号/删字段/改类型/改方法签名/改包名/删 RPC → 禁止，必须 `major`+1 → `v2` 并行包，旧 major 只读不删保留至少一个完整发布周期。
- **理由**：签名 + 加载时复验消除验后替换；**自动兼容化会掩盖不兼容**，让安全问题延后到运行时；ID 不复用是签名体系基本要求。
- **替代（拒）**：类路径硬编码；动态 dex 无签名；只在安装时验签；自动兼容化适配层；模块 ID 可复用；模块直连宿主 DB；模块自带页面自弹窗；模块自带网络栈；删旧 major 包；远程仓库自动安装。
- **影响**：+ 模块独立发版增删、准入可审计、接口稳定；− 沙箱化是实打实工作量、签名信任根管理需 ADR-013、多 major 并存维护成本、模块 UI 自由度受限。**沙箱逃逸 = 单个恶意模块即突破 ADR-001/005** → R-12。密钥吊销只吊**发布者**密钥，**绝不吊销账户**。

---

## 5. 接口契约草案

```
proto/framework/v1/framework.proto
proto/onboarding/v1/onboarding.proto
proto/capture/v1/capture.proto
proto/auto_register/v1/auto_register.proto
proto/account/v1/account.proto
proto/account_state/v1/account_state.proto
proto/identification/v1/identification.proto
proto/dialog/v1/dialog.proto
proto/module/v1/module.proto
proto/node_capability/v1/node_capability.proto
proto/storage/v1/storage.proto
proto/passive/v1/passive.proto
```

契约全局规则：删除字段号必进 `reserved`（不复用/不重编号）；仅加性变更 + `minor` bump；破坏性变更走 `v2` 并行包；服务端不信任客户端上报的结果字段；确定性序列化；枚举不承载权限语义；每个 service 必须有缺席即契约清单；每个 message 留 reserved 尾段。

各契约关键内容（本阶段为草案，冻结与实现见 PROJECT-001）：

- **framework**：前后端接口、会话、错误码目录；`FrontendCapabilityKind` 白名单。
- **onboarding**：一次性告知、权限、同意记录；无 `RePrompt*`。
- **capture**：渐进式采集、质量判断、采集状态机；`QUALITY_ACCEPT_BEST` 永久保留。
- **auto_register**：自动注册、**分片提交**（全部到位才组装）、**只读唯一性检查**（强制 `pipeline_proof`）。
- **account**：账户、**承诺**（Pedersen）、**辅助数据**（非身份性）、**永久性证明**。
- **account_state**：账户状态机 + 冻结相变表 + 状态推送；无 `REVOKED`/`DELETED`。
- **identification**：识别、候选集（k-匿名下限）、对话触发。
- **dialog**：对话挑战、知识因子（熵下限 + 旁听风险）、消歧状态；无 `ShowDialog`。
- **module**：模块注册、发现、可用性检查。
- **node_capability**：节点能力、描述性角色、租约、gossip 反熵。
- **storage**：**Shamir 分片**（顺序：明文→分片→每片密封→分发）、读写、定位、反熵。
- **passive**：无感触发、后台识别预算。

### 模块分级与 `account_req` 映射

| capability 类别 | 建议级别 | 降级形态（L1 要求） |
|---|---|---|
| `ui/*`, `hud/*`, `system/status`, `capture/*`, `passive/presence`, `link/*`, `module/registry`, `capability/*` | **L0** | 无需降级 |
| `context/personalized_sort`, `context/room_preference`, `notify/smart_filter`, `search/personalized_rank` | **L1** | 全局默认排序 / 设备默认偏好 / 启发式过滤 / 通用排序 |
| `automation/*`, `wallet/*`, `profile/identity_*`, `unlock/personal`, `access/private_store`, `audit/owner_scoped_log` | **L2** | — |
| `unlock/sensitive`, `presence/high_assurance`, `dialog/*` | **L2+** | — |

规则：声明级别必须等于建议级别，更高需 `override_reason`（**升级需理由，降级自由**）。Manifest 校验规则 GR-01…GR-08。L1 强制要求：存在**可用的**降级实现、有 `degraded_behavior_id`、host 去重、降级结果语义可区分。

### EasyTier 多设备测试拓扑

**T1 三设备最小基线**：Phone A `.11`（家用 NAT）+ Phone B `.12`（**对称 NAT**）+ Node C `.13`（家庭常驻）— 8 项检查：虚拟 IP 无重复、3 条 mTLS 通道、对称 NAT 走**网内** relay、无 exit node、抓包无隧道外明文、`channel_binding` 一致且每次不同、断开 C 后 A/B 仍可识别、三节点同时断网恢复后 `merkle_root` 收敛一致。

**T2 四设备异构 NAT**：+ Phone D `.14`（**运营商 CGNAT**）+ Node E `.15`（**无 StrongBox** → 软件密钥标记，不得担任账户级签名者）。

**T3 secret 轮换**：生成 v2 → 滚动更新 → **验证轮换期间账本可达、账户不受影响** → 作废 v1 → 旧 secret 不出现在日志/配置快照 → 跨部署 secret 无法入本部署。

---

## 6. 任务卡拆分（PROJECT-001 … PROJECT-016）

| ID | 角色 | 范围 | 测试命令 |
|---|---|---|---|
| PROJECT-001 | PROTO | proto 基线与代码生成链路 | `tools/contract/compile.sh` |
| PROJECT-002 | SERVER+PROTO | FrameworkService 骨架与握手/版本协商 | `kotlin test -m server` |
| PROJECT-003 | SEC+NET | mTLS 通道与 TEE 设备身份 | `gate-trust-algorithms.sh` |
| PROJECT-004 | NET | EasyTier 底座落地与多设备拓扑 | `verify-topology.sh --topology T1/T2/T3` |
| PROJECT-005 | QA | 前端 allowlist 静态门禁扫描器 | `gate-frontend-allowlist.sh --self-test` |
| PROJECT-006 | FE+PROTO | 采集契约落地与前台服务骨架 | `kotlin build -m androidApp` |
| PROJECT-007 | SERVER | 无感注册状态机骨架 | `gate-no-client-phase-assert.sh` |
| PROJECT-008 | SERVER+SEC | 账户唯一性账本与幂等 upsert | `gate-account-id.sh` |
| PROJECT-009 | SERVER | 对话交叉验证编排骨架 | `gate-dialog-round.sh` |
| PROJECT-010 | MOD | 模块加载器与沙箱宿主骨架 | `gate-module-signature.sh` |
| PROJECT-011 | FE+MOD | 账户分级评估与非模态提示 | `gate-no-blocked-outcome.sh` |
| PROJECT-012 | SERVER | 分布式存储与跨节点一致性 | `gate-no-delete-path.sh` |
| PROJECT-013 | FE+SERVER | 被动感知与 L0 能力通道 | `gate-non-modal.sh` |
| PROJECT-014 | SERVER | 节点能力注册与所有权仲裁 | `gate-capability-ownership.sh` |
| PROJECT-015 | QA | 端到端干跑（无账户，L0 通路） | `tools/e2e/dryrun.sh` |
| PROJECT-016 | QA+ARCH | 门禁流水线与冻结签署 | `verify-freeze.sh` + `gate.sh` |

每卡含：ID、背景、目标、接口、安全要求、验收标准、测试命令、禁止事项。
**PROJECT-001 是其余卡的前置。** 依赖关系：`001 → {002,003,005,006,010,011}`；
`002 → {007,008,009,012,014}`；`003+004 → {008,012}`；`006 → 013`；
`{002,004,006} → 015`；全部 → `016`。

---

## 7. 风险登记册与门禁清单

### 风险（18 条）

| ID | 风险 | 概率 | 影响 | 门禁 |
|---|---|---|---|---|
| R-01 | 无 StrongBox 设备承载账户级签名 | 中 | 严重 | GATE-01 |
| R-02 | 密钥材料在内存/日志/崩溃栈泄漏 | 中 | 严重 | GATE-01 |
| R-03 | 软件密钥设备混入敏感路径 | 中 | 高 | GATE-08 |
| R-04 | OEM attestation 不一致致误拒 | 高 | 中 | GATE-01 |
| R-05 | EasyTier 上游漏洞/停更 | 中 | 高 | GATE-03 |
| R-06 | network-secret 泄漏 | 中 | 严重 | GATE-04 |
| R-07 | 不可撤销与隐私删除权冲突 | 高 | 高 | GATE-02 |
| R-08 | `K_framework` 泄漏致离线关联 | 低 | 高 | GATE-02 |
| R-09 | 断网时能力过度丧失 | 中 | 中 | GATE-07 |
| **R-10** | **跨节点模板派生不一致 → 同一人两个账户** | 中 | 严重 | GATE-02 |
| R-11 | 时钟漂移致合法请求被拒 | 中 | 中 | GATE-01 |
| R-12 | 模块沙箱逃逸 | 中 | 严重 | GATE-09 |
| R-13 | 多版本共存致隐式行为耦合 | 中 | 中 | GATE-09 |
| R-14 | 知识因子被旁听者学到后复用 | 中 | 中 | GATE-07 |
| R-15 | 用户不理解"为何还没有账户" | 高 | 中 | GATE-07 |
| R-16 | 高质量模板与数据最小化冲突 | 中 | 中 | GATE-02 |
| R-17 | 模态弹窗经"看起来不像弹窗"路径回流 | 中 | 高 | GATE-07 |
| R-18 | 弱网背压致帧堆积 | 中 | 中 | GATE-06 |

> 后续阶段新增：R-20…R-28（见 `reports/PROJECT-001B.md`）。

### 门禁（12 组，无豁免）

```
GATE-01  gate-trust-algorithms.sh  gate-replay-window.sh  gate-sealed-blob.sh
GATE-02  gate-no-delete-path.sh  gate-account-id.sh  gate-no-hardware-binding.sh
         gate-witness-threshold.sh
GATE-03  gate-network-params.sh
GATE-04  gate-no-default-secret.sh
GATE-05  gate-frontend-allowlist.sh
GATE-06  gate-pipeline-order.sh  gate-trace.sh
GATE-07  gate-non-modal.sh  gate-no-blocked-outcome.sh
         gate-no-identity-in-enumeration.sh  gate-no-reprompt.sh
GATE-08  gate-capability-ownership.sh  gate-no-role-bias.sh
GATE-09  gate-module-signature.sh  gate-module-api-window.sh
         gate-no-classpath-discovery.sh
GATE-10  gate-account-req-mapping.sh
GATE-11  gate-contract.sh
GATE-12  verify-freeze.sh
```

> 本阶段门禁为**规则定义**；脚本与实测落地见 PROJECT-001。

### 冻结变更流程（FROZEN-CHANGE）

```
1. PR 附 FROZEN-CHANGE 记录：改动的 F-NN / 语义差异 / 影响面与迁移窗口 / 是否触及缺席即契约
2. 双签：ARCH + SEC（涉 F-01..F-19）；仅 ARCH（其余）
3. ./tools/gate/gate.sh 全通过
4. 刷新 freeze.lock；ADR 由 DRAFT → ACCEPTED 或新增 ADR 并标旧 ADR SUPERSEDED
5. 记录进 CHANGELOG-frozen.md
```

---

## 8. 文件路径

```
framework/docs/PROJECT-000/README.md                    执行摘要 + 12 约束矩阵
framework/docs/PROJECT-000/01-framework-boundary.md     F-01..F-20 / E-01..E-08 / 缺席即契约 / 前端 allowlist
framework/docs/PROJECT-000/02-module-grading.md         L0/L1/L2/L2+ + account_req 映射 + GR-01..08 + 决策表
framework/docs/PROJECT-000/03-easytier-topology.md      T1/T2/T3 拓扑与检查点 + secret 管理规范
framework/docs/PROJECT-000/04-task-cards.md             PROJECT-001..016
framework/docs/PROJECT-000/05-risk-and-gates.md         R-01..18 + GATE-01..12
framework/docs/PROJECT-000/06-repo-layout.md            目标文件树 + 分层规则 + 命名约定
framework/docs/adr/README.md                            ADR 索引与状态
framework/docs/adr/ADR-001..ADR-010-*.md                10 个 ADR
framework/freeze/FROZEN-FRAMEWORK.yaml                  冻结轴/可扩展轴/缺席即契约/门禁
framework/freeze/freeze.lock                            sha256 锁定
network/easytier/easytier.frozen.params.yaml            网络参数冻结唯一来源
proto/*/v1/*.proto                                      12 个契约
```

---

## 9. 本阶段未做的事（Negative scope）

- 未实现任何推理、匹配、模板算法
- 未实现账户业务逻辑（只有派生与幂等规则）
- 未引入 Gradle/模块化改造
- 未生成 proto 代码
- 未写 EasyTier 部署脚本
- **未设计任何绕过安全框架的路径**，包括"调试后门"、"仅本地测试用明文模板"、"用默认 network-secret 快速联调"
- 未写任何业务实现代码（仅 `.md` / `.proto` / `.yaml`）
- 未修改任何 `.kt` 文件，未改 `project.yaml`

---

## 10. 下一步建议

1. **先签 ARCH + SEC**：10 个 ADR 从 DRAFT 转 ACCEPTED，刷新 `freeze.lock`。
2. **启动 PROJECT-001（PROTO）**——它是唯一真正的瓶颈，其余 15 张卡全部依赖它。
3. **R-10 提到最高优先级做验证设计**：跨节点派生不一致会产生两个 `account_id`，且账户**不可撤销、不可重注册**——这是全项目唯一会造成"永久不可修复数据损坏"的缺陷。
4. **R-07 需要法务输入，不要等**：不可撤销与删除权的冲突不解决，产品无法上线。
5. **并行启动 PROJECT-005（QA，门禁）**：门禁应当**先于**实现落地。
6. **PROJECT-003/004 需真机与多网络环境**：至少 4 台设备 + 对称 NAT 与 CGNAT 两种链路。
7. **建议遗留三个待决问题**：① 断网时 L0 的本地降级白名单边界（ADR-015）；② 账本容量增长下的 append-only checkpoint 压缩策略（ADR-016）；③ 知识因子冻结文案库的初始内容与本地化范围（ADR-017）。
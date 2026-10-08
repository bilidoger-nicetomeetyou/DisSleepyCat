# 任务卡 — PROJECT-001C 启动批次

> 裁决：ARCH-001（2026-10-08，授权来源 PROJECT-001C）
> 冻结面依赖：`proto/**`（F-21）+ 已 ACCEPTED 的 ADR 决策段

**通用禁止事项（全部卡）**：
不写绕过安全框架的代码；不引入第二网络底座；不实现账户删除/撤销/重注册；
不引入模态弹窗打断用户；不引入端侧生物推理；不使用默认 network-secret；
不静默写账户；不修改 `proto/**` 字段号或包名（新增走 FROZEN-CHANGE + `refresh-lock.sh`）；
不移动契约源位置（ADR-018 / F-21，违者 GATE-11 G11-070 拦截）；
不提供 `--skip`/`--allow`/`--force`；不给门禁加豁免；
不修改 `tools/contract/fixtures/*.json` 与 `derivation-spec.md`（R-10 冻结面）。

---

## 批次 1（本轮启动）

### PROJECT-012 — 跨语言 R-10 闭环 【关键路径，最高优先】

- **背景**：R-10 的预言机 `--emit` 与 `--check` 共享同一份编码实现，能捕获
  "向量被误改 / 编码被无意改动"，**不能替代跨语言验证**。这是全项目唯一会造成
  永久不可修复数据损坏的缺陷的唯一未闭环项（`framework/freeze/R-10-STATUS.yaml`）。
- **目标**：Kotlin 实现对全部 **35 条** fixture 向量逐条一致，
  **9 个规范拒绝用例**行为一致；输出差异分析。
- **前置**（全部已就绪）：
  - `tools/contract/fixtures/derivation-spec.md` 已冻结（FIX-002，含 §1.6.1 永久承诺）
  - `deterministic-v1` 长度前缀 TLV 已冻结；**不得引入新编码、不得绕过 TLV**
  - `K_framework` 为永久承诺（长度固定 32 字节）
  - GATE-02 G02-060 每轮已执行 fixture
- **接口**：`tools/contract/fixtures/*.json`（4 文件 / 24 case）、
  `derivation-spec.md`、生成的 proto 类型（**首次执行 `generate.sh` 需先备好
  `protoc-gen-kotlin` 与 `protoc-gen-grpc-kotlin`**）
- **范围**（本卡必须实现）：

  | # | 内容 |
  |---|---|
  | 1 | `deterministic-v1` 编码器（TLV，域分离标签 0x01/0x02/0x03/0x11-0x14/0x20） |
  | 2 | **排序键 = 编码后记录字节升序**（不得用 `template_id`，见 FIX-002 G-1） |
  | 3 | `canonical_template_digest = SHA-256(bundle)` |
  | 4 | `account_id = base64url(HMAC-SHA256(K, digest))[0:16]` |
  | 5 | 全部 9 个拒绝用例（空 bundle / 重复记录 / 未知算法 / 未知量化 / 未知模态 / 空 template_ref / 记录数超限 / 单记录超限 / K 长度错误） |
  | 6 | `StorageService`：append-only 账本、见证法定数、Merkle、Shamir 分片族、定位、反熵 |

- **禁止事项**：
  | 禁止 | 原因 |
  |---|---|
  | 修改 `fixtures/*.json` 或 `derivation-spec.md` | 它们是 R-10 的**被测基准**，改了就等于自证通过 |
  | 引入 protobuf 序列化作为编码输入 | 规范明确禁止（默认值省略/map 顺序/字段声明顺序差异） |
  | 绕过长度前缀 TLV | 规范冻结 |
  | 实现 `Fold` / `Compact` | ADR-016 P0 禁止，门禁 G11-091 拦截 |
  | 实现 `Delete`/`Update`/`Truncate` | ADR-006 F-19，GATE-02 拦截 |
  | 持有或提交 `K_framework` 生产值 | ADR-006 §3.1，GATE-04 拦截 |

- **交付物**：
  1. Kotlin 实现（派生 + `StorageService` 骨架）
  2. **逐条一致性报告**：35/35，每条列出期望值与实测值
  3. **9 个拒绝用例行为报告**：每条列出期望异常类型/原因与实测
  4. **差异分析**：必须为空，或全部条目都有解释
  5. 报告 → `reports/PROJECT-012.md`

- **验收标准**（可机械验证）：

  | # | 标准 | 验证方式 |
  |---|---|---|
  | 1 | 35/35 向量逐条一致 | `kotlin test` 输出 + 报告 |
  | 2 | 9/9 拒绝用例行为一致 | 同上 |
  | 3 | 差异分析为空或全解释 | 报告 §差异分析 |
  | 4 | 未修改 fixture 与规范 | `git diff --exit-code tools/contract/fixtures/` |
  | 5 | 门禁全绿 | `./tools/gate/ci-entry.sh --with-self` |
  | 6 | `storage.proto` 无 `Fold`/`Compact` | GATE-11 G11-091 |

- **测试命令**：
  ```
  DSF_ALLOW_CODEGEN=1 tools/contract/generate.sh --out .build/gen
  ./kotlin test -m server
  ./tools/contract/fixtures/run-fixtures.sh
  ./tools/gate/gate.sh GATE-02
  ./tools/gate/ci-entry.sh --with-self
  ```
- **完成后**：R-10 降级为 MITIGATED（按 `R-10-STATUS.yaml` 的 6 步流程），
  放行 **PROJECT-008 的 8a 段**。**8b 段仍由 R-07 阻塞。**

---

### PROJECT-005 — 门禁规则维护 + CI 平台选型 【门禁先于实现】

- **背景**：12 组门禁规则层已完成（`tools/gate/rules/*.yaml`，全部进 freeze.lock）。
  本卡转为**规则维护 + CI 平台选型**。
- **目标**：① CI 平台选型并给出接线方案；② 建立门禁持续维护流程；
  ③ 收窄既有规则误报（按 PROJECT-001 `03-task-cards.md` 验收标准 ②）
- **前置**：ADR-018（F-21）已 ACCEPTED；`tools/gate/ci-entry.sh` 已就绪；
  GATE-11/12 已就绪
- **接口**：`tools/gate/ci-entry.sh`、`tools/gate/rules/GATE-*.yaml`、
  `tools/gate/runner.py`、`tools/gate/self-test.sh`
- **交付物**：
  1. CI 平台选型报告（至少比较 2 个候选：托管 vs 自建；给出理由）
  2. 接线方案（触发时机、必需检查项、日志保留、失败处理）
  3. 门禁持续维护流程（新增规则的路径：先改规则文件 → refresh-lock → 双签）
  4. 每条规则至少 1 个注入用例（纳入 `self-test.sh`）
  5. 报告 → `reports/PROJECT-005.md`
- **CI 入口契约（不得放宽）**：
  | 要求 | 实现 |
  |---|---|
  | 只依赖退出码 | 0=通过，非 0=阻断 |
  | 无跳过参数 | 不接受 `SKIP*` / `ALLOW*` |
  | 无软失败通道 | CI 侧不得标记"允许失败" |
  | 缺工具链 fail-closed | 缺 protoc/buf → **exit 2，不跳过当通过** |
  | 日志保留 | 完整输出 |
- **禁止事项**：不接受跳过参数；不设软失败通道；不把缺工具链当通过；
  不为通过 CI 而删规则；不在规则文件中写可执行逻辑。
- **测试命令**：
  ```
  ./tools/gate/gate.sh
  ./tools/gate/self-test.sh
  ./tools/gate/ci-entry.sh --with-self
  ```
- **验收标准**：260+ 断言全通过；13 注入全捕获；CI 接线方案可直接执行。

---

### LEGAL-R07 — 法务审查（异步，不占工程批次）

- **背景**：ADR-014（去标识化 + 密钥销毁出口）因 R-07 阻塞。
  不可撤销（F-05）与隐私删除权正面冲突。
- **目标**：对 L-01..L-12 给出**逐条书面**答复，为 ADR-014 提供法务输入，
  解除 PROJECT-008-8b 阻塞。
- **交付物**：法务答复（记录于 `reports/LEGAL-R07.md`）；ADR-014 据此转 ACCEPTED
  或明确标记为"约束冲突，需产品取舍"
- **L-04 特殊处置**：若法务要求销毁 `canonical_template_digest`，
  则与约束 7（不可重注册）**正面冲突**（digest 销毁 ⇒ 身份可被重新注册）。
  **不得由工程单方妥协**，必须升级为 ARCH + 产品决策并新建 ADR 记录该取舍。
- **测试命令**：`N/A`（文档审查）；落地后 `./tools/gate/gate.sh GATE-02`
- **禁止事项**：不得以"技术上可以绕过约束 7"作为答复；
  不得在未答复前放行去标识化实现上线。
- **报告**：`reports/LEGAL-R07.md`（已交付问题清单，见下）

---

## 批次 2（本轮并行启动）

### PROJECT-003 — mTLS 通道与 TEE 设备身份 【SEC】

- **背景**：约束 5 要求 TEE/StrongBox 设备身份与模板加密、防重放。ADR-005 已 ACCEPTED。
- **目标**：身份密钥生成与 `node_id` 派生、attestation 出示与校验、
  防重放三件套、凭据轮换、`SealedBlob` 两级信封、`WriteAuthorization` 签发器。
- **前置**：ADR-005 ACCEPTED；GATE-01 / GATE-04 已就绪；契约已冻结
- **接口**：`framework.proto`（`PresentCredential`/`RotateCredential`/`CryptoProof`）、
  `storage.proto`（`SealedBlob`/`WriteAuthorization`）
- **安全要求**：
  | # | 要求 |
  |---|---|
  | 1 | 私钥不出 TEE；算法仅 `ES256` / `Ed25519` |
  | 2 | 防重放三层：`ts ±60000ms` / `nonce ≥16B` / `counter` 严格递增 + 服务端高水位与 nonce 滑动窗口 |
  | 3 | 无 StrongBox 设备必须显式 `degraded` 标记，且**不得担任账户级签名者** |
  | 4 | `K_framework` 构建期注入，不进仓库、不进产物、不下发 |
  | 5 | 三级材料分离：`identity_key`（永久）/ `transport_cert`（可轮换）/ `ledger_key`（可轮换） |
  | 6 | **设备吊销 ≠ 账户吊销**：吊销设备只让该节点离线 |
- **禁止事项**：
  | 禁止 | 原因 |
  |---|---|
  | 提供导出私钥/明文密钥的调试接口 | 不可撤销体系下即永久漏洞 |
  | `--insecure` 开关 | 同上 |
  | 把 secret / salt / key 写入日志或默认值 | GATE-04 拦截 |
  | 软件密钥混入账户级签名路径 | 约束 5 + ADR-005 §5.1.4 |
  | 默认 network-secret | 约束 13 |
  | 实现账户删除/撤销 | F-05 |
- **交付物**：身份与防重放实现 + 测试；报告 → `reports/PROJECT-003.md`
- **验收标准**：
  1. 代码级不存在私钥导出路径
  2. attestation 失败握手被拒
  3. 重放同一 nonce / counter 回退被拒
  4. 无 StrongBox 节点 capability 可见降级标记，且未被选为账户级签名者
  5. `UnsealResponse.plaintext_returned` 恒 false
  6. `channel_binding` 两端可独立复算一致
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/gate/gate.sh GATE-01
  ./tools/gate/gate.sh GATE-04
  ```

---

### PROJECT-004 — EasyTier 底座落地与多设备拓扑 【NET】

- **背景**：约束 4 固定底座与网段。ADR-004 已 ACCEPTED；参数已冻结。
- **目标**：搭建拓扑 T1/T2/T3，落地 15 项冻结参数，验证 mTLS、NAT 穿透、
  网内 relay、per-deployment secret 轮换。
- **前置**：ADR-004 ACCEPTED；GATE-03 已就绪；
  **至少 4 台设备 + 对称 NAT 与 CGNAT 两种链路**；
  **两个独立的 per-deployment secret**（开发 + CI 各一）
- **接口**：`network/easytier/easytier.frozen.params.yaml`、
  `network/easytier/rules.yaml`、`network/easytier/verify-topology.sh`
- **安全要求**：
  | # | 要求 |
  |---|---|
  | 1 | per-deployment secret ≥32B CSPRNG、带外人工分发 |
  | 2 | **禁命令行传参**（shell history） |
  | 3 | 禁 exit node / 子网代理；relay 仅 `10.144.144.0/24` |
  | 4 | CI 无 secret 时 skip 并标注，**不得用默认值跑通** |
- **禁止事项**：
  | 禁止 | 原因 |
  |---|---|
  | 默认 network-secret（含测试/CI/文档示例） | 约束 13，GATE-04 拦截 |
  | 引入 Tailscale / ZeroTier / WireGuard 直连 / FRP 临时组网 | F-10 唯一底座 |
  | 启用 exit node | ADR-004 §决策 5 |
  | 提交 secret 或写进测试常量 | GATE-04 |
  | 硬编码参数绕过冻结文件 | GATE-03 |
  | **单链路验证冒充多链路** | 验收标准要求 T1(对称NAT) + T2(CGNAT) 均通过 |
- **交付物**：T1/T2/T3 拓扑与验证报告；报告 → `reports/PROJECT-004.md`
- **验收标准**：
  | 拓扑 | 检查项 |
  |---|---|
  | T1 | 8 项全过（IP 无重复 / 3 条 mTLS / 对称 NAT 网内 relay / 无 exit node / 抓包无隧道外明文 / channel_binding 一致且每次不同 / 断开 C 后 A·B 仍可识别 / 三节点断网恢复后 merkle_root 收敛一致） |
  | T2 | 6 项全过（CGNAT 入网 / 无 StrongBox 节点降级标记 / 账户级签名未分配给它 / 任一节点离线 L0·L1 仍可用 / 分区恢复无双写 / IP 冲突时拒绝上线并非模态提示） |
  | T3 | 4 项全过（轮换期间账户可达性不受影响 / 旧 secret 失效 / secret 不出现在日志·配置快照 / 跨部署 secret 无法入本部署） |
- **测试命令**：
  ```
  ./network/easytier/verify-topology.sh --topology T1
  ./network/easytier/verify-topology.sh --topology T2
  ./network/easytier/verify-topology.sh --topology T3
  ./tools/gate/gate.sh GATE-03
  ./tools/gate/gate.sh GATE-04
  ```

---

### PROJECT-017 — Android 应用壳 【FE，DECISION-005 新建】

- **背景**：ADR-001 要求前端持有前台服务与生命周期管理，但无任何卡负责
  "应用骨架 + 前台服务宿主容器"。PROJECT-006 聚焦采集契约，其"前台服务骨架"
  指采集服务，不等于应用级宿主容器。
- **目标**：应用骨架、Activity/Compose 宿主、前台服务宿主容器、常驻被动指示。
- **前置**：PROJECT-002（握手/会话）、PROJECT-006（采集会话在其内运行）
- **范围内**：S1 `Application` 依赖装配 · S2 Activity 仅承载非模态表面 ·
  S3 前台服务宿主容器与 `SessionState` 映射 · S4 前台服务类型与权限对应 ·
  S5 常驻被动活动指示
- **范围外（明确禁止）**：

  | 禁止项 | 依据 |
  |---|---|
  | 账户状态判定 / `AccountReq` 判定 | ADR-001；判定只来自 `EvaluateRequirement` |
  | 生物推理 / 模板比对 | ADR-001 |
  | 模态表面（`AlertDialog`/`Dialog`/全屏遮罩/浮窗/强提醒） | ADR-009 F-16 |
  | 帧落盘 | ADR-002 F-09 |
  | 明文密钥 / network-secret | ADR-005 / ADR-004 |
  | 账户写操作 | ADR-006 F-05 |

- **测试命令**：
  ```
  ./kotlin build -m androidApp
  ./tools/gate/gate.sh GATE-05
  ./tools/gate/gate.sh GATE-07
  ```

---

## 批次 3（待批次 1/2 产出后启动）

| 卡 | 角色 | 范围 | 阻塞 |
|---|---|---|---|
| PROJECT-002 | SERVER | FrameworkService 骨架（9 rpc）+ 握手/会话 | 批次 1 门禁就绪 |
| PROJECT-006 | FE | 采集契约 + 前台服务（`CapturePolicy`/`RampPlan`/`QualityGate`） | 批次 1 |
| PROJECT-007 | SERVER | 注册状态机 6 态 + 分片提交 + 原子链接 | PROJECT-002 |
| PROJECT-008 | SERVER+SEC | **8a** 派生/upsert/见证；**8b** 去标识化 | 🔒 8a: R-10；🔒 8b: R-07 |
| PROJECT-009 | SERVER | 对话编排 + 知识因子熵评估 + 文案库 | PROJECT-002 |
| PROJECT-010 | MOD | manifest 双验签 + API 窗口 + 沙箱宿主 | 批次 1 |
| PROJECT-011 | FE+MOD | `EvaluateRequirement` + 非模态提示 + L0 离线白名单 | PROJECT-002；ADR-015 已 ACCEPTED |
| PROJECT-014 | SERVER | 能力注册 + 唯一所有权仲裁 + gossip 反熵 | PROJECT-002 |

## 批次 4（收尾）

| 卡 | 角色 | 范围 | 阻塞 |
|---|---|---|---|
| PROJECT-013 | FE+SERVER | 被动感知 + 无感触发 + 后台识别预算 | PROJECT-006 / PROJECT-017 |
| PROJECT-015 | QA | 端到端干跑（无账户 L0 通路） | R-10 闭环 |
| PROJECT-016 | QA+ARCH | CI 接线 + 冻结终签 | 全部实现卡 |

---

## 依赖图（冻结面依赖）

```
PROJECT-001C (裁决 + 启动)
   │
   ├─ 批次1 ── PROJECT-012 (R-10 闭环) ──┐   PROJECT-005 (门禁/CI)   LEGAL-R07 (异步)
   │                                    │
   ├─ 批次2 ── PROJECT-003 (SEC 身份) ───┼──> PROJECT-004 (NET 拓扑)
   │           PROJECT-017 (Android 壳) │
   │                                    │
   └─ 批次3 <───────────────────────────┘
              PROJECT-002 ──> 006/007/008/009/010/011/014
                                   │
        批次4 <───────────────────┘
              PROJECT-013 / PROJECT-015 / PROJECT-016

关键路径: PROJECT-012 → PROJECT-008(8a) → PROJECT-015 → PROJECT-016
```
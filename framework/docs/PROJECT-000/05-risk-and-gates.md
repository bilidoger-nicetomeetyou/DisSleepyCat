# 风险登记册与门禁清单

> 风险可追踪规则：每条风险有唯一 ID、owner 角色、缓解措施、对应门禁号与关联任务卡。门禁未实现前，风险状态保持 `OPEN`。

---

## 1. 风险登记册

| ID | 风险 | 概率 | 影响 | 缓解措施 | 门禁 | 任务卡 | 状态 |
|---|---|---|---|---|---|---|---|
| R-01 | 无 StrongBox 设备承载账户级签名，密钥被提取 | 中 | 严重 | 显式降级标记 + 禁止担任账户级签名者 + 能力广告可见 | GATE-01 | 003 | OPEN |
| R-02 | 密钥材料在内存/日志/崩溃栈中泄漏 | 中 | 严重 | 私钥不出 TEE；禁 payload 日志；崩溃报告清洗 | GATE-01 | 003 | OPEN |
| R-03 | 软件密钥设备混入敏感路径 | 中 | 高 | capability 标记 + 路由排除账户级签名 | GATE-08 | 014 | OPEN |
| R-04 | OEM attestation 行为不一致导致误拒 | 高 | 中 | OEM 矩阵 + 已知问题清单 + 显式降级而非静默放行 | GATE-01 | 003 | OPEN |
| R-05 | EasyTier 上游漏洞/停更 | 中 | 高 | 版本固定 + 回滚预案（不引入第二底座） | GATE-03 | 004 | OPEN |
| R-06 | network-secret 泄漏 | 中 | 严重 | per-deployment ≥32B + 轮换 + 禁止默认值（含测试） | GATE-04 | 004 | OPEN |
| R-07 | 不可撤销与隐私删除权冲突（法务） | 高 | 高 | ADR-014 去标识化 + 密钥销毁出口（不删账本） | GATE-02 | ADR | OPEN |
| R-08 | `K_framework` 盐泄漏导致离线关联 | 低 | 高 | 构建期注入 + 不入产物 + 轮换策略 | GATE-02 | 003 | OPEN |
| R-09 | 断网时能力过度丧失 | 中 | 中 | L0/L1 保持 + 断网降级白名单（ADR-015） | GATE-07 | 015 | OPEN |
| R-10 | 跨节点模板派生不一致 → 同一人生成两个账户 | 中 | 严重 | `deterministic-v1` 冻结 + 跨节点一致性测试（关键验收） | GATE-02 | 012 | OPEN |
| R-11 | 时钟漂移致合法请求被拒 | 中 | 中 | `SyncClock` + ±60s 窗口 + 实测校准 | GATE-01 | 003 | OPEN |
| R-12 | 模块沙箱逃逸 | 中 | 严重 | 沙箱独立里程碑 + 渗透测试 + 模块无特权 | GATE-09 | 010 | OPEN |
| R-13 | 多版本共存导致隐式行为耦合 | 中 | 中 | 兼容性矩阵 + API 窗口纪律 | GATE-09 | 010 | OPEN |
| R-14 | 知识因子被旁听者学到后复用 | 中 | 中 | 挑战 nonce + 时间窗 + 每轮不同问题 + 会话内使用 | GATE-07 | 009 | OPEN |
| R-15 | 用户不理解"为何还没有账户" | 高 | 中 | 克制的非模态 chip；不视为失败；L0/L1 体验支撑 | GATE-07 | 011 | OPEN |
| R-16 | 高质量模板与数据最小化冲突（留存长） | 中 | 中 | 阈值与留存策略一起评审；密文 + AAD 最小暴露 | GATE-02 | 007 | OPEN |
| R-17 | 模态弹窗经由"看起来不像弹窗"的路径回流 | 中 | 高 | GATE-07 扫描全仓含模块；无豁免 | GATE-07 | 005/011 | OPEN |
| R-18 | 弱网导致 L1 背压，帧堆积 | 中 | 中 | 服务端下发丢弃策略 + 端侧零队列堆积 | GATE-06 | 006 | OPEN |

---

## 2. 门禁清单（可执行）

每个门禁是一个可运行脚本，`./tools/gate/gate.sh` 聚合执行。**任一门禁 fail 即阻断合入；门禁不可通过配置或环境变量关闭。**

| 门禁 | 名称 | 校验内容 | 豁免 |
|---|---|---|---|
| GATE-01 | `gate-trust-algorithms.sh` | 算法仅 `ES256`/`Ed25519`；attestation 格式；时间窗常量 = 60000 | 无 |
| GATE-01 | `gate-replay-window.sh` | `Meta` 必填字段齐备；nonce ≥16B；counter 严格递增 | 无 |
| GATE-01 | `gate-sealed-blob.sh` | `UnsealResponse.plaintext_returned` 恒 false；无明文跨节点 | 无 |
| GATE-02 | `gate-no-delete-path.sh` | 账户/账本无 update/delete/truncate/compact/tombstone | 无 |
| GATE-02 | `gate-account-id.sh` | `account_id` 派生函数与冻结公式逐字符一致 | 无 |
| GATE-02 | `gate-no-hardware-binding.sh` | 账户/模板无硬件字段 | 无 |
| GATE-02 | `gate-witness-threshold.sh` | settled 阈值 ≥2 且不可配为 1 | 无 |
| GATE-03 | `gate-network-params.sh` | 生成配置与 `easytier.frozen.params.yaml` 逐键一致；无 exit node | 无 |
| GATE-04 | `gate-no-default-secret.sh` | 仓库/配置/测试/文档中无默认 network-secret | 无 |
| GATE-05 | `gate-frontend-allowlist.sh` | 前端无生物推理/模态/帧落盘/密钥常量/账户写/硬编码账户判断 | 无 |
| GATE-06 | `gate-pipeline-order.sh` | 无跨级 RPC；五级 trace 贯通 | 无 |
| GATE-06 | `gate-trace.sh` | 所有五级消息含 `Meta.trace_id` | 无 |
| GATE-07 | `gate-non-modal.sh` | 全仓无模态 API；`modal_blocking`/`modal_allowed`/`modal_required` 恒 false | 无 |
| GATE-07 | `gate-no-blocked-outcome.sh` | `RequirementOutcome` 无 `BLOCKED`；无客户端 `SetState` | 无 |
| GATE-07 | `gate-no-identity-in-enumeration.sh` | 未确认前响应无 `account_id` | 无 |
| GATE-07 | `gate-no-reprompt.sh` | 无 `RePrompt*`/`ShowConsent*`；首启告知含"不可注销"声明 | 无 |
| GATE-08 | `gate-capability-ownership.sh` | 能力所有权走 `Disposition` 仲裁；无 `force` | 无 |
| GATE-08 | `gate-no-role-bias.sh` | 无 master/leader/primary 分支；无按 `node_id` 特判 | 无 |
| GATE-09 | `gate-module-signature.sh` | 签名有效 + 加载时复验 + `module_id` 不复用 | 无 |
| GATE-09 | `gate-module-api-window.sh` | `framework_api` 在冻结窗口；窗口外拒绝不兼容化 | 无 |
| GATE-09 | `gate-no-classpath-discovery.sh` | 无反射扫描/目录遍历发现模块 | 无 |
| GATE-10 | `gate-account-req-mapping.sh` | 声明级别 = 建议级别（或有 `override_reason`）；L1 降级存在 | 无 |
| GATE-11 | `gate-contract.sh` | proto 兼容性（R1–R4）+ `reserved` 完整性 | 无 |
| GATE-12 | `verify-freeze.sh` | `freeze.lock` 哈希一致 | 无 |

---

## 3. 冻结变更流程（FROZEN-CHANGE）

```
1. 提出:  在 PR 中附 FROZEN-CHANGE 记录
   - 改动的冻结 ID（F-01…F-20）
   - 语义差异（不是文件差异）
   - 影响面与迁移窗口
   - 是否触及"缺席即契约"
2. 双签:  ARCH + SEC（涉及 F-01..F-19）/ 仅 ARCH（其余）
3. 校验:  ./tools/gate/gate.sh 全通过
4. 定版:  刷新 freeze.lock；ADR 由 DRAFT → ACCEPTED 或新增 ADR 并标旧 ADR SUPERSEDED
5. 归档:  记录进 CHANGELOG-frozen.md
```

---

## 4. 定义"完成"（Definition of Done，PROJECT-000）

- [x] 12 条固定约束全部映射到 ADR / 契约 / 门禁
- [x] 10 个 ADR 各含决策、理由、替代方案、影响
- [x] 12 个 proto 契约各含消息定义与服务定义
- [x] 模块分级标准与 `account_req` 映射可校验
- [x] EasyTier 拓扑与参数冻结清单
- [x] 16 张任务卡可独立分配
- [x] 风险登记册（18 条）带 owner 与门禁
- [x] 门禁清单（12 组）可执行、无豁免
- [x] 无业务实现代码
- [ ] ARCH 签署 + `freeze.lock` 定版（PROJECT-016）
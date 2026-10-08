# PROJECT-001B 并行启动清单

> 裁决人：ARCH（总架构 Agent）｜日期：2026-10-08
> 前置：PROJECT-000 / PROJECT-001 已闭环；ADR-001..010 + ADR-018 已 ACCEPTED。

---

## 1. 一处必须先澄清的范围冲突（DECISION-004）

PROJECT-001B 指令的批次建议把 **PROJECT-002 标为「Android 壳」、PROJECT-003 标为
「EasyTier 真机」、PROJECT-004 标为「多网络」**。这与已冻结的任务卡定义不一致：

| 卡 | PROJECT-000/001 已冻结的定义 | 指令批次建议 | 是否一致 |
|---|---|---|---|
| PROJECT-002 | FrameworkService 骨架与握手/版本协商（**服务端**） | Android 壳 | ❌ |
| PROJECT-003 | mTLS 通道与 TEE 设备身份（**安全+网络**） | EasyTier 真机 | ❌ |
| PROJECT-004 | EasyTier 底座落地与多设备拓扑 T1/T2/T3（**网络**） | 多网络 | ⚠️ 接近 |
| PROJECT-006 | 采集契约落地与前台服务骨架（**Android 前端**） | — | Android 壳实际是 006 |

**裁决 DECISION-004：保留已冻结卡定义，按功能而非标签排批次。**

理由：任务卡范围已写入 PROJECT-000 `04-task-cards.md` 与 PROJECT-001
`03-task-cards.md`，并被 ADR 与门禁引用。按指令标签重命名会使文档与门禁引用不一致，
且"Android 壳"这个范围**目前不对应任何一张卡**——贸然新建会把一个未经评审的范围
塞进冻结面。

**处置建议**（需你确认）：若确实需要一个独立的「Android 壳」卡（应用骨架、
Application/Activity 生命周期、前台服务宿主容器），应作为**新卡 PROJECT-017**
走 FROZEN-CHANGE 立项，而不是重定义 002。本清单暂不包含它。

---

## 2. 依赖图（冻结面依赖，非工作流依赖）

```
                         ┌── 卡 ──► 契约 (proto/**, FROZEN) ──┐
                         │                                        │
                         └── 卡 ──► ADR (ACCEPTED) ──────────────┘

  ┌────────────────────────── 批次 1：门禁 + R-10 闭环 ──────────────────────────┐
  │  PROJECT-005 (QA 门禁)              PROJECT-012 (SERVER 存储 + R-10)         │
  │  门禁先于实现落地                    跨语言派生一致性（关键路径）               │
  └───────────────┬──────────────────────────────────┬───────────────────────────┘
                  │ 门禁就绪后所有实现卡才可合入     │ R-10 闭环后账户派生卡才可放行
                  ▼                                  ▼
  ┌──────── 批次 2：基础设施 ────────┐   ┌──────── 批次 3：管道实现 ────────┐
  │ PROJECT-002 (SERVER 框架)        │   │ PROJECT-006 (FE 采集)             │
  │ PROJECT-003 (SEC 身份+防重放)    │   │ PROJECT-007 (SERVER 注册状态机)     │
  │ PROJECT-004 (NET EasyTier 拓扑)  │   │ PROJECT-008 (SERVER 账户唯一性) ⚠️  │
  │ PROJECT-010 (MOD 模块加载)       │   │ PROJECT-009 (SERVER 对话消歧)       │
  │ PROJECT-011 (FE+MOD 分级评估)    │   │ PROJECT-014 (SERVER 节点能力)       │
  └───────────────┬──────────────────┘   └───────────────┬───────────────────┘
                  │                                      │
                  └──────────────┬───────────────────────┘
                                 ▼
              ┌──────── 批次 4：验证 / 合规 / 发布 ────────┐
              │ PROJECT-013 (FE+SERVER 被动感知 L0)         │
              │ PROJECT-014/015 → PROJECT-015 (QA e2e 干跑)  │
              │ LEGAL-R07 (法务，不占工程批次)               │
              │ PROJECT-016 (QA+ARCH CI 接线 + 终签)         │
              └──────────────────────────────────────────────┘
```

### 并行度

| 批次 | 卡数 | 最大并行度 | 关键路径 |
|---|---|---|---|
| 1 | 2 | 2 | **PROJECT-012（最短路径到 R-10 闭环）** |
| 2 | 5 | 5 | PROJECT-003 → 004 |
| 3 | 5 | 5 | PROJECT-012 → 008 |
| 4 | 3 | 2 | 015 → 016 |

**关键路径**：`PROJECT-012 → PROJECT-008 → PROJECT-015 → PROJECT-016`

---

## 3. 卡片明细

图例：🔒 被阻塞 ｜ ⚠️ 有条件 ｜ ✅ 可立即启动

### 批次 1

#### ✅ PROJECT-005 — 门禁规则与脚本一一对应（QA）

- **前置条件**：PROJECT-001 契约冻结（本阶段已完成）
- **接口**：`tools/gate/rules/GATE-*.yaml`（12 规则文件，进 freeze.lock）、
  `tools/gate/runner.py`（执行引擎）、24 个 `gate-*.sh` + `verify-freeze.sh` 包装器
- **安全要求**：脚本**不含任何规则条目**；规则文件进 freeze.lock（GATE-12 G12-010）；
  规则解析 fail-closed（折行 inline list 直接报错，防作用范围悄悄缩小）；
  不接受 `--skip`/`--allow`/`--force`
- **验收标准**：255 条断言全通过；13 项注入式自检全被捕获；
  `ci-entry.sh` 缺工具链时 fail-closed（不跳过当作通过）
- **测试命令**：
  ```
  ./tools/gate/gate.sh
  ./tools/gate/gate.sh --self-test
  ./tools/gate/ci-entry.sh --with-self
  ```
- **禁止事项**：不加白名单豁免；不把关键词改成可被简单变体绕过的精确匹配；
  不因误报而删规则（应修正规则）；不在规则文件中写可执行逻辑

#### ✅ PROJECT-012 — 分布式存储、Shamir 分片与 **R-10 跨语言闭环**（SERVER）

- **前置条件**：PROJECT-001 完成；`derivation-spec.md` FIX-002 已冻结（本阶段）
- **接口**：`storage.proto`、`tools/contract/fixtures/*.json`（35 条断言向量）
- **安全要求**：append-only 无删除；`plaintext_returned` 恒 false；
  AAD 绑定 `store_class/owner/seq`；settled ≥2 不可配为 1；
  单分片永不可解；分片明文永不过网；组装只在单节点 TEE 内
- **验收标准**：
  1. **Kotlin 实现对本目录全部 fixture 向量逐条一致**（R-10 跨语言闭环，**放行条件**）
  2. **全部 9 个规范拒绝用例行为一致**（空 bundle / 重复记录 / 未知算法 / 未知量化 /
     未知模态 / 空 template_ref / 记录数超限 / 单记录超限 / K 长度错误）
  3. 分区/乱序/重放下 Merkle 收敛一致
  4. 少于 k 个分片无法还原
- **测试命令**：
  ```
  ./kotlin test -m server
  ./tools/contract/fixtures/run-fixtures.sh
  ./tools/gate/gate.sh GATE-02
  ```
- **禁止事项**：不实现 delete/truncate/compact；Unseal 不返回明文；
  不用 LWW；不把分片明文过网；**未通过跨语言一致性前不得关闭 R-10**

---

### 批次 2（门禁就绪后启动）

| 卡 | 角色 | 范围 | 前置 | 测试命令 |
|---|---|---|---|---|
| ✅ PROJECT-002 | SERVER | FrameworkService 骨架（9 rpc） | 批次1 | `./kotlin test -m server` + `GATE-01`/`GATE-11` |
| ✅ PROJECT-003 | SEC | TEE 身份、attestation、防重放、`SealedBlob`、`WriteAuthorization` | 批次1 | `./kotlin test -m server` + `GATE-01`/`GATE-04` |
| ⚠️ PROJECT-004 | NET | EasyTier 拓扑 T1/T2/T3 + 15 参数落地 | PROJECT-003 | `verify-topology.sh --topology T1/T2/T3` + `GATE-03`/`GATE-04` |
| ✅ PROJECT-010 | MOD | manifest 双验签、API 窗口、沙箱宿主 | 批次1 | `./kotlin test -m server` + `GATE-09`/`GATE-10` |
| ✅ PROJECT-011 | FE+MOD | `EvaluateRequirement` + 非模态提示渲染 | 批次1；**ADR-015 待签** | `./kotlin test -m server` + `GATE-07`/`GATE-10` |

**PROJECT-011 说明**：ADR-015（断网 L0 白名单）尚未 ACCEPTED。
L0 白名单的**基础部分**（W1–W3 三条件 + L1 断网降级为全局默认）可先行实现，
断网判定逻辑需等 ADR-015 签署后接入。

---

### 批次 3

| 卡 | 角色 | 范围 | 前置 | 阻塞 |
|---|---|---|---|---|
| ✅ PROJECT-006 | FE | 采集契约 + 前台服务（`CapturePolicy`/`RampPlan`/`QualityGate`） | 批次1 | — |
| ✅ PROJECT-007 | SERVER | 注册状态机 6 态 + 分片提交 + 原子链接 | PROJECT-002 | — |
| ⚠️ PROJECT-008 | SERVER | 账户派生、幂等 upsert、承诺、永久性、去标识化 | PROJECT-002, **PROJECT-012（R-10）** | **R-10**；去标识化部分 🔒 **R-07** |
| ✅ PROJECT-009 | SERVER | 对话编排、知识因子熵评估 | PROJECT-002 | ADR-017 文案库待签 |
| ✅ PROJECT-014 | SERVER | 能力注册、唯一所有权仲裁、gossip 反熵 | PROJECT-002 | — |

#### 🔒 PROJECT-008 的分段放行（R-07 阻塞的具体切法）

PROJECT-008 包含两块，只有第二块被 R-07 阻塞。**必须分段，不得整卡阻塞**：

| 分段 | 内容 | 放行条件 |
|---|---|---|
| **8a** | `ResolveAccount` / `AugmentAccount` / 派生 / 幂等 upsert / 见证仲裁 | R-10 闭环（PROJECT-012） |
| **8b** | 去标识化路径（`ACCOUNT_DEIDENTIFIED` 相变 + `GetAccountDisclosure` + ADR-014 销毁） | **R-07 法务答复 L-01..L-12** |

整卡阻塞会让一个已经可以开工的 R-10 关键路径被法务拖住——这是本清单最重要的
一条切分建议。

---

### 批次 4

| 卡 | 角色 | 范围 | 前置 |
|---|---|---|---|
| ✅ PROJECT-013 | FE+SERVER | 被动感知、无感触发、后台识别预算 | PROJECT-006 |
| ⚠️ PROJECT-015 | QA | 端到端干跑（无账户 L0 通路） | 002/004/006/008a/013 |
| 🔒 PROJECT-016 | QA+ARCH | CI 接线 + 冻结终签 | 全部实现卡 |

---

## 4. 阻塞标注汇总

| 卡 | 🔒 R-07 | 🔒 R-10 | 依赖 DECISION-001 | 备注 |
|---|---|---|---|---|
| PROJECT-002 | — | — | 无 | 契约位置已由 ADR-018 冻结，无影响 |
| PROJECT-003 | — | — | 无 | |
| PROJECT-004 | — | — | 无 | |
| PROJECT-005 | — | — | 无 | 门禁已就绪，本卡转为规则维护 |
| PROJECT-006 | — | — | 无 | |
| PROJECT-007 | — | ⚠️ 弱依赖 | 无 | 注册→账户派生，但可先做状态机不做链接 |
| PROJECT-008 | 🔒 **8b 段** | 🔒 **8a 段** | 无 | **分段放行** |
| PROJECT-009 | — | — | 无 | ADR-017 仅影响文案库，不阻塞编排 |
| PROJECT-010 | — | — | 无 | |
| PROJECT-011 | — | — | 无 | ADR-015 仅影响断网部分 |
| PROJECT-012 | — | 🔒 **负责闭环** | 无 | 批次 1 |
| PROJECT-013 | — | — | 无 | |
| PROJECT-014 | — | — | 无 | |
| PROJECT-015 | — | ⚠️ 需 8a | 无 | |
| PROJECT-016 | — | — | 无 | 终签需全部 ADR ACCEPTED |
| LEGAL-R07 | 🔒 **本体** | — | 无 | 不占工程批次 |

---

## 5. 通用禁止事项（全部卡）

- 不写绕过安全框架的代码；不引入第二网络底座
- 不实现账户删除/撤销/重注册
- 不引入模态弹窗打断用户；不引入端侧生物推理
- 不使用默认 network-secret（无 secret 时 skip 并标注，不得跑通）
- 不静默写账户（写入必须带 `WriteAuthorization`）
- 不修改 `proto/**` 字段号或包名（新增走 FROZEN-CHANGE + `refresh-lock.sh`）
- 不移动契约源位置（ADR-018 / F-21 已冻结，违者 GATE-11 G11-070 拦截）
- 不提供 `--skip`/`--allow`/`--force`；不给门禁加豁免

## 6. 立即可执行的下一步

```
批次 1 立即并行启动：
  [Agent-QA]     PROJECT-005   门禁规则维护 + CI 接线准备
  [Agent-SERVER] PROJECT-012   R-10 跨语言闭环（关键路径，优先）
  [LEGAL]        LEGAL-R07     启动法务审查（异步，不阻塞工程）
```
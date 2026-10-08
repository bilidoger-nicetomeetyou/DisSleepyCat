# PROJECT-001B — ARCH 裁决与并行启动

| 项 | 值 |
|---|---|
| 项目 | PROJECT-001B |
| 角色 | ARCH（总架构 Agent） |
| 日期 | 2026-10-08 |
| 状态 | DELIVERED — 6 项待确认（G-01..G-06，见 §9） |
| 门禁实测 | **255 条断言 / 12 门禁全 PASS / 13 项注入自检全捕获** |
| R-10 fixture | **35 条断言全通过**（FIX-002 封闭 6 个缺口） |
| freeze.lock | **52 条目**（15 个 ADR 全覆盖） |
| 未改动 | 任何 `.kt`、`project.yaml` |

---

## 1. 执行摘要

本阶段做了四件事，其中两件发现了实质问题：

**① DECISION-001 裁决：契约源位置冻结为 `proto/**`（新增 F-21）。**
不是"选最优"，而是**消除歧义**。契约源位置本身已是冻结面（PROJECT-000 写入了
14 条哈希、20+ 文档引用），移动它需要走 FROZEN-CHANGE——用一次工具链交付顺带改动
冻结面是不允许的。已写入 ADR-018 并加 4 条门禁强制（`G11-070..073`）。

**② R-10 闭环审计抓出 6 个新缺口，其中 2 个是严重的。**
方法是对抗性审计——向派生函数投喂"规范未定义"的输入，看它是否产生不可预期的
`account_id`：

| 缺口 | 严重度 | 后果 |
|---|---|---|
| **G-1 排序键是 `template_id`（非内容字段）** | **严重** | 两节点给同一逻辑记录分配不同 `template_id` → digest 不同 → **身份分叉**。单节点测试永远正确，只有跨节点暴露 |
| **G-2 空 bundle 被接受** | **严重** | "什么都没采到"也能派生账户 |
| G-3 重复记录 / G-4 未知算法·量化·模态 / G-5 无规模上限 / G-6 空 template_ref | 中-低 | 换模型静默改变身份、语义歧义、边界未定义 |

G-1 是 R-10 最隐蔽的一种形态：**它在单节点测试中永远正确**。原有 fixture 只测了
"记录顺序无关"，没测"template_id 无关"。已新增 `D1-006` 固化。

**③ 门禁自身又发现第 3 类失效模式。**
规则文件里一个折行的 inline list 让 `files` 作用范围悄悄缩小——门禁"看起来在跑"
而实际漏检。已加解析器 fail-closed 守卫。这是同类问题的第三例（前两例：YAML 行尾
注释、自检锚点漂移）。

**④ ADR-001..010 + ADR-018 转 ACCEPTED**，ARCH + SEC 双签，SEC 签署附具体门禁证据。

---

## 2. DECISION-001 裁决（A）

> **契约唯一权威源 = `proto/**`。`tools/contract/` 承载工具链、规则、fixture、脚本，不含契约本体。位置就此冻结，不得再移动。**

完整裁决见 `framework/docs/adr/ADR-018-contract-source-location.md`（ACCEPTED）。

### A1 最终决定

```
proto/**                     ← 唯一权威源（契约本体），冻结面 F-21
   <domain>/v1/*.proto       包名 dsf.<domain>.v1

tools/contract/**            ← 工具链（非契约本体）
   buf.gen.yaml              生成目标语言与路径
   rules/*.yaml              契约规则 / 缺席即契约 / fixture 规则
   fixtures/**               R-10 测试向量与规范
   *.sh                      编译 / 生成 / 校验脚本

buf.yaml                     ← buf workspace（仓库根，见 DECISION-002）
framework/freeze/            ← 冻结清单与哈希锁
```

### A2 落实要求（若保持 `proto/**`）

| # | 要求 | 状态 |
|---|---|---|
| 1 | `freeze.lock` 覆盖 `proto/*/v1/*.proto` 且门禁校验覆盖完整性 | ✅ GATE-12 G12-001 |
| 2 | `tools/contract/README.md` 声明契约权威源为 `proto/**` | ✅ |
| 3 | `buf.yaml` 的 `modules[].path` 指向 `proto` | ✅ |
| 4 | `refresh-lock.sh` glob 指向 `proto/*/v1/*.proto` | ✅ |
| 5 | 文档路径引用保持 `proto/**` | ✅ |
| 6 | 门禁禁止出现指向 `tools/contract/proto` 的引用 | ✅ 新增（§2 机械化） |

### A3/A4 理由、替代方案、影响

**理由**：
1. **契约源位置本身已是冻结面**——PROJECT-000 把它逐文件写进了 `freeze.lock`。
   若源位置不是冻结面，就意味着"移动冻结文件"不需要走 FROZEN-CHANGE 流程。
   那等于给所有冻结对象开了一个后门。
2. **"工具链目录"与"契约本体"混在一起会模糊审查边界**——`tools/` 可替换，
   `proto/` 不可变。混在一起会让"哪些文件受冻结面保护"变成需要记忆的约定。
3. **迁移成本与收益不成比例**——纯命名收益 vs 动冻结面的代价。

**替代方案（被拒）**：

| 方案 | 拒绝原因 |
|---|---|
| 迁移到 `tools/contract/proto/**` | 纯命名收益 vs 动冻结面的代价；违反"冻结对象移动须走 FROZEN-CHANGE"的纪律 |
| 单一顶层 `contracts/` | 收益同上；且既有引用仍需改 |
| `proto/` 与 `tools/contract/proto/` 双向软链 | 符号链接使 `freeze.lock` 相对路径解析产生歧义；`sha256sum` 与 git 对链接处理不一致 |
| 合并成单一 monorepo 工具目录 | 冻结面与非冻结面混同，审查边界消失 |
| 保持现状但不裁决 | 悬置本身是风险：任何人可能"顺手迁移"。裁决的目的是**消除歧义** |

**影响**：
- 正面：冻结面与非冻结面目录层面可分辨；`freeze.lock` 路径稳定；工具链可独立演进。
- 负面：`tools/contract/` 下出现 "contract" 一词但不含契约本体，存在轻微认知负担
  → 缓解：`tools/contract/README.md` 首段即声明权威源是 `proto/**`。

### A5 机械化（F-21）

```
GATE-11 G11-070  禁止可执行脚本/构建配置指向 tools/contract/proto
GATE-11 G11-071  buf.yaml 模块根必须为 path: proto
GATE-11 G11-072  buf.yaml 不得出现第二个模块根
GATE-11 G11-073  所有 ADR 必须在 freeze.lock 覆盖内
```

实测：`compile.sh` 里加一行引用 → 被捕获；`buf.yaml` 模块根改偏 → 被捕获；
README 里提及被否方案（散文）→ 正确放行（规则范围刻意排除 `*.md`/`*.yaml`）。

---

## 3. ADR 签署清单与 freeze.lock 刷新（B）

| ADR | 标题 | 状态 | 冻结面 | ARCH | SEC | SEC 审查证据 |
|---|---|---|---|---|---|---|
| ADR-001 | 前后端分离与薄前端 | **ACCEPTED** | F-01, F-09 | ✔ | ✔ | GATE-05 (19) |
| ADR-002 | 无感识别管道 | **ACCEPTED** | F-08, F-09 | ✔ | ✔ | GATE-06 (27) |
| ADR-003 | 分布式节点模型 | **ACCEPTED** | 对等语义 | ✔ | ✔ | GATE-08 (22) |
| ADR-004 | EasyTier 网络底座 | **ACCEPTED** | F-10, F-11 | ✔ | ✔ | GATE-03(16)+GATE-04(10) |
| ADR-005 | 安全框架与信任链 | **ACCEPTED** | F-01..03, F-07 | ✔ | ✔ | GATE-01 (13) |
| ADR-006 | 账户唯一性与不可撤销 | **ACCEPTED** | F-04..06, F-19 | ✔ | ✔ | GATE-02 (34) |
| ADR-007 | 对话交叉验证 | **ACCEPTED** | F-15, F-16 | ✔ | ✔ | GATE-07 (39) |
| ADR-008 | 渐进式无感注册 | **ACCEPTED** | F-18, F-08 | ✔ | ✔ | GATE-07/06 |
| ADR-009 | 模块分级与账户非门槛 | **ACCEPTED** | F-12, F-16, F-17 | ✔ | ✔ | GATE-07(39)+GATE-10(20) |
| ADR-010 | 模块加载机制 | **ACCEPTED** | F-13, F-14, F-20 | ✔ | ✔ | GATE-09(26)+GATE-11(18) |
| ADR-018 | 契约源位置裁决 | **ACCEPTED** | **F-21** | ✔ | ✔ | GATE-12 (11) |
| ADR-014 | 去标识化 + 密钥销毁 | DRAFT | — | — | — | 🔒 R-07 法务 |
| ADR-015 | 断网 L0 白名单 | DRAFT | — | 建议 ACCEPT | — | 见 §8 |
| ADR-016 | 账本 checkpoint 折叠 | DRAFT | — | 建议 ACCEPT | — | 见 §8 |
| ADR-017 | 知识因子文案库 | DRAFT | — | 建议 ACCEPT | — | 见 §8 |

### 签署效力

签署后 ADR 进入冻结面：修改必须新增 ADR 替代并将原 ADR 标 `SUPERSEDED`，
**不得直接编辑决策段**。

### freeze.lock 刷新

```
PROJECT-001: 51 条目（14 ADR）  →  PROJECT-001B: 52 条目（15 ADR）
新增: framework/docs/adr/ADR-018-contract-source-location.md
全部哈希已更新，verify-freeze.sh PASS
```

覆盖范围（`tools/freeze/rules.yaml` coverage）：12 契约 + 15 ADR + 12 门禁规则
+ 3 契约规则 + 4 fixture + 6 单文件 = **52 条目**。

---

## 4. R-10 闭环确认（C）

### C1/C2 规范完整性：✅ 闭环（FIX-002）

审计发现的 6 个缺口全部封闭，fixture 从 24 → **35 条断言**：

| 向量 | 断言内容 |
|---|---|
| D1-001..006 | 基准、多记录、顺序无关、未知算法拒绝、版本不参与身份、**template_id 无关** |
| D1-007..013 | **空 bundle / 重复记录 / 未知量化 / 未知模态 / 空 template_ref / 记录数超限 / 单记录超限 拒绝** |
| D2-001..003 | 同人 3 节点 3 时间 3 顺序 → 同一 account_id |
| D3-001..003 | 三人两两不同（且 template_id 相同、仅内容不同） |
| D4-001..005 | 截断恰 16 字节 / 差末字节不同 / salt 隔离 / 前 16 相同后 16 不同 / **K 长度固定 32** |

另补 **1.6.1 永久承诺**：`deterministic-v1` / `BUNDLE_SCHEMA_VERSION=1` /
`K_framework` 三者一旦发布即永久承诺——若改用 v2 编码，同一模板得到不同 digest，
等于全量身份分叉。固化：`D4-05`。

### C3/C4 fixture 全部通过：✅

```
$ python3 tools/contract/fixtures/verify-vectors.py --check
fixture 断言数: 35
PASS: 全部 fixture 一致性断言通过（含 FIX-002 规范拒绝用例）
```

### C5 缺口（明确列出，禁止模糊放行）

| 缺口 | 影响 | 责任卡 | 放行条件 |
|---|---|---|---|
| **跨语言独立实现一致性未做** | 预言机 `--emit`/`--check` 共享同一实现，能捕获向量漂移，**不能替代跨语言验证** | **PROJECT-012** | Kotlin 实现对全部 35 条向量逐条一致 + 9 个拒绝用例行为一致 |

### C6 状态判定

> **R-10 = OPEN（规范与向量已闭环；跨语言实现未闭环）。**
>
> **禁止放行 PROJECT-008（账户派生实现）。** PROJECT-012 完成跨语言一致性后方可降级
> 为 MITIGATED。不得以"向量通过"替代"实现一致"。

该判定已写入 `tools/contract/rules/fixture-rules.yaml` 的
`independent_cross_check_required_by: PROJECT-012`。

---

## 5. PROJECT-005 启动方案（D）

### D1/D2 门禁规则清单（由执行器实测生成，非手写）

| 门禁 | 规则数 | 断言数 | 检查类型 | 入口脚本 |
|---|---|---|---|---|
| GATE-01 | 13 | 13 | 4 | `gate-trust-algorithms.sh` |
| GATE-02 | 34 | 34 | 9 | `gate-witness-threshold.sh` |
| GATE-03 | 16 | 16 | 3 | `gate-network-params.sh` |
| GATE-04 | 10 | 10 | 4 | `gate-no-secret-material.sh` |
| GATE-05 | 19 | 19 | 3 | `gate-frontend-allowlist.sh` |
| GATE-06 | 27 | 27 | 8 | `gate-trace.sh` |
| GATE-07 | 39 | 39 | 7 | `gate-non-modal.sh` |
| GATE-08 | 22 | 22 | 7 | `gate-no-role-bias.sh` |
| GATE-09 | 26 | 26 | 5 | `gate-no-classpath-discovery.sh` |
| GATE-10 | 20 | 20 | 4 | `gate-account-req-mapping.sh` |
| GATE-11 | 18 | 18 | 9 | `gate-contract.sh` |
| GATE-12 | 11 | 11 | 4 | `verify-freeze.sh` |
| **合计** | **255** | **255** | 16 种检查 | 25 个包装器 |

清单由 `tools/gate/runner.py` 自身解析 + 实测得出，因此**与实际执行结果不可能不一致**。

### D3 门禁先于实现

```
PROJECT-005（本阶段已完成规则层）
   ↓ 门禁就绪
PROJECT-002..016 实现落地
```

规则文件已全部进 `freeze.lock`（GATE-12 G12-010 强制），因此**门禁规则不可被静默改写**。

### D4 门禁自检：注入式变异测试（fail-closed）

```
[ok  ] DeleteAccount RPC            [ok  ] passive.Notify RPC
[ok  ] OUTCOME_BLOCKED              [ok  ] HINT_SURFACE_DIALOG
[ok  ] ShowDialog RPC               [ok  ] 破坏 reserved 尾段
[ok  ] storage.Update RPC           [ok  ] 启用 exit_node
[ok  ] Top1Fallback RPC             [ok  ] 允许默认 network-secret
[ok  ] ROLE_MASTER                  [ok  ] 篡改 R-10 向量
[ok  ] Account.node_id
自检结果: pass=13 fail=0
```

**自检自身的正确性**：每项注入都比对变异前后哈希——**变异未生效即判失败**，
杜绝"从未注入却报告未捕获"的假阳性。

### D5 门禁接入 CI 的方案

`tools/gate/ci-entry.sh`（3 阶段：门禁全量 → 注入式自检 → R-10 fixture）

| 契约要求 | 实现方式 |
|---|---|
| 只依赖退出码 | 0=通过，非 0=阻断 |
| 无跳过参数 | 不接受 `SKIP*`/`ALLOW*` |
| 无软失败通道 | CI 侧不得标记"允许失败" |
| **缺工具链 fail-closed** | 缺 protoc/buf → **exit 2，不跳过当通过** |
| 日志保留 | 完整输出 |

仓库当前**无 CI 配置**（无 `.github/` 等），平台接线归 PROJECT-016。

### D6 门禁验收标准（已达成）

255 断言全通过 / 13 注入全捕获 / 0 空脚本 / 25 包装器全部对应已实现规则。

---

## 6. 并行启动清单与依赖图（E）

详见 `framework/docs/PROJECT-001B/02-parallel-launch.md`。

### DECISION-004：批次建议与已冻结卡定义的冲突（需裁决）

指令批次建议把 **PROJECT-002 标为「Android 壳」、PROJECT-003 标为
「EasyTier 真机」**，与已冻结任务卡定义不一致：

| 卡 | 已冻结定义 | 指令批次建议 | 一致 |
|---|---|---|---|
| PROJECT-002 | FrameworkService 骨架与握手/版本协商（**服务端**） | Android 壳 | ❌ |
| PROJECT-003 | mTLS 通道与 TEE 设备身份（**安全+网络**） | EasyTier 真机 | ❌ |
| PROJECT-004 | EasyTier 底座落地与多设备拓扑 T1/T2/T3（**网络**） | 多网络 | ⚠️ |
| PROJECT-006 | 采集契约落地与前台服务骨架（**Android 前端**） | — | Android 壳实际是 006 |

**裁决 DECISION-004：保留已冻结卡定义，按功能而非标签排批次。**

理由：任务卡范围已写入 PROJECT-000 `04-task-cards.md` 与 PROJECT-001
`03-task-cards.md`，并被 ADR 与门禁引用。按指令标签重命名会使文档与门禁引用不一致，
且"Android 壳"这个范围**目前不对应任何一张卡**——贸然新建会把一个未经评审的范围
塞进冻结面。

**处置建议**：若确实需要一个独立的「Android 壳」卡（应用骨架、
Application/Activity 生命周期、前台服务宿主容器），应作为**新卡 PROJECT-017**
走 FROZEN-CHANGE 立项，而不是重定义 002。

### 依赖图（冻结面依赖，非工作流依赖）

```
                         ┌── 卡 ──► 契约 (proto/**, FROZEN) ──┐
                         └── 卡 ──► ADR (ACCEPTED) ──────────────┘

  ┌────────────────── 批次 1：门禁 + R-10 闭环 ──────────────────┐
  │  PROJECT-005 (QA 门禁)          PROJECT-012 (SERVER 存储+R-10) │
  │  门禁先于实现落地                跨语言派生一致性（关键路径）   │
  └───────────────┬──────────────────────────┬───────────────────┘
                  │ 门禁就绪后所有实现卡可合入 │ R-10 闭环后账户派生卡放行
                  ▼                          ▼
  ┌──────── 批次 2：基础设施 ────────┐  ┌──────── 批次 3：管道实现 ────────┐
  │ PROJECT-002 (SERVER 框架)        │  │ PROJECT-006 (FE 采集)             │
  │ PROJECT-003 (SEC 身份+防重放)    │  │ PROJECT-007 (SERVER 注册状态机)     │
  │ PROJECT-004 (NET EasyTier 拓扑)  │  │ PROJECT-008 (SERVER 账户唯一性) ⚠️  │
  │ PROJECT-010 (MOD 模块加载)       │  │ PROJECT-009 (SERVER 对话消歧)       │
  │ PROJECT-011 (FE+MOD 分级评估)    │  │ PROJECT-014 (SERVER 节点能力)       │
  └───────────────┬──────────────────┘  └───────────────┬───────────────────┘
                  └──────────────┬───────────────────────┘
                                 ▼
              ┌──────── 批次 4：验证 / 合规 / 发布 ────────┐
              │ PROJECT-013 (FE+SERVER 被动感知 L0)         │
              │ PROJECT-015 (QA e2e 干跑)                   │
              │ LEGAL-R07 (法务，不占工程批次)               │
              │ PROJECT-016 (QA+ARCH CI 接线 + 终签)         │
              └──────────────────────────────────────────────┘
```

**关键路径**：`PROJECT-012 → PROJECT-008 → PROJECT-015 → PROJECT-016`

### 阻塞标注

| 卡 | 🔒 R-07 | 🔒 R-10 | 依赖 DECISION-001 | 备注 |
|---|---|---|---|---|
| PROJECT-002 | — | — | 无 | 契约位置已由 ADR-018 冻结，无影响 |
| PROJECT-003 | — | — | 无 | |
| PROJECT-004 | — | — | 无 | |
| PROJECT-005 | — | — | 无 | 门禁已就绪，本卡转为规则维护 |
| PROJECT-006 | — | — | 无 | |
| PROJECT-007 | — | ⚠️ 弱依赖 | 无 | 注册→账户派生，但可先做状态机不做链接 |
| **PROJECT-008** | 🔒 **8b 段** | 🔒 **8a 段** | 无 | **分段放行** |
| PROJECT-009 | — | — | 无 | ADR-017 文案库待签 |
| PROJECT-010 | — | — | 无 | |
| PROJECT-011 | — | — | 无 | ADR-015 仅影响断网部分 |
| PROJECT-012 | — | 🔒 **负责闭环** | 无 | 批次 1 |
| PROJECT-013 | — | — | 无 | |
| PROJECT-014 | — | — | 无 | |
| PROJECT-015 | — | ⚠️ 需 8a | 无 | |
| PROJECT-016 | — | — | 无 | 终签需全部 ADR ACCEPTED |
| LEGAL-R07 | 🔒 **本体** | — | 无 | 不占工程批次 |

#### PROJECT-008 分段放行（R-07 阻塞的具体切法）

| 分段 | 内容 | 放行条件 |
|---|---|---|
| **8a** | `ResolveAccount` / `AugmentAccount` / 派生 / 幂等 upsert / 见证仲裁 | R-10 闭环（PROJECT-012） |
| **8b** | 去标识化路径（`ACCOUNT_DEIDENTIFIED` 相变 + `GetAccountDisclosure` + ADR-014 销毁） | **R-07 法务答复 L-01..L-12** |

整卡阻塞会让一个已经可以开工的 R-10 关键路径被法务拖住——这是本清单最重要的
一条切分建议（对应新增风险 R-27）。

---

## 7. 风险与门禁刷新（F）

### F1 风险登记册更新（25 条）

| ID | 风险 | 概率 | 影响 | 状态 | 门禁 |
|---|---|---|---|---|---|
| **R-10** | 跨节点派生不一致 → 身份分叉 | 中 | 严重 | **OPEN（规范闭环 / 跨语言未闭环）** | GATE-02 |
| **R-07** | 不可撤销 vs 删除权 | 高 | 高 | **BLOCKED-LEGAL**（仅阻塞 008-8b） | GATE-02 |
| R-01 | 无 StrongBox 设备承载账户级签名 | 中 | 严重 | OPEN | GATE-01 |
| R-02 | 密钥材料泄漏 | 中 | 严重 | OPEN | GATE-01 |
| R-03 | 软件密钥设备混入敏感路径 | 中 | 高 | OPEN | GATE-08 |
| R-04 | OEM attestation 不一致致误拒 | 高 | 中 | OPEN | GATE-01 |
| R-05 | EasyTier 上游漏洞/停更 | 中 | 高 | OPEN | GATE-03 |
| R-06 | network-secret 泄漏 | 中 | 严重 | OPEN | GATE-04 |
| R-08 | `K_framework` 泄漏致离线关联 | 低 | 高 | OPEN | GATE-04 |
| R-09 | 断网能力过度丧失 | 中 | 中 | OPEN（ADR-015 待签） | GATE-07 |
| R-11 | 时钟漂移致合法请求被拒 | 中 | 中 | OPEN | GATE-01 |
| R-12 | 模块沙箱逃逸 | 中 | 严重 | OPEN | GATE-09 |
| R-13 | 多版本共存致行为耦合 | 中 | 中 | OPEN | GATE-09 |
| R-14 | 知识因子旁听泄漏 | 中 | 中 | OPEN（ADR-017 待签） | GATE-07 |
| R-15 | 用户不理解"为何还没有账户" | 高 | 中 | OPEN | GATE-07 |
| R-16 | 模板质量 vs 数据最小化 | 中 | 中 | OPEN（ADR-016 待签） | GATE-02 |
| R-17 | 模态弹窗回流 | 中 | 高 | OPEN | GATE-07 |
| R-18 | 弱网背压致帧堆积 | 中 | 中 | OPEN | GATE-06 |
| R-20 | 门禁规则被静默改写 | 中 | 严重 | 已缓解 | GATE-12 |
| R-21 | **门禁自身失效** | 中 | 严重 | 已缓解（本阶段再修 1 例） | GATE-11 |
| R-22 | 工具链版本漂移 | 中 | 中 | 已缓解 | GATE-11 |
| R-23 | 单调递增字段参与身份派生 | 低 | 严重 | 已缓解（FIX-001） | GATE-02 |
| R-24 | lint 豁免累积 | 中 | 低 | 已缓解 | GATE-11 |
| **R-25** | **非内容字段参与身份派生（FIX-002 G-1）** | 中 | 严重 | **已缓解** | GATE-02 |
| **R-26** | **规范未定义输入被接受** | 中 | 严重 | **已缓解** | GATE-02 |
| **R-27** | **法务进度成为工程关键路径瓶颈** | 中 | 高 | **新增（缓解：008 分段）** | — |
| **R-28** | **任务卡范围被批次建议隐式改写** | 中 | 中 | **新增（DECISION-004）** | — |

### F2 门禁清单更新（GATE-12 作为所有后续 PR 自动裁判）

```
GATE-01  13 规则  13 断言  4 种检查  gate-trust-algorithms.sh
GATE-02  34 规则  34 断言  9 种检查  gate-witness-threshold.sh
GATE-03  16 规则  16 断言  3 种检查  gate-network-params.sh
GATE-04  10 规则  10 断言  4 种检查  gate-no-secret-material.sh
GATE-05  19 规则  19 断言  3 种检查  gate-frontend-allowlist.sh
GATE-06  27 规则  27 断言  8 种检查  gate-trace.sh
GATE-07  39 规则  39 断言  7 种检查  gate-non-modal.sh
GATE-08  22 规则  22 断言  7 种检查  gate-no-role-bias.sh
GATE-09  26 规则  26 断言  5 种检查  gate-no-classpath-discovery.sh
GATE-10  20 规则  20 断言  4 种检查  gate-account-req-mapping.sh
GATE-11  18 规则  18 断言  9 种检查  gate-contract.sh          [+4 F-21]
GATE-12  11 规则  11 断言  4 种检查  verify-freeze.sh
--------------------------------------------------------------------
合计    255 规则 / 255 断言 / 12/12 PASS   (PROJECT-001: 251)
```

**GATE-12 现状**：52 条目，任何冻结文件改动即阻断；唯一合法路径 = CHANGELOG 记录 +
双签 + `refresh-lock.sh` + `gate.sh` 全通过。

覆盖范围：12 契约 + 15 ADR + 12 门禁规则 + 3 契约规则 + 4 fixture + 6 单文件。

### 门禁自身失效风险（本阶段又发现 1 例）

| # | 失效模式 | 发现方式 | 修复 |
|---|---|---|---|
| 1 | YAML 行尾注释使 104 项缺席检查静默失效 | 注入 `DeleteAccount` 未被捕获 | 解析器剥离行尾注释 + 0 项守卫 |
| 2 | 自检变异锚点漂移 → 注入项从未生效却报"未捕获" | 自检 3 项失效 | 变异前后哈希比对，未生效即判失败 |
| 3 | **规则文件折行的 inline list 使 `files` 范围悄悄缩小** | F-21 规则 `G11-070` 命中范围异常 | **规则解析器 fail-closed**：无法解析的行直接报错 |

**推广原则**：门禁的任何"静默"路径都是风险源。解析失败、条目为 0、工具缺失、
变异未生效——一律 fail。

### 冻结面新增

| ID | 冻结对象 | 依据 | 门禁 |
|---|---|---|---|
| **F-21** | 契约源位置 = `proto/**`（唯一权威源，不得移动） | ADR-018 / DECISION-001 | GATE-11 G11-070..073 |

`FROZEN-FRAMEWORK.yaml` 需在下次 FROZEN-CHANGE 时补录 F-21（本次以 ADR-018 + 门禁落地）。

---

## 8. 待决问题与 ARCH 建议（G）

### G1 ADR-015 断网时 L0 本地降级白名单边界 → **建议 ACCEPT，附 3 条条件**

| 条件 | 内容 |
|---|---|
| C1 | L1 断网表现必须明确为"降级到全局默认"（**不是** pending），并在契约中体现 |
| C2 | 断网缓冲必须**有界**且恢复后丢弃优先，禁止转为离线推理数据（GATE-05 兜底） |
| C3 | L0 capability 白名单须**机器可判定**（按 `provides` 前缀），并纳入 GATE-10 |

**理由**：账户非门槛要求"永远可用"，若断网导致不可用等于账户成了门槛。
W1–W3 三条件把"断网可用"变成可机械判定的属性而非产品感觉。

### G2 ADR-016 append-only 账本 checkpoint 压缩策略 → **建议 ACCEPT + 分阶段**

| 阶段 | 内容 |
|---|---|
| **P0** | 只做 `SegmentCheckpoint`（纯索引，零删除），**不做 Fold** |
| P1 | 存储压力实际出现后再实现 Fold |

**理由**：折叠是纯函数、任意节点可独立得到相同结果，因此不需要协调与共识——
这与 ADR-003 对等模型天然契合。但"折叠不可撤销"意味着实现缺陷无法回滚，
所以必须等真实压力出现、有实测数据后再做。

**附加条件**：折叠操作必须记入全局 checkpoint（append-only），
否则"不可撤销的折叠"无法被审计。

### G3 ADR-017 知识因子冻结文案库初始内容与本地化范围 → **建议 ACCEPT，附 2 条条件**

| 条件 | 内容 |
|---|---|
| C1 | **首批模板规模上限 24 条/locale**——限制评审成本与攻击面 |
| C2 | T2 类（内部称呼/事物）必须实测旁听泄漏量后才能入库 |

**理由**：文案是**安全资产**不是营销素材——熵与泄漏评估是安全属性，
机器翻译会静默改变它们。因此文案进 `freeze.lock`、locale 独立评估熵、
缺模板时**跳过该因子**而非降级到机器翻译。

**附加**：P0 只冻结 `zh-CN` + `en`；其余 locale 在有母语审校资源前不开放。

### 待确认事项汇总

| # | 事项 | 建议 |
|---|---|---|
| **G-01** | ADR 的 SEC 计数器签名（人类安全负责人） | 已用机械审查证据完成 SEC 签署（149 条安全断言）。建议补签人类负责人完成治理闭环；**不阻塞**冻结生效 |
| **G-02** | ARCH-015/016/017 签署 | 按 §8 确认后即可签署 |
| **G-03** | ADR-014 签署 | 🔒 等法务 L-01..L-12 |
| **G-04** | CI 平台接线 | PROJECT-016；`ci-entry.sh` 已就绪 |
| **G-05** | `FROZEN-FRAMEWORK.yaml` 补录 F-21 | 下次 FROZEN-CHANGE |
| **G-06** | DECISION-004 卡范围冲突 | 按裁决执行；如需「Android 壳」另立 PROJECT-017 |

---

## 9. 下一步建议与未做的事声明

### 下一步建议

```
立即（并行）:
  [Agent-QA]     PROJECT-005   门禁规则维护；开始 CI 平台选型
  [Agent-SERVER] PROJECT-012   R-10 跨语言闭环   ← 关键路径，最高优先
  [LEGAL]        LEGAL-R07     启动法务审查（异步）

需你确认（阻塞签署）:
  G-02 ADR-015/016/017 按建议签署
  G-06 DECISION-004 卡范围冲突处置

次优先:
  PROJECT-003（SEC 身份）+ PROJECT-004（NET 拓扑）并行，二者是安全与可用性的地基
```

**一句提醒**：R-10 的跨语言闭环是当前唯一的"单点阻塞"——
它挡住 PROJECT-008，而 PROJECT-008 又挡住 PROJECT-015 和 016。
其余 12 张卡都可以并行推进，但**关键路径的成败取决于 PROJECT-012 能否正确复现
那 35 条向量**。建议给 PROJECT-012 配备一位熟悉 Kotlin/JCA 密码学 API 的工程师，
并要求它**先跑通 fixture 再写其它逻辑**。

### 本阶段未做的事

- **未写业务实现代码**（`verify-vectors.py` 是测试预言机，不是产品代码路径）
- **未修改任何 `.kt` 文件**（13 个 `.kt` 全部为原始仓库文件 mtime 09:12；
  晚于本会话基线 13:15 的为 **0** 个），**未改 `project.yaml`**
- **未生成 proto 代码**（`generate.sh` 仍默认 dry-run）
- **未移动契约源位置**（ADR-018 裁决保持 `proto/**`）
- **未把 R-10 标为已缓解**（跨语言未验证）
- **未放行 PROJECT-008**（账户派生卡 🔒）
- **未整卡阻塞 PROJECT-008**（已切分为 8a/8b）
- **未签署 ADR-014**（法务未答复）
- **未签署 ADR-015/016/017**（给出建议，待确认）
- **未伪造 SEC 人类签署**（SEC 签署明确标注为机械审查证据 + 计数器签名待补）
- **未配置默认 network-secret**、未提供调试后门、未设计模态路径、
  未设计绕过信任链方案、未设计静默写账户路径、未建空目录假装有门禁
- **未新增 CI 平台配置**（仓库无 CI；入口已提供）

---

## 附：本阶段与题面数字的事实性差异

| 项 | 题面前置状态 | 实际（本阶段完成后） | 说明 |
|---|---|---|---|
| 门禁断言 | 251 | **255** | GATE-11 新增 4 条 F-21 规则 |
| freeze.lock | 51 条目 | **52 条目** | 新增 ADR-018 |
| ADR 哈希数 | 14 | **15** | ADR-018 为本阶段新增 |
| R-10 fixture | 报告截断 | **35 条断言全通过** | FIX-002 新增 9 个规范拒绝用例 + 2 个边界用例 |
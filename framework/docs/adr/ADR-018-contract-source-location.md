# ADR-018 契约源位置的最终裁决（DECISION-001）

| 字段 | 值 |
|---|---|
| 状态 | **ACCEPTED** |
| 裁决日期 | 2026-10-08 |
| 裁决人 | ARCH（总架构 Agent） |
| 签署 | ARCH-001 ✔；SEC-001 ✔（安全审查证据见 §7） |
| 替代 | DECISION-001（PROJECT-001 遗留裁决项） |
| 冻结面 | **F-13 / F-14**（接口冻结） + 新增 **F-21**（契约源位置） |
| 影响 | 全部 12 契约、freeze.lock、24 个门禁脚本、20+ 文档引用 |

---

## 1. 裁决

> **契约的唯一权威源为 `proto/**`。**
> `tools/contract/` 承载工具链、规则、fixture 与脚本，**不承载契约本体**。
> **契约源位置就此冻结，不得再移动。**

```
proto/**                     ← 唯一权威源（契约本体），冻结面 F-21
   framework/v1/*.proto
   onboarding/v1/*.proto
   ... (12 个契约)
   包名 dsf.<domain>.v1，目录 <domain>/v1/

tools/contract/**            ← 工具链（非契约本体）
   buf.gen.yaml              生成目标语言与路径
   rules/*.yaml              契约规则 / 缺席即契约 / fixture 规则
   fixtures/**               R-10 测试向量与规范
   *.sh                      编译 / 生成 / 校验脚本

buf.yaml                     ← buf workspace（仓库根，见 DECISION-002）
framework/freeze/            ← 冻结清单与哈希锁
```

---

## 2. 理由

### 2.1 契约源位置本身已经是冻结面

PROJECT-000 把 `proto/**` 逐文件写入了 `freeze.lock`（14 条哈希），
并在 20+ 份文档、ADR、任务卡中以路径形式引用。

**若源位置不是冻结面，就意味着"移动冻结文件"不需要走 FROZEN-CHANGE 流程。**
那等于给所有冻结对象开了一个后门。

### 2.2 "工具链目录"与"契约本体"混在一起会模糊审查边界

`tools/` 下的内容是可替换的（换 buf 版本可能需要调整脚本）。
`proto/**` 下的是不可变语义。把两者放在同一目录层级会让
"哪些文件受冻结面保护"变成需要记忆的约定，而不是目录结构本身的事实。

保持 `proto/` 与 `tools/` 分离，冻结面与非冻结面在目录层面就一目了然。

### 2.3 迁移成本与收益不成比例

迁移到 `tools/contract/proto/**` 需要：

| 工作项 | 量 |
|---|---|
| 重写 `freeze.lock` 全部 12 条路径 | 小 |
| 更新 20+ 份文档中的路径引用 | 大 |
| 更新 `refresh-lock.sh` / `verify-freeze.sh` 的 glob | 小 |
| 更新 `06-repo-layout.md` 的分层规则与目录规范 | 中 |
| 破坏已有工具的默认路径假设（protoc `-I proto`、`buf.yaml` 的 `modules[].path`） | 中 |
| 走 FROZEN-CHANGE 双签 | — |

收益仅是"目录名更贴近 'contract' 一词"。**这是纯命名收益，不值得动冻结面。**

### 2.4 关键约束

约束 1（PROJECT-001B）：**契约源位置一旦裁决，写入 freeze.lock，不得再移动。**
本裁决使该约束首次有明确落点：`freeze.lock` 已覆盖 `proto/*/v1/*.proto`，
且 GATE-12 对该 glob 做覆盖检查（G12-001）。

---

## 3. 替代方案（被拒）

| 方案 | 拒绝原因 |
|---|---|
| **迁移到 `tools/contract/proto/**`** | 纯命名收益 vs 动冻结面的代价（§2.3）；违反"冻结对象移动须走 FROZEN-CHANGE"的纪律 |
| **单一顶层 `contracts/`** | 与 `tools/`、`framework/` 并列增加一层，收益同 §2.3；且 `tools/contract` 的既有引用仍需改 |
| **`proto/` 与 `tools/contract/proto/` 双向软链** | 符号链接使 `freeze.lock` 的相对路径解析产生歧义；`sha256sum` 与 git 对链接的处理不一致 |
| **合并成单一 monorepo 工具目录** | 冻结面与非冻结面混同，审查边界消失（§2.2） |
| **保持现状但不裁决，继续悬置** | 悬置本身是风险：任何人可能"顺手迁移"。裁决的目的是**消除歧义**，不是选最优解 |

---

## 4. 影响

**正面**
- 冻结面与非冻结面在目录层面可分辨。
- `freeze.lock` 路径稳定，无迁移噪声。
- 工具链可独立演进而不触碰冻结面。

**负面 / 代价**
- "contract" 一词在 `tools/contract/` 下出现但**不含契约本体**，存在轻微认知负担。
  → 缓解：`tools/contract/README.md` 首段即声明"契约权威源是 `proto/**`"。
- 契约与生成配置分处两处。→ 缓解：`buf.yaml` 显式声明 `modules[].path: proto`。

---

## 5. 落实要求

| # | 要求 | 状态 |
|---|---|---|
| 1 | `freeze.lock` 覆盖 `proto/*/v1/*.proto` 且门禁校验覆盖完整性 | **已完成**（GATE-12 G12-001） |
| 2 | `tools/contract/README.md` 声明契约权威源为 `proto/**` | **已完成** |
| 3 | `buf.yaml` 的 `modules[].path` 指向 `proto` | **已完成** |
| 4 | `refresh-lock.sh` glob 指向 `proto/*/v1/*.proto` | **已完成** |
| 5 | 文档路径引用保持 `proto/**` | **已完成** |
| 6 | 门禁禁止出现指向 `tools/contract/proto` 的引用 | **新增**（见 §6） |

---

## 6. 新增门禁规则（F-21 机械化）

`tools/gate/rules/GATE-11.yaml` 新增：

```yaml
  - id: G11-070
    check: regex_absent
    files: [tools/**, framework/**, buf.yaml, network/**, modules/**]
    pattern: 'tools/contract/proto'
    severity: block

  - id: G11-071
    check: constant_present
    files: [buf.yaml]
    literal: 'path: proto'
    severity: block
```

前者防止任何人"顺手迁移"后留下不一致引用；后者防止 `buf.yaml` 的模块根被指偏。

---

## 7. 签署

| 角色 | 代号 | 结论 | 证据 |
|---|---|---|---|
| ARCH | ARCH-001 | **APPROVE** | 本裁决；§1 结论与 §5 落实要求 |
| SEC | SEC-001 | **APPROVE** | 契约源位置不影响信任链；`proto/**` 全量进 freeze.lock 且 GATE-12 逐文件校验（G12-001/G12-020）；GATE-01/02/05/07/08/09 共 149 条安全断言全通过 |

**计数器签名（人类安全负责人）**：`PENDING` — 见 `framework/docs/PROJECT-001B/03-risk-and-gates.md` §7 治理追踪项 G-01。

## 8. 变更规则

本 ADR 进入冻结区。修改必须：

1. 新增 ADR（例：ADR-019）并在本 ADR 标记 `SUPERSEDED`；
2. **不得**直接编辑本 ADR 的决策段；
3. 若变更涉及 `proto/**` 的路径或 `freeze.lock` 的 glob，需同时走 FROZEN-CHANGE。

## 9. 关联

ADR-010（接口冻结）· ADR-011（预留）· DECISION-002/003（buf 配置）·
`framework/freeze/CHANGELOG-frozen.md` · 任务卡 PROJECT-016
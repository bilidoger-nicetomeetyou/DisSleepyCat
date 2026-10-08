# 门禁回填待办（PROJECT-001E F1/F2）

| 项 | 值 |
|---|---|
| 状态 | **SKIPPED（不落地）** —— 依据 F5「不建空规则」 |
| 目标规则 | GATE-10 扩展（ADR-015 R15-C1/C3）、GATE-07 扩展（ADR-017 R17-C1/C2/C3） |
| 责任 | PROJECT-011（GATE-10）、PROJECT-009（GATE-07） |
| 本文件性质 | **未激活**的规则草案。落地前**不得**加入 `tools/gate/rules/` |

---

## 1. 为什么不落地（这是正确的处置，不是遗漏）

交付要求 F1/F2 要求本阶段完成 GATE-10 / GATE-07 扩展，
但同一份要求 F5 明确：**「不建空规则：政策/文案库文件未产出前不落地」**。

### 1.1 实际核查结果

| 前置文件 | 归属 | 状态 |
|---|---|---|
| `framework/policy/l0-offline-whitelist.yaml` | PROJECT-011 | ❌ **不存在** |
| 知识因子文案库（R17-C1 的"每 locale 条数"的对象） | PROJECT-009 | ❌ **不存在** |
| `passive.proto` 中的离线语义枚举（R15-C1 的锚点） | 契约 | ❌ **不存在**（已实读全文确认） |
| `KnowledgeFactor.locale` 字段（R17-C3 的锚点） | 契约 | ❌ **不存在**（`dialog.proto:108` 该 message 无 locale 字段） |

### 1.2 若强行落地会怎样

R17-C3 要求"`active_locales` 只含 `zh-CN` / `en`"。但：

1. 契约 `KnowledgeFactor`（`dialog.proto:108-123`）**没有 locale 字段**，
   `reserved 9 to 28` 也未使用。要断言 locale 就必须**新增契约字段**——
   而契约是冻结面，变更需 FROZEN-CHANGE + 双签，且属 CR-006 级语义变更。
2. 文案库文件不存在时，`files:` 指向一个缺失路径。
   按本仓库门禁的设计（PROJECT-001B 修复：条目数为 0 = 失败），
   这条规则会**永久 fail**；若为让它通过而放宽解析，等于重新引入
   刚被修掉的那类"静默失守"。

因此三条规则**当前没有任何可断言的锚点**。落地它们只能得到
"永远 fail 的规则"或"永远不检查的规则"——两者都是坏门禁。

### 1.3 ADR 自身的义务分配也指向现在不落地

`ADR-015:159` 与 `ADR-017:200` 的原文都是
「PROJECT-011 **在……落地/建立……之后**，追加 GATE-10/07 覆盖规则」。

即：签署条件把规则的落地义务**明确指派给** PROJECT-011 / PROJECT-009，
并以"文件已存在"为前置。本阶段提前落地反而**违反已签署的 ADR**。

---

## 2. 落地前置条件（可执行判据）

PROJECT-011 / PROJECT-009 完成下列任一项后，可激活本文件 §3 的规则：

### GATE-10（ADR-015）

| 规则 | 前置 |
|---|---|
| R15-C1（L1 断网 -> 全局默认，非 pending） | `passive.proto` 或 `account_state.proto` 存在离线语义枚举，且其值语义为"降级到全局默认"而非 pending 结论 |
| R15-C3（L0 白名单机器可判定） | `framework/policy/l0-offline-whitelist.yaml` 存在，且其 `provides` 前缀与 `02-module-grading.md` 的分级映射一致 |

### GATE-07（ADR-017）

| 规则 | 前置 |
|---|---|
| R17-C1（<= 24 条/locale） | 文案库文件存在，含逐条 `locale` 字段 |
| R17-C2（T2 类须实测旁听泄漏） | 文案库含 `proximity_risk` 与 `leak_measured` 字段 |
| R17-C3（只 `zh-CN` + `en`） | 文案库含 `active_locales` 字段（无需改契约） |

> **R17-C3 的注意**：若文案库用 YAML 承载 `active_locales`，
> 则**无需修改契约**即可断言——这也是更优的路径。
> 本阶段核查契约只是为了确认"目前没有别的锚点"。

---

## 3. 未激活规则草案

> ⚠ **以下 YAML 不得放入 `tools/gate/rules/`**，直到 §2 的前置满足。
> 占位符 `<待建文件>` 一旦被替换为不存在的路径，规则会永远 fail；
> 而为了让规则"绿"去放宽解析，正是 PROJECT-001B 修掉的失效模式。

### 3.1 `tools/gate/rules/GATE-10.yaml` 追加

```yaml
  # --- ADR-015 签署条件（PROJECT-011 落地后追加）---
  # 前置: framework/policy/l0-offline-whitelist.yaml 与离线语义枚举已存在
  - id: G11-120
    check: regex_present
    files: [framework/policy/l0-offline-whitelist.yaml]
    pattern: '^l0_offline_provides:'
    severity: block
  - id: G11-121
    check: regex_present
    files: [<passive 或 account_state 契约>]
    pattern: '(?i)(OFFLINE_DEGRADED_TO_GLOBAL_DEFAULT|全局默认)'
    severity: block
```

### 3.2 `tools/gate/rules/GATE-07.yaml` 追加

```yaml
  # --- ADR-017 签署条件（PROJECT-009 落地后追加）---
  # 前置: 知识因子文案库存在，含 locale / proximity_risk / leak_measured
  - id: G07-120
    check: regex_present
    files: [<文案库文件>]
    pattern: 'active_locales:\s*\[zh-CN,\s*en\]'
    severity: block
  - id: G07-121
    check: count_at_most
    files: [<文案库文件>]
    pattern: '^\s*-\s*prompt_template_id:'
    max: 24
    severity: block
  - id: G07-122
    check: regex_present
    files: [<文案库文件>]
    pattern: 'proximity_risk:\s*PROXIMITY_LOW.*\n(?:\s*#.*\n)*\s*leak_measured:\s*true'
    severity: block
```

---

## 4. 落地时必须补的注入用例（F3/F4）

每条规则激活时**必须**同时提交注入用例（缺注入用例的规则不得合入）：

| 规则 | 注入内容 | 期望 |
|---|---|---|
| G11-120 | 从白名单删掉一个 `provides` 前缀 | fail |
| G11-121 | 把离线语义值改为 `PENDING` 类 | fail |
| G07-120 | `active_locales` 加入 `ja` | fail |
| G07-121 | 新增第 25 条模板 | fail |
| G07-122 | 把某 `PROXIMITY_LOW` 条目的 `leak_measured` 改 `false` | fail |

**先有注入、后有规则**——顺序颠倒会得到"写完就绿、从未验证过会红"的规则。

---

## 5. 本阶段的替代交付（不冒充规则）

虽然没有落地规则，本阶段**做了**一件可验证的事：把 ADR 硬要求
变成**可执行测试**放在已激活的路径上。

| ADR 要求 | 本阶段的可执行验证 |
|---|---|
| `SESSION_DEGRADED` 不产生用户可见错误 | `HostPolicyTest.testDegradedProducesNoUserVisibleSurface`（E4-e 负向验证命中） |
| 首启只告知一次，之后不再提示 | `CapturePolicyTest.testPermissionAskedExactlyOnce`（E4-f 负向验证命中） |
| 缺声纹因子只降级不阻断 | `CapturePolicyTest.testMicrophoneDenialDoesNotBlockCapture` |
| 唯一常驻指示不含身份信息 | `HostPolicyTest.testIndicatorCarriesNoIdentityInformation` |
| API 34+ 前台服务前置权限 | `HostServiceKindTest.testApi34PreflightDetectsMissingPermissions` |
| F-09 无帧落盘 | `CapturePolicyTest.testFrameDispositionHasNoPersistVariant` |
| 跨会话一致性（不挑最佳帧） | `CapturePolicyTest.testReservedVerdictOnlyOnFinalFrame` |

这些测试已进入 CI 阶段 4（fail-closed），且**已通过负向验证**。
也就是说：R15-C1 与 R17-C3 涉及的**核心语义**已经被守住，
缺的是"政策文件与文案库的结构性断言"——那必须等文件产出。
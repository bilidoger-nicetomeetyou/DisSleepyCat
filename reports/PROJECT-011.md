# PROJECT-011 报告：L0 断网离线白名单产出

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SEC / 策略 |
| 授权 | PROJECT-001F：产出 `framework/policy/l0-offline-whitelist.yaml` |
| 状态 | **完成**；GATE-10 扩展已激活（CR-008） |
| 结论 | **8 条白名单条目，R15-C1 与 R15-C3 均已机械化** |

---

## 1. 为什么这份文件必须**机器可判定**（R15-C3）

ADR-015 §2 给出的 L0 判定标准是三条**属性**：

```
W1  输出不含任何身份信息（不需要知道"是谁"）
W2  输入不含任何生物材料（不需要摄像头/麦克风参与决策）
W3  不产生任何持久状态写入（无需账本可用）
```

**必须编码进数据结构**，否则白名单会与 `PROJECT-000/02-module-grading.md`
的分级映射漂移 —— 那正是 **R-28**（范围被隐式改写）的形态。

因此每条目**必须显式声明**三个布尔字段，缺任一项即拒绝加载。

---

## 2. 白名单内容（8 条）

| prefix | tier | W1 | W2 | W3 | 依据 |
|---|---|---|---|---|---|
| `ui/` | L0 | ✅ | ✅ | ✅ | 纯呈现 |
| `hud/` | L0 | ✅ | ✅ | ✅ | 纯呈现 |
| `system/status` | L0 | ✅ | ✅ | ✅ | 系统状态 |
| `link/` | L0 | ✅ | ✅ | ✅ | 链路可见性，本地可知 |
| `capture/health` | L0 | ✅ | ✅ | ✅ | 仅传感器健康，不含生物数据 |
| `passive/presence/basic` | L0 | ✅ | ✅ | ✅ | 在场检测不需要身份 |
| `module/registry` | L0 | ✅ | ✅ | ✅ | 本地注册表 |
| `capability/registry` | L0 | ✅ | ✅ | ✅ | 本地注册表 |

### 2.1 默认拒绝

**未在本文件出现的 capability 一律不被视为 L0 离线可用。**

这样新增 capability 时，若有人忘了判断它能否离线，行为是"不能用"而非"能用"。

### 2.2 显式排除（逐条给出理由）

`context/` · `notify/smart_filter`（L1）· `automation/` · `wallet/` · `unlock/personal` ·
`access/private_store` · `audit/owner_scoped_log`（L2）· `unlock/sensitive` ·
`presence/high_assurance` · `dialog/`（L2+）

这一节**不用于判定**（默认拒绝已足够），而是给人看的。

> 注意：`passive/presence/basic` 在白名单内，而 `presence/high_assurance` 是 L2+ **不在**。
> 两者名字相近，分级完全不同。

---

## 3. R15-C1 的落地：L1 断网 = 降级到全局默认

```yaml
l1_offline_behavior:
  default_offline_outcome: degrade_to_global_default   # L1 唯一正确取值
  forbidden_offline_outcome_for_l1: pending            # pending 对 L1 是违约
  pending_allowed_for_tiers: [L2, L2+]
  must_return_valid_result: true
  must_declare_degraded_behavior_id: true
  must_not_repeat_hint: true
```

**为什么这一节是核心**：

若 L1 断网返回 pending，**断网就等价于"账户成为门槛"** —— 与 ADR-009 F-17 正面冲突。

注释明确写出：`pending 对 L1 而言是违约，不是"更严格的可用性"`。

---

## 4. ADR-015 §4 五项禁止（机器可判定）

| 禁止 | 文件中的编码 |
|---|---|
| 端侧身份判定 | `local_identity_decision: forbidden` |
| 缓存身份决策结果 | `identity_decision_cache: forbidden` |
| "离线模式"独立开关 | `offline_mode_switch: forbidden` |
| 模态提示"网络已断开" | `modal_link_degraded_notice: forbidden` + `degraded_surface_kind: INLINE_STATUS` |
| 无限期缓冲采集 | `unbounded_sample_buffer: forbidden` |

---

## 5. 缓冲上限与恢复（R-18）

```yaml
sampling_bounds:
  max_samples_per_minute_ceiling: 3    # 契约 PassivePolicy 默认值，不得放宽
  on_recovery: discard_first           # 丢弃优于缓存（ADR-002）
  buffer_unbounded_allowed: false

recovery:
  user_action_required: false          # 用户无需任何操作
  account_state_mutation_on_link_change: forbidden
```

**账户状态不因链路变化而改写** —— 断网不是账户问题，
改状态会污染 `AccountState` 语义（ADR-015 §5）。

---

## 6. GATE-10 扩展已激活（CR-008）

| 规则 | 内容 |
|---|---|
| **G11-120** | `run_script` → `tools/gate/checks/l0-offline-whitelist.sh`（V1–V9） |
| **G11-121** | `constant_present`: `default_offline_outcome: degrade_to_global_default` |
| **G11-122** | `constant_present`: `forbidden_offline_outcome_for_l1: pending` |
| **G11-123** | `constant_present`: `local_identity_decision: forbidden` |
| **G11-124** | `constant_present`: `identity_decision_cache: forbidden` |
| **G11-125** | `constant_present`: `max_samples_per_minute_ceiling: 3` |

### 6.1 检查脚本的 9 项校验

| # | 项 | 内容 |
|---|---|---|
| V1 | 文件存在且可解析 | 缺失 → `exit 2`（fail-closed） |
| V2 | 白名单非空 | 缺失或为空 → fail |
| V3 | 每条目 W1/W2/W3 全显式且取值为 `true`/`false` | **R15-C3 核心** |
| V4 | 白名单内 tier 只能是 L0 | L1 走 `l1_offline_behavior` |
| V5 | R15-C1 双向锁定 + 三条降级要求 | — |
| V6 | pending 只允许 L2 / L2+ | — |
| V7 | 五项禁止 + 非模态表面 | — |
| V8 | 采样上限 ≤ 3 + 丢弃优先 + 有界 | **R-18** |
| V9 | 恢复不要求用户操作 + 不改账户状态 | — |

---

## 7. 负向验证（8 项全中）

| # | 注入 | 命中 |
|---|---|---|
| N1 | 删掉一个 W3 声明 | ✅ `条目 [0] 缺 w3_no_persistent_write` |
| N2 | `default_offline_outcome` → `pending` | ✅ `必须为 degrade_to_global_default` |
| N3 | 采样上限 3 → 60 | ✅ `超过硬上限` |
| N4 | `ui/` 条目 tier L0 → L1 | ✅ `白名单内 tier=L1` |
| N5 | `local_identity_decision` → `allowed` | ✅ `必须为 forbidden` |
| N6 | `user_action_required` → `true` | ✅ `必须为 false` |
| N7 | 删除整个文件 | ✅ `exit 2`（fail-closed） |
| N8 | 白名单置空 | ✅ `l0_offline_provides 为空` |

### 7.1 一次自检项失效的修正

N4 首次执行**未生效**：注入脚本用 `sed` 在 `- prefix: ui/` **同一行**替换 `tier`，
而 `tier` 在**下一行** → 变异未落地，规则自然 PASS。

`self-test.sh` 本身对此有防护（"变异未生效 → 判失败"），
但手工负向验证没有。重做注入后 N4 正常命中。

> 这正是 `self-test.sh` 里"变异未生效判失败"那条设计的价值：
> **静默通过的测试比没有测试更危险**。

---

## 8. 冻结与后续

| 项 | 状态 |
|---|---|
| 文件 | **进 `freeze.lock`**（CR-008，条目 54 → 57） |
| 变更方式 | FROZEN-CHANGE + 双签 |
| 新增 capability 需 | 显式判断能否离线；否则默认不可用 |
| L1 降级文案 | 由 PROJECT-009 的文案库提供 `degraded_behavior_id` |

---

## 9. 未做的事

1. **未落地 ADR-015 §1 的 C 类"采集不可用"处置** —— 属 PROJECT-006 范围
2. **未实现白名单的消费方**（模块注册时的离线能力校验）—— 属 PROJECT-009/011 后续
3. **未实现 capability 租约的离线行为** —— 需 PROJECT-002 续约机制
4. **未做真实断网实测** —— 0 台设备

---

## 10. 关联

ADR-015（R15-C1 / R15-C2 / R15-C3 / §4 五项禁止 / §5 可观测性 / §6 恢复）·
ADR-009（F-16 非模态 / F-17 账户非门槛）· ADR-002（丢弃优于缓存 / F-09 无落盘）·
`framework/policy/l0-offline-whitelist.yaml` ·
`tools/gate/checks/l0-offline-whitelist.sh` ·
`tools/gate/rules/GATE-10.yaml`（G11-120..125）·
`framework/freeze/CHANGELOG-frozen.md` CR-008 ·
风险 R-09 / R-18 / R-21 · `reports/PROJECT-013.md` · `reports/PROJECT-001F.md`

# 模块分级标准与 `account_req` 映射

> 依据 ADR-009（F-12/F-16/F-17 冻结面）。本文件是**可校验的映射表**，不是描述性建议。

---

## 1. 分级刻度（冻结）

| 级别 | `AccountReq` | 判定条件 | 账户 `ABSENT` 时 | 账户 `PROVISIONAL` 时 | 账户 `READY` 时 | 账户 `DEGRADED` 时 |
|---|---|---|---|---|---|---|
| **L0** | `REQ_NONE` (0) | 功能与身份、模板、账本**完全无关** | 完整可用 | 完整可用 | 完整可用 | 完整可用 |
| **L1** | `REQ_DEGRADED_ALLOWED` (1) | 需要身份**上下文**（个性化/排序/便利），但缺账户也能工作 | 受限可用 | 受限可用 | 完整可用 | 完整可用 |
| **L2** | `REQ_ACCOUNT_READY` (2) | 结果必须归属到唯一账户 | `PENDING_ACCOUNT`，功能不可用但系统其余部分正常 | `PENDING_ACCOUNT` | 完整可用 | `PENDING_ACCOUNT` |
| **L2+** | `REQ_REALTIME_VERIFICATION` (3) | 依据必须来自**本次**实时验证（不是"已注册"） | `PENDING_VERIFICATION` | `PENDING_VERIFICATION` | `PENDING_VERIFICATION`（仍需本次验证） | `PENDING_VERIFICATION` |

**关键区分**：L2 依赖"账户就绪"（一个**持久状态**）；L2+ 依赖"本次实时验证"（一个**事件**）。账户 `READY` 并不让 L2+ 自动可用。

---

## 2. `capability` → 建议级别 默认映射

模块在 manifest 中必须声明 `provides`（capability id）。下表把 capability 归类到级别，作为校验基准。

| capability 前缀 / 类别 | 建议级别 | 理由 | 降级形态（L1 要求） |
|---|---|---|---|
| `ui/*`, `system/status`, `hud/*` | **L0** | 纯呈现 | 无需降级 |
| `capture/*`（传感器健康、传感器状态） | **L0** | 与身份无关 | — |
| `passive/presence` | **L0** | 在场检测不需要身份 | — |
| `link/*`（网络/节点状态） | **L0** | 运维可见性 | — |
| `module/registry`, `capability/*` | **L0** | 框架元能力 | — |
| `context/personalized_sort` | **L1** | 缺账户时用全局默认排序 | 全局默认排序 |
| `context/room_preference` | **L1** | 缺账户时用设备/场所默认 | 设备默认偏好 |
| `notify/smart_filter` | **L1** | 缺账户时用启发式规则 | 启发式过滤 |
| `search/personalized_rank` | **L1** | 缺账户时用时间/热度排序 | 通用排序 |
| `automation/*`（个人自动化规则） | **L2** | 规则必须归属账户 | — |
| `wallet/*`, `profile/identity_*` | **L2** | 归属唯一账户 | — |
| `unlock/personal`, `access/private_store` | **L2** | 需要账户归属 | — |
| `audit/owner_scoped_log` | **L2** | 归属账户 | — |
| `unlock/sensitive`, `presence/high_assurance` | **L2+** | 需本次实时验证 | — |
| `dialog/*`（对外暴露消歧能力） | **L2+** | 需实时识别链路 | — |

**规则**：模块声明的 `AccountReq` 必须等于建议级别；若更高（如 `context/room_preference` 声明 L2），必须在 manifest 中附 `override_reason`，由 GATE-10 校验并在 registry 记录。**升级需理由，降级自由**。

---

## 3. Manifest 校验规则（GATE-10）

| 规则 | 描述 | 失败处理 |
|---|---|---|
| GR-01 | `account_req ∈ {0,1,2,3}`，无其他值 | 拒绝注册 |
| GR-02 | `account_req == 建议级别(provider)` 或存在 `override_reason` | 拒绝注册 |
| GR-03 | 声明 L2+ 的模块必须 `requires` 一个实时识别能力 | 拒绝注册 |
| GR-04 | 声明 L0 的模块 `dependencies` 中不得出现需要账户的模块 | 拒绝注册 |
| GR-05 | 模块不得自行渲染模态提示；只能消费 `ModalityHint` | 门禁扫描 fail |
| GR-06 | 模块不得直接读写账户账本（只能经契约 + `WriteAuthorization`） | 门禁扫描 fail |
| GR-07 | 同一 `provides` 被两个 L2+ 模块声明时需显式仲裁声明 | 拒绝注册 |
| GR-08 | 模块必须声明 `kind`；`KIND_UI_SURFACE` 额外要求非模态能力集 | 拒绝注册 |

---

## 4. L1 降级形态的强制要求

L1 的核心风险是"名义 L1、实际不可用"。因此 L1 模块必须满足：

1. **存在可用的降级实现**：账户缺失时模块必须返回有效结果，而不是抛错或空结果。
2. **降级必须可声明**：模块在 manifest 或注册信息中给出 `degraded_behavior_id`，指向冻结文案库中的说明（例如"未启用个性化排序"）。
3. **不重复提示**：同一 `degraded_behavior_id` 在同一状态下只提示一次（由 host 去重），不靠模块自行限流。
4. **不误导**：降级结果必须与非降级结果在语义上可区分（例如排序策略不同需在 UI 中体现），不得让用户误以为个性化已生效。

---

## 5. `EvaluateRequirement` 决策表（服务端实现需严格遵循）

```
输入: module.account_req, 当前 AccountState, 模块入口 entry_point
输出: RequirementOutcome + (可选) ModalityHint

switch (account_req):
  REQ_NONE:
      -> OUTCOME_ALLOWED                          // 永远可用
  REQ_DEGRADED_ALLOWED:
      if state == ACCOUNT_READY or state == ACCOUNT_DEGRADED:
          -> OUTCOME_ALLOWED
      else:
          -> OUTCOME_DEGRADED + ModalityHint{ surface: "chip",
                                                severity: HINT_PASSIVE,
                                                reason: "account_pending_minimal" }
  REQ_ACCOUNT_READY:
      if state == ACCOUNT_READY:
          -> OUTCOME_ALLOWED
      else if state == ACCOUNT_RECONCILING:
          -> OUTCOME_PENDING_ACCOUNT + hint{ surface: "chip",
                                              severity: HINT_PASSIVE,
                                              reason: "account_reconciling" }
      else:
          -> OUTCOME_PENDING_ACCOUNT + hint{ surface: "chip",
                                             severity: HINT_PASSIVE,
                                             reason: "account_pending" }
  REQ_REALTIME_VERIFICATION:
      if state == ACCOUNT_READY:
          -> OUTCOME_PENDING_VERIFICATION + hint{ surface: "inline_status",
                                                   severity: HINT_PASSIVE,
                                                   reason: "verification_in_progress" }
      else:
          -> OUTCOME_PENDING_VERIFICATION + hint{ surface: "chip",
                                                   severity: HINT_PASSIVE,
                                                   reason: "verification_needs_account" }

以上任何分支:
  - 绝不产生模态表面
  - 绝不返回阻断结论（无 OUTCOME_BLOCKED）
  - hint.auto_dismiss_ms = 0（sticky，随状态自动更新），不使用强提醒
  - 传感器类前置条件缺失时返回 OUTCOME_PREREQUISITE_MISSING，同样非模态
```

---

## 6. 覆盖检查（新增模块时的自检清单）

```
[ ] module.account_req 已声明，且与建议映射一致（或有 override_reason）
[ ] L1 模块实现了可用降级路径，并有 degraded_behavior_id
[ ] 模块不引用 AlertDialog / Dialog( / startActivity / SYSTEM_ALERT_WINDOW
[ ] 模块不读写 account ledger（仅经 StorageService + WriteAuthorization）
[ ] 模块不自行判定 AccountState（仅经 EvaluateRequirement）
[ ] 模块不自行判定 AccountReq（不从 manifest 之外读取）
[ ] L2+ 模块 requires 实时识别能力
[ ] 模块 manifest 已签名，framework_api 在窗口内
[ ] 模块不引入非 EasyTier 网络路径
[ ] 模块不引入生物推理依赖（推理归服务端节点，ADR-001）
```

---

## 7. 与门禁的对应

| 门禁 | 校验内容 |
|---|---|
| GATE-07 | 非模态（GR-05）、无非阻断结论、非枚举侧信道 |
| GATE-09 | 模块签名、API 窗口、禁止类路径发现 |
| GATE-10 | GR-01…GR-08、L1 降级存在性、`account_req` 映射一致性 |
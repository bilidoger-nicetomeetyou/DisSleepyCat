# PROJECT-009 报告：知识因子文案库产出

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SEC / 文案 |
| 授权 | PROJECT-001F：产出 `knowledge-factor/locale-{zh-CN,en}.yaml` |
| 状态 | **完成**；GATE-07 扩展已激活（CR-008） |
| 结论 | **zh-CN 23 条 / en 22 条，T1-only，熵下限 12，locale 仅 zh-CN + en** |

---

## 1. 存放路径的调和

| 来源 | 路径 |
|---|---|
| ADR-017 §6 | `framework/text/dialog/<locale>/<factor_id>.json` |
| 本命令要求 | `knowledge-factor/locale-<x>.yaml` |

**采用 ADR 路径**（ADR 是 ACCEPTED 的冻结决策）：
`framework/text/dialog/{zh-CN,en}/knowledge-factors.yaml`。

保留 ADR 的目录约定 + 本命令的 per-locale 文件结构。

---

## 2. 为什么首批**只收 T1**（R17-C2）

ADR-017 §2 的五类：

| 类型 | proximity_risk | 本库 |
|---|---|---|
| **T1 早期共同经历** | PROXIMITY_LOW | ✅ **收录** |
| **T2 内部约定称呼/事物** | PROXIMITY_LOW | ❌ **不收录** |
| T3 偏好型私人事实 | CONDITIONAL | ❌ |
| T4 自传性细节 | CONDITIONAL | ❌ |
| T5 环境绑定私人标记 | HIGH | ❌ |

**为什么 T2 不收录**：ADR-017 §2 把 T2 标为 PROXIMITY_LOW，
但 §理由明确写着"『说出答案对旁听者无用』是**设计意图而非实测结论**"。

**把设计意图当实测结论 = 把 R-14 当已缓解。**

T2 需先完成旁听泄漏实测（记录样本数、泄漏条件、结论），再走 FROZEN-CHANGE 追加。

---

## 3. R17-C1：每 locale ≤ 24 条

| locale | 条数 | 上限 |
|---|---|---|
| zh-CN | **23** | 24 |
| en | **22** | 24 |

**硬上限 24 由检查脚本强制**，即使文件里声明更大的上限也 fail——
因为上限本身是安全参数，不该由被检文件自我放宽。

**为什么有上限**：文案库是安全资产，每条都需熵评估与旁听泄漏评审。
无上限则评审成本不可控，且攻击面随库增长无限扩大。

---

## 4. R17-C3：只冻结 zh-CN + en

```yaml
active_locales: [zh-CN, en]
```

- 缺任一文件 → `exit 2`（fail-closed）
- `active_locales` 多一个 locale → fail
- P1（ja-JP / ko-KR / de-DE）需**母语审校**，非机器翻译

---

## 5. R17-C4：缺 locale 时跳过该因子

```yaml
missing_locale_fallback: skip_factor
```

**绝不使用机器翻译临时代替。** 检查脚本同时扫 5 个机器翻译标记
（`machine_translation` / `auto_translate` / `mt_fallback` / …），出现即 fail。

**为什么禁止**：机器翻译会**静默改变熵与泄漏评估** ——
那是安全参数，不是文案属性。

---

## 6. 英文版**独立撰写**而非翻译

ADR-017 §理由：
> "熵是语言相关性质（某些语言可用更短词表达同一概念）。
>  沿用 en 的数值会在某语言下防护更弱"

因此：

| 做法 | 本库 |
|---|---|
| 每个 `entropy_bits` | **独立评估**，部分条目比中文版**低**（更保守） |
| 文案措辞 | 为覆盖同等答案空间，英文需更长措辞 |
| 条目对应 | `t1_shared_season_milestone` 只在 zh-CN（22 vs 23） |
| **C10 断言** | 两 locale 文案**不得完全相同** —— 捕获"直接翻译"退化 |

---

## 7. 答案空间全部为开放集

```yaml
answer_space: open_set
```

ADR-017 §3 禁止"任何可在 2 次尝试内暴力枚举完的答案空间"。
固定枚举 = 低熵 = 可暴力试探。

检查脚本强制每个模板 `answer_space == open_set`。

---

## 8. 熵下限（契约一致）

```yaml
entropy_floor_bits: 12
```

ADR-017 §4 推导：3 轮 × 每轮一个知识因子。
`12 bit × 3 轮 = 36 bit` 足以在家庭/团队规模内区分所有候选。

检查脚本用**契约常量** `CONTRACT_ENTROPY_FLOOR = 12` **双向校验**
（既检查文件声明值，也检查每个模板的实际熵）。

---

## 9. GATE-07 扩展已激活（CR-008）

| 规则 | 内容 |
|---|---|
| **G07-120** | `run_script` → `tools/gate/checks/knowledge-corpus.sh`（C1–C10） |
| **G07-121** | `constant_present`: `missing_locale_fallback: skip_factor`（两文件） |
| **G07-122** | `constant_present`: `max_templates_per_locale: 24`（两文件） |
| **G07-123** | `constant_present`: `entropy_floor_bits: 12`（两文件） |

### 9.1 检查脚本的 10 项校验

| # | 项 |
|---|---|
| C1 | 两个 locale 文件都存在（缺一 → `exit 2`） |
| C2 | `active_locales` 恰为 `[zh-CN, en]` |
| C3 | 条数 ≤ 声明上限且 ≤ 硬上限 24 |
| C4 | `factor_class` 在 `included_factor_classes` 内；`proximity_risk` 取值合法 |
| C5 | **T2 类必须 `leak_measured: true`** |
| C6 | `missing_locale_fallback == skip_factor` |
| C7 | 无机器翻译兜底标记 |
| C8 | 每模板熵 ≥ 12（且声明值 == 12） |
| C9 | 每模板 `answer_space == open_set` |
| C10 | `template_id` 唯一；两 locale 文案不得完全相同 |

---

## 10. 负向验证（7 项全中）

| # | 注入 | 命中 |
|---|---|---|
| K1 | 模板数推过 24 | ✅ `模板数 25 超过上限 24` |
| K2 | 混入未实测 T2 | ✅ `factor_class='T2' 不在 included_factor_classes` + `C5 leak_measured='false'` |
| K3 | `active_locales` 加 ja-JP | ✅ `R17-C3 要求 P0 只冻结 ['zh-CN', 'en']` |
| K4 | 改用机器翻译兜底 | ✅ `C7 出现机器翻译兜底标记` + `C6 必须为 skip_factor` |
| K5 | 熵降到 8 | ✅ `entropy_bits=8 < 下限 12` |
| K6 | 答案空间改固定枚举 | ✅ `必须为 open_set` |
| K7 | 缺 en 文件 | ✅ `exit 2`（fail-closed） |

> K2 首次执行**未命中**：注入脚本的 shell 转义问题导致内容未落地。
> 重做为 heredoc 后正常命中 C4 + C5 两项。

---

## 11. 冻结与后续

| 项 | 状态 |
|---|---|
| 文件 | **进 `freeze.lock`**（CR-008，条目 54 → 57） |
| 变更方式 | FROZEN-CHANGE + 双签 |
| 轮换 | 每模板带 `template_version`；新旧并存至少一个发布周期 |
| 客户端引用 | 只拿 `prompt_template_id`，**禁止**自行拼装（契约规则 R6） |
| T2 追加 | 需先完成旁听泄漏实测 + FROZEN-CHANGE |
| 新 locale | 需母语审校 + 独立熵评估 + FROZEN-CHANGE |

---

## 12. 未做的事

1. **未收录 T2/T3/T4/T5** —— T2 等旁听泄漏实测
2. **未开放 P1 locale** —— 需母语审校
3. **未做真实旁听泄漏实验** —— 需真人参与
4. **未实现文案库的消费方**（服务端因子选择 + `entropy_floor_bits` 校验）—— 属对话模块
5. **未实现参数化占位符** —— ADR-017 §6 允许，本批模板未使用
6. **未合并进首启告知文档**（ADR-017 §8 要求的隐私说明）—— 属 PROJECT-017 后续

---

## 13. 关联

ADR-017（R17-C1/C2/C3/C4 / §2 五类因子 / §3 禁止项 / §4 熵下限 / §6 冻结机制 / §7 本地化范围）·
ADR-007（对话交叉验证 / 因子最小化）· ADR-009（F-16 非模态）·
`framework/text/dialog/zh-CN/knowledge-factors.yaml` · `framework/text/dialog/en/knowledge-factors.yaml` ·
`tools/gate/checks/knowledge-corpus.sh` · `tools/gate/rules/GATE-07.yaml`（G07-120..123）·
`tools/contract/rules/negative-contract.yaml`（`KnowledgeFactor.prompt_template_id` 引用式，契约规则 R6）·
`framework/freeze/CHANGELOG-frozen.md` CR-008 · 风险 R-14 · `reports/PROJECT-001F.md`

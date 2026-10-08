# PROJECT-001F 报告：端到端推进与前置产出

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 执行 | 总架构 Agent（ARCH-005/006/007） |
| 授权来源 | PROJECT-001F：裁决 D-01/D-02 + 015/013/011/009 实现 + git init |
| 结论 | **两项裁决落地、五张卡交付、git 首次提交完成**；门禁 274→**284**；冻结面 54→**57** |

---

## 0. 一句话结论

两个待决项（`allowBackup`、`frontend-core`）已作出**最终裁决并落地**；
前置文件（ADR-015 白名单、ADR-017 文案库）产出后，**F1/F2 门禁扩展从 SKIPPED 转为落地**，
注入自检 13→**24** 项全部被捕获；PROJECT-015 端到端干跑与 PROJECT-013 预算完成；
仓库**首次提交**完成且泄漏检查命中数 0。

**过程中发现 2 个真实缺陷**：`.gitignore` 的 `*secret*` 通配规则会把一条**门禁脚本静默排除出仓库**；
两个新检查脚本的 YAML 解析器有 3 个 bug（均表现为误报）。

---

## 1. D-01 裁决：`android:allowBackup`

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/framework/docs/decisions/DECISION-006.md
```

### 1.1 裁决

> `android:allowBackup` 由 `true` 改为 **`false`**，
> 并落地 `android:dataExtractionRules`（API 31+）与 `android:fullBackupContent`（API ≤30），
> **三个通道全部逐项 exclude**。

**双保险**：任一层被误改，另一层仍在（失败安全）。

### 1.2 理由

| # | 理由 |
|---|---|
| 1 | `allowBackup=true` 会把应用私有目录（密钥句柄、密封件、会话状态、账本条目）交给设备外备份服务器 —— 与 ADR-005 §决策 1 `private_key_export: forbidden` **直接冲突** |
| 2 | ADR-006 F-05 要求账户数据永久不可撤销、不可重注册。设备外的额外副本会**扩大 R-07 去标识化的处置面**，而 R-07 尚未关闭 |
| 3 | ADR-001（薄前端）：前端不应持有需要备份保护的状态 |

### 1.3 替代方案与否决理由

| 方案 | 否决理由 |
|---|---|
| S1 保持 true，靠规则排除敏感目录 | 需枚举所有敏感路径，**漏一个就失效**；且"漏"不可被门禁发现 |
| **S2 false + 规则全排除** | **采纳**：规则冗余但失败安全 |
| S3 保持 true 且不写规则 | 与 ADR-005 无辩护空间 |
| S4 保持 true 并记录为已知偏差 | 「已知偏差」无补偿控制即永久敞口 |

### 1.4 残余风险 R-33（新增）

`allowBackup=false` 的覆盖范围**依厂商而异**：Android 12+ 的 D2D 走独立迁移通道，
部分厂商实现不遵循 `allowBackup`；厂商自带换机工具可能绕过平台机制。

**诚实标注**：本裁决消除的是**平台声明层面**的敞口，无法消除厂商通道层面。
真正的补偿是**不做可备份的持久化**（密钥与账本不进应用私有目录）。

### 1.5 落地文件

```
app/androidApp/src/AndroidManifest.xml              allowBackup=false + 两个规则引用
app/androidApp/res/xml/data_extraction_rules.xml    API 31+（cloud-backup / device-transfer / device-root）
app/androidApp/res/xml/backup_rules.xml             API ≤30（full-backup-content）
```

> 同时写 `backup_rules` 的原因：`dataExtractionRules` 仅 API 31+ 生效，
> API ≤30 走 `fullBackupContent`。**只写前者会留下 API ≤30 的敞口** —— 而契约假设 minSdk ≥ 9。

### 1.6 后续可加门禁（未落地）

`allowBackup=false` 与规则全排除的断言列于 DECISION-006 §6，
**未在本阶段落地**（需先补注入用例，遵循"先有注入、后有规则"）。

---

## 2. D-02 裁决：`project.yaml` 新增 `app/frontend-core`

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/framework/docs/decisions/DECISION-007.md
```

### 2.1 裁决

> **批准，判定为合规。**
>
> 同时确立边界规则：授权的**字面范围是上限而非目标**；
> 当工程判断认为字面范围内的做法**无法满足验收标准**时，
> ARCH 可做最小必要的范围外变更，条件是
> **① 立即显式标注 ② 论证不这样做则验收不可达 ③ 请求复核。**

PROJECT-001E 三条全部满足 → 判定合规。

### 2.2 为什么合规

| # | 理由 |
|---|---|
| 1 | **不这样做则验收不可达**：三条验收是纯决策规则（降级不打扰用户、首启只告知一次、无帧落盘）。写在 `androidApp` 里只能靠真机验证，而 0 台设备 + `maven.google.com` 被封锁（R-31）→ 只能标"未验证" |
| 2 | 拆分本身是更好的工程形态：决策可单测、决策错误不需重新部署 APK、门禁可覆盖、降低 R-31 风险面 |
| 3 | 变更面被严格限制：4 个文件（1 行级别），**未触碰任何冻结面** |

### 2.3 确立的边界规则（本次裁决的核心产出）

| 类别 | 定义 | ARCH 权限 |
|---|---|---|
| **I 类** | 完全落在授权字面路径内 | 直接做 |
| **II 类** | 字面范围内**无法满足验收**，且变更面最小、不触碰冻结面 | **可做**，条件见下 |
| **III 类** | 触碰冻结面 / 改变架构方向 / 变更面显著 | **必须**先回请求授权 |

**II 类三条件**：① 立即显式标注 ② 论证不可达 ③ 请求复核。

**不得自行升级为 II 类**（即使技术上更优）：

| 情形 | 原因 |
|---|---|
| 变更触碰冻结面 | 需 FROZEN-CHANGE + 双签，ARCH 不能自批 |
| 删除既有能力或回退既有交付 | 方向性变更 |
| 变更面跨多模块且不可分割 | 无法论证"最小" |
| 变更会**削弱**某项安全保证 | 安全降低必须显式批准 |
| 授权已明确说"不得"的事 | 字面禁令不受本规则宽免 |

### 2.4 与 DECISION-005 的一致性

DECISION-005 禁止的是「用未评审的范围定义覆盖已评审范围」；
本决策处理的是「已评审范围的**实现路径选择**」。两者不冲突。

---

## 3. PROJECT-015：端到端干跑

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/reports/PROJECT-015.md
```

| 验收 | 结果 |
|---|---|
| 全链路 dry-run 通过 | ✅ 5 段按序，无跳段 |
| 每步 trace_id 贯通（F-08） | ✅ |
| 降级路径不产生用户可见错误 | ✅ 契约 `:234` |
| 无帧落盘（G05-010/011） | ✅ `framePersistCount == 0` |
| 无账户写静默路径 | ✅ 无同 seq 冲突 + 必须见证 |

**管道级序做成类型层面**：跳过 TRANSPORT 直接进 SERVER_INFERENCE **抛异常**；
乱序回退同样抛异常。

**关键设计**：`EndToEndDryRun` **只编排不重实现** —— 握手用 PROJECT-002、
派生用 PROJECT-008-8a（复用 PROJECT-012 编码器）、预算用 PROJECT-013。

**发现的建模缺陷**：初版"推理产出数"用 `transported / 3`，
而质量门丢弃了 1/3 的帧 → 产出数与输入模板数对不上。
修正为显式常量 `ACCEPTED_FRAMES_PER_TEMPLATE = 2`，使帧数与模板数之间有**可核对的关系**——
否则干跑只是在跑通一条恒真的路径。

---

## 4. PROJECT-013：后台识别预算

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/reports/PROJECT-013.md
```

| 验收 | 结果 |
|---|---|
| 账户不可用时 L0/L1 可用（F-17） | ✅ L0 在**任何**账户状态 ALLOWED |
| 无账户时 L0 完全可用、L1 降级、L2 禁用 | ✅ 决策表 16 格逐格比对 |
| 后台预算不违反 R-18 | ✅ 硬上限 3/分钟 + 单次有界 + 降级自动收窄 |
| 无模态弹窗 | ✅ `Outcome` 枚举**无阻断取值** |

**三条不可让步的性质**：

1. L0 永远 `ALLOWED` —— 若 L0 会因账户缺失而 pending，断网就等于系统不可用。
2. [Outcome] 枚举里**没有**阻断取值 —— "把用户挡住"无法表达。
3. L2+ 即使账户 READY 也是 `PENDING_VERIFICATION` —— 依据必须来自**本次**实时验证。

**预算方向性做成类型层面**：`Budget.narrowerThan` 只能收窄，**不存在放宽方向的方法**。

---

## 5. PROJECT-011：L0 离线白名单

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/framework/policy/l0-offline-whitelist.yaml
/home/user/AndroidStudioProjects/DisSleepyCat/reports/PROJECT-011.md
```

**产出**：8 条白名单条目，每条显式声明 W1/W2/W3 三个布尔（R15-C3 机器可判定的核心）。

**R15-C1 双向锁定**：`default_offline_outcome: degrade_to_global_default` +
`forbidden_offline_outcome_for_l1: pending`。

**默认拒绝**：未在本文件出现的 capability 一律不被视为 L0 离线可用——
新增 capability 时若忘了判断，行为是"不能用"而非"能用"。

**GATE-10 扩展已激活**：G11-120..125（6 条）+ `tools/gate/checks/l0-offline-whitelist.sh`（V1–V9）。

**负向验证 8 项全中**：L1 断网改 pending / 删 W3 声明 / 允许端侧身份判定 /
放宽采样上限 / 条目提升到 L1 / 恢复要求用户操作 / 缺文件 / 白名单置空。

---

## 6. PROJECT-009：知识因子文案库

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/framework/text/dialog/zh-CN/knowledge-factors.yaml  (23 条)
/home/user/AndroidStudioProjects/DisSleepyCat/framework/text/dialog/en/knowledge-factors.yaml      (22 条)
/home/user/AndroidStudioProjects/DisSleepyCat/reports/PROJECT-009.md
```

**存放路径的调和**：ADR-017 §6 规定 `framework/text/dialog/<locale>/`，
本命令要求 `knowledge-factor/locale-<x>.yaml`。
**采用 ADR 路径**（ADR 是 ACCEPTED 的冻结决策），保留 per-locale 文件结构。

### 6.1 为什么首批只收 T1（R17-C2）

ADR-017 §2 把 T2 标为 PROXIMITY_LOW，但 §理由明确写着
"『说出答案对旁听者无用』是**设计意图而非实测结论**"。

把设计意图当实测结论 = 把 R-14 当已缓解。
因此 T2/T3/T4/T5 **一律不入库**，待旁听泄漏实测后再走 FROZEN-CHANGE 追加。

### 6.2 英文版独立撰写而非翻译

每个 `entropy_bits` **独立评估**，部分条目比中文版**低**（更保守）。
C10 额外断言两 locale 文案**不得完全相同**，捕获"直接翻译"这一退化。

### 6.3 GATE-07 扩展已激活

G07-120..123（4 条）+ `tools/gate/checks/knowledge-corpus.sh`（C1–C10）。

**负向验证 7 项全中**：混入未实测 T2 / `active_locales` 加 ja-JP /
机器翻译兜底 / 熵低于下限 / 答案空间改固定枚举 / 模板数超 24 / 缺 en 文件。

---

## 7. FROZEN-CHANGE（CR-008）

| 项 | 值 |
|---|---|
| 类型 | 冻结资产新增 + 门禁规则扩展 |
| 新增冻结文件 | `framework/policy/l0-offline-whitelist.yaml`<br>`framework/text/dialog/{zh-CN,en}/knowledge-factors.yaml` |
| 新增门禁规则 | GATE-10 **G11-120..125**（6 条）<br>GATE-07 **G07-120..123**（4 条） |
| 注入自检 | **+11 项**，总计 **24/24 全部被捕获** |
| freeze.lock | 54 → **57 条目** |
| 门禁断言 | 274 → **284** |
| 签署 | **ACCEPTED**（ARCH-007 + SEC-007） |

### 7.1 顺带修正的一处门禁工具链缺口

两个新检查脚本的极简 YAML 解析器暴露 3 个 bug：

| # | Bug | 表现 |
|---|---|---|
| 1 | 行尾注释未剥离 | `tier: L1   # 说明` 被当作取值 → 误报 |
| 2 | `.strip()` 吞掉前导缩进 | 续行键（`    factor_class: T1`）无法匹配 → **全部 23 条模板被误判为缺字段** |
| 3 | 条目首行 `  - key:` 的缩进未被 key 正则容纳 | 首行 `template_id` 无法解析 |

三个 bug 都表现为**误报**（把合法文件判为违规），不会漏判——
但误报会导致人放宽门禁，那才是真危险（与 R-32 同类）。
修正后重跑全部 11 项注入确认仍能捕获。

---

## 8. git init 与首次提交

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/reports/PROJECT-GIT-001.md
```

| 项 | 结果 |
|---|---|
| `git init` | ✅ |
| `.gitignore` | ✅ 224 文件，排除 build/.idea/.kotlin/env/密钥扩展名 |
| `.gitattributes` | ✅ 强制 LF；`*.bat` 例外（CRLF） |
| 首次提交 | ✅ `41d0a79`，224 文件 / 34777 行 |
| `.github/workflows/gates.yml` | ✅ 已入库 |
| 泄漏检查 | ✅ 生产 secret 命中 **0**；`.env`/`*.pem`/`*.keystore` 入库 **0** |

### 8.1 发现的真实缺陷：`.gitignore` 过宽会静默丢文件

最初写 `*secret*`（通配全部含该词的文件名），结果把
**`tools/gate/gate-no-secret-material.sh` 整条门禁脚本排除出仓库**。

**为什么危险**：过宽的 ignore 规则**不报错**，只是让该文件"看起来不存在"——
门禁脚本缺失会导致某天有人重新创建它，而重新创建的实现可能与冻结版本不同。

**修复**：改按扩展名与显式文件名匹配（`*.pem` / `*.key` / `network-secret.*` / `K_framework`），
并显式放行 `tools/gate/**`、`framework/**`。

已记为 **R-34**（工具链静默降级）。

---

## 9. 风险与门禁刷新

详见 `framework/docs/PROJECT-001F/03-risk-and-gates.md`。

| ID | 变更 |
|---|---|
| **R-31** | 不变 OPEN。CI 仍不覆盖 Android 编译 |
| **R-32** | 不变 OPEN。本阶段仍用中文描述避字面量 |
| **R-33**（新增） | **allowBackup=false 的厂商迁移通道残余面**。DECISION-006 §4.2 |
| **R-34**（新增） | **工具链静默降级**：过宽的 `.gitignore` 曾把一条门禁脚本排除出仓库且**不报错** |
| R-09 | **部分缓解**：ADR-015 R15-C1/C3 已机械化（G11-120..125） |
| R-14 | 状态不变，但**T2 未实测不入库**使该风险不再被误判为已缓解 |
| R-18 | **部分缓解**：预算硬上限 3/分钟已进入类型层面 |
| R-29 / R-30 / R-07 / R-27 | 不变 |

**门禁 274 → 284**（GATE-07 +4、GATE-10 +6）。

---

## 10. 未做的事（明确声明）

1. **未编译验证 `app/androidApp`** —— R-31 未闭环
2. **未注册自托管 runner** / **未在 GitHub 上执行 workflow** —— 需组织权限与 push 到远端
3. **未推送到远端** —— 无远端仓库配置
4. **未实现 8b 任何内容** —— R-07 未答复（0/12）
5. **未实现 attestation / TEE 密钥 / 凭据轮换** —— 需 Android 硬件
6. **未做任何真实设备互操作测试** —— 0 台设备
7. **未验证 EasyTier 两种 NAT 链路**
8. **未实现 Shamir 的 BN256 常数时间版本** —— R-29，不得擅自实现
9. **未落地 DECISION-006 §6 的门禁规则**（`allowBackup` 断言）—— 需先补注入用例
10. **未纳入 T2/T3/T4/T5 因子类** —— 等旁听泄漏实测
11. **未开放 P1 locale**（ja-JP / ko-KR / de-DE）—— 需母语审校
12. **未代签 SEC 计数器签名**
13. **未修改任何已冻结 ADR / 契约**（新裁决走 DECISION-006/007；门禁扩展走 CR-008）
14. **未补齐逐规则注入矩阵**（284 条各 1 个）
15. **未实现模块加载**（ADR-010）—— 属 PROJECT-009/011 的后续范围

---

## 11. 当前门禁与测试总账

| 门禁 | 断言 | 结果 |
|---|---|---|
| GATE-01 | 13 | PASS |
| GATE-02 | 34 | PASS |
| GATE-03 | 16 | PASS |
| GATE-04 | 10 | PASS |
| GATE-05 | 19 | PASS |
| GATE-06 | 27 | PASS |
| **GATE-07** | **43**（+4） | PASS |
| GATE-08 | 22 | PASS |
| GATE-09 | 26 | PASS |
| **GATE-10** | **26**（+6） | PASS |
| GATE-11 | 27 | PASS |
| GATE-12 | 21 | PASS |
| **合计** | **284**（+10） | **12/12 PASS** |

| 套件 | 结果 |
|---|---|
| `server` 测试 | **130/130**（97 → 130） |
| `frontend-core` 测试 | **38/38** |
| 注入式自检 | **24/24** 全部被捕获（13 → 24） |
| 检查脚本专项负向验证 | **15/15**（L0 8 + 文案库 7） |
| Python 预言机 | **35 断言 PASS** |
| R-10 跨语言 | **27 语义 + 9/9 拒绝**，差异为空 |
| `freeze.lock` | **57 条目**（54 → 57） |
| git | **224 文件 / 34777 行**，泄漏命中 0 |
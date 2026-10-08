# 风险与门禁刷新（PROJECT-001D）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 角色 | ARCH |
| 前序 | `PROJECT-001B/03-risk-and-gates.md`（25 条） |
| 本次变更 | R-10 `OPEN`→`MITIGATED`、R-28 →`MITIGATED`、**新增 R-29/R-30**，合计 **29 条** |

---

## 1. R-10 状态变更：`OPEN` → `MITIGATED`

### 1.1 缺口是什么

`verify-vectors.py` 的 `--emit` 与 `--check` **共享同一份编码实现**。
若编码实现有系统性错误（字段顺序、TLV 长度、排序键），预言机会与错误实现
**一致地错**，`--check` 永远 PASS。

R-10 的全部风险建立在"`account_id` 在所有节点上完全相同"这个假设上，
而该假设此前**没有任何独立第二实现**支撑。

### 1.2 怎么闭环的

新增独立 Kotlin 实现（`server/src/derivation/`），与 Python 预言机共享同一份
冻结规范但**不同语言、不同实现路径**：

| 环节 | Python | Kotlin |
|---|---|---|
| TLV 拼接 | `bytes` 列表相加 | `ByteArray` + `arraycopy` |
| 字节序 | Python 原生字典序 | 自写**无符号**比较器 |
| HMAC | `hmac` 模块 | JCA `Mac("HmacSHA256")` |
| base64url | `base64.urlsafe_b64encode` | `java.util.Base64.getUrlEncoder()` |
| 错误分类 | `SpecViolation`（字符串） | `SpecViolation` + **机读 `Reason` 枚举** |

### 1.3 结果

| 项 | 结果 |
|---|---|
| Kotlin 语义断言 | **27/27 通过** |
| 规范拒绝用例 | **9/9 行为一致** |
| Kotlin 单元测试 | **46/46 通过** |
| **差异分析** | **空** |
| 跨语言暴露的真实缺陷 | **3 个**（见 §4） |

**断言计数差异（27 vs 35）已完整解释**：D4-01 在预言机中被计为
"account_id 与自身相等"——一次**恒真**的自比较。Kotlin 侧改为断言 4 条有实质意义的
截断性质，因此该 case 处语义更严而条数不同，其余 case 分类一一对应。

### 1.4 六步闭环流程（全部已执行）

| 步 | 内容 | 状态 |
|---|---|---|
| 1 | Kotlin 实现逐条一致 + 9 个拒绝用例行为一致 | ✅ |
| 2 | `reports/PROJECT-012.md` 写入并含证据 | ✅ |
| 3 | CHANGELOG 追加 **CR-006** + ARCH-002/SEC-002 双签 | ✅ |
| 4 | `R-10-STATUS.yaml`: `OPEN`→`MITIGATED`、`cross_language_verified`: `false`→`true` | ✅ |
| 5 | `refresh-lock.sh` + `gate.sh` 全通过 | ✅ 54 条目 / 274 断言 |
| 6 | 同步 GATE-12 断言规则（G11-100/101 改新值 + 新增 G11-105..109） | ✅ |

---

## 2. R-07 状态：**不变**

| 项 | 值 |
|---|---|
| `legal_input_received` | **`false`** |
| L-01..L-12 | 未答复 |
| ADR-014 | 仍 DRAFT |
| PROJECT-008 分段 8b | **仍阻塞** |
| PROJECT-008 分段 8a | 已放行（由 R-10 而非 R-07） |

`R-07-STATUS.yaml` 本次**未被触碰**，G11-102 保持原断言。
负向验证 N5 证明：`legal_input_received: true` 会被门禁拦下，
因此 8b **无法**被静默放行。

---

## 3. 门禁清单（PROJECT-001D 实测）

| 门禁 | 断言 | 结果 |
|---|---|---|
| GATE-01 | 13 | PASS |
| GATE-02 | 34 | PASS |
| GATE-03 | 16 | PASS |
| GATE-04 | 10 | PASS |
| GATE-05 | 19 | PASS |
| GATE-06 | 27 | PASS |
| GATE-07 | 39 | PASS |
| GATE-08 | 22 | PASS |
| GATE-09 | 26 | PASS |
| GATE-10 | 20 | PASS |
| GATE-11 | 27 | PASS |
| GATE-12 | **21**（+5） | PASS |
| **合计** | **274**（PROJECT-001C 为 269） | **12/12** |

新增的 5 条（G11-105..109）是**「闭环必须留证据」的约束**：

| ID | 断言 |
|---|---|
| G11-105 | `R-10-STATUS.yaml` 含 `closed_gap:` |
| G11-106 | `kotlin_semantic_assertions: 27` |
| G11-107 | `rejection_cases_matched: 9` |
| G11-108 | `diff_analysis: 空` |
| G11-109 | 残留风险 `- id: R-29` 记录在位 |

> **设计意图**：只翻状态不记证据会被门禁拦下。
> 风险"降级"必须留下可机器校验的证据，否则下次交接时无法区分
> "真的验证过了"和"有人把 OPEN 改成了 MITIGATED"。

---

## 4. 本阶段新发现的失效模式（3 个真实缺陷）

全部属于「单语言单节点测试永远通过、只有独立第二实现才能发现」：

| # | 缺陷 | 为何单节点抓不到 | 修复 |
|---|---|---|---|
| 1 | `template_id` 误作排序键 | 一个节点只有一套 id，排序必然自洽 | 排序键改编码后字节（FIX-002 G-1） |
| 2 | `node_id` 误读 X.509 SPKI（91B）为原始 EC 点（65B） | 单实现自洽 | 读 `ECPublicKey.w` 仿射坐标 |
| 3 | Shamir 求值写错 + 拉格朗日符号因子缺失 | k=n 全片还原巧合正确 | Horner + 符号因子修正 |

**推广原则（已写入 PROJECT-012 报告）**：
单一 oracle 的自检是**形式检查**，不是验证。
`account_id` 这类"一次性错误、永久不可修复"的量，必须有第二实现**且第二实现必须进 CI**。

---

## 5. 风险登记册（PROJECT-001D 版，29 条）

| ID | 风险 | 可能性 | 影响 | 状态 | 门禁 |
|---|---|---|---|---|---|
| R-01 | 无 StrongBox 设备承载账户级签名 | 中 | 严重 | OPEN（**结构性削弱**：软件密钥身份 `maySignAccountLevel=false`，类型层面禁止） | GATE-01 |
| R-02 | 密钥材料泄漏 | 中 | 严重 | OPEN | GATE-01 |
| R-03 | 软件密钥设备混入敏感路径 | 中 | 高 | OPEN（**结构性削弱**，同上） | GATE-08 |
| R-04 | OEM attestation 不一致致误拒 | 高 | 中 | OPEN | GATE-01 |
| R-05 | EasyTier 上游漏洞/停更 | 中 | 高 | OPEN | GATE-03 |
| R-06 | network-secret 泄漏 | 中 | 严重 | OPEN（**缓解**：两个独立 secret 已生成，仓库外 0600，仓库命中数 0） | GATE-04 |
| R-08 | `K_framework` 泄漏致离线关联 | 低 | 高 | OPEN | GATE-04 |
| R-09 | 断网能力过度丧失 | 中 | 中 | OPEN（ADR-015 已签） | GATE-07 |
| R-10 | **跨节点模板派生不一致** | 中 | 严重 | ✅ **MITIGATED**（2026-10-08，CR-006） | GATE-02 |
| R-11 | 时钟漂移致合法请求被拒 | 中 | 中 | OPEN | GATE-01 |
| R-12 | 模块沙箱逃逸 | 中 | 严重 | OPEN | GATE-09 |
| R-13 | 多版本共存致行为耦合 | 中 | 中 | OPEN | GATE-09 |
| R-14 | 知识因子旁听泄漏 | 中 | 中 | OPEN（ADR-017 已签） | GATE-07 |
| R-15 | 用户不理解"为何还没有账户" | 高 | 中 | OPEN | GATE-07 |
| R-16 | 模板质量 vs 数据最小化 | 中 | 中 | OPEN（ADR-016 已签 P0） | GATE-02 |
| R-17 | 模态弹窗回流 | 中 | 高 | OPEN | GATE-07 |
| R-18 | 弱网背压致帧堆积 | 中 | 中 | OPEN | GATE-06 |
| R-20 | 门禁规则被静默改写 | 中 | 严重 | 已缓解 | GATE-12 |
| R-21 | 门禁自身失效 | 中 | 严重 | 已缓解（累计修复 3 例） | GATE-11 |
| R-22 | 工具链版本漂移 | 中 | 中 | 已缓解 | GATE-11 |
| R-23 | 单调递增字段参与身份派生 | 低 | 严重 | 已缓解（FIX-001） | GATE-02 |
| R-24 | lint 豁免累积 | 中 | 低 | 已缓解 | GATE-11 |
| R-25 | 非内容字段参与身份派生 | 中 | 严重 | 已缓解（FIX-002 G-1） | GATE-02 |
| R-26 | 规范未定义输入被接受 | 中 | 严重 | 已缓解（白名单+上限+拒绝用例） | GATE-02 |
| R-27 | 法务进度成为工程关键路径瓶颈 | 中 | 高 | **部分缓解**（008 分段放行；8b 仍阻塞） | — |
| R-28 | 任务卡范围被批次建议隐式改写 | 中 | 中 | ✅ **MITIGATED**（DECISION-005 已裁决 + 017 已立项 + 启动包已交付） | — |
| **R-29** | **Shamir 分片为骨架实现**（BigInteger / 非常数时间 / 域为 secp256k1 阶素数而非契约 `SHAMIR_ALG_SHAMIR_BN256` 的 BN256 标量域） | 高（**必然**被误用） | 严重 | **新增 OPEN** | — |
| **R-30** | **CI 阶段 4 依赖 JVM + `./kotlin`**；CI 镜像不提供则 `ci-entry.sh` exit 2 | 高 | 低 | **新增 已缓解**（设计上的 fail-closed，但会让 CI 全红） | — |

**R-19 仍空缺**（原表跳过，沿用）。

### 5.1 R-29 详述

| 项 | 内容 |
|---|---|
| 现象 | `ShamirSharding` 域为 `secp256k1` 阶大素数（256 bit），而契约 `SHARD_ALG_SHAMIR_BN256` 要求 BN256 标量域 |
| 附加问题 | `BigInteger` 实现**非常数时间**；插值与求值均未做常数时间处理 |
| 门限语义 | **真实且被测试覆盖**（k=3/n=5 任取 3 片还原、少于 k 片抛异常、重复索引拒绝） |
| 处置 | **在切换到常数时间的 BN256 实现之前，不得用于保护任何真实秘密** |
| 收口条件 | 切换到常数时间 BN256 实现；或契约层面改写 `SHARD_ALG_SHAMIR_BN256`（需 FROZEN-CHANGE） |
| 记录位置 | 代码内 `ShamirSharding` 类注释 + `R-10-STATUS.yaml` `residual_risks` + G11-109 门禁断言 |

> 该风险记录在**三处**（代码、状态文件、门禁断言），
> 因为它最容易被忽略：代码能跑、测试全绿，只有读类注释才知道不能用于生产。

### 5.2 R-30 详述

`ci-entry.sh` 阶段 4 调 `./kotlin test -m server`。该运行器首次执行会下载
Kotlin 工具链。CI 镜像若不提供 JVM + 网络，阶段 4 `exit 2`。

**这是设计上的 fail-closed**（宁可全红也不跳过 R-10 唯一防线），
但会造成"门禁坏了"与"环境没配好"两种情况的**相同症状**。
接线时（PROJECT-016）需在自托管镜像中预置工具链，并在文档中区分这两种 exit 2。

---

## 6. 冻结面变更

| ID | 冻结对象 | 依据 | 变更 |
|---|---|---|---|
| F-21 | 契约源位置 = `proto/**` | ADR-018 / CR-004 | ✅ **已补录进 `FROZEN-FRAMEWORK.yaml`**（CR-007，治理项 G-05 关闭） |

---

## 7. 治理追踪项

| ID | 事项 | 状态 | 说明 |
|---|---|---|---|
| **G-01** | ADR 的 SEC 计数器签名（人类安全负责人） | PENDING | **只确认路径，未伪造**。CR-006 / CR-007 的计数器签名栏同样标注 `PENDING`。工程 Agent 不得代签人类安全结论 |
| G-02 | ARCH-015/016/017 签署 | ✅ 已完成 | PROJECT-001C |
| **G-03** | ADR-014 签署 | 🔒 法务 | L-01..L-12 未答复 |
| **G-04** | CI 平台接线 | 进行中 | 选型完成（**GitHub Actions**，见 `reports/PROJECT-005.md` §2）；实际接线归 PROJECT-016。本次已把 `ci-entry.sh` 收敛为 4 阶段单一入口 |
| **G-05** | `FROZEN-FRAMEWORK.yaml` 补录 F-21 | ✅ **已关闭** | CR-007，新增 `contract_source_location` 冻结轴，与 ADR-018 §5 及 G11-070..073 对齐 |
| G-06 | DECISION-004 确认 | ✅ 已完成 | DECISION-005 |

---

## 8. 自检与负向验证

| 套件 | 结果 |
|---|---|
| `self-test.sh` 注入式自检 | **13/13 全部被捕获** |
| R-10 棘轮负向验证 N1–N4 | **4/4 命中**（状态翻转 ×2、差异分析、R-29 记录） |
| R-07 越权放行验证 N5 | **命中**（G11-102） |
| CI fail-closed 验证 D5-a..d | **4/4 命中**（缺 protoc / 缺 buf / 缺 kotlin / 篡改实现） |

**共 9 项负向验证全部命中**，覆盖"状态静默翻转""证据被抹除""放行越权""CI 空转"四类。

---

## 9. 本阶段未做的事

1. 未实现 attestation 验证链（无 TEE API）
2. 未实现 TEE/StrongBox 不可导出密钥（无硬件）
3. 未实现凭据轮换自动触发器
4. 未做任何真实设备互操作测试（0 台设备）
5. 未验证 EasyTier 两种 NAT 链路
6. 未配置 CI 平台（只交付平台无关单一入口）
7. 未关闭 R-07 / 未签署 ADR-014
8. 未代签 SEC 计数器签名
9. 未写入 PROJECT-017 / PROJECT-006 的 `.kt`（无授权）
10. 未实现 Fold/Compact（ADR-016 P0）
11. 未实现任何账本删除/撤销路径（F-19）
12. 未持有任何 `K_framework` 生产值
13. 未把 `reports/**` 纳入 freeze.lock（CR-005 刻意排除）
14. 未初始化 git 仓库
15. 未修改 `project.yaml`
16. 未补齐逐规则注入矩阵（274 条各 1 个）——见 `reports/PROJECT-005.md` §4.3

---

## 10. PROJECT-001D 完成定义

- [x] R-10 闭环（27/27 + 9/9，差异为空），按 6 步流程降级
- [x] PROJECT-008 分段 8a 与 PROJECT-015 放行
- [x] PROJECT-008 分段 8b **仍**由 R-07 阻塞（未被越权放行，N5 验证）
- [x] PROJECT-003 §7 验收 7/8 通过，1 条 SKIPPED（无 TEE 硬件）
- [x] PROJECT-004 资源清单 + 2 个独立 secret 生成（SKIPPED 明确标注）
- [x] PROJECT-005 选型（GitHub Actions）+ 接线方案 + 4 项 fail-closed 负向验证
- [x] PROJECT-017 / PROJECT-006 启动包（基于已核实仓库状态）
- [x] G-05 关闭（CR-007 补录 F-21）
- [x] 门禁 274 断言 / 12 门禁 PASS；`freeze.lock` 54 条目
- [x] 9 项负向验证全部命中
- [x] 全部报告真实写入 `reports/`
- [ ] G-01 计数器签名（人类，PENDING）
- [ ] G-03 ADR-014（法务，未答复）
- [ ] G-04 CI 实际接线（PROJECT-016）
- [ ] 逐规则注入矩阵（274 条）
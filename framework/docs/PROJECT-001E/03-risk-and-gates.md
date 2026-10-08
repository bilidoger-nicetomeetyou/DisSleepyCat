# 风险与门禁刷新（PROJECT-001E）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 角色 | ARCH |
| 前序 | `PROJECT-001D/03-risk-and-gates.md`（29 条） |
| 本次变更 | **新增 R-31 / R-32**，合计 **31 条**；R-10 / R-07 / R-29 / R-30 状态见 §4 |

---

## 1. 门禁清单（PROJECT-001E 实测）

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
| GATE-12 | 21 | PASS |
| **合计** | **274** | **12/12 PASS** |

**本阶段门禁断言数未变（274）**。原因：

- F1/F2（GATE-10 / GATE-07 扩展）**SKIPPED** —— 前置文件未产出，
  落地只能得到"永远 fail"或"永不检查"的坏门禁（详见
  `framework/docs/PROJECT-001E/02-gate-backfill-pending.md`）；
- 未新增其它规则；
- 未改动任何规则文件。

**冻结面：本阶段零改动。** ADR / 契约 / 门禁规则 / `freeze.lock`（54 条目）
全部未修改，因此本阶段**无需** FROZEN-CHANGE。

---

## 2. 测试总账

| 套件 | 数量 | 结果 |
|---|---|---|
| `server`（PROJECT-001D 46 → 本阶段 97） | 97 | **97/97 PASS** |
| `frontend-core`（本阶段新增） | 38 | **38/38 PASS** |
| `self-test.sh` 注入自检 | 13 | **13/13 全部被捕获** |
| 本阶段负向验证 | 6 | **6/6 命中** |
| Python 预言机 | 35 断言 | PASS |
| R-10 跨语言 | 27 语义 + 9 拒绝 | 差异为空 |

新增测试分布：

| 卡 | 测试数 | 关键内容 |
|---|---|---|
| PROJECT-002 | 34 | 握手 / 版本协商 / 能力保留区间 / 相变表完整性 / 降级无可见错误 |
| PROJECT-008-8a | 17 | 派生一致性 / 幂等 / 见证仲裁 / 无变异面 / **无 8b 内容** / augment 不改 id |
| PROJECT-017 + 006 | 38 | 状态映射 / 权限时序 / 质量门 / 9 态采集机 / API 34 前置 / 无帧落盘 |

---

## 3. 本阶段抓到的 2 个真实缺陷

延续 PROJECT-001D 的结论：**没有独立第二实现 / 第二视角，缺陷不会暴露。**

### 3.1 幂等 upsert 的 seq 不稳定

| 项 | 内容 |
|---|---|
| 现象 | 幂等命中时用 `ledger.read(id).maxOf { it.seq }` 重算 seq |
| 为何单次调用看不出 | 首次调用 seq 恰好等于 max |
| 暴露条件 | 同一 upsert 两次，**且中间有别的 store_class 写入** |
| 后果 | 同一个 upsert 报出不同 seq → **违反幂等语义**，调用方无法判断"是不是同一笔" |
| 根因 | `AppendOnlyLedger` 的 seq 按 `ledger_key` 递增，不区分 `store_class` |
| 修复 | seq 在写入时记入索引（`Indexed(entrySeq, settled)`），命中时原样返回 |
| 测试 | `testIdempotentUpsertIndexKeyIncludesStoreClass` |

**可推广的教训**：幂等不只是"不产生新记录"。
**返回的标识（seq / 幂等键）也必须稳定**，否则调用方无法做去重判断。

### 3.2 身份泄漏防护缺中文侧

| 项 | 内容 |
|---|---|
| 现象 | `IndicatorPolicy.verifyNoIdentityInIndicator` 的禁用词表只有英文（`account`/`template`/…） |
| 为何单语言测试看不出 | 测试用例全是英文文案 |
| 暴露条件 | 加入中文文案用例「识别账户中」→ 通过了检查 |
| 后果 | **主 locale（zh-CN）的指示文案可泄漏身份信息** → 枚举侧信道（R-14/R-17 近亲） |
| 修复 | 禁用词表补中文：账户/帐户/身份/识别/模板/注册/生物 |
| 依据 | ADR-017 R17-C3 只冻结 `zh-CN` + `en`，枚举侧信道不因换语言而失效 |
| 测试 | `testIndicatorCarriesNoIdentityInformation`（含 3 条中文负面用例） |

**可推广的教训**：**枚举侧信道 / 关键词扫描类规则，必须覆盖每一门实际支持的语言。**
只用英文词表的"中文扫描"在中文项目里等于没有。

---

## 4. 既有风险状态变更

| ID | 风险 | 状态 | 本阶段动作 |
|---|---|---|---|
| **R-10** | 跨节点派生不一致 | ✅ **MITIGATED**（不变） | 8a **复用**其编码器，12 条向量逐条一致。`testDerivationMatchesProject012Fixtures` 防止有人重写派生 |
| **R-07** | 不可撤销 vs 删除权 | **BLOCKED-LEGAL**（不变） | 清单已 `SUBMITTED`（0/12 答复）。`R-07-STATUS.yaml` **未被触碰**；8b 零内容已由四层断言锁定 |
| **R-29** | Shamir 未生产化 | **OPEN**（不变） | 8a **未持有任何分片/秘密字段**（`testShamirStillCarriesR29Warning` 反射断言）。生产化计划已登记，**未擅自实现 BN256** |
| **R-30** | CI 阶段 4 需 JDK | **已缓解 → 见 R-31** | 镜像需求文档化（`01-ci-runner-image.md`）；R-30 的 Android 部分析出为 R-31 |
| **R-27** | 法务成关键路径瓶颈 | **部分缓解** | 清单已 `SUBMITTED`；答复仍未到位。8a 完成**且** 8b 仍阻塞，两件事不矛盾 |
| R-20 | 门禁被静默改写 | 已缓解 | 本阶段**零规则改动** |
| R-21 | 门禁自身失效 | 已缓解 | 本阶段又发现并记录一类：**denylist 不区分注释与代码**（R-32） |

### 4.1 R-29 生产化计划（G2，不擅自实现）

三条可能路径，按代价排序：

| # | 方案 | 代价 | 风险 |
|---|---|---|---|
| 1 | 引入常数时间 BN256 实现库 | 引入外部依赖，需评估其常数时间保证是否可信 | 依赖自身的侧信道风险 |
| 2 | 走 FROZEN-CHANGE 改写契约 `SHARD_ALG_SHAMIR_BN256` 为实际算法 | 需 CR + 双签；契约兼容性判定需重跑 | 契约语义变更影响 PROJECT-008-8a |
| 3 | 维持现状，**明确禁止**用于真实秘密 | 零成本 | 分片能力实际上不可用；需在部署文档中强制声明 |

**当前状态**：三条**均未执行**。在选定前，
`R-29` 由四处记录锁定：代码类注释 · `R-10-STATUS.yaml` · G11-109 门禁断言 · 8a 字段反射断言。

---

## 5. 风险登记册（PROJECT-001E 版，31 条）

| ID | 风险 | 可能性 | 影响 | 状态 | 门禁 |
|---|---|---|---|---|---|
| R-01 | 无 StrongBox 设备承载账户级签名 | 中 | 严重 | OPEN | GATE-01 |
| R-02 | 密钥材料泄漏 | 中 | 严重 | OPEN | GATE-01 |
| R-03 | 软件密钥设备混入敏感路径 | 中 | 高 | OPEN | GATE-08 |
| R-04 | OEM attestation 不一致致误拒 | 高 | 中 | OPEN | GATE-01 |
| R-05 | EasyTier 上游漏洞/停更 | 中 | 高 | OPEN | GATE-03 |
| R-06 | network-secret 泄漏 | 中 | 严重 | OPEN | GATE-04 |
| R-08 | `K_framework` 泄漏致离线关联 | 低 | 高 | OPEN | GATE-04 |
| R-09 | 断网能力过度丧失 | 中 | 中 | OPEN | GATE-07 |
| R-10 | 跨节点模板派生不一致 | 中 | 严重 | ✅ **MITIGATED** | GATE-02 |
| R-11 | 时钟漂移致合法请求被拒 | 中 | 中 | OPEN | GATE-01 |
| R-12 | 模块沙箱逃逸 | 中 | 严重 | OPEN | GATE-09 |
| R-13 | 多版本共存致行为耦合 | 中 | 中 | OPEN | GATE-09 |
| R-14 | 知识因子旁听泄漏 | 中 | 中 | OPEN | GATE-07 |
| R-15 | 用户不理解"为何还没有账户" | 高 | 中 | OPEN | GATE-07 |
| R-16 | 模板质量 vs 数据最小化 | 中 | 中 | OPEN | GATE-02 |
| R-17 | 模态弹窗回流 | 中 | 高 | OPEN | GATE-07 |
| R-18 | 弱网背压致帧堆积 | 中 | 中 | OPEN | GATE-06 |
| R-20 | 门禁规则被静默改写 | 中 | 严重 | 已缓解 | GATE-12 |
| R-21 | 门禁自身失效 | 中 | 严重 | 已缓解（累计 4 类） | GATE-11 |
| R-22 | 工具链版本漂移 | 中 | 中 | 已缓解 | GATE-11 |
| R-23 | 单调递增字段参与身份派生 | 低 | 严重 | 已缓解（FIX-001） | GATE-02 |
| R-24 | lint 豁免累积 | 中 | 低 | 已缓解 | GATE-11 |
| R-25 | 非内容字段参与身份派生 | 中 | 严重 | 已缓解（FIX-001D） | GATE-02 |
| R-26 | 规范未定义输入被接受 | 中 | 严重 | 已缓解（FIX-001D） | GATE-02 |
| R-27 | 法务进度成为工程关键路径瓶颈 | 中 | 高 | 部分缓解（已 SUBMITTED） | — |
| R-28 | 任务卡范围被批次建议隐式改写 | 中 | 中 | ✅ MITIGATED | — |
| R-29 | Shamir 分片为骨架实现 | 高（**必然被误用**） | 严重 | **OPEN** | G11-109 |
| R-30 | CI 阶段 4 需自托管镜像预置 JDK | 高 | 低 | 已缓解（文档化） | fail-closed |
| **R-31** | **CI 不覆盖 Android 模块编译** | **高** | **中** | **新增 OPEN** | — |
| **R-32** | **denylist 正则不区分注释与代码** | **高** | **低** | **新增 OPEN** | — |

**R-19 仍空缺**（沿用）。

### 5.1 R-31 详述

| 项 | 内容 |
|---|---|
| 现象 | 门禁 4 阶段只涉及 `server` 与 `frontend-core` 两个 **JVM 模块**，不依赖 Android SDK。因此当前 CI **完全不编译** `app/androidApp` |
| 为何重要 | Android 外壳（Activity / Service / Manifest）的编译正确性未被任何自动化验证 |
| 根因 | runner 网络若封锁 `maven.google.com`，androidx 依赖无法解析；amper 不支持仓库覆盖（`project.yaml` 顶层与 `settings` 均无 `repositories` 键） |
| 当前缓解 | 决策逻辑已全部抽到 `app/frontend-core`（38 测试 + 2 项负向验证），风险面大幅缩小 |
| 收口条件 | ① 部署可访问 Google Maven 的 runner（`dsf-android`）；② 以**独立 job** 加入，不与门禁 job 混用 |
| 验证命令 | `./kotlin build -m androidApp` |

### 5.2 R-32 详述

| 项 | 内容 |
|---|---|
| 现象 | GATE-05 / GATE-07 的 `regex_absent` 规则扫描 `app/**` 的**全部文本**，包括注释与 `module.yaml` |
| 后果 | 在注释里说明"为什么不用某个被禁的东西"会触发 fail |
| 本阶段发生 | **4 次**（G05-020 / G07-001 / G05-031 / G05-040） |
| 已做 | 全部改写为中文描述或仅引用规则编号 |
| 待做 | 后续卡中需提醒：注释里不得出现 denylist 字面量；或考虑让规则支持"排除注释行"，但**须先有注入用例**证明该放宽不会造成漏检 |
| 风险方向 | 这是"安全方向"的误报（多拦而非少拦），因此**不紧急**；但会造成对门禁的信任下降而促使人放宽规则，那才是真正危险 |

---

## 6. 治理追踪项

| ID | 事项 | 状态 |
|---|---|---|
| G-01 | SEC 人类计数器签名 | **PENDING** —— 只确认路径，未伪造。本阶段未新增 CR |
| G-03 | ADR-014 签署 | 🔒 等法务（L-01..L-12 已 `SUBMITTED`，0/12 答复） |
| G-04 | CI 平台接线 | **进行中** —— 选型完成 + workflow 已写入；**实际注册 runner 需运维**（R-30/R-31） |

---

## 7. 本阶段未做的事

1. 未编译验证 `app/androidApp`（R-31）
2. 未注册自托管 runner（需 GitHub 组织权限）
3. 未在 GitHub 上执行 workflow（仓库仍非 git repo）
4. 未落地 GATE-10 / GATE-07 扩展（前置文件未产出，F5）
5. 未实现 8b 任何内容（R-07 未答复）
6. 未实现 attestation / TEE 密钥 / 凭据轮换（需 Android 硬件）
7. 未做任何真实设备互操作测试（0 台设备）
8. 未验证 EasyTier 两种 NAT 链路
9. 未实现 Shamir 的 BN256 常数时间版本（R-29）
10. 未代签 SEC 计数器签名
11. 未修改任何冻结面（ADR / 契约 / 门禁规则 / freeze.lock 零改动）
12. 未初始化 git 仓库
13. 未补齐逐规则注入矩阵（274 条各 1 个）
14. 未修改 `android:allowBackup` / `dataExtractionRules` / `minSdk`（待决项，需 ARCH 裁决）

---

## 8. PROJECT-001E 完成定义

- [x] PROJECT-017 S1–S5 完成；验收 8 条（1 条因环境限制部分）；2 项负向验证命中
- [x] PROJECT-006 F1–F2 完成；验收 9 条；3 项负向验证命中
- [x] PROJECT-008-8a 完成；验收 5 条全过；8b 零内容已四层断言
- [x] PROJECT-002 完成；验收全过
- [x] CI workflow 写入 + runner 镜像文档化
- [x] 6 项负向验证全部命中
- [x] L-01..L-12 状态更新为 **SUBMITTED**
- [x] 门禁 274 断言 / 12 门禁 PASS；`freeze.lock` 54 条目（**零改动**）
- [x] 135 个测试通过（server 97 + frontend-core 38）
- [x] 全部报告真实写入 `reports/`
- [x] 新增 `app/frontend-core` 模块（构建配置变更，已明确记录）
- [x] 抓到 2 个真实缺陷（幂等 seq 不稳定 / 中文身份泄漏防护缺失）
- [x] F1/F2 明确 SKIPPED 并给出落地前置条件
- [ ] G-01 SEC 计数器签名（人类，PENDING）
- [ ] G-03 ADR-014（法务，0/12 答复）
- [ ] R-31 Android 编译验证（需 runner）
- [ ] 逐规则注入矩阵（274 条）
- [ ] `allowBackup` / `dataExtractionRules` / `minSdk` 待决项裁决
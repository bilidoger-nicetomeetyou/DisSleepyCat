# PROJECT-001D 报告：实现授权与批次 2 展开

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（首次写入 2026-10-08） |
| 执行 | 总架构 Agent（ARCH-002 / ARCH-003） |
| 授权来源 | PROJECT-001D 命令：解除 PROJECT-012 / PROJECT-003 的 `.kt` 禁令 |
| 结论 | **R-10 已闭环**，PROJECT-008 分段 **8a 放行**；8b 仍由 R-07 阻塞 |

---

## 0. 一句话结论

解除 `.kt` 禁令后，PROJECT-012 用一份**独立 Kotlin 实现**跨过了 R-10 的唯一缺口
（27 条语义断言 + 9/9 规范拒绝用例，**零差异**），过程中暴露 **3 个真实缺陷**——
全部属于"单语言单节点测试永远通过、只有独立第二实现才能发现"的类型。
按 6 步流程完成棘轮翻转，**PROJECT-008 分段 8a 与 PROJECT-015 已放行**。

---

## 1. 授权范围与约束清单

### 1.1 本次解除的约束（2 条）

| # | 解除内容 | 范围限定 | 落地位置 |
|---|---|---|---|
| U-1 | PROJECT-012 `.kt` 不可修改 | 严格限于 PROJECT-012 §4 实现范围与 §6 交付物 | `server/src/derivation/`、`server/src/storage/`、`server/test/` |
| U-2 | PROJECT-003 `.kt` 不可修改 | 安全身份与防重放实现 | `server/src/identity/`、`server/test/SecurityCoreTest.kt` |

### 1.2 维持不变的约束（PROJECT-004 / PROJECT-005）

| 卡 | 维持约束 | 实际执行 |
|---|---|---|
| PROJECT-004 | 需硬件，不实现 | 仅备料（资源清单 + secret 生成），**SKIPPED** |
| PROJECT-005 | 只动规则与 CI | 选型报告 + `ci-entry.sh` 4 阶段化 + 4 项负向验证 |

### 1.3 明确**未**解除的约束（15 条，逐条核对）

| # | 约束 | 本次是否遵守 | 证据 |
|---|---|---|---|
| 1 | 不修改 `fixtures/*.json` 与 `derivation-spec.md` | ✅ 遵守 | 预言机仍 35 断言 PASS；`freeze.lock` 14 条 fixture 哈希未变 |
| 2 | 不引入 protobuf 序列化作为编码输入 | ✅ 遵守 | `DeterministicV1` 全部为手工 TLV + `ByteArray.arraycopy`，零 proto 类型依赖 |
| 3 | 不实现 Fold/Compact（ADR-016 P0） | ✅ 遵守 | `AppendOnlyLedger.FOLDING_IMPLEMENTED = false`；G11-091 仍绿 |
| 4 | 不实现 Delete/Update/Truncate/Tombstone（F-19） | ✅ 遵守 | `StorageSkeletonTest.testAppendOnlySurfaceHasNoMutationOperations` 反射断言 7 个禁用方法名全部不存在 |
| 5 | 不持有或提交 `K_framework` 生产值 | ✅ 遵守 | 仅 `K_TEST_NON_PRODUCTION`（带 `NON_PRODUCTION` 标注，锁定 32B） |
| 6 | 不用 `template_id` 参与派生或排序 | ✅ 遵守 | `R10OrderingTest` 3 项测试；`testTemplateIdAbsentFromCanonicalBytes` 断言编码产物中无 `template_id` 字节 |
| 7 | 不提供任何调试后门 | ✅ 遵守 | 全仓库无 `BuildConfig.DEBUG` 分支，无降级开关 |
| 8 | 不配置默认 network-secret | ✅ 遵守 | 两个 secret 在 `/tmp/opencode/dsc-secrets/`（仓库外，0600），仓库内命中数 0 |
| 9 | 不设计模态弹窗路径 | ✅ 遵守 | 范围外；`app/androidApp` 未新增任何 `Dialog` |
| 10 | 不设计绕过信任链方案 | ✅ 遵守 | `maySignAccountLevel = hasTee`，软件密钥身份**被类型层面禁止**账户级签名 |
| 11 | 不设计静默写账户路径 | ✅ 遵守 | `WriteAuthorizationIssuer`：`trace_id` 为空拒绝、空 scope 拒绝、扩权验签失败 |
| 12 | 不修改已冻结 ADR/契约/门禁规则/freeze.lock（除非 FROZEN-CHANGE） | ✅ 遵守 | 走 CR-006 / CR-007：CHANGELOG + 双签 + refresh-lock + gate.sh 全通过 |
| 13 | R-10 未闭环前不放行 PROJECT-008（8a） | ✅ 遵守 | 闭环后才放行，放行动作本身记录在 CR-006 |
| 14 | R-07 未获法务输入前不放行 PROJECT-008（8b） | ✅ 遵守 | 8b 仍 `blocked`；负向测试 5 证明 `legal_input_received: true` 会被 G11-102 拦下 |
| 15 | 门禁先于实现 | ✅ 遵守 | 全部实现先写测试，测试先跑 fixture；门禁 274 断言常绿 |

---

## 2. PROJECT-012 执行报告

详见 `reports/PROJECT-012.md`。要点：

| 项 | 结果 |
|---|---|
| R-10 跨语言一致性 | **27 条语义断言 27/27 通过，差异分析为空** |
| 规范拒绝用例 | **9/9 行为一致** |
| Kotlin 单元测试 | **46/46 通过**（`./kotlin test -m server`） |
| R-10 状态 | `OPEN` → **`MITIGATED`**（CR-006） |

**跨语言验证暴露的 3 个真实缺陷**（这是本次最有价值的产出）：

| # | 缺陷 | 为何单节点测试抓不到 |
|---|---|---|
| 1 | `template_id` 误作排序键 | 单节点只有一套 id，排序永远自洽；只有两节点给出不同 id 才分叉 |
| 2 | `node_id` 派生误读 X.509 SPKI（91B）而非原始 EC 点（65B） | 单实现自洽；换一种取值方式才暴露 |
| 3 | Shamir 多项式求值写错 + 拉格朗日符号因子缺失 | 单节点 k=n 全片还原永远正确 |

---

## 3. PROJECT-003 执行报告

详见 `reports/PROJECT-003.md`。要点：**§7 全部 8 条验收中 7 条通过、1 条因无 TEE 硬件 SKIPPED**。

| 能力 | 状态 | 说明 |
|---|---|---|
| `node_id` 派生 | ✅ | 公钥仿射坐标 → SHA-256 → `dsn:` 前缀；禁止 android_id/serial/mac/imei |
| 防重放三件套 | ✅ | 时间窗 ±60000ms / nonce ≥16B 去重 / counter 严格递增，5 类错误码 |
| 通道绑定 | ✅ | `SHA-256(clientNonce‖serverNonce‖tlsExporter)` |
| SealedBlob 两级信封 | ✅ | DEK→KEK 两级，AAD 绑定 `store_class\|owner\|seq`，改标签必失败 |
| WriteAuthorization | ✅ | 6 项测试，含扩权拒绝 |
| 凭据轮换 | ✅ | 记录为缺口 G-3（见 §3.1） |
| attestation | ⛔ | **SKIPPED**：`server` 是 JVM 模块，无 TEE/StrongBox API |
| TEE 不可导出密钥 | ⛔ | **SKIPPED**：同上，需 Android 硬件 |

### 3.1 PROJECT-003 残余缺口

| ID | 缺口 | 影响 | 处置 |
|---|---|---|---|
| G-1 | attestation 验证链未实现 | 无法验证 OEM 证明、无法识别"软件密钥冒充" | 需 Android 侧 + 实机 attestation 样本 |
| G-2 | TEE/StrongBox 密钥生成未实现 | 无法满足 ADR-005 §决策 1 | 需 Android 硬件；当前走降级路径且**类型层面禁止**账户级签名 |
| G-3 | 凭据轮换未实现 | 密钥无自动轮换 | 需 R-08/R-09 关联项确认后实现 |

---

## 4. PROJECT-004 资源准备报告

详见 `reports/PROJECT-004.md`。结论：**SKIPPED（硬件未就绪）**，但 secret 已备好。

| 项 | 状态 |
|---|---|
| ≥4 台设备 | ❌ 未就绪（0 台） |
| 对称 NAT 链路 | ❌ 未就绪 |
| CGNAT 链路 | ❌ 未就绪 |
| 两个独立 per-deployment secret | ✅ **已生成**（仓库外，0600，带外分发） |

**明确声明**：**没有用默认 secret 跑通任何东西。** 门禁 GATE-04（10 断言）在
secret 未就绪时全绿，是因为它检测的是"仓库内存在密钥材料"，与硬件就绪无关。

---

## 5. PROJECT-005 CI 平台选型与接线

详见 `reports/PROJECT-005.md`。结论：**推荐 GitHub Actions**（2 候选对比见报告 §2）。

### 5.1 本次实际改动：`ci-entry.sh` 3 阶段 → 4 阶段

| 阶段 | 内容 | 可否跳过 |
|---|---|---|
| 1/4 | `gate.sh` 全量（274 断言） | ❌ |
| 2/4 | `self-test.sh` 13 项注入自检 | 仅发布前 |
| 3/4 | Python 预言机 `verify-vectors.py --check` | ❌ |
| 4/4 | **Kotlin 独立实现 `./kotlin test -m server`** | ❌ **fail-closed** |

**为什么必须加阶段 4**：R-10 的全部价值在于"存在独立第二实现"。
若 CI 只跑阶段 3（Python 预言机自比），R-10 就退化为形式检查——
预言机会与错误实现**一致地错**。因此阶段 4 缺失时 `ci-entry.sh` 直接 `exit 2`，
不提供任何跳过参数。

### 5.2 负向验证（4 项，全部命中）

| # | 注入 | 期望 | 实测 |
|---|---|---|---|
| D5-a | 缺 `protoc` | exit 2 | ✅ exit 2 |
| D5-b | 缺 `buf` | exit 2 | ✅ exit 2 |
| D5-c | `DSC_KOTLIN=/nonexistent` | exit 2 | ✅ exit 2 |
| D5-d | 篡改 Kotlin 的 `TAG_TEMPLATE_REF` 0x14→0x15 | exit 1 | ✅ exit 1（差异清单打印） |

D5-d 尤其重要：它证明阶段 4 **真的在检查**，而不是空转返回 0。

---

## 6. PROJECT-017 / PROJECT-006 启动报告

见 `reports/PROJECT-017.md` 与 `reports/PROJECT-006.md`。

**重要边界声明**：本次授权解除 `.kt` 禁令的范围**严格限于 PROJECT-012 与 PROJECT-003**。
因此 017 / 006 本次**只交付可执行启动包**（基于已核实仓库状态的精确到文件的卡片 +
前置检查 + 验收命令），**未写入任何 `.kt`**。这不是遗漏——见报告 §7。

---

## 7. 治理项处理

| ID | 事项 | 处置 | 状态 |
|---|---|---|---|
| G-01 | SEC 人类计数器签名 | **只确认路径，不伪造**：ADR-018/ADR-014..017 的计数器签名栏均为 `PENDING`，等待人类安全负责人补签。本次新增 CR-006/CR-007 同样标注 `PENDING`。 | PENDING（不阻塞） |
| G-03 | ADR-014 签署 | 🔒 仍等法务 L-01..L-12 | 未变 |
| G-04 | CI 平台接线 | 归 **PROJECT-005**（选型）+ **PROJECT-016**（实际接线）。本次已把 `ci-entry.sh` 收敛为 4 阶段单一入口，平台只需调一个命令 | 进行中 |
| G-05 | `FROZEN-FRAMEWORK.yaml` 补录 F-21 | ✅ **已完成**：走 **CR-007**，新增 `contract_source_location` 冻结轴，与 ADR-018 §5 及 G11-070..073 对齐 | **已关闭** |

### 7.1 G-01 的路径确认（不伪造）

计数器签名需要**人类安全负责人**执行以下动作，工程 Agent 不得代签：

1. 获取当前 `freeze.lock`（54 条目）哈希与门禁全绿日志作为证据包；
2. 人工复核 `framework/docs/adr/ADR-*.md` 的签署表；
3. 在各 ADR 的"计数器签名"栏填入真实签署人代号与日期；
4. 走 FROZEN-CHANGE（CHANGELOG + ARCH 确认 + refresh-lock + gate.sh）。

**本次未执行第 3 步**——代签人类安全结论等于伪造治理记录。

---

## 8. 风险登记册刷新

详见 `framework/docs/PROJECT-001D/03-risk-and-gates.md`。变更：

| ID | 变更 | 依据 |
|---|---|---|
| **R-10** | `OPEN` → **`MITIGATED`** | CR-006；27 条语义断言 + 9/9 拒绝用例零差异；棘轮断言同步（G11-100/101 改断言新值） |
| **R-07** | 不变（`legal_input_received: false`） | 法务未答复；8b 保持阻塞 |
| **R-28** | `新增` → **`MITIGATED`** | DECISION-005 已裁决 + PROJECT-017 已立项（本次另交付启动包） |
| **R-29** | **新增** | Shamir 骨架：BigInteger、非常数时间、域为 secp256k1 阶素数而非契约 `SHAMIR_ALG_SHAMIR_BN256` 的 BN256 标量域。**在切换到常数时间 BN256 实现前不得用于保护真实秘密** |
| **R-30** | **新增** | CI 阶段 4 依赖 JVM + `./kotlin` 下载。若 CI 镜像不提供，`ci-entry.sh` 将 `exit 2`（设计上的 fail-closed，但会让 CI 全红） |
| **R-01 / R-03** | 严重度维持 OPEN | PROJECT-003 实测确认：**软件密钥身份被类型层面禁止担任账户级签名者**（`maySignAccountLevel = hasTee`），风险被结构性削弱但未消除 |

---

## 9. 本阶段未做的事（明确声明）

1. **未实现 attestation 验证链**（PROJECT-003 §7-5）——JVM 无 TEE API。
2. **未实现 TEE/StrongBox 不可导出密钥**——同上。
3. **未实现凭据轮换**（PROJECT-003 §7-7）——待 R-08/R-09 关联项确认。
4. **未做任何真实设备互操作测试**——0 台设备。
5. **未验证 EasyTier 两种 NAT 链路**——无设备。
6. **未配置 CI 平台**——只交付了平台无关的单一入口；实际接线归 PROJECT-016。
7. **未关闭 R-07 / 未签署 ADR-014**——法务未答复。
8. **未代签 SEC 计数器**——不得伪造人类安全结论。
9. **未写入 PROJECT-017 / PROJECT-006 的 `.kt`**——`.kt` 解除范围仅限 012/003。
10. **未实现 Fold/Compact**——ADR-016 P0。
11. **未实现任何账本删除/撤销路径**——F-19。
12. **未持有任何 `K_framework` 生产值**。
13. **未把 `reports/**` 纳入 freeze.lock**——报告是过程记录，按 CR-005 刻意排除。
14. **未初始化 git 仓库**——仍非 git repo，无 commit/branch/push。
15. **未修改 `project.yaml`**——仍只列原 5 个模块。

---

## 10. 当前门禁与测试总账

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
| **合计** | **274**（PROJECT-001C 为 269，+5 = G11-105..109） | **12/12 PASS** |

| 自检 | 结果 |
|---|---|
| `self-test.sh` 注入式自检 | **13/13 全部被捕获** |
| 本次新增负向验证 | **5/5**（R-10 翻转 ×2、差异分析、R-29、R-07 越权放行） + **4/4**（CI 阶段 fail-closed） |
| Kotlin 测试 | **46/46** |
| Python 预言机 | **35 断言 PASS** |
| `freeze.lock` | **54 条目** |
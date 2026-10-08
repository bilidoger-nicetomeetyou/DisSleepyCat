# reports — 项目报告索引

> 全局规则（PROJECT-001B 起生效，后续所有 PROJECT 均适用）:
> 1. 每完成一个 PROJECT，必须把完整报告保存为 `reports/PROJECT-<编号>.md`
> 2. 报告文件必须真实写入，不得只声明路径
> 3. Markdown / UTF-8 / LF 换行
> 4. 报告若已存在则覆盖更新，并在本索引记录版本或时间戳
> 5. 本索引必须列出所有已保存报告的路径与一句话摘要

| 报告 | 项目 | 角色 | 类型 | 日期 | 一句话摘要 |
|---|---|---|---|---|---|
| [PROJECT-000.md](PROJECT-000.md) | PROJECT-000 | ARCH | 完成 | 2026-10-08 | 固定框架启动：20 项冻结面 + 10 个 ADR + 12 个契约草案 + 任务卡/风险/门禁骨架，零业务代码 |
| [PROJECT-001.md](PROJECT-001.md) | PROJECT-001 | PROTO | 完成 | 2026-10-08 | PROTO 冻结：12 契约编译通过、protoc 36.2 + buf 1.73.0 固定、12 组门禁 251 断言、R-10 fixture 24 断言，并抓出 FIX-001 |
| [PROJECT-001B.md](PROJECT-001B.md) | PROJECT-001B | ARCH | 完成 | 2026-10-08 | ARCH 裁决：契约源位置冻结为 F-21、11 个 ADR 双签 ACCEPTED、R-10 闭环审计封闭 6 缺口（35 断言）、门禁 255 断言、四批次并行清单 |
| [PROJECT-001C.md](PROJECT-001C.md) | PROJECT-001C | ARCH | 完成 | 2026-10-08 | G-02 裁决：ADR-015/016/017 双签 ACCEPTED；G-06 裁决 DECISION-005 并新建 PROJECT-017；R-10/R-07 状态棘轮落地（禁止静默放行）；启动批次 1/2 五张卡 |
| [PROJECT-001D.md](PROJECT-001D.md) | PROJECT-001D | ARCH | 完成 | 2026-10-08 | 实现授权：R-10 跨语言闭环（27/27 + 9/9，差异为空）、PROJECT-003 安全核心、PROJECT-004/005 执行、017/006 启动包、门禁 274 断言、CR-006/007 |
| [PROJECT-001E.md](PROJECT-001E.md) | PROJECT-001E | ARCH | 完成 | 2026-10-08 | **FE 解禁与 8a 启动：017/006/008-8a/002 四卡全部交付；135 测试通过；抓到 2 个真实缺陷；CI 接线完成；F1/F2 明确 SKIPPED** |
| [PROJECT-012.md](PROJECT-012.md) | PROJECT-012 | SERVER | 完成（R-10 已闭环） | 2026-10-08 v2.0 | 独立 Kotlin 实现跨语言验证：27 条语义断言 + 9/9 拒绝用例零差异，暴露 3 个真实缺陷，R-10 `OPEN`→`MITIGATED`（CR-006） |
| [PROJECT-003.md](PROJECT-003.md) | PROJECT-003 | SEC | 部分完成（7/8） | 2026-10-08 v2.0 | 安全核心：node_id 派生、防重放三件套、通道绑定、SealedBlob 两级信封、WriteAuthorization；attestation/TEE 因无硬件 SKIPPED |
| [PROJECT-004.md](PROJECT-004.md) | PROJECT-004 | NET | SKIPPED（硬件未就绪） | 2026-10-08 v2.0 | 资源清单：4 台 StrongBox 设备 + 对称 NAT + CGNAT；2 个独立 per-deployment secret 已生成（仓库外 0600） |
| [PROJECT-005.md](PROJECT-005.md) | PROJECT-005 | QA | 完成 | 2026-10-08 **v2.1** | **CI 接线：workflow 已写入（4 阶段 fail-closed）、runner 镜像文档化（R-30/R-31）、6 项负向验证全中；D4 逐规则注入矩阵仍未补齐** |
| [PROJECT-017.md](PROJECT-017.md) | PROJECT-017 | FE | **完成** | 2026-10-08 v2.0 | **Android 应用壳 S1–S5：Application 装配、非模态 Activity、前台服务宿主容器 + SessionState 映射、服务类型权限对应、唯一常驻指示；2 项负向验证命中** |
| [PROJECT-006.md](PROJECT-006.md) | PROJECT-006 | FE | **完成** | 2026-10-08 v2.0 | **FE 采集：9 态采集状态机、逐帧质量门（保留 verdict 仅收尾一次）、权限一次性时序、F-09 无帧落盘结构性保证；3 项负向验证命中** |
| [PROJECT-008a.md](PROJECT-008a.md) | PROJECT-008-8a | SERVER | **完成** | 2026-10-08 | **账户派生 + 幂等 upsert + 见证仲裁：验收 5 条全过、8b 零内容四层断言、augment 不改 account_id、抓到幂等 seq 不稳定缺陷** |
| [PROJECT-002.md](PROJECT-002.md) | PROJECT-002 | SERVER | **完成** | 2026-10-08 | **框架握手与会话层：拒绝优先握手、版本窗口、能力保留区间、SessionState 6 态冻结相变表、确定性虚拟 IP 推导；34 项测试** |
| [LEGAL-R07.md](LEGAL-R07.md) | LEGAL-R07 | LEGAL | **已提交，待答复** | 2026-10-08 | 法务审查问题清单 L-01..L-12，状态 **SUBMITTED**（0/12 答复），含 L-04 约束冲突升级路径 |

## 版本记录

| 时间戳 | 变更 |
|---|---|
| 2026-10-08 | 首次建立 `reports/`。写入 PROJECT-000 / PROJECT-001 / PROJECT-001B 三份完整报告 |
| 2026-10-08 15:20 | PROJECT-001C：新增 PROJECT-001C / 012 / 003 / 004 / 005 / LEGAL-R07 共 6 份报告；关键数字刷新为 269 断言 / 54 条目 / 14 ACCEPTED |
| 2026-10-08 | PROJECT-001D：新增 PROJECT-001D / 017 / 006 共 3 份；覆盖更新 012 / 003 / 004 / 005 至 v2.0；274 断言 / 29 条风险 / R-10 MITIGATED |
| 2026-10-08 | **PROJECT-001E：新增 PROJECT-001E / 008a / 002 共 3 份；覆盖更新 017 / 006 至 v2.0、005 至 v2.1、LEGAL-R07 至 SUBMITTED；135 测试 / 31 条风险 / 新增模块 `app/frontend-core`** |

## 关键数字（截至 PROJECT-001E）

| 项 | 值 |
|---|---|
| 契约 | 12 个 / 234 message / 81 rpc / 12 service |
| 缺席即契约 | 104 项 / 11 个 service |
| 门禁 | 12 组 / **274 条断言** / 25 个包装器 / **12/12 PASS**（本阶段零改动） |
| 注入自检 | **13/13** 全部被捕获 |
| 本阶段负向验证 | **6/6 命中**（CI fail-closed ×3 + 篡改派生 ×1 + FE 决策篡改 ×2） |
| 状态棘轮 | 2 组：R-10 `MITIGATED` / R-07 `false`（**未被越权翻转**） |
| R-10 fixture | 35 断言（Python）+ **27 语义断言 / 9 拒绝用例**（Kotlin），差异为空 |
| Kotlin 测试 | **135/135**（`server` 97 + `frontend-core` 38） |
| CI 入口 | **4 阶段** fail-closed（门禁 / 注入自检 / Python 预言机 / Kotlin × 2 模块） |
| 模块 | 6 个（新增 `app/frontend-core`） |
| 工具链 | protoc `libprotoc 36.2`、buf `1.73.0`、Kotlin Toolchain `0.13.0`、JDK 17+ |
| freeze.lock | **54 条目**（本阶段**零改动**） |
| ADR | **14 ACCEPTED**（001–010, 015–018）/ 1 DRAFT（ADR-014，🔒 法务） |
| CHANGELOG | **CR-001..CR-007**（本阶段未新增） |
| 冻结面 | F-01…F-21 |
| 风险 | **31 条**（R-10 / R-28 MITIGATED；R-29 / R-30 OPEN；**R-31 / R-32 新增**） |
| 任务卡 | PROJECT-002..017（002 / 006 / 008-8a / 017 已完成） |

## 未闭环事项（跨报告汇总）

| 项 | 状态 | 责任 | 机械守卫 |
|---|---|---|---|
| ~~R-10 跨语言一致性~~ | ✅ 已闭环 2026-10-08 | PROJECT-012（已完成） | G11-100/101/105..109 + 8a 复用其编码器 |
| **R-29 Shamir 未生产化** | OPEN（BigInteger / 非常数时间 / 域非 BN256） | 生产化计划已登记，**未擅自实现** | G11-109 + 代码类注释 + 8a 字段反射断言 |
| **R-07 删除权** | **SUBMITTED**，答复 0/12 | LEGAL-R07 | G11-102（`legal_input_received: false` 未动） |
| **R-31 CI 不覆盖 Android 编译** | **新增 OPEN** | 需 `dsf-android` runner | 无（见 `01-ci-runner-image.md`） |
| **R-32 denylist 不区分注释/代码** | **新增 OPEN** | 后续卡提醒 | 安全方向误报，不紧急 |
| **R-30 CI 阶段 4 需 JDK** | 已缓解（文档化） | 运维 | fail-closed exit 2 |
| **PROJECT-003 attestation / TEE 密钥** | SKIPPED（无 Android 硬件） | PROJECT-003 | 降级路径类型层面禁止账户级签名 |
| **PROJECT-003 凭据轮换** | 部分（语义已定义，无触发器） | PROJECT-003 | — |
| **PROJECT-004 硬件** | SKIPPED（0 台设备） | 采购 | — |
| **`allowBackup` / `dataExtractionRules` / `minSdk`** | **待决**（需 ARCH 裁决） | ARCH | 已写入 Manifest 注释 |
| SEC 人类计数器签名 | PENDING（不阻塞冻结生效） | G-01 | — |
| ADR-014 签署 | 🔒 等法务 | G-03 | — |
| **CI runner 注册** | workflow 已写入，**runner 未注册** | 运维 | R-30 / R-31 |
| **GATE-10 / 07 扩展** | **SKIPPED**（前置文件未产出，F5） | PROJECT-011 / 009 | 草案见 `02-gate-backfill-pending.md` |
| 逐规则注入矩阵（274 条各 1 个） | 未完成（策略级 13/13 已覆盖） | PROJECT-005 后续 | — |

## 阻塞关系（当前）

```
PROJECT-012 ✅ ──► PROJECT-008-8a ✅ ──► PROJECT-015 ──► PROJECT-016
LEGAL-R07（已 SUBMITTED，待答复）──► PROJECT-008-8b   （仍阻塞）

PROJECT-002 ✅（握手/会话）+ PROJECT-017 ✅（宿主容器）──► PROJECT-006 ✅（采集）
Android 硬件 ──► PROJECT-003 的 attestation / TEE 子项
`framework/policy/l0-offline-whitelist.yaml` ──► GATE-10 的 R15-C1/C3 规则
知识因子文案库 ──► GATE-07 的 R17-C1/C2/C3 规则
可访问 Google Maven 的 runner ──► R-31（Android 编译验证）
```

## 报告路径速查

```
reports/
├── INDEX.md                  本文件
├── PROJECT-000.md            框架边界 / 冻结面 / ADR-001..010 / 任务卡骨架
├── PROJECT-001.md            12 契约冻结 + 工具链 + 12 组门禁 + FIX-001
├── PROJECT-001B.md           DECISION-001 / ADR-018 / FIX-002 / 并行启动计划
├── PROJECT-001C.md           G-02 签署 / DECISION-005 / 状态棘轮 / 五张卡启动
├── PROJECT-001D.md           实现授权 / R-10 闭环 / 全卡执行 / 治理
├── PROJECT-001E.md           ★ 本阶段总报告（FE 解禁 + 8a 启动 + CI + 治理）
├── PROJECT-002.md            ★ 框架握手与会话层（拒绝优先 + 6 态相变表）
├── PROJECT-006.md            ★ FE 采集（9 态机 + 质量门 + 权限时序 + 无落盘）
├── PROJECT-008a.md           ★ 账户派生 + 幂等 upsert + 见证仲裁（无 8b）
├── PROJECT-012.md            R-10 跨语言闭环（27/27 + 9/9，差异为空）
├── PROJECT-003.md            安全核心（防重放 / 身份 / 密封 / 写授权）
├── PROJECT-004.md            EasyTier 资源准备（SKIPPED + 2 secret 已生成）
├── PROJECT-005.md            ★ CI 选型 + workflow + 4 阶段 fail-closed 入口
├── PROJECT-017.md            ★ Android 应用壳（S1–S5 完成）
└── LEGAL-R07.md              法务 L-01..L-12 清单（SUBMITTED）
```
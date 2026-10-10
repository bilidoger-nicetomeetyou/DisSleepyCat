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
| [PROJECT-001E.md](PROJECT-001E.md) | PROJECT-001E | ARCH | 完成 | 2026-10-08 | FE 解禁与 8a 启动：017/006/008-8a/002 四卡全部交付；135 测试通过；抓到 2 个真实缺陷；CI 接线完成 |
| [PROJECT-001F.md](PROJECT-001F.md) | PROJECT-001F | ARCH | 完成 | 2026-10-08 | **端到端推进与前置产出：D-01/D-02 最终裁决落地、015/013/011/009 交付、F1/F2 门禁从 SKIPPED 转落地（274→284 断言）、git 首次提交** |
| [PROJECT-001H.md](PROJECT-001H.md) | PROJECT-001H | ARCH | 完成 | 2026-10-08 | **技术债清理与门禁加固：发现并修复 17 条假门禁（历时 7 阶段从未执行，指向不存在路径）、逐规则注入矩阵 287/287、执行器 7 处 fail-closed 守卫、DECISION-006 §6 落地（G05-060）、修好即抓出契约拼写缺陷、有效断言 268→287** |
| [PROJECT-001I.md](PROJECT-001I.md) | PROJECT-001I | ARCH | 完成 | 2026-10-08 | **剩余工程债闭环：R-36 androidApp 委托（单 oracle 2 条新规则 + 改造前负向验证）、R-37 结构化输出（4 类掏空全部机械可检 + 逐脚本等价证明，5/10 部分闭环）、G11-140 扩到 checks/** + runner.py（三层 + 每层对照组）、pairwise 静态 0 对 + 动态 289/289；R-21 第 8 类（工具并发污染）实测并收口；新增 R-38** |
| [PROJECT-001J.md](PROJECT-001J.md) | PROJECT-001J | ARCH | 完成 | 2026-10-08 | **R-37 全量闭环（11/11 掏空可检 + 10 脚本 × 30 场景等价证明）、R-38 真实权限实现（checkSelfPermission + GRANTED/DENIED 语义）、修复 PROJECT-001I 误删的 2 个生产函数（文件曾无法编译）、R-31 精确定位为 SNI 级封锁且工具覆盖机制无效、G05-072 AH1-AH6 结构守卫；新增 R-39** |
| [PROJECT-001R.md](PROJECT-001R.md) | PROJECT-001R | ARCH | 部分闭环 | 2026-10-10 | **Android 入网与 CI 远端化的裁决：A 三条路径逐条实测** —— ★ 决定性发现：设备上**根本不存在 `/dev/net/tun`**（`ls` 实测），`adb shell` 为 uid 2000 ⇒ **裸二进制无法建虚拟接口**，与编译成败无关；①交叉编译：Rust/NDK **均可获取**（rustup 200、dl.google.com 200），但可信源码渠道全不可达（`codeload`/`raw.githubusercontent` 均不可达），仅第三方镜像可用 ⇒ **构成信任链绕过**（约束 11），**未执行** `cargo build` 并在文中写明理由；②Magisk：**设备无 root**（无 `su`、无 `magisk`）；③替代入口：`--vpn-portal` 撞同一 VpnService/root 阻断；**`--socks5` 技术可行且已实测**（`--no-tun` 节点返回 SOCKS 错误码 6；带 tun 节点时 TCP **穿达** `10.144.144.147:8443`，证据是 mTLS 服务端回 `tlsv13 alert certificate required`）⇒ **但不予采纳**（未授权传输偏离 + 把环境权宜写进产品路径）；**B：`github.com` 0/5 超时而 `api.github.com` 3/3=200**，clone 与 runner 下载双双失败，TCP 通但 **TLS 不通** ⇒ SNI 层阻断；**据此更正 001Q 的「HTTP 200」记录**（单次连通性观测不构成状态变更）；且**即便可达仍缺 GitHub 凭据** ⇒ runner 注册/push/workflow **均未执行**；**C：PROJECT-004 最小化落地** —— `PeerDirectory`（只编排、不判定，全部委托既有 `CapabilityRegistry.routableAt` 与 `VirtualIpDeriver`）+ `peer-resolve` 入口 + **11 测试**（208→**219**）；★ 自查抓到自己的错：初版 `register()` 用 `leaseValidAt` 而 `discover()` 用 `routableAt`（后者含 P4 `verified`）⇒ **租约有效 ≠ 可路由**，已统一；★ `check()` 在首跑当场抓到 CLI 把「名册展开」误用 `discover`（多节点同能力时返回首个）；**2 节点宿主实测**：`peer-resolve` 输出 `10.144.144.147`/`10.144.144.74` 与实跑拓扑**逐字节一致**，双向 ping 0% 丢包；**D：SUBKILL 运维口径成文**（`tools/ci/README.md` §7.7 + 04 号文档）；**E：INDEX 从「截至 001O」整体重刷至 001R**；**F：CR-017 未开**，规则 296→**296**、`freeze.lock` 57→**57**、**GATE-12 通过**即证明未改冻结面；**R-36⑤ 仍 OPEN** —— Android 侧接线需先入网，否则等于编造 `peerNodeId`（001Q 已否决）；真机 `hostSessionState` **仍 UNKNOWN** |
| [PROJECT-001Q.md](PROJECT-001Q.md) | PROJECT-001Q | ARCH | 部分闭环 | 2026-10-10 | **会话核心落地：EasyTier **2 节点最小拓扑**（虚拟 IP **由 node_id 派生**、双向 ping 3/3、**直连 P2P**，判据取自 EasyTier 自己的 `PeerConnInfo.remote_addr` 而非从 ping 推断）；★ GitHub 实测**可达**（HTTP 200，与 001K/N 记录相反）—— ⚠ **该观测已被 001R 判定为瞬时，0/5 复现，见 001R 报告**；宿主无 `CAP_NET_ADMIN` → 节点改放容器；**Android 端不可行**（官方 35 资产无 Android CLI / 无 root / APK 是 Tauri GUI）；**PROJECT-002C mTLS 通道端到端成功**：绑定三输入两端**逐字节一致**（客户端独立重算并 require 比对），★ 抓到两处「我记错了」：JDK 的 `SSLSession` **没有** `exportKeyingMaterial`；**TLS 1.3 下两端 `getId()` 不同** → 改 TLS 1.2；responder 复用 `HandshakeEngine`，**未新增任何拒绝码**；server 测试 193→**208**；★ **间歇性 288/291 定位完成**：`--memory=4g` 稳定复现 **G04-001/002/009**（与 001M 同一批规则），`SUBKILL` 直接给出**信号 9 SIGKILL** —— 「间歇」是宿主内存压力的随机性，非规则问题；★ **我把真实 secret 泄漏进自己的报告，被 GATE-04 三处当场抓住**（我同文写下「先过 redact.sh」然后自己没做）；R-30 子问题**已回答**：删 `openjdk-17` 能跑（Kotlin 自下 JDK 25）但**不建议**（引入未声明的 GitHub 依赖）；真机 `hostSessionState` **仍 UNKNOWN**（Android 无法入网，拒用 `adb reverse` 当传输）；**未新增任何规则**，CR-017 未开 |
| [PROJECT-001P.md](PROJECT-001P.md) | PROJECT-001P | ARCH | 部分闭环 | 2026-10-10 | **Android 身份降级 + 三项守卫补强：`IdentityPolicy`(SOFTWARE_FALLBACK/KEYSTORE_UNVERIFIED/STRONGBOX) 纯 JVM 决策，`degraded = !hasStrongBox`、`maySignAccountLevel` 仅 StrongBox 为 true（+9 测试，58→67）；`AndroidIdentityProvider` 走 Keystore EC P-256 → **同一份** `deriveNodeId`（无第二实现），私钥不出 Keystore、软件回退只在进程堆内；真机 OnePlus 5T/API 29：`nodeId=dsn:e6bd63...` **跨 3 次重启稳定**、`virtualIpv4=10.144.144.83` 在冻结网段、`KEYSTORE_UNVERIFIED`、FATAL 0；★ 真机首跑抓到 3 个我自己写的真实缺陷（`setDigests("SHA256")` 应为 `SHA-256` → **静默**退回软件密钥；`getOrNull()` 吃掉根因；`requireP256` 冲出 `obtain()` → `Application.onCreate` FATAL）；R-36/R-38 阻塞 ④ **部分解除**（nodeId 可派生，attestation/StrongBox/mTLS 仍未）；★ 实测缺口：删掉 F-2 修复在 Python≥3.13 上**门禁照样全绿**（G1 不敏感、CI 镜像正是 3.13）→ CR-016 **W11** 结构守卫，**R-39 家族第四次收紧**（docstring 里原文写着那行 glob，naive grep 会被注释满足），5 变异 + 1 反向检验全中；**未新增规则**（挂既有 `_engine_scan.py`/`G11-140`）；R-21 **12→13 类**（薄封装盖掉断言集，刻意不加守卫）；`ci-entry` 摘要首行 `SUBKILL=n TIMEOUT=n`（并发现 `self-test.sh` 原本**根本不落盘** JSON）；容器内 `--reproduce 3`（888 次求值）**仍未复现**间歇性 |
| [PROJECT-001O.md](PROJECT-001O.md) | PROJECT-001O | ARCH | 部分闭环 | 2026-10-10 | **守卫加固与文档同步：`commit-safety.sh` 比索引而非工作树 + 本仓库 `pre-commit` hook 关掉 R-21 第 12 类（锁占用**阻断**、工作树漂移**仅告警**；8 场景 / 7 变异全命中，**CS10/CS11 是被变异逼出来补的**；端到端复刻 001N 事故后 `git commit` rc=1、HEAD 未变）；`eval_rule` 新增 `SUBKILL`/`TIMEOUT` 分类 —— 修正了「变异后 rc!=0 一律记 CAUGHT」导致基础设施抖动虚高通过率的问题；`--reproduce 5` 跑 1480 次求值 **0 次子进程异常、0 跨轮分歧** → 间歇性 288/291 **未复现、未定位**（但下次能第一眼定性）；规则 291→**296**；R-30 已实测满足（删 `openjdk-17` 仍 OPEN）；LEGAL-R07 清单完整性复核通过（0/12）；★ 被本项目自己的守卫抓 4 次（W8 吞错误 ×3、W6 结构化输出 ×1），另发现 G12-052 正则双重转义一直是坏的 |
| [PROJECT-001N.md](PROJECT-001N.md) | PROJECT-001N | ARCH | 主体闭环 | 2026-10-10 | **会话核心下沉与容器自洽收口：`core-session` 新模块承载 server/src/{session,framework,identity}（1143 行，全 20 处 diff 只是 package 改名，零逻辑改动，server 193/193 原样通过）；amper 0.13.0 **无源码集逃生口**（三种布局都在 compileWasmJs 报 unresolved reference 'java'）→ 改独立模块；`SessionCoordinator` 现在**真的调用冻结相变表**；`server/module.yaml` 补 `mavenLocal` → **容器 `ci-entry.sh --with-self` EXIT=0，宿主与容器首次结论一致**；CR-014 AH9 覆盖 DisSleepyCatApplication.kt，R-39 覆盖 3/4→**4/4**，5 个注入用例全命中（其中 ③ 第一版未命中：`if (false) x = …` 子串仍匹配 → 锚定行首）；★ 严重事故：在注入运行期间 `git add -A` 把 G04 变异写进**冻结文件**，三处门禁分别抓到，已还原；R-21 增至 12 类；`hostSessionState` 仍未非 UNKNOWN（缺 node_id 上游）** |
| [PROJECT-001M.md](PROJECT-001M.md) | PROJECT-001M | ARCH | 部分闭环 | 2026-10-09 | **会话集成与 CI 自洽化：新增 SessionCoordinator 以真实用户操作（进程启动）触发会话建立，真机日志可观测（状态保持 UNKNOWN、原因精确、0 崩溃）；★ 真机抓到自引入崩溃（占位 IP 撞冻结的网段检查）；发现 androidApp **无法**依赖 //server（ktor jar 撞车）而 frontend-core 只有词汇没有相变表 -> 在 androidApp 重写相变就是第二个 oracle；★ Android 闭包烤镜像发现**有两个外部依赖不是一个**（Maven + SDK 平台）；CR-013 落地 G11-150 + AH7 + AH8，双签 + freeze.lock 刷新，门禁 291/291；负向验证两次抓到假守卫** |
| [PROJECT-001L.md](PROJECT-001L.md) | PROJECT-001L | ARCH | 部分闭环 | 2026-10-09 | **阻塞闭环与待决裁决：F-1 正式追认（不开 CR-013，SEC 签署缺口如实登记）；F-2 修复 glob 版本依赖 —— 宿主 3.14 上 47 个 pattern **零差异**，Python 3.11 命中 85→**455** 个文件（此前门禁有 81% 范围是盲的）；gates.yml timeout 45→**90**（三组实测数据）并加 Android 构件闭包诊断步骤；★ 发现 CI **无法**构建 Android（~/.m2 为空 + dl.google.com 同被阻断 → 三个来源全断）；补上 ForegroundHostService 调用方（ServiceCommand + HostSessionBridge，frontend-core 52→**57** 测试，真机日志可观测 UNKNOWN→NONE）；★ 修好后暴露出更深阻塞：**无任何合法调用方能产生非 UNKNOWN 的会话状态**（四条候选方案全否决），归 PROJECT-002；采购需求文档化（2 Pixel + 2 国产）** |
| [PROJECT-001K.md](PROJECT-001K.md) | PROJECT-001K | ARCH | 主体闭环 | 2026-10-09 | **本地镜像与 CI 容器闭环：国内 Maven 镜像 3/4 家 14/14（三家字节互证）；R-31 堵点重新定位为 maven.google.com TCP 封锁 + ampler 硬编码（dl.google.com 其实可达）；★ R-31 闭环 —— 首次真编译抓到 11 个从未暴露的外壳缺陷（serviceType 是 String 却 .toIntArray()；App(...) 对 shared 根本不可见）；APK 45 MB 装上 OnePlus 5T 运行不崩溃；docker runner 跑通 ci-entry.sh --with-self exit 0；阶段 4 接入 androidApp 编译并验证；抓到自检脚本删入库文件并报成功的缺陷；R-21 增至 11 类** |
| [PROJECT-002.md](PROJECT-002.md) | PROJECT-002 | SERVER | 完成 | 2026-10-08 | 框架握手与会话层：拒绝优先握手、版本窗口、能力保留区间、SessionState 6 态冻结相变表、确定性虚拟 IP 推导；34 项测试 |
| [PROJECT-003.md](PROJECT-003.md) | PROJECT-003 | SEC | 部分完成（7/8） | 2026-10-08 v2.0 | 安全核心：node_id 派生、防重放三件套、通道绑定、SealedBlob 两级信封、WriteAuthorization；attestation/TEE 因无硬件 SKIPPED |
| [PROJECT-004.md](PROJECT-004.md) | PROJECT-004 | NET | SKIPPED（硬件未就绪） | 2026-10-08 v2.0 | 资源清单：4 台 StrongBox 设备 + 对称 NAT + CGNAT；2 个独立 per-deployment secret 已生成（仓库外 0600） |
| [PROJECT-005.md](PROJECT-005.md) | PROJECT-005 | QA | 完成 | 2026-10-08 v2.1 | CI 接线：workflow 已写入（4 阶段 fail-closed）、runner 镜像文档化（R-30/R-31）、6 项负向验证全中 |
| [PROJECT-006.md](PROJECT-006.md) | PROJECT-006 | FE | 完成 | 2026-10-08 v2.0 | FE 采集：9 态采集状态机、逐帧质量门（保留 verdict 仅收尾一次）、权限一次性时序、F-09 无帧落盘结构性保证 |
| [PROJECT-007.md](PROJECT-007.md) | PROJECT-007 | SERVER | **完成** | 2026-10-08 | **账户注册状态机：契约相变表逐条落地（14 边 / 无死状态）、非法相变拒绝并记审计、state_version 不因被拒相变产生空洞、8b 四层断言、与 013/015 一致** |
| [PROJECT-001G.md](PROJECT-001G.md) | PROJECT-001G | ARCH | 完成 | 2026-10-08 | **三卡启动与最后待决项：minSdk 裁决（29）、007/010/014 全部交付、server 测试 130→185、声明不新增门禁规则（三项负向验证）、修正 001E 遗留缺陷** |
| [PROJECT-010.md](PROJECT-010.md) | PROJECT-010 | SERVER | **完成** | 2026-10-08 | **模块加载：manifest 12 必需字段 + Ed25519/deterministic-v1、API 窗口拒绝不兼容化、module_id 永不复用、TOCTOU 加载期校验、classpath discovery 结构性地不存在** |
| [PROJECT-014.md](PROJECT-014.md) | PROJECT-014 | SERVER | **完成** | 2026-10-08 | **节点能力：租约上下界（5/30 分钟）、伪造拒绝 4 类、NodeRole 描述性无权限、degraded 标记、反熵 P6** |
| [PROJECT-008a.md](PROJECT-008a.md) | PROJECT-008-8a | SERVER | 完成 | 2026-10-08 | 账户派生 + 幂等 upsert + 见证仲裁：验收 5 条全过、8b 零内容四层断言、augment 不改 account_id |
| [PROJECT-009.md](PROJECT-009.md) | PROJECT-009 | SEC/文案 | **完成** | 2026-10-08 | **知识因子文案库产出：zh-CN 23 条 / en 22 条、T1-only（R17-C2 不收未实测 T2）、熵下限 12、locale 仅 zh-CN+en、开放集答案空间；GATE-07 +4 规则** |
| [PROJECT-011.md](PROJECT-011.md) | PROJECT-011 | SEC/策略 | **完成** | 2026-10-08 | **L0 断网离线白名单产出：8 条条目 W1-W3 全显式（R15-C3 机器可判定）、R15-C1 双向锁定、默认拒绝、采样上限锁契约值；GATE-10 +6 规则** |
| [PROJECT-012.md](PROJECT-012.md) | PROJECT-012 | SERVER | 完成（R-10 已闭环） | 2026-10-08 v2.0 | 独立 Kotlin 实现跨语言验证：27 条语义断言 + 9/9 拒绝用例零差异，暴露 3 个真实缺陷 |
| [PROJECT-013.md](PROJECT-013.md) | PROJECT-013 | SERVER | **完成** | 2026-10-08 | **后台识别预算：分级可用性决策表 16 格逐格比对、L0 永远 ALLOWED（F-17）、预算硬上限 3/分钟且只能收窄、降级自动收窄、在场默认"不确定"** |
| [PROJECT-015.md](PROJECT-015.md) | PROJECT-015 | SERVER/集成 | **完成** | 2026-10-08 | **端到端干跑：5 段管道按序（跳段/乱序抛异常）、trace 贯通、降级无可见表面、零帧落盘、无静默账户写；验收 5 条全过** |
| [PROJECT-017.md](PROJECT-017.md) | PROJECT-017 | FE | 完成 | 2026-10-08 v2.0 | Android 应用壳 S1–S5：Application 装配、非模态 Activity、前台服务宿主容器 + SessionState 映射、服务类型权限对应、唯一常驻指示 |
| [PROJECT-GIT-001.md](PROJECT-GIT-001.md) | PROJECT-GIT-001 | ARCH | **完成** | 2026-10-08 | **仓库初始化与首次提交（41d0a79 / 224 文件 / 34777 行）；发现 .gitignore 过宽会静默丢门禁脚本（R-34）；泄漏检查命中 0** |
| [LEGAL-R07.md](LEGAL-R07.md) | LEGAL-R07 | LEGAL | 已提交，待答复 | 2026-10-08 | 法务审查问题清单 L-01..L-12，状态 **SUBMITTED**（0/12 答复），含 L-04 约束冲突升级路径 |

## 版本记录

| 时间戳 | 变更 |
|---|---|
| 2026-10-08 | 首次建立 `reports/`。写入 PROJECT-000 / PROJECT-001 / PROJECT-001B 三份完整报告 |
| 2026-10-08 15:20 | PROJECT-001C：新增 PROJECT-001C / 012 / 003 / 004 / 005 / LEGAL-R07 共 6 份报告；关键数字刷新为 269 断言 / 54 条目 / 14 ACCEPTED |
| 2026-10-08 | PROJECT-001D：新增 PROJECT-001D / 017 / 006 共 3 份；覆盖更新 012 / 003 / 004 / 005 至 v2.0；274 断言 / 29 条风险 |
| 2026-10-08 | PROJECT-001E：新增 PROJECT-001E / 008a / 002 共 3 份；覆盖更新 017 / 006 / 005 / LEGAL-R07；135 测试 / 31 条风险 / 新增模块 `app/frontend-core` |
| 2026-10-08 | **PROJECT-001F：新增 PROJECT-001F / 015 / 013 / 011 / 009 / GIT-001 共 6 份；DECISION-006/007；CR-008；门禁 274→284；注入自检 13→24；freeze.lock 54→57；git 首次提交** |
| 2026-10-08 | PROJECT-001G / 001H / 001I / 001J：有效断言 268→**290**；逐规则注入矩阵 **290/290**；策略级注入 24→**53**；CR-009..CR-012；新增 R-34..R-39 |
| 2026-10-10 | **PROJECT-001R：Android 入网三条路径裁决 + CI 远端化重估 + PROJECT-004 host 侧落地 + SUBKILL 口径成文。Android：设备**无 `/dev/net/tun`** ⇒ 三路径全不可行（`--socks5` 技术可行但不予采纳）；CI：`github.com` **0/5**（`api.github.com` 3/3=200 对照）⇒ **更正 001Q 记录**，runner/push/workflow **均未执行**；PROJECT-004：`PeerDirectory` + `peer-resolve`，**解析 IP 与实跑拓扑逐字节一致**，server 测试 208→**219**；规则 296（**未新增**）、Kotlin **286**、`freeze.lock` 57（**未刷新**）、`gate.sh` ALL GATES PASS；R-36/R-38 **仍 OPEN**（真机 UNKNOWN）** |
| 2026-10-10 | **PROJECT-001Q：2 节点 EasyTier 拓扑（直连 P2P，虚拟 IP 由 node_id 派生）+ mTLS 通道端到端（绑定三输入两端逐字节一致）+ **间歇性 288/291 定位完成（内存压力 -> SIGKILL，G04-001/002/009）** + R-30 子问题已回答；规则 296（**未新增**）、Kotlin 测试 260->**275**、`gate.sh` ALL GATES PASS；R-36/R-38 **仍 OPEN**（真机 UNKNOWN）** |
| 2026-10-10 | **PROJECT-001P：Android 身份降级（PROJECT-003B，node_id 可派生且跨重启稳定）+ W11 结构守卫（CR-016，R-39 家族第四次收紧）+ R-21 第 13 类登记 + `ci-entry` SUBKILL 摘要；规则 296（**未新增**）、Kotlin 测试 251→**260**、宿主 `ci-entry --with-self` exit 0 / **11m51s**；R-36/R-38 阻塞 ④ 部分解除、仍 OPEN** |
| 2026-10-10 | **PROJECT-001O：提交路径守卫（R-21 第 12 类）+ `eval_rule` SUBKILL 分类 + `--reproduce`；规则 291→296，宿主 `ci-entry.sh --with-self` exit 0 / 10m48s；`--reproduce 5`（1480 次求值）未复现间歇性；R-30 已实测满足；LEGAL 0/12** |
| 2026-10-10 | **PROJECT-001N：core-session 承载会话核心（1143 行零逻辑改动）+ server/webApp 补 mavenLocal → **容器 ci-entry.sh --with-self EXIT=0**（宿主与容器首次一致）；CR-014 AH9 落地，R-39 覆盖 4/4，断言 291→292；R-21 增至 12 类（注入运行期间提交把变异写进冻结文件）；hostSessionState 仍未非 UNKNOWN** |
| 2026-10-09 | **PROJECT-001M：SessionCoordinator 触发会话建立（真机可观测）+ Android 闭包烤镜像（Maven 627 坐标 + SDK 平台，2.15→6.83 GB）+ CR-013（G11-150/AH7/AH8，双签、freeze.lock 刷新、门禁 291/291、frontend-core 58 测试）** |
| 2026-10-09 | **PROJECT-001L：F-1 追认（不开 CR-013）+ F-2 修复（glob 47 pattern 零差异 / 3.11 从 85→455）+ gates.yml timeout 45→90 + 服务桥接（frontend-core 52→57 测试）+ 采购需求；新增「无合法触发源」阻塞归 PROJECT-002；freeze.lock 仍 57 条** |
| 2026-10-09 | **PROJECT-001K：新增 PROJECT-001K + 7 份配套文档 + 2 个探测脚本 + `tools/ci/`；门禁在容器内同结果（290/290/245/54）；修掉自检脚本删除入库文件的破坏性缺陷；R-31 闭环（APK 45 MB，抓 11 个外壳缺陷）；阶段 4 接入 Android 编译；R-21 累计 11 类；freeze.lock 仍 57 条** |

## 关键数字（截至 PROJECT-001R）

> 本节此前停留在「截至 PROJECT-001O」。001P/001Q 已陆续刷新过若干行，
> 但标题与部分行仍是旧值；本阶段整体重刷，**每一行都可追溯到实测命令**。

| 项 | 值 |
|---|---|
| 契约 | 12 个 / 234 message / 81 rpc / 12 service |
| 缺席即契约 | 104 项 / 11 个 service |
| 门禁 | 12 组 / **296 条规则** / **12/12 PASS**（`gate.sh` ALL GATES PASS；**001R 未新增规则**；宿主 `ci-entry --with-self` **exit 0 / 11m51s**（001Q 实测）+ 容器 **exit 0**）|
| 注入自检 | **策略级 53 + 逐规则矩阵 296/296**；另有 **13 个行为自测场景**（提交守卫 8 + 子进程分类 5）|
| 降压复现（001Q）| `--memory=4g` 3 轮 -> **SUBKILL=3**（`G04-001/002/009`，**SIGKILL**）= 001M 间歇性的根因。**001R 已成文运维口径**（`tools/ci/README.md` §7.7）|
| 检查脚本专项负向验证 | **15/15**（L0 白名单 8 + 文案库 7）+ **9/9**（提交守卫 7 + 子进程分类 2）+ **6/6**（W11：5 变异 + 1 反向检验） |
| Kotlin 测试 | **286/286**（`server` **219**（001R **+11**，新增 `PeerDirectoryTest`）+ `frontend-core` 67） |
| EasyTier 2 节点（001Q）| 宿主容器 2 节点，`10.144.144.0/24`，虚拟 IP **由 `node_id` 派生**（A=`10.144.144.147` / B=`10.144.144.74`），双向 ping 0% 丢包，**直连 P2P** |
| PROJECT-004（001R）| `PeerDirectory` + `peer-resolve` 落地；**解析结果与实跑拓扑逐字节一致**；未新增拒绝码/能力种类/租约语义 |
| `github.com` 可达性（001R）| **0/5 超时**；`api.github.com` **3/3 = 200**（对照组）。**更正 001Q 的「HTTP 200」记录** —— 该次为瞬时观测 |
| CI 入口 | **4 阶段** fail-closed（…+ **Android 外壳编译**）；宿主 **exit 0 / 11m51s**；**容器 exit 0**；摘要首行含 `SUBKILL=n TIMEOUT=n`；闭包含 Maven **691** 坐标 + SDK 平台/工具链/许可证，镜像 2.15→**8.19 GB**；`timeout-minutes` **90** |
| 状态棘轮 | 2 组：R-10 `MITIGATED` / R-07 `false`（**未被越权翻转**） |
| R-10 | 35 断言（Python）+ **27 语义断言 / 9 拒绝用例**（Kotlin），差异为空 |
| freeze.lock | **57 条目**（001R **未刷新**，57 → 57）；CR-015 刷新哈希，条目数不变 |
| ADR | **14 ACCEPTED**（001–010, 015–018）/ 1 DRAFT（ADR-014，🔒 法务） |
| DECISION | **8 条**（001–008） |
| CHANGELOG | **CR-001..CR-016**（**CR-017 未开** —— 001R 未改任何冻结面）|
| 冻结面 | F-01…F-21（001Q / 001R **均未改任何冻结面**）|
| 风险 | **33 条**（R-34..R-39 由 001H..001J 陆续登记；**R-21 累计 13 类** —— 001N 第 12 类「注入运行期间提交」001O 已补守卫；**001P 登记第 13 类「薄封装盖掉断言集」**；**001R 无新增**） |
| 任务卡 | PROJECT-002..017 —（同前） **002/006/007/008a/009/010/011/013/014/015/017 已完成**；016 依赖真机；**PROJECT-004 最小化（host 侧）001R 已落地** |
| git | **35 commits** / 泄漏命中 **0**（001Q 泄漏 secret 一次，被 GATE-04 抓住并脱敏）|
| 模块 | **7 个**（001N 新增 `core-session`） |

## 未闭环事项（跨报告汇总）

| 项 | 状态 | 责任 | 机械守卫 |
|---|---|---|---|
| ~~R-10 跨语言一致性~~ | ✅ 已闭环 | PROJECT-012 | G11-100/101/105..109 + 8a 复用其编码器 |
| **R-07 删除权** | **SUBMITTED，0/12 答复** | LEGAL-R07 | G11-102（`legal_input_received: false` 未动） |
| **R-29 Shamir 未生产化** | OPEN | 生产化计划已登记，**未擅自实现** | G11-109 + 代码注释 + 8a 字段反射断言 |
| **R-30 CI 阶段 4 需 JDK** | ✅ **已实测满足**（001O 复核）；「能否删 `openjdk-17`」仍 OPEN | 运维 | fail-closed exit 2；容器内 `ci-entry.sh --with-self` EXIT=0 实测 |
| **R-32 denylist 不区分注释/代码** | OPEN | 后续卡提醒 | 安全方向误报 |
| **R-33 allowBackup 厂商迁移通道残余面** | **重申 OPEN** | DECISION-006 §4.2 | 三通道全排除 + `allowBackup=false` 双保险；由 `G05-060` + `backup-rules.sh` 机械化，**001K 未改动** |
| **R-34 工具链静默降级** | **OPEN（001K 新增同族第 11 类）** | 后续卡 | 镜像缺 `bc` → 自检输出「`逐规则矩阵: 条`」**数字为空且退出码 0** |
| ~~R-31 Android 编译~~ | ✅ **已闭环** | ARCH | 堵点是 `maven.google.com` **TCP 封锁**（6 个 anycast IP 全失败）+ ampler **硬编码该地址**；可达的是 `dl.google.com`。授权给的 `repositories` URL 方案**实测无效** → 改 `mavenLocal` + 从 Google 端点预取约 600 坐标。**exit 0 / APK 45 MB / 装上真机运行不崩溃**。代价：首次真编译抓到 **11 个从未暴露的缺陷** |
| **R-36 真机验证** | **OPEN（001P：④ 部分解除）** | PROJECT-003 + 采购 | 阻塞 **①④**：④ 已**部分**解除 —— `node_id` 真机可派生且**跨 3 次重启稳定**（`dsn:e6bd63...`）、`virtualIpv4=10.144.144.83` 入冻结网段、`degraded=true`、`maySignAccountLevel=false`；**仍未**：attestation 链验证、StrongBox 路径、API≥31 安全级别核验、mTLS 通道。①：① API 29 上 `preflightFor` 短路 → API 34 分支物理不可达，需 **API ≥34 + StrongBox** 设备（采购已文档化）；④ `node_id` 归 PROJECT-003 TEE 派生 —— `attemptSession` 第一道检查就是 `peerNodeId.isEmpty()`，没有 node_id 就拿不到虚拟 IP。**⑤ ✅ 001N 已关闭**：`SessionStateMachine` 下沉到 `core-session`，`SessionCoordinator` 现在**真的调用**冻结相变表（`UNKNOWN→NEGOTIATING→ACTIVE`），androidApp 编译通过且不拉 ktor。真机实测：APK 45 MB 装上、**FATAL 0**、触发路径执行、原因精确记录、状态正确保持 `UNKNOWN`（fail-closed） |
| **R-38 真机验证** | **OPEN（001N：阻塞同 R-36 ①④）** | PROJECT-003 + 采购 | ✅ `checkSelfPermission` 真机实测：授予/撤销后 `granted` 翻转，证明不是恒空集合；✅ `ServiceCommand` 决策由 **57 个 frontend-core JVM 测试**逐态锁定；❌ 「服务真的启动」同 R-36 ③ 缺触发源。API 29 上平台不认识 `FOREGROUND_SERVICE_*` 子类型权限 → 恒 DENIED，**属预期非缺陷** |
| **R-39 脚本化编辑** | **OPEN（覆盖 4/4）** | ARCH | ① 001K：`self-test.sh` 硬编码宿主路径 → 备份失败仍删入库文件（已修）；② **001M：AH7 两版「假守卫」** —— 第一版 grep 标识符（`sync()` 实参仍匹配）、第二版 grep 类型名（KDoc 的 `[HostPolicy.serviceCommand]` 仍匹配）；均已收紧。AH 覆盖 **1/4 → 4/4**（001N 的 AH9 + CR-014；注入 ③ 又抓到「`if (false) x = …`」子串仍匹配 → 锚定行首）；**④ 001O：W8 吞错误** —— 本阶段新写的 `commit-safety.sh` 里有 3 处 `\|\| true`，被本项目自己的 `G11-140` 判 FAIL 后重写 |
| **★ R-21 第 12 类：注入运行期间提交** | ✅ **001O 已加机械守卫** | ARCH | 001N 真实事故：`git add -A` 把 G04 注入变异提交进**冻结文件**。`REPO_MUTATION` 锁防**并发**、不防这条路径。现由 `tools/gate/checks/commit-safety.sh`（比**索引**而非工作树）+ 本仓库 `pre-commit` hook 拦住；**8 个行为场景 / 7 个变异全命中**，其中 CS10/CS11 是被变异逼出来补的；端到端复刻事故后 `git commit` rc=1、HEAD 未变。门禁侧由 G12-050 行为验证 |
| **★ F-2 门禁覆盖范围依赖 Python 版本** | **未修，待授权** | ARCH | `tools/gate/runner.py:69` 用 `Path.glob()`；**Python 3.13 改了末位 `**` 语义**：宿主 3.14 命中 43 文件，Debian 3.11 命中 **0** → **7 个门禁的规则作用域整体为空**（靠 R-21 fail-closed 守卫报 FAIL 而非静默通过）。最小修法已验证在宿主上是**严格 no-op** |
| **★ CI 镜像须 Python ≥ 3.13** | 已通过镜像基线缓解 | ARCH | `tools/ci/Dockerfile` 基镜像改为 `python:3.13-slim-bookworm`；**F-2 本身未修** |
| **PROJECT-003 attestation / TEE 密钥** | SKIPPED（无硬件） | PROJECT-003 | 降级路径类型层面禁止账户级签名 |
| **PROJECT-003 凭据轮换** | 部分（无触发器） | PROJECT-003 | — |
| **PROJECT-004 硬件** | SKIPPED（0 台设备） | 采购 | — |
| **★ PROJECT-004 对端能力注册（host 侧）** | **✅ 001R 已落地** | ARCH | `PeerDirectory` + `peer-resolve`；**只编排不判定**（全委托既有 `CapabilityRegistry.routableAt` 与 `VirtualIpDeriver`）；未新增拒绝码/能力种类/租约语义；**解析 IP 与实跑拓扑逐字节一致**（`10.144.144.147`/`74`）；11 测试（208→219）。**未做**：Android 侧消费、动态发现 |
| **★ Android 入网阻断（001R 新显式化）** | **OPEN（三路径全不可行）** | 采购 / 上游 | 决定性：设备**无 `/dev/net/tun`**，`adb shell` 为 uid 2000 ⇒ 裸二进制无法建虚拟接口（与编译成败无关）。①交叉编译：Rust/NDK 可获取，但**可信源码渠道全不可达**，仅第三方镜像可用 ⇒ 信任链绕过（约束 11）；②Magisk：**无 root**；③`--socks5` 技术可行已实测（`tlsv13 alert certificate required` 即证明穿达），但**不予采纳**（未授权传输偏离）。**关键路径 = 官方 Android APK + 用户授予 VPN 权限**（见 001R 报告 §6 的 D1–D5） |
| **★ CI 远端化（001R 重估）** | **OPEN（001Q 记录已更正）** | 运维 / 外部 | `github.com` **0/5 超时**，而 `api.github.com` **3/3=200**（对照组）；TCP 通但 **TLS 不通** ⇒ SNI 层阻断。`git clone` 与 `actions/runner` 下载双双失败。**001Q 记的「HTTP 200」为瞬时观测，不构成状态变更**。且**无 GitHub 凭据**、无 remote ⇒ 即便网络恢复仍不可执行。runner 注册 / push / workflow **均未执行** |
| **T2 知识因子类** | 未入库（等旁听泄漏实测） | PROJECT-009 | G07-120 C5 |
| **P1 locale** | 未开放（需母语审校） | PROJECT-009 | G07-120 C2 |
| **`minSdk` / `dataExtractionRules` 待决** | `dataExtractionRules` 已落地；`minSdk` 待决 | ARCH | Manifest 注释 |
| SEC 人类计数器签名 | PENDING（不阻塞冻结生效） | G-01 | — |
| ADR-014 签署 | 🔒 等法务 | G-03 | — |
| **CI runner 注册 / 远端推送** | 未做（需组织权限） | 运维 | — |
| 逐规则注入矩阵（284 条各 1 个） | 未完成（策略级 24/24 已覆盖） | PROJECT-005 后续 | — |

## 阻塞关系（当前）

```
R-10 ✅ ──► 008-8a ✅ ──► 015 ✅ ──► 016
LEGAL-R07（SUBMITTED，0/12 答复）──► 008-8b / ADR-014   （仍阻塞）

002 ✅ + 017 ✅ ──► 006 ✅        013 ✅（预算/分级）
011 ✅ ──► GATE-10 的 R15-C1/C3 规则已激活 ✅
009 ✅ ──► GATE-07 的 R17-C1/C2/C3/C4 规则已激活 ✅

Android 构件可达（`dl.google.com` 或本地仓库预取 483 坐标）
    └─► R-31（Android 编译）────► 产出 APK
                                        └─► R-36 / R-38 真机验证
                                        └─► R-39 通用化 + ci-entry 阶段 4 启用
API ≥ 34 且带 StrongBox 的物理设备
    └─► R-36（API 29 设备物理不可达）
    └─► R-38 真机验证
    └─► 003 的 attestation / TEE 子项
    └─► 016（e2e 全链路）

runner 二进制来源（github.com 不可达）──► CI runner 注册
GitHub 组织权限 ──► 远端推送 / 远端 CI 实跑（当前仅本地 + 本地容器已验证 exit 0）
法务答复 ──► R-07 / 8b / ADR-014
指派修 F-2（runner.py glob）──► 门禁不再隐含依赖 Python ≥ 3.13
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
├── PROJECT-001E.md           FE 解禁 + 8a 启动 + CI 接线 + 治理
├── PROJECT-001F.md           前置产出 + D-01/D-02 裁决 + git 首次提交
├── PROJECT-001G.md           minSdk 裁决 + 三卡交付
├── PROJECT-001H.md           17 条假门禁修复 + 逐规则矩阵 287/287
├── PROJECT-001I.md           R-36 委托 + R-37 掏空检测 + G11-140 三层
├── PROJECT-001J.md           R-37 闭环 11/11 + R-38 修复 + 修复 001I 生产缺陷
├── PROJECT-001K.md           ★ 本地镜像与 CI 容器闭环（★ R-31 闭环；R-36/R-38 部分）
├── PROJECT-001L.md           ★ 阻塞闭环与待决裁决（F-1 追认 / F-2 修复 / timeout 90 / 服务桥接）
├── PROJECT-001M.md           ★ 会话集成与 CI 自洽化（触发会话建立 + CI 闭包 + CR-013）
├── PROJECT-001Q.md           ★ 2 节点拓扑 + mTLS 通道 + 间歇性定位
├── PROJECT-001P.md           ★ Android 身份降级 + W11 + R-21 第13类
├── PROJECT-001O.md           ★ 守卫加固（R-21 第12类 + SUBKILL）与文档同步
├── PROJECT-001N.md           ★ 会话核心下沉 + 容器 EXIT=0 + CR-014（R-39 覆盖 4/4）
├── PROJECT-002.md            框架握手与会话层（拒绝优先 + 6 态相变表）
├── PROJECT-003.md            安全核心（防重放 / 身份 / 密封 / 写授权）
├── PROJECT-004.md            EasyTier 资源准备（SKIPPED + 2 secret 已生成）
├── PROJECT-005.md            CI 选型 + workflow + 4 阶段 fail-closed 入口
├── PROJECT-006.md            FE 采集（9 态机 + 质量门 + 权限时序 + 无落盘）
├── PROJECT-007.md            ★ 账户注册状态机（契约相变表 + 8b 四层断言）
├── PROJECT-008a.md           账户派生 + 幂等 upsert + 见证仲裁（无 8b）
├── PROJECT-009.md            ★ 知识因子文案库（T1-only + R17-C1..C4 机械化）
├── PROJECT-011.md            ★ L0 断网离线白名单（W1-W3 + R15-C1/C3 机械化）
├── PROJECT-010.md            ★ 模块加载（签名 + 永不复用 + 无类路径发现）
├── PROJECT-012.md            R-10 跨语言闭环（27/27 + 9/9，差异为空）
├── PROJECT-013.md            后台识别预算 + L0/L1/L2 分级判定
├── PROJECT-014.md            ★ 节点能力（租约 + 描述性角色 + 降级标记）
├── PROJECT-015.md            ★ 端到端干跑（5 段管道 + trace 贯通）
├── PROJECT-017.md            Android 应用壳（S1–S5 完成）
├── PROJECT-GIT-001.md        ★ git init + 首次提交（R-34 缺陷与修复）
└── LEGAL-R07.md              法务 L-01..L-12 清单（SUBMITTED）
```

├── framework/docs/PROJECT-001H/01-injection-matrix.md  逐规则注入矩阵（287/287）
├── framework/docs/PROJECT-001H/02-gate-hardening.md     G05-060 + 执行器 7 处守卫
├── framework/docs/PROJECT-001H/03-risk-and-gates.md      风险与门禁刷新
└── tools/gate/injection-matrix.py                        逐规则注入矩阵执行器

--- PROJECT-001J 配套文档 ---
framework/docs/PROJECT-001J/01-r37-full-closure.md       R-37 全量闭环（11/11）
framework/docs/PROJECT-001J/02-r38-real-permissions.md  R-38 真实权限实现
framework/docs/PROJECT-001J/03-android-build-check.md   R-31 编译可行性评估
framework/docs/PROJECT-001J/04-gate-delta.md            门禁增量
framework/docs/PROJECT-001J/05-risk-and-gates.md        风险与门禁刷新
framework/docs/PROJECT-001J/baseline-scripts.txt        改造等价性基线（30 场景）
tools/gate/checks/android-host-invariants.sh            Android 宿主结构与权限不变量

--- PROJECT-001R 配套文档 ---
framework/docs/PROJECT-001R/01-android-easytier.md   三路径逐条评估（决定性：无 /dev/net/tun）
framework/docs/PROJECT-001R/02-ci-remote.md          github.com 0/5 重估 + 更正 001Q 记录
framework/docs/PROJECT-001R/03-peer-registration.md  PROJECT-004 host 侧 + 2 节点实测
framework/docs/PROJECT-001R/04-subkill-ops.md        SUBKILL 运维口径（先查内存，勿改规则）
framework/docs/PROJECT-001R/05-doc-sync.md           INDEX 同步（001O -> 001R）
framework/docs/PROJECT-001R/06-gate-delta.md         未新增规则，CR-017 未开
framework/docs/PROJECT-001R/07-risk-and-gates.md     R-21/R-36/R-38 刷新 + 未做清单
server/src/capability/PeerDirectory.kt              对端解析（只编排，不判定）
server/src/capability/PeerDirectoryMain.kt          peer-resolve 入口（无监听面）
server/test/PeerDirectoryTest.kt                     11 测试（含 001Q 实跑拓扑 IP 回归）

--- PROJECT-001Q 配套文档 ---
framework/docs/PROJECT-001Q/01-easytier-2node.md        2 节点拓扑 + 覆盖边界（不声称 NAT 穿透）
framework/docs/PROJECT-001Q/02-mtls-channel.md          mTLS + 等效导出器（TLS 1.2）
framework/docs/PROJECT-001Q/03-host-responder.md        responder（复用 HandshakeEngine）
framework/docs/PROJECT-001Q/04-first-session.md         真机：未完成（据实）
framework/docs/PROJECT-001Q/05-intermittent-pressure.md 降压复现：G04-001/002/009 SIGKILL
framework/docs/PROJECT-001Q/06-r30-subquestion.md      R-30 子问题：能删但不建议
framework/docs/PROJECT-001Q/07-gate-delta.md            未新增规则，CR-017 未开
framework/docs/PROJECT-001Q/08-risk-and-gates.md        R-21 无新增 / R-36,R-38 仍 OPEN
network/easytier/minimal-2node/{setup,up,verify,down,redact}.sh   2 节点编排 + 日志脱敏
core-session/src/.../framework/WireCodec.kt            握手编解码（两端同一份）
core-session/src/.../framework/TlsExporter.kt          会话导出器（TLS 1.2）
server/src/mtls/MtlsResponder{,Main}.kt               应答器 / 客户端
server/test/WireCodecAndBindingTest.kt                 +15 测试

--- PROJECT-001P 配套文档 ---
framework/docs/PROJECT-001P/01-android-identity.md  PROJECT-003B 身份降级 + 真机 3 个缺陷
framework/docs/PROJECT-001P/02-f2-fix.md            F-2 复核（3.14 零差异 / 3.11 14 个空 pattern）
framework/docs/PROJECT-001P/03-cr-016.md            CR-016 W11（5 变异 + 1 反向检验）
framework/docs/PROJECT-001P/04-r21-class13.md       R-21 第 13 类登记与「不加守卫」决策
framework/docs/PROJECT-001P/05-intermittent.md       容器 --reproduce 3：888 次求值仍未复现
framework/docs/PROJECT-001P/06-ci-summary.md        ci-entry 摘要 SUBKILL/TIMEOUT
framework/docs/PROJECT-001P/07-gate-delta.md        门禁扩展（未新增规则）
framework/docs/PROJECT-001P/08-risk-and-gates.md    R-21 13 类 / R-36,R-38 仍 OPEN / 未做清单
app/androidApp/src/AndroidIdentityProvider.kt       三级身份来源 + 降级
app/frontend-core/src/IdentityPolicy.kt             纯 JVM 降级决策
tools/gate/verify-w11.py                            W11 负向验证（可独立运行）

--- PROJECT-001O 配套文档 ---
framework/docs/PROJECT-001O/01-commit-safety.md   R-21 第12类守卫（8场景/7变异 + 端到端复刻事故）
framework/docs/PROJECT-001O/02-subkill.md         eval_rule SUBKILL/TIMEOUT 分类（5用例/2变异）
framework/docs/PROJECT-001O/03-intermittent.md     --reproduce 5：1480 次求值，未复现（未定位≠已修复）
framework/docs/PROJECT-001O/04-doc-sync.md        INDEX / ci-README / LEGAL-R07 同步 + R-30 复核
framework/docs/PROJECT-001O/05-gate-delta.md      门禁扩展（CR-015，规则 291->296）
framework/docs/PROJECT-001O/06-risk-and-gates.md  R-21 12类已守卫 / R-36,R-38 仍 OPEN / 未做清单
tools/gate/checks/commit-safety.sh               提交守卫（比索引 + 注入锁）
tools/gate/checks/commit-safety-selftest.sh      8 个行为场景（沙箱真跑 git）
tools/gate/checks/subkill-classification-test.py 子进程分类负向用例（沙箱真跑 runner.py 桩）
tools/ci/git-hooks/pre-commit                   本仓库 pre-commit hook 源

--- PROJECT-001N 配套文档 ---
framework/docs/PROJECT-001N/01-session-core-sink.md   会话核心下沉（1143 行零逻辑改动）+ 提交事故
framework/docs/PROJECT-001N/02-container-stage4-fix.md 容器阶段 4 修复（server mavenLocal）-> 容器 EXIT=0
framework/docs/PROJECT-001N/03-ah9.md                 CR-014 AH9（R-39 覆盖 4/4）
framework/docs/PROJECT-001N/04-timeout-note.md         gates.yml timeout 注释依据 3m03s->9m38s
framework/docs/PROJECT-001N/05-intermittent.md         间歇性 288/291：未复现、未定位
framework/docs/PROJECT-001N/06-gate-delta.md           门禁扩展（292 断言）
framework/docs/PROJECT-001N/07-risk-and-gates.md       R-21 增至 12 类 / 覆盖 4/4
core-session/module.yaml                              会话核心模块（jvm + android，不含 wasmJs）

--- PROJECT-001M 配套文档 ---
framework/docs/PROJECT-001M/01-session-integration.md   PROJECT-002B：SessionCoordinator + 触发路径 + 真机
framework/docs/PROJECT-001M/02-ci-android-closure.md    Android 闭包烤镜像（四个外部依赖 + 阶段4停滞）
framework/docs/PROJECT-001M/03-cr-013.md                CR-013：G11-150 + AH7 + AH8 + 双签
framework/docs/PROJECT-001M/04-gate-delta.md             门禁扩展（291 断言）
framework/docs/PROJECT-001M/05-risk-and-gates.md         风险与门禁刷新
app/androidApp/src/SessionCoordinator.kt                会话建立触发（真实用户操作）
tools/ci/prefetch-android.sh                           Maven 闭包 + Android SDK 平台打包
tools/gate/checks/glob-coverage.sh                     新增（G11-150 守卫）

--- PROJECT-001L 配套文档 ---
framework/docs/PROJECT-001L/01-f1-ratification.md   F-1 追认（不开 CR-013 的理由 + SEC 签署缺口）
framework/docs/PROJECT-001L/02-f2-fix.md            F-2 glob 修复（47 pattern 零差异 + 负向验证）
framework/docs/PROJECT-001L/03-gates-timeout.md     timeout 90 + CI 无法构建 Android
framework/docs/PROJECT-001L/04-service-bridge.md    服务桥接（含"无合法触发源"完整论证）
framework/docs/PROJECT-001L/05-procurement.md       设备采购需求（3 候选 + 验收 checklist）
framework/docs/PROJECT-001L/06-gate-delta.md         门禁扩展（0 新规则 + 2 个未补缺口）
framework/docs/PROJECT-001L/07-risk-and-gates.md    风险与门禁刷新
tools/gate/verify-glob-fix.py                      glob 修复逐 pattern 等价性验证器
app/androidApp/src/HostSessionBridge.kt            会话状态 -> 前台服务启停桥接

--- PROJECT-001K 配套文档 ---
framework/docs/PROJECT-001K/01-mirror-probe.md            国内 Maven 镜像探测（3/4 家 14/14 + 字节互证）
framework/docs/PROJECT-001K/02-r31-local-build.md         R-31 编译闭环：堵点重新定位 + 11 个外壳缺陷
framework/docs/PROJECT-001K/03-device-verification.md     真机：APK 装 OnePlus 5T 不崩溃；API 29 测不了 R-36
framework/docs/PROJECT-001K/04-docker-runner.md           docker runner（exit 0 / 2.15 GB / 14m35s）
framework/docs/PROJECT-001K/05-ci-entry-delta.md          ci-entry 阶段 4（已启用 + 验证 EXIT=0）
framework/docs/PROJECT-001K/06-gate-delta.md              门禁增量（0 新规则 + F-1 已修 + F-2 待授权）
framework/docs/PROJECT-001K/07-risk-and-gates.md          R-21 增至 11 类 / 门禁清单
framework/docs/PROJECT-001K/scripts/probe-mirror-coverage.sh    镜像覆盖率探测
framework/docs/PROJECT-001K/scripts/probe-mirror-integrity.sh  三家镜像字节一致性
tools/ci/Dockerfile                                   CI 镜像（基镜像 python:3.13-slim-bookworm）
tools/ci/docker-compose.yml                           编排
tools/ci/README.md                                    镜像/工具链/网络/注册步骤
tools/ci/prepare-net.sh                               /etc/hosts 阻断项（不用 JDK hosts 文件）
tools/ci/fetch-tools.sh                               暂存 protoc/buf/Gradle（版本精确匹配）
tools/ci/fetch-google-maven.py                        从 dl.google.com 预取构件闭包
tools/ci/gradle-init-mirrors.gradle                   Gradle init 脚本（镜像追加式）

--- PROJECT-001I 配套文档 ---
framework/docs/PROJECT-001I/01-r36-closure.md              R-36 androidApp 单 oracle
framework/docs/PROJECT-001I/02-r37-structured-output.md     R-37 结构化输出与掏空检测
framework/docs/PROJECT-001I/03-g11-140-extension.md        G11-140 三层边界扩展
framework/docs/PROJECT-001I/04-pairwise-matrix.md           规则相互作用检查
framework/docs/PROJECT-001I/pairwise-report.md              pairwise 结果
framework/docs/PROJECT-001I/baseline-scripts.txt            改造等价性基线
tools/gate/pairwise-matrix.py                               规则相互作用检查器
tools/gate/script-equivalence.py                            检查脚本等价性验证器
tools/gate/checks/_result.sh                                GATE_CHECK_RESULT 输出
tools/gate/checks/_engine_scan.py                           层 1b 静态守卫扫描

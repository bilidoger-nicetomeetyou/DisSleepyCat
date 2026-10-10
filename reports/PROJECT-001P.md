# PROJECT-001P —— Android 身份降级实现与三项守卫补强

> 角色：ARCH　日期：2026-10-10　状态：**部分闭环**（R-36/R-38 阻塞 ④ 部分解除，仍 OPEN）
> 前置：PROJECT-001O（R-21 第 12 类已守卫、SUBKILL 分类、296 规则全绿、宿主与容器一致、R-30 已实测满足）

---

## 0. 执行摘要

四项授权全部执行。三项工程债全部处理，其中 F-2 那项挖出一个此前没人知道的缺口。

| 项 | 结果 |
|---|---|
| **A：PROJECT-003B Android 身份降级** | ✅ 完成 + **真机验证通过**。`node_id` 跨 3 次重启稳定；R-36/R-38 阻塞 ④ **部分解除** |
| **B：F-2 修复** | ✅ 001L 已落地，本阶段复核验证（3.14 零差异 / 3.11 量化） |
| **C：CR-016 `--assert-no-empty` 纳入门禁** | ✅ 落地，**但结论是「不需要新规则」**，改为补 W11 结构守卫 |
| **D：R-21 第 13 类登记** | ✅ 已登记，**决策：不加机械守卫**（理由见 D） |
| **E：容器 `--reproduce 3`** | ❌ **仍未复现**（888 次求值，原始环境） |
| **F：`ci-entry` SUBKILL 摘要** | ✅ 落地（并发现数据源**根本不存在**） |

### 0.1 三件最该记住的事

**① 真机首跑抓到三个我自己写的真实缺陷 —— 全部源于「异常被吞或被顶掉」。**

| # | 缺陷 | 后果 |
|---|---|---|
| 1 | `setDigests("SHA256")` —— Keystore 要的是 `"SHA-256"` | 两条路径**都失败** → **静默**退回软件密钥，`node_id` 每次重启都变 |
| 2 | `runCatching{}.getOrNull()` 把根因吃掉 | 日志只剩**我自己抛的** `IllegalStateException`，根因被自己顶掉 |
| 3 | `requireP256` **冲出** `obtain()` | `Application.onCreate` **FATAL**，进程起不来 |

第 3 个是负向验证逼出来的：把场宽改成 384，app 直接崩。
它的 KDoc 承诺「永不抛出」—— 承诺与实现不符，而**只有真注入破坏才会发现**。

> 三条同源：**失败不可见**。
> 这正是「可观测的降级」比「优雅的降级」更重要的原因。

**② F-2 的修复没人看守 —— 删掉它，门禁照样全绿。**

实测：删掉 `rel_files()` 的补齐行，跑门禁 →

```
末位 /** 的 pattern: 14 个，命中 0 个文件的: 0
PASS: 谓词 glob 覆盖正常
```

因为 Python 3.13 起 `**` 本身含文件，而 **CI 镜像正是 3.13**。
G1 是行为检查，对这条退化**恰好不敏感**。

⇒ CR-016 的 W11 从**结构侧**补上。而 W11 又撞上 **R-39 家族第四次收紧**：
`runner.py` 的 docstring 里**原文写着**那行 glob，naive grep 会被注释满足。

**③ `--assert-no-empty` 已经在门禁里了 —— 命令的前提「若尚未存在」不成立。**

`glob-coverage.sh` + `G11-150`（001L）做的正是这件事。
本阶段**没有重复它**，只补它够不着的方向。

---

## A. PROJECT-003B：Android 身份降级

完整报告：`framework/docs/PROJECT-001P/01-android-identity.md`

### A1 现状

`core-session` 的 `DeviceIdentity` 已提供**全部**所需
（`deriveNodeId` / `maySignAccountLevel` / `createSoftwareIdentity` /
`VirtualIpDeriver.derive`）⇒ **003B 主要是接线，不是重写**。

能力边界的关键分界：**能*声明* StrongBox（API 28+）≠ 能*核验*（API 31+）**。

### A2/A3/A4 设计与实现

```
新增  app/frontend-core/src/IdentityPolicy.kt       三级枚举 + 决策
新增  app/frontend-core/test/IdentityPolicyTest.kt  9 个决策表测试
新增  app/androidApp/src/AndroidIdentityProvider.kt 三级来源 + 降级
修改  app/androidApp/src/DisSleepyCatApplication.kt 接线
修改  app/androidApp/src/SessionCoordinator.kt     真实 nodeId + 真实 virtualIp
修改  core-session/.../SecurityCore.kt              新增 keystoreBacked() 工厂
```

三档：`STRONGBOX` / `KEYSTORE_UNVERIFIED` / `SOFTWARE_FALLBACK`。
`degraded = !hasStrongBox`；`maySignAccountLevel` 仅 `STRONGBOX` 为 true。

**为什么不提供 `mayEstablishSession()`**：它对三档一律为 true，
写成忽略参数的函数是**假装有判定** —— 比不写更糟。

**两处实质变化**：
① 删掉 `VIRTUAL_IP_PLACEHOLDER`，改用 `VirtualIpDeriver.derive(peerNodeId)`；
② 早退理由从「我们没有身份」变成「没有对等方」。

### A5 测试：58 → **67**（+9）

含一条**被我自己删掉的空断言**：
`assertTrue(a in IdentityAssurance.entries)` 恒为真 ——
本项目已为「看起来写对了但什么都拦不住」付过三次代价（001M AH7×2、001N AH9、001O M4/M5/M7）。

### A6 真机（OnePlus 5T / API 29）

```
Success
I DscIdentity: nodeId=dsn:e6bd63f675a27e3b12cb5e4759a9f16a
                virtualIpv4=10.144.144.83 source=android-keystore
                assurance=KEYSTORE_UNVERIFIED degraded=true maySignAccountLevel=false
```

| 项 | 结果 |
|---|---|
| 走 Android Keystore | ✅ `android-keystore` |
| 明确标记 degraded | ✅ `true` |
| 不可账户级签署 | ✅ `false` |
| `virtualIpv4` 在冻结网段 | ✅ `10.144.144.83` |
| FATAL | **0** |
| **`node_id` 跨 3 次重启稳定** | ✅ 三次**完全相同** |

**`hostSessionState` 仍是 `UNKNOWN`** —— 原因不再是「身份拿不到」，
而是「没有可寻址的对等方」（PROJECT-004）+ `PendingChannelFactory` 显式抛。
A6 的条件句（nodeId 已派生 / virtualIpv4 已计算 / 日志显示降级）**三项全达成**。

### A7 R-36 / R-38

| # | 阻塞 | 001O | **001P** |
|---|---|---|---|
| ① | API 34 设备 | OPEN | 未变 |
| ④ | `node_id` | OPEN | ✅ **部分解除** |
| ⑤ | `SessionStateMachine` | 已关闭 | 保持 |

④ 未解除的部分：**attestation 链验证、StrongBox 路径、API≥31 核验、mTLS 通道**。
**R-36/R-38 仍 OPEN**（约束 19）。

---

## B. F-2 修复复核

完整报告：`framework/docs/PROJECT-001P/02-f2-fix.md`

**001L 已落地，本阶段只需复核。**

| 环境 | 结果 |
|---|---|
| 宿主 3.14 | 48 pattern / 527 文件 / before == after → **严格 no-op** |
| **真机 Python 3.11.17** | 修复前 **14 个 `/**` 命中 0 个**，修复后 0 个、527 文件<br>（`proto/**: 0→12`、`server/**: 0→29`、`tools/**: 0→102`） |

**296 条矩阵不受影响**（未改动 `rel_files()`）。
副产品：发现了 C 节那个缺口。

---

## C. CR-016 / W11

完整报告：`framework/docs/PROJECT-001P/03-cr-016.md`

**归属裁决：GATE-11**，挂既有 `_engine_scan.py`、由既有 `G11-140` 调用，
**未新增规则**（约束 25）。

### C3/C4：5 变异 + 1 反向检验全中

N1 删 `runner.py` 补齐行 / N2 删 `glob-coverage.sh` 补齐行 /
N3 **降级为注释** / N4 两处都删 / N5 保留赋值形态换 pattern /
**反向**：只留 docstring 删代码行 → **正确报失败**。

**R-39 家族第四次收紧**：

| 阶段 | 假守卫形态 | 修法 |
|---|---|---|
| 001M AH7 ① | grep 标识符，实参仍匹配 | 匹配声明 |
| 001M AH7 ② | grep 类型名，KDoc 引用仍匹配 | 匹配调用形态 |
| 001N AH9 ③ | 子串匹配，`if (false) x = …` 仍匹配 | 锚定行首 |
| **001P W11** | **docstring 仍匹配** | **锚定赋值语句形态** |

### ⚠ 一条**无效变异**被 harness 自己抓出来

N5 初版用 `'ROOT.glob(pattern + "/*")'` 作锚点，`replace(...,1)` 命中的是
**docstring**，代码行根本没改，W11 正确地没报，harness 却判「漏过」。

若不是 harness 里「先断言锚点命中 + 输出差异行数 + 0 直接判无效」，
这会变成一次**假的负向验证**。已修正为整条代码行作锚点。

### C5 FROZEN-CHANGE

CHANGELOG CR-016 + ARCH-015/SEC-015 双签 + refresh-lock（57 条目）+ `gate.sh` 全绿。

---

## D. R-21 第 13 类

完整报告：`framework/docs/PROJECT-001P/04-r21-class13.md`

**形态**：`_parse_check_result` 取**最后一条** ⇒ 薄封装多发的那条
会盖掉内层被钉住的断言集。
**处置**：不封装，拆两个单一职责脚本（001O 已做）。
**决策：不加守卫** —— ① 后果已被 `expect_assertions`（在**已冻结**的规则文件里）
机械拦住；②「用了封装」本身不是缺陷形态；③ 约束 25。

**代价如实记录**：`expect_assertions` 只在退出码 0 时比对，
非 0 时跳过 —— R-37 既有语义，本次不扩大。

---

## E. 容器 `--reproduce 3` —— **仍未复现**

完整报告：`framework/docs/PROJECT-001P/05-intermittent.md`

001O 自陈「复现设计有缺陷」（宿主无限额 ≠ 容器 8g 限额）。本阶段补上那一格：

```
逐规则注入矩阵: 总 296 条   被捕获 296   未通过 0
状态分布        CAUGHT=296
跨轮一致性（3 轮）  296 条规则在 3 轮中结果完全一致（无间歇性）
```

001M 当时失败的三条（`G04-001/002/009`）**每轮都是 CAUGHT**。

| 阶段 | 环境 | 求值 | SUBKILL | TIMEOUT | 分歧 |
|---|---|---|---|---|---|
| 001O | 宿主 | 1480 | 0 | 0 | 0 |
| **001P** | **容器 8g** | **888** | **0** | **0** | **0** |
| 合计 | | **2368** | **0** | **0** | **0** |

**未复现 ≠ 已修复。** 下一步最可能复现的路径是**主动降压**
（`--memory=4g` / `--cpus=1`）—— 正常配置下跑，压不出来。

---

## F. `ci-entry` SUBKILL 摘要

完整报告：`framework/docs/PROJECT-001P/06-ci-summary.md`

```
==============================================
 GATES PASS  (无豁免 / 无软失败通道)
 SUBKILL=0  TIMEOUT=0   <- 子进程被信号杀/超时的次数
==============================================
```

### ⚠ 实施中发现：数据源**根本不存在**

第一版写完后检查数据源，发现 `self-test.sh` 跑注入矩阵时
**没有 `--json`** ⇒ 摘要永远读到「文件不存在」⇒ 永远显示 0。

> 一个永远显示「正常」却没接数据源的指示灯，**比没有更糟**。

修：先让 `self-test.sh` 落盘，再让摘要读它。
并把「**没跑**」与「跑了且是 0」分开说（前者报 `n/a`）——
报 0 会让人以为检查过了（R-21 第 6 类）。

**F3：退出码语义完全未变** —— 摘要全在末尾、所有 `exit` 之后。

---

## G. 门禁扩展

完整报告：`framework/docs/PROJECT-001P/07-gate-delta.md`

**只 CR-016 一条，且未新增规则。**

| 指标 | 001O | **001P** |
|---|---|---|
| 门禁组数 / 规则数 | 12 / 296 | **12 / 296** |
| 新增检查点 | 9 | **1**（W11） |
| `G11-140` 断言 | 17 | **18** |
| 负向验证 | 9 | **+6** |
| **Kotlin 测试** | 251 | **260**（193 + **67**） |
| `freeze.lock` | 57 | **57** |
| FROZEN-CHANGE | CR-015 | **CR-016** |

**宿主 vs 容器**：12/12 · 296/296 · 54/0 · 260/260 · Build successful ·
宿主 **11m51s** / 容器 exit 0。

明确「不加规则」的 6 处见 `07` §5。

---

## H. 治理项

| 项 | 结论 |
|---|---|
| **H1 R-21** | **12 → 13 类**；第 12 类已守卫（001O），第 13 类已登记、刻意不加守卫 |
| **H2 R-29** | **未擅自实现** BN256；软件回退是 EC P-256 且只在进程堆内，**不涉及 Shamir** |
| **H3 R-31** | 已闭环，不重开 |
| **H4 R-33** | 厂商迁移残余面**重申**，未改动 |
| **H5 R-36 / R-38** | **仍 OPEN**；④ **部分解除**（nodeId 可派生且跨重启稳定） |
| **H6 R-37** | 已闭环，不重开 |
| **H7 R-39** | **4/4 覆盖保持**；家族又抓 1 次（`G05-040` 命中我写的命名实参） |
| **H8 SEC 计数器** | 路径确认，**不伪造**，PENDING |
| **H9 法务** | 仍 **SUBMITTED 0/12** |

### H7 值得单记：R-39 的第三类命中

`G05-040`（禁止 `private[-_]?key` 出现在 `app/**`）命中了我写的
`privateKey = null,` —— 一个**命名实参**。

选择：**改调用点，不改规则**。
规则是冻结的，而它的本意是「前端不得持有密钥材料」，
构造一个 Keystore 支撑的身份恰恰是**不持有**。
⇒ 把这个事实搬进 `core-session` 的 `DeviceIdentity.keystoreBacked()`。

---

## 报告文件清单

```
reports/PROJECT-001P.md                              ★ 本文件
reports/INDEX.md                                      已更新

framework/docs/PROJECT-001P/01-android-identity.md    A  身份降级 + 真机 3 个缺陷
framework/docs/PROJECT-001P/02-f2-fix.md             B  F-2 复核
framework/docs/PROJECT-001P/03-cr-016.md             C  CR-016 W11
framework/docs/PROJECT-001P/04-r21-class13.md        D  R-21 第 13 类
framework/docs/PROJECT-001P/05-intermittent.md        E  容器 --reproduce 3
framework/docs/PROJECT-001P/06-ci-summary.md         F  SUBKILL 摘要
framework/docs/PROJECT-001P/07-gate-delta.md         G  门禁扩展
framework/docs/PROJECT-001P/08-risk-and-gates.md      H/J 风险与治理

app/androidApp/src/AndroidIdentityProvider.kt         新增
app/frontend-core/src/IdentityPolicy.kt               新增
app/frontend-core/test/IdentityPolicyTest.kt          新增（9 测试）
app/androidApp/src/DisSleepyCatApplication.kt         接线
app/androidApp/src/SessionCoordinator.kt              真实 IP；删占位常量
core-session/.../SecurityCore.kt                      +DeviceIdentity.keystoreBacked()

tools/gate/checks/_engine_scan.py                     +W11
tools/gate/checks/gate-engine-integrity.sh            +L3_W11
tools/gate/verify-w11.py                              新增（可独立运行）
tools/gate/rules/GATE-11.yaml                         G11-140 断言 17->18
tools/gate/self-test.sh                               落盘矩阵 JSON
tools/gate/ci-entry.sh                                摘要 SUBKILL/TIMEOUT
framework/freeze/CHANGELOG-frozen.md                 +CR-016
framework/freeze/freeze.lock                          CR-016 哈希刷新
```

---

## 下一步建议（按性价比）

| # | 事项 | 理由 |
|---|---|---|
| 1 | **采购 API ≥34 + StrongBox** | R-36 ①；也是 ④ 剩余部分（attestation / StrongBox / API≥31 核验）的前提。周期最长，应与 ③ 并行 |
| 2 | **PROJECT-002：mTLS 通道** | `PendingChannelFactory` 至今显式抛；这是 `hostSessionState` 变非 `UNKNOWN` 的**最后一道** |
| 3 | **PROJECT-004：对端能力注册** | 现在缺的正是「对端是谁」 |
| 4 | **容器降压复现**（`--memory=4g` / `--cpus=1`） | 正常配置下压不出来；主动降压最可能复现 001M 的间歇性 |
| 5 | 把 `identity` 写进 `capability` 声明 | 需契约侧确认 `degraded` 字段语义（PROJECT-004） |
| 6 | 推远端 + 注册 runner；法务催办 | 仍 0/12 |

---

## 未做的事（明确声明）

1. **未实现 attestation 链验证**（需真实 TEE 样本）
2. **未实现 StrongBox 路径**（设备不支持）
3. **未实现 mTLS 通道**（PROJECT-002）
4. **未做设备间 `node_id` 对拍**（PROJECT-004）
5. **未把 identity 写进 capability 声明**（PROJECT-004）
6. **间歇性 288/291 未复现、未定位**（2368 次求值 0 异常；未复现 ≠ 已修复）
7. **未在容器降压配置下复现**
8. **未把 `tools/gate/checks/` 纳入冻结区**（架构决策）
9. **未改 `chk_run_script` 的比对口径**
10. **未采购设备** ⇒ R-36 ① 仍阻塞
11. **未推远端 / 未注册 runner**
12. **未伪造 SEC 计数器签名**（PENDING）
13. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29）
14. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
15. **未提供任何调试后门**（固定 alias 是 ADR-003 必要条件，非开关）
16. **未在注释出现 denylist 字面量**（R-32，已过 296 条断言）
17. **未用过宽 `.gitignore` 通配**（R-34，本阶段未改 `.gitignore`）
18. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（**未新增任何规则**）
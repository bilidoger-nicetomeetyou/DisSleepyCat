# PROJECT-001N —— 会话核心下沉与容器自洽收口

> 角色：ARCH　日期：2026-10-10　状态：**主体闭环**（阻塞 ⑤ 关闭；①②④ 仍依赖硬件）
> 前置：PROJECT-001M（容器阶段 1–3 全过；阶段 4 停滞根因已定位）

---

## 0. 执行摘要

本阶段三项授权全部执行，两项取得超出预期的结果，一项引出一次严重事故。

| 项 | 结果 |
|---|---|
| **会话核心下沉**（PROJECT-002C） | ✅ 完成。3 文件 1143 行，**零逻辑改动**，server 193/193，androidApp 编译 |
| **容器阶段 4 停滞修复** | ✅ **容器 `ci-entry.sh --with-self` EXIT=0** —— 宿主与容器首次结论一致 |
| **AH9 / CR-014** | ✅ 落地，R-39 覆盖 **3/4 → 4/4**，5 个注入用例全命中 |
| **gates.yml timeout** | ✅ 注释依据 3m03s → **9m38s**，值保持 90 |
| **间歇性 288/291** | ⏸️ **未复现、未定位**（非"已修复"） |

### 0.1 三件最重要的事

**① 容器与宿主首次结论一致。**

容器内 `ci-entry.sh --with-self` **EXIT=0**：

```
阶段 1/4 门禁全量            ALL GATES PASS（12/12）
阶段 2/4 注入式自检          291/291；自检 54/0
阶段 3/4 R-10 预言机         27 条语义断言
阶段 4/4 Kotlin vs Python    server 193/193
阶段 4/4 前端决策内核          frontend-core 58/58
阶段 4/4 Android 外壳编译     Build successful
GATES PASS (无豁免 / 无软失败通道)
```

这收口了 PROJECT-001K 以来七轮容器实测的最后一项：
**`server/module.yaml` 未声明 `mavenLocal`**。
（001M 识别的五个外部依赖里，唯一纯工程的那条。）

**② 一次严重事故：我在注入运行期间提交，把变异写进了冻结文件。**

后台 `ci-entry.sh --with-self` 跑注入矩阵时执行了 `git add -A && git commit`，
G04 的注入变异（`default_allowed: true`）被提交进
`network/easytier/easytier.frozen.params.yaml` —— 一个**冻结文件**。

被三处独立机制分别抓到（G03 摘要 / G04 语义 / G12 哈希）。
已从上一提交取回并逐文件复核其余 23 个文件无残留。

**教训**：`REPO_MUTATION` 锁防**并发**，不防「宿主在跑注入时提交」。
与 R-21 第 8 类同族但后果更重 —— 那次污染缓存，这次进历史。
**已登记为 R-21 第 12 类。**

**③ AH9 的假守卫本阶段第三次要求收紧。**

注入 ③「`if (false) sessionCoordinator = …`」第一版**未命中** ——
子串在死分支里仍然匹配。改为锚定行首 `^\s+` 后才生效。

同家族三次：

| 阶段 | 假守卫形态 | 修法 |
|---|---|---|
| 001M AH7 ① | grep 标识符，实参仍匹配 | 匹配声明 |
| 001M AH7 ② | grep 类型名，KDoc 引用仍匹配 | 匹配调用形态 |
| **001N AH9 ③** | 子串匹配，`if (false) x = …` 仍匹配 | **锚定行首** |

**一条「看起来写对了」的守卫，在没人真正注入破坏它之前，
无法知道它守的是什么。**

---

## A. PROJECT-002C：会话核心下沉

完整报告：`framework/docs/PROJECT-001N/01-session-core-sink.md`

### A1 依赖图

3 个文件 / **1143 行**：

```
session/SessionStateMachine.kt (275)  ──► framework.Err / HandshakeRejected
framework/Handshake.kt        (400)   ──► identity.ChannelBinding / DeviceIdentity
identity/SecurityCore.kt      (468)   ──► java.security.* / javax.crypto.*
```

`SecurityCore.kt` 是**依赖驱动**必须一起搬的 ——
所以「只搬 session/**」不可行。

### A2 源码集方案被实测否决

`core/src/jvmMain/kotlin/`、`core/src/jvmMain/`、`core/src/jvm/`
三种布局**全部**在 `core:compileWasmJs` 报 `unresolved reference 'java'`。

**根因**：amper 0.13.0 把 `src/**` 全树对每个已声明平台编译，
**没有源码集逃生口**（本仓库此前从未用过源码集拆分，无先例可循）。

**最终方案**：独立模块 `core-session`（`platforms: [jvm, android]`，不含 wasmJs）
⇒ 那些文件**根本不会被 wasmJs 编译**，`core` 的 wasmJs 目标一行未动。

验证：`core`（含 wasmJs）✅ `core-session` ✅ 均 `Build successful`。

### A3/A4 语义保全 —— 零逻辑改动

| 文件 | 总差异行 | package/import | 全限定名 | **其它** |
|---|---|---|---|---|
| `SessionStateMachine.kt` | 12 | 5 | 6 | **0** |
| `Handshake.kt` | 6 | 3 | 2 | **0** |
| `SecurityCore.kt` | 2 | 2 | 0 | **0** |

⇒ **零逻辑改动。** 冻结语义逐条比对：6 态 wireName、相变表、
7 个拒绝码编号全部一致。

`server` 的 **193 个测试全部原样通过**（测试留在 `server/test/`，
搬走只会让 `kotlin test -m server` 失去覆盖）。

### A5 集成与真机

`androidApp` ✅ 编译。`SessionCoordinator` **现在真的调用冻结相变表**
（`UNKNOWN → NEGOTIATING → ACTIVE`），状态映射用穷尽 `when`
（新增态会编译失败，不会静默落 `UNKNOWN`）。

真机（OnePlus 5T / API 29）：

```
D HostSessionBridge: sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
I DisSleepyCatApp: 会话暂不可用，保持降级运行（状态仍为 UNKNOWN）:
    本节点身份尚未派生（node_id 归 PROJECT-003 TEE），暂无可寻址对等方
进程存活   FATAL 数: 0
```

### A6 状态

| 阻塞 | 001M | **001N** |
|---|---|---|
| ① API 34 设备物理限制 | OPEN | **未变**，需采购 |
| ④ `node_id` 归 PROJECT-003 TEE | OPEN | **未变**，需 StrongBox |
| ⑤ `SessionStateMachine` 不可被消费 | OPEN | ✅ **已关闭** |

**R-36 / R-38 仍 OPEN。** ⑤ 是 001M 两条中唯一不依赖硬件的，现已关闭；
「服务真的启动」**只差 ④**。未声称闭环（约束 19）。

---

## B. 容器阶段 4 停滞修复

完整报告：`framework/docs/PROJECT-001N/02-container-stage4-fix.md`

**根因**：`server/module.yaml` 未声明 `repositories: [mavenLocal]`。
宿主能过是因为有 amper 自己的 `~/.cache/JetBrains/Kotlin/.m2.cache`；
容器是干净环境，只有 `~/.m2/repository`。

**修复**：`server/module.yaml` 与 `app/webApp/module.yaml` 各加
`repositories: [mavenLocal]`（追加，约束 30 满足）。

**验证**：容器内 `ci-entry.sh --with-self` **EXIT=0**，宿主与容器
**完全一致**（291/291、54/0、251 测试、Android 编译通过）。

### ⚠ 一次镜像陈旧事故

修复后第一次容器跑仍失败（`G12-040` 冻结文件被改动）——
因为镜像是在**被污染的那个提交**上构建的，我还原了文件却没重建镜像。

**教训**：**修了冻结文件必须重建镜像。** 镜像里的 `/opt/dsc` 与
`freeze.lock` 的关系和宿主一样刚性。

### 收口的五个外部依赖

| # | 依赖 | 状态 |
|---|---|---|
| ① | Maven 构件 691 坐标（含 androidTest 变体） | ✅ |
| ② | Android SDK 平台 | ✅ |
| ③ | SDK 工具链 | ✅ |
| ④ | SDK 许可证（8 KB） | ✅ |
| ⑤ | **`server` 未声明 `mavenLocal`** | ✅ **本阶段** |

---

## C. CR-014 / AH9

完整报告：`framework/docs/PROJECT-001N/03-ah9.md`

**缺口**：`DisSleepyCatApplication.kt` 无守卫，而其失效形态是
「编译过但行为静默退化」—— 删掉 `attemptSession(` 会让
「hostSessionState 恒为 UNKNOWN」静默回归。

**检查点** `AH9_application_members`：2 个字段声明 + 2 个赋值（锚定行首）
+ `attemptSession(` 调用 + `onSessionStateChanged` + `bridge?.sync(`。

**5 个注入用例全部命中**（含 ③ 死分支藏赋值、④ KDoc 引用不算命中）。

FROZEN-CHANGE：CHANGELOG CR-014 + ARCH-013/SEC-013 双签 +
`refresh-lock.sh` + `gate.sh` **ALL GATES PASS**。
宿主 `ci-entry.sh --with-self` **EXIT=0**。

断言 **291 → 292**；R-39 覆盖 **3/4 → 4/4**。

---

## D. gates.yml timeout

`timeout-minutes` **保持 90**；注释依据 3m03s → **9m38s**
（增长主因：G11-150 每次注入解析 47 pattern、AH9、矩阵 290→291）。
YAML 合法，契约干净。

---

## E. 间歇性 288/291 —— **未复现、未定位**

单次容器跑约 40 分钟，5 次连续复跑超时预算。已有证据：
**同镜像两次结果不同**（288/291 与 291/291），detail 为空
⇒ 子进程被信号杀，不是超时异常。

一个看似很真的假设（875 MB tarball 导致 G04 超时）被**实测否证**
（G04 全量仅 34 s，limit 600 s），且按它改 `.dockerignore` 会让构建失败。

**明确声明：未定位 ≠ 已修复。**
未做的守卫：让 `eval_rule` 区分「子进程被信号杀」与「正常非零退出」。

---

## F. 门禁扩展

**只 CR-014 一项（AH9）**，未新增 GATE 规则，只扩 `G05-072` 的
`expect_assertions`（7 → 8 项）。

| 指标 | 001M | **001N** |
|---|---|---|
| 门禁 / 规则 / 断言 | 12 / 291 / 291 | **12 / 291 / 292** |
| 逐规则注入矩阵 | 291/291 | **291/291** |
| 自检 | 54/0 | **54/0** |
| Kotlin 测试 | 251 | **251**（193+58） |
| `freeze.lock` | 57 | **57**（CR-014 哈希更新） |
| FROZEN-CHANGE | CR-013 | **CR-014** |

---

## G. 治理项

| 项 | 结论 |
|---|---|
| **G1 R-21** | **11 → 12 类**（新增：宿主在注入运行期间提交） |
| **G2 R-29** | 未擅自实现 BN256 Shamir |
| **G3 R-31** | 已闭环，不重开 |
| **G4 R-33** | 厂商迁移残余面重申，未改动 |
| **G5 R-36** | **仍 OPEN**（阻塞 ①④） |
| **G6 R-37** | 已闭环，不重开 |
| **G7 R-38** | **仍 OPEN**（阻塞 ①④）；R-39 覆盖 **4/4** |
| **G8 SEC 计数器签名** | 路径确认，**不伪造**，PENDING |
| **G9 法务 L-01..L-12** | 仍 SUBMITTED 0/12 |

---

## H. 报告文件清单

```
reports/PROJECT-001N.md                              ★ 本文件
reports/INDEX.md                                      已更新

framework/docs/PROJECT-001N/01-session-core-sink.md   A  会话核心下沉 + 提交事故
framework/docs/PROJECT-001N/02-container-stage4-fix.md B  容器阶段 4 修复
framework/docs/PROJECT-001N/03-ah9.md                 C  CR-014 AH9
framework/docs/PROJECT-001N/04-timeout-note.md        D  timeout 注释
framework/docs/PROJECT-001N/05-intermittent.md        E  间歇性 288/291
framework/docs/PROJECT-001N/06-gate-delta.md          F  门禁扩展
framework/docs/PROJECT-001N/07-risk-and-gates.md       I/G 风险与治理

core-session/module.yaml                              新增：会话核心模块
core-session/src/com/example/dissleepycat/core/{session,framework,identity}/*.kt
                                                       自 server/src 迁入（git 识别为 rename）
server/module.yaml                                    +repositories: [mavenLocal]
app/webApp/module.yaml                                +repositories: [mavenLocal]
app/androidApp/module.yaml                            +//core-session
project.yaml                                          +core-session
app/androidApp/src/SessionCoordinator.kt              接入冻结相变表
tools/gate/checks/android-host-invariants.sh          +AH9
tools/gate/rules/GATE-05.yaml                         expect_assertions 7->8
framework/freeze/CHANGELOG-frozen.md                 +CR-014
framework/freeze/freeze.lock                          CR-014 哈希更新
.github/workflows/gates.yml                           timeout 注释依据更新
```

---

## I. 风险与门禁刷新

见 `07-risk-and-gates.md`。

| 环境 | 门禁 | 注入矩阵 | 自检 | 测试 | Android | 退出码 |
|---|---|---|---|---|---|---|
| 宿主 | 12/12 | **291/291** | **54/0** | **251/251** | ✅ | **0** |
| 容器 | 12/12 | **291/291** | **54/0** | **251/251** | ✅ | **0** |

`freeze.lock` 57 条，CR-014 合法刷新。

---

## 下一步建议（按优先级）

| # | 事项 | 理由 |
|---|---|---|
| 1 | **PROJECT-003：Android mTLS + `node_id` 派生** | R-36/R-38 的**唯一**剩余阻塞（④）；需 StrongBox |
| 2 | **采购 API ≥34 + StrongBox 设备** | 阻塞 ①④；周期最长，应与 ③ 并行 |
| 3 | **给提交路径加机械守卫** | R-21 第 12 类：防「注入运行期间提交」 |
| 4 | **`eval_rule` 区分信号杀/非零退出** | 让间歇性 288/291 下次能第一眼定性 |
| 5 | 推远端 + 注册 runner | `github.com` 不可达，二进制来源需先解决 |
| 6 | 法务催办 L-01..L-12 | 仍 0/12，阻塞 8b 与 ADR-014 |

---

## 未做的事（明确声明）

1. **`hostSessionState` 仍未非 `UNKNOWN`**；R-36/R-38 **未闭环**（约束 19）
2. **未实现 PROJECT-003**（mTLS / `node_id` / attestation）—— 需 TEE
3. **未定位间歇性 288/291**；未复现 ≠ 已修复
4. **未给提交路径加机械守卫**（R-21 第 12 类）
5. **未给 `eval_rule` 区分「信号杀」与「非零退出」**
6. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29）
   ｜**未持有 `K_framework` 生产值**｜**未配置默认 network-secret**
7. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
8. **未在注释出现 denylist 字面量**（R-32）—— 已过 292 条断言
9. **未用过宽 `.gitignore` 通配**（R-34）—— 本阶段未改 `.gitignore`
10. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（约束 25）
11. **未伪造 SEC 人类计数器签名**
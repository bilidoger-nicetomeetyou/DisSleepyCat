# PROJECT-001N / 07 —— 风险登记册与门禁清单刷新

> 交付物：I / G（I1–I4，G1–G9）

---

## 1. I1：风险登记册

### R-21 —— 11 类，本阶段**新增 1 类（12 类）**

001M 结束时是 11 类。本阶段发生一起真实事故，构成**第 12 类**：

> **⑫ 宿主在注入式自检运行期间执行 `git add -A` / `git commit`，
> 把注入变异写进仓库与历史。**

| 项 | 值 |
|---|---|
| 后果 | G04 的 `default_allowed: true` 被提交进**冻结文件** `network/easytier/easytier.frozen.params.yaml` |
| 发现 | 三处独立机制分别抓到（G03 摘要 / G04 语义 / G12 哈希） |
| 处置 | 从上一提交取回，哈希与 `freeze.lock` 一致；逐文件复核其余 23 个文件无残留 |
| 与第 8 类的区别 | 第 8 类是「两个注入工具并发互相污染缓存」；本类是「提交路径没防注入进行中」—— 后者进**历史**，更重 |

**尚未做的机械守卫**：给提交路径加「仓库无未预期冻结文件漂移」前置检查。

### R-36 / R-38 —— 仍 OPEN，阻塞从三条收敛为两条

| # | 阻塞 | 001M | **001N** |
|---|---|---|---|
| ① | API 29 上 `preflightFor` 短路 → API 34 分支物理不可达 | OPEN | **未变**，需采购 |
| ④ | `node_id` 归 PROJECT-003 TEE | OPEN | **未变**，需 StrongBox |
| ⑤ | `SessionStateMachine` 不可被 androidApp 消费 | OPEN | ✅ **已关闭**（`core-session`） |

`hostSessionState` **仍未**非 `UNKNOWN` —— 因为 `attemptSession` 的
第一道检查就是 `peerNodeId.isEmpty()`，而 `node_id` 来自 TEE。

**G5/G7 结论：均仍 OPEN。** 剩余两条都依赖硬件；
「服务真的启动」现在**只差 ④**。

### R-39 —— AH 覆盖 **3/4 → 4/4**

| 文件 | 001N 前 | **001N 后** |
|---|---|---|
| `ForegroundHostService.kt` | ✅ AH1 | ✅ AH1 |
| `HostSessionBridge.kt` | ✅ AH7 | ✅ AH7 |
| `HostSurface.kt` | ✅ AH8 | ✅ AH8 |
| `DisSleepyCatApplication.kt` | ❌ 无 | ✅ **AH9** |

**G7 结论：R-39 覆盖达 4/4。** 本阶段无新增未覆盖文件。

## 2. I2/I3：门禁清单与 freeze.lock

见 `06-gate-delta.md`。`freeze.lock` **57 条已刷新**（CR-014 合法路径）。

## 3. I4 / G：本阶段未做的事

1. **`hostSessionState` 仍非 `UNKNOWN`**；R-36/R-38 未闭环（约束 19）
2. **未实现 PROJECT-003**（mTLS / `node_id` 派生 / attestation）—— 需 TEE
3. **未定位间歇性 288/291**（`05-intermittent.md`）；未复现，非已修复
4. **未给提交路径加机械守卫**（R-21 第 12 类）
5. **未给 `eval_rule` 区分「子进程被信号杀」与「正常非零退出」**
6. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29）
   ｜**未持有 `K_framework` 生产值**｜**未配置默认 network-secret**
7. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
8. **未在注释出现 denylist 字面量**（R-32）—— 已过 292 条断言
9. **未用过宽 `.gitignore` 通配**（R-34）—— 本阶段未改 `.gitignore`
10. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（约束 25）
11. **未伪造 SEC 人类计数器签名**

## 4. G1–G9 治理项汇总

| 项 | 结论 |
|---|---|
| **G1 R-21** | **11 → 12 类**（新增：宿主在注入运行期间提交） |
| **G2 R-29** | **未擅自实现** BN256 Shamir，保持 OPEN |
| **G3 R-31** | 已闭环，**不重开**（宿主与容器均 Build successful） |
| **G4 R-33** | 厂商迁移残余面**重申**：三通道全排除 + 双保险，由 G05-060 机械化，**未改动** |
| **G5 R-36** | **仍 OPEN**，阻塞 ①④ |
| **G6 R-37** | 已闭环，不重开 |
| **G7 R-38** | **仍 OPEN**，阻塞 ①④；R-39 覆盖 4/4 |
| **G8 SEC 计数器签名** | 路径确认（CR-014 计数器栏），**不伪造**，仍 PENDING |
| **G9 法务 L-01..L-12** | 仍 **SUBMITTED 0/12** |

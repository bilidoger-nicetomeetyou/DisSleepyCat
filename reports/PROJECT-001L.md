# PROJECT-001L —— 阻塞闭环与待决裁决

> 角色：ARCH　日期：2026-10-09　状态：**三个待决项全部裁决；R-36/R-38 仍未闭环**
> 前置：PROJECT-001K（R-31 闭环、docker runner 跑通、ci-entry 阶段 4 启用、R-21 增至 11 类）

---

## 0. 执行摘要

本阶段处理三个待决项，并尝试消除 PROJECT-001K 遗留的两条阻塞。

| 待决项 | 裁决 / 结果 |
|---|---|
| **F-1 追认** | ✅ **正式追认**，不开 CR-013（理由见 A 段），SEC 签署缺口如实登记 |
| **F-2 授权修复** | ✅ **已修复并验证**：宿主 3.14 零差异；3.11 从 85 → **455** 个文件 |
| **gates.yml timeout** | ✅ **45 → 90 分钟**，附三组实测数据与前置诊断步骤 |

| 阻塞 | 001K | **001L** |
|---|---|---|
| ① API 29 设备物理限制 | OPEN | **未变**（采购需求已文档化） |
| ② `ForegroundHostService` 无调用方 | OPEN | ✅ **已修**（桥接已接线，真机日志可观测） |
| ③ **新识别**：无合法触发源 | 未发现 | ❌ **新阻塞**，归属 **PROJECT-002** |

### 0.1 最重要的三件事

**① F-2 修之前，门禁在 Python 3.11 上有 81% 的范围是盲的。**

47 个 pattern 里 14 个末位是 `/**`；在 3.11 上它们**全部命中 0 个文件**，
总命中 85 个（3.14 是 455 个）。7 个门禁的规则作用域整体为空。
它们显示 FAIL 而不是通过，是 R-21 的 fail-closed 守卫在救场 ——
**门禁自己发现了自己的静默失效，但守卫保护的是规则，不是引擎自己。**

**② 修好「服务无调用方」之后暴露出更深的一层：没有任何合法调用方能产生非 `UNKNOWN` 的会话状态。**

试过四条路，全部否决：

| 方案 | 否决理由 |
|---|---|
| `MainActivity` 加"测试用 intent extra" | `MainActivity` 本身 `exported="true"`，任何应用都能发 → **是后门**，违反约束 8 |
| 仅 debug 构建启用的开关 | 约束 8 **明文禁止** |
| `MainActivity.onStart()` 时置 `NEGOTIATING` | 「用户打开了 app」≠「会话已协商」—— **发明会话层逻辑**，违反约束 28 |
| 把服务改 `exported="true"` | 任意应用可启停本应用前台服务，安全不可接受 |

**因此本阶段没有添加任何测试触发。** 这不是「没做完」，是「做不得」——
那个触发源的所有权明确属于 PROJECT-002。

**③ CI 目前无法构建 Android —— 这是本阶段最意外的一条实测。**

`gates.yml` 加上 Android 步骤后，在容器里必然失败：

```
容器内 ~/.m2/repository 坐标数: 0     （镜像未预置）
/etc/hosts 同时阻断 maven.google.com 与 dl.google.com
  => 三个构件来源全断
FAIL: Android 外壳编译失败 -> 阻断合入
GATE EXIT=1
```

阶段 1/2/3 全过（290/290、54/0），失败纯属 runner 前置条件。
这是 fail-closed 按设计工作，但**「代码坏了」与「runner 没配好」仍同为 exit 1** —
诊断步骤缓解了排查成本，没有消除歧义（需退出码契约变更，超本次授权）。

---

## A. F-1 追认

完整报告：`framework/docs/PROJECT-001L/01-f1-ratification.md`

| 项 | 值 |
|---|---|
| 缺陷 | `self-test.sh:224` 硬编码 `/tmp/opencode/der.bak` → 备份失败不查返回值就 `rm` → **入库文件永久消失 → 仍打印 `[ok]`** |
| 变更性质 | 改门禁**脚本**，非门禁**规则**；**未触及 freeze.lock**；断言数仍 290 |
| 是否开 CR-013 | **否**。CR 的语义是「冻结面变更」，本项目无冻结面变更；硬开会让 CHANGELOG 失真、双签无标的 |
| 验证 | 宿主 **290/290 / 54/0**；修复前 289/290 / 53/1，且文件被删 |
| 修法 | `mktemp` + **备份失败就不删** + 备份为空也放弃 + **恢复后验证存在** |

⚠ **已知签署缺口**：ARCH 已签；**SEC 未签**。理由：改动只涉及自检脚本的
备份/恢复路径，与 F-01..F-19 的安全属性无关。
若 SEC 认为「门禁自检完整性」属其范围，本记录应升级为 CR-013 并补签。

R-21 归为**第 9 类**（宿主私有路径写死进入库脚本）。
本质是「验证动作本身是破坏性的，且破坏不影响它的成功判定」。

---

## B. F-2 修复

完整报告：`framework/docs/PROJECT-001L/02-f2-fix.md`

### B1 修法

```python
files = {p for p in ROOT.glob(pattern) if p.is_file()}
if pattern.endswith("/**"):
    files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
return sorted(files)
```

性质：**只补一次查询，不扩大语义。** ≥3.13 上第二次是第一次的子集（并集不变）；
<3.13 上恰好补上第一次漏掉的文件。

### B2 逐 pattern 验证（47 个，从 rules 实解析）

| Python | 修复前 | 修复后 |
|---|---|---|
| **宿主 3.14.4** | 455 个文件 / 0 空 | **455 个文件 / 0 空 —— 零差异 ✅** |
| **容器 3.11.2** | **85 个文件 / 14 个 pattern 全空** | **455 个文件 / 0 空 —— 与 3.14 完全一致 ✅** |

约束 26（宿主 3.14 行为严格不变）**达成**。

### B3 负向验证

```
$ --pattern 'app/**'           (3.11)  修复前 0 个 -> 修复后 44 个
$ --pattern 'framework/docs/**' (3.11)  修复前 0 个 -> 修复后 64 个
$ --pattern 'tools/**'          (3.11)  修复前少 83 个
$ --assert-no-empty            两个版本下 14 个 /** pattern 命中 0 个的均为 0 -> 通过
```

`--assert-no-empty` 在**修复前的 3.11 上必然命中**（14 个全空），
具备「未生效判失败」的能力，满足约束 23。

工具：`tools/gate/verify-glob-fix.py`（新增）。

### B4 门禁回归

| 环境 | 门禁 | 注入矩阵 | 自检 | 退出码 |
|---|---|---|---|---|
| 宿主 | 12/12 失败 0 | 290/290 | 54/0 | **0** |
| 容器 | 12/12 失败 0 | 290/290 | 54/0 | 1（Android 阶段，见 C 段） |

---

## C. gates.yml timeout 裁决

完整报告：`framework/docs/PROJECT-001L/03-gates-timeout.md`

### C1 成本量化

| 环境 | 耗时 |
|---|---|
| 宿主（缓存热，含 Android） | **3m03s** |
| 容器（每次全新，不含 Android） | **14m35s** |
| 容器（全新 + Android 尝试） | **17m30s** |

容器的 14m35s 大头是 Kotlin Toolchain + JDK 25 自举**每次重下**
（`docker run --rm` 无状态）；runner 常驻时这笔只付一次。
所以 **14m35s 是容器口径上界，不是 runner 典型值**。

### C2 裁决：**`timeout-minutes: 90`**

```
实测最坏值 17m30s，Android 冷启动估 20–45 分钟（约 600 坐标 ×
repo1/maven.google(快速失败)/mavenLocal × 4 种校验和）
=> 90 分钟 = 实测最坏值约 5 倍余量，仍在 GitHub 常规范围内
```

**不能调小的理由**：超时与"门禁失败"在 CI 上是同一种红色，
一个总被超时杀掉的 job 会训练团队忽略红灯 —— 比慢更糟。

### C3 落地

```yaml
timeout-minutes: 90
steps:
  - 检出
  - Android 构件闭包可用性（诊断，不设门禁）   # 新增
  - 报告工具链版本
  - 门禁                                        # env 含 JAVA_TOOL_OPTIONS
  - 上传门禁日志
```

契约检查通过：**无** `continue-on-error` / `allow-failure` / `|| true`。

`JAVA_TOOL_OPTIONS` 必须在 **job 步骤**显式设置 ——
runner 的每个 step 是新进程，不继承容器入口的环境变量（001K 实测踩到）。

### C4 ⚠ CI 目前无法构建 Android

三个条件同时成立：`maven.google.com` 与 `dl.google.com` **都**被 hosts
指向回环；容器内 `~/.m2` 为 **0** 个坐标。⇒ 三个构件来源全断。

三条可选修法（均未实施，需授权）：

| 方案 | 代价 |
|---|---|
| **(a) 把 Android 闭包烤进镜像** | +0.8–1.5 GB，**唯一与「无 Google 可达性」前提相容** |
| (b) runner 放行 dl.google.com | 与国内网络前提冲突 |
| (c) 挂载持久卷承载 `~/.m2` | 首跑仍需外网 |

---

## D. ForegroundHostService 调用方补全

完整报告：`framework/docs/PROJECT-001L/04-service-bridge.md`

### D1 现状

`hostSessionState` **只被读、从未被写**，恒 `UNKNOWN`；
`requiresForegroundService(UNKNOWN)` 恒 false → 服务永不自启。
`grep` 确认 `ForegroundHostService` **无任何调用方**。

### D2/D3 设计与实现（三层）

| 层 | 内容 |
|---|---|
| `frontend-core`（纯 JVM） | `HostPolicy.serviceCommand(state, running): ServiceCommand` |
| `androidApp` | `HostSessionBridge`：**只执行命令，不判断** |
| `DisSleepyCatApplication` | 持有桥接 + 把状态变更喂给它 |

```kotlin
fun serviceCommand(state: HostSessionState, running: Boolean): ServiceCommand = when {
    requiresForegroundService(state) && !running -> ServiceCommand.START
    !requiresForegroundService(state) && running -> ServiceCommand.STOP
    else -> ServiceCommand.NONE
}
```

**这不是新业务规则**，只是把既有 `requiresForegroundService` 与
「当前是否在跑」组合成**幂等命令**。换来三件事：

1. 桥接层不需要自己判断 → **不可能绕过** `requiresForegroundService`
2. 「不要重复启停」成为可纯 JVM 测试的决策
3. PROJECT-002 实现后只需喂真实 state，**这里一个字都不用改**

设计取舍（详见 04 报告）：`sync(state)` 而非 `start()/stop()` 两入口；
`serviceRunning` 不查 `dumpsys`；`start()` **不捕获异常**；
`start()` 里**不复制 preflight 判定**（API 34+ 由 Service 内部统一处理）；
sync **不读 passive 做判定**（否则出现两个 oracle）。

### D4 测试（约束 29）

`app/frontend-core` **52 → 57** 个测试，全部通过：

| 测试 | 守什么 |
|---|---|
| `...SourceOfTruthIsRequiresForegroundService` | **单 oracle**：必须由既有函数唯一决定 |
| `testNoStateCanForceStartWhenRequiresForegroundServiceIsFalse` | **约束 28 机械化**：任何状态不得绕过判定强制 START |
| `...ExhaustiveAndIdempotent` | 6 态 × 2 运行状态 = **12 格逐格比对** |
| `testDegradedKeepsForegroundServiceAlive` | 契约 `framework.proto:234` |
| `testRepeatedSyncOfSameStateProducesNoFurtherCommands` | 幂等：5 次 sync 只 1 次 START |

既有 52 个测试**原样通过** —— 证明 `HostPolicy` 语义未改。

编译：`./kotlin build -m androidApp` **exit 0**，APK 45 078 659 B。

### D5 真机验证 —— **部分完成**

已验证 ✅：

```
$ adb -s d5b395cf install -r -t ...apk
Performing Streamed Install
Success

$ adb logcat -d | grep HostSessionBridge
10-09 12:42:20.941 HostSessionBridge: sync state=UNKNOWN passive=UNKNOWN running=false -> NONE
```

证明：`Application.onCreate` 执行、桥接就位、决策链路正确、
服务**正确地没有启动**（fail-closed）。进程无崩溃。

未达成 ❌：「服务真的启动」—— 无合法触发源（见 §0.1②）。

⚠ **刻意没做的事**：没有为了让测试"看起来在工作"而把初始状态伪造成 `ACTIVE`。
`UNKNOWN` 是进程启动时的**真实**状态，服务因此不启动是正确行为。

### R-36 / R-38 状态

- **R-36：仍 OPEN**。阻塞从「双」变为「一（API ≥34 设备）+ 一（PROJECT-002 触发源）」
- **R-38：仍 OPEN**。`checkSelfPermission` 已验证；「服务真的启动」仍缺触发源
- **API 34 降级分支仍物理不可达**（`preflightFor(29,…)` 短路）

---

## E. 设备采购需求

完整报告：`framework/docs/PROJECT-001L/05-procurement.md`

### E1 硬性要求

**H-1 API ≥ 34**（`preflightFor` 短路，物理前提）｜**H-2 StrongBox**（ADR-005 F-01，无替代路径）｜**H-3 bootloader 可解锁**｜**H-4 可 attestation**

数量：**≥1 台**验证 R-36/R-38；**≥4 台**支撑 PROJECT-003/004/016。

### E2 候选机型（3 个，均标注查证状态）

| 机型 | StrongBox | 备注 |
|---|---|---|
| **Pixel 7/7a/8/8a**（Titan M2） | ✅ | **最贴合 ADR-005**，文档工具链最全，作为基准设备 |
| **三星 A54/A55/A34** | ⚠️ **需查证** | 保有量大价低；A 系列部分型号只有普通 Keymaster |
| **小米 13/14** | ⚠️ **需查证** | 国内供货快；解锁需账号与等待期 |

**建议：2 台 Pixel + 2 台国产品牌**（Pixel 作基准，国产品牌覆盖厂商实现差异 —— R-33 的教训）。

附收货验收 checklist（`ro.build.version.sdk` / keymaster / strongbox / fastboot）。

### E3 解锁的卡

R-36 真机验证｜R-38「服务真的启动」｜PROJECT-003 attestation/TEE/凭据轮换｜PROJECT-004 全部实测｜PROJECT-016 e2e｜R-33 厂商对比。

**现有 OnePlus 5T（骁龙 835 / API 29 / 无 StrongBox）两项硬性要求都不满足**，
仅能作「装得上、跑得起来」的快速回归机。

**StrongBox 部分没有替代路径**：云真机不开放 attestation 细节；
模拟器已由约束 28 否决且本就没有 StrongBox。

---

## F. 门禁扩展

完整报告：`framework/docs/PROJECT-001L/06-gate-delta.md`

**新增 0 条规则。** 触发 FROZEN-CHANGE 0 次，`freeze.lock` 未刷新。

| 指标 | 001K | **001L** |
|---|---|---|
| 门禁 / 断言 | 12 / 290 | **12 / 290** |
| 逐规则注入矩阵 | 290/290 | **290/290** |
| 策略级注入 / 自检 | 53 / 54 | **53 / 54** |
| Kotlin 测试 | 245 | **250**（frontend-core 52→**57**） |
| 互为反向规则对 | 0 | **0** |
| `freeze.lock` | 57 | **57** |

**两个已识别但未补的真实缺口**（均需 CR-013，本阶段不加）：

1. `--assert-no-empty` 未纳入门禁 —— 引擎自身的 glob 范围曾静默失效 81% 且无守卫
2. 「代码坏」与「环境没配好」仍同为 exit 1

---

## G. 治理项

| 项 | 处理 |
|---|---|
| **G1 R-21** | **11 类，无新增**。⑩ 本阶段修复，⑨ 正式追认 |
| **G2 R-29** | **未擅自实现** BN256 Shamir。保持 OPEN |
| **G3 R-31** | **已闭环，未重开** |
| **G4 R-33** | 厂商迁移残余面**重申**：三通道全排除 + `allowBackup=false` 双保险，由 G05-060 机械化，**未改动** |
| **G5 R-36** | **仍 OPEN**。桥接已修；新增第三条阻塞（缺触发源，归 PROJECT-002）；API ≥34 设备仍缺 |
| **G6 R-37** | **已闭环，不重开** |
| **G7 R-38** | **仍 OPEN**。`checkSelfPermission` 已验证；「服务真的启动」仍缺触发源 |
| **G8 R-39** | **AH1 覆盖范围未变**（仍只覆盖 `ForegroundHostService.kt`）；新增的 `HostSessionBridge.kt` / `HostSurface.kt` **未被覆盖**（授权未包含） |
| **G9 SEC 计数器签名** | 路径确认（CR-012 计数器栏），**不伪造**。仍 PENDING；**F-1 的 SEC 签署缺口如实登记** |
| **G10 法务 L-01..L-12** | 仍 **SUBMITTED 0/12**。`legal_input_received: false` 未动 |

---

## H. 报告文件清单

```
reports/PROJECT-001L.md                           ★ 本文件
reports/INDEX.md                                   已更新

framework/docs/PROJECT-001L/01-f1-ratification.md  A  F-1 追认（不开 CR-013 的理由）
framework/docs/PROJECT-001L/02-f2-fix.md           B  F-2 修复（47 pattern 零差异 + 负向验证）
framework/docs/PROJECT-001L/03-gates-timeout.md    C  timeout 90 + CI 无法构建 Android 的发现
framework/docs/PROJECT-001L/04-service-bridge.md   D  服务桥接（含"无合法触发源"的完整论证）
framework/docs/PROJECT-001L/05-procurement.md      E  设备采购需求（3 候选 + 验收 checklist）
framework/docs/PROJECT-001L/06-gate-delta.md       F  门禁扩展（0 新规则）
framework/docs/PROJECT-001L/07-risk-and-gates.md   I  风险与门禁刷新

tools/gate/runner.py                               F-2 修复
tools/gate/verify-glob-fix.py                      新增：glob 修复逐 pattern 验证器
app/frontend-core/src/HostPolicy.kt                ServiceCommand + serviceCommand
app/frontend-core/test/FrontendCoreTest.kt         +5 桥接决策测试
app/androidApp/src/HostSessionBridge.kt            新增桥接
app/androidApp/src/DisSleepyCatApplication.kt      接线
.github/workflows/gates.yml                        timeout 90 + 诊断步骤 + env
```

---

## I. 风险与门禁刷新

完整报告：`framework/docs/PROJECT-001L/07-risk-and-gates.md`

| 指标 | 宿主 | 容器 |
|---|---|---|
| 门禁 | 12/12 失败 0 | 12/12 失败 0 |
| 注入矩阵 | **290/290** | **290/290** |
| 自检 | **54/0** | **54/0** |
| Android 编译 | ✅ Build successful | ❌ runner 前置条件（见 C 段） |
| `ci-entry.sh` 退出码 | **0** | 1 |

`freeze.lock` **57 条未变**，无 FROZEN-CHANGE。

---

## 下一步建议（按优先级）

| # | 事项 | 理由 |
|---|---|---|
| 1 | **采购 2 台 Pixel + 2 台国产（API ≥34 + StrongBox）** | R-36/R-38 的硬条件；周期最长，且与 PROJECT-003/004/016 需求重叠 |
| 2 | **PROJECT-002 交付第一个真实会话状态** | R-36/R-38 的最后一条阻塞；没有它，「服务真的启动」永远验证不了 |
| 3 | **把 Android 构件闭包烤进镜像** | CI 唯一的自洽解（+0.8–1.5 GB）；不做则远端 CI 的 Android 步骤必红 |
| 4 | **开 CR-013 把 `--assert-no-empty` 纳入门禁** | 引擎自身的 glob 范围曾静默失效 81% 且无守卫 |
| 5 | **协 `ci-entry.sh` 退出码契约引入 exit 3** | 区分「代码坏」与「环境没配好」；当前同为 1 |
| 6 | **把 AH1 扩展到 `HostSessionBridge.kt` / `HostSurface.kt`** | R-39 覆盖 |
| 7 | **推远端 + 注册 runner** | `github.com` 不可达，二进制来源需先解决 |
| 8 | **法务催办 L-01..L-12** | 仍 SUBMITTED 0/12，阻塞 8b 与 ADR-014 |

---

## 未做的事（明确声明）

1. **R-36 / R-38 未闭环**（约束 19）。R-36 另有新增阻塞（缺触发源）
2. **未添加任何测试触发来启动服务** —— 四个候选方案里两条违反约束 8、
   一条违反约束 28、一条安全上不可接受
3. **未实现任何会话层逻辑**（约束 28）：不建通道、不协商、不推断状态
4. **未改动 `requiresForegroundService` / `surfaceFor` / `HostDecision.decide`
   的任何一行** —— 既有 52 个测试原样通过即为证据
5. **未把 `--assert-no-empty` 纳入门禁规则**；**未引入 exit 3**；
   **未把 Android 闭包烤进镜像**
6. **未扩展 AH1**；**未推远端**；**未注册 runner**
7. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29）
   ｜**未持有 `K_framework` 生产值**｜**未配置默认 network-secret**
8. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
9. **未在注释出现 denylist 字面量**（R-32）—— 本阶段新增注释已过 290 条断言
10. **未用过宽 `.gitignore` 通配**（R-34）—— 本阶段未改 `.gitignore`
11. **未建空目录假装有门禁**；**未为「看起来更严」加规则**（约束 25）
# PROJECT-001J 报告：R-37 全量闭环与 R-38 真实实现

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 执行 | 总架构 Agent（ARCH-011） |
| 授权来源 | PROJECT-001J：R-37 余项 + R-38 + R-31 评估 |
| 结论 | **R-37 已闭环 11/11**；**R-38 已修复**；**修复一处 PROJECT-001I 引入的生产缺陷**；R-31 精确定位但仍 OPEN |

---

## 0. 一句话结论

三项工程债中两项闭环（R-37 11/11、R-38 已修复），第三项（R-31）从
「未探测的阻塞」推进为「**已精确定位且官方机制不可绕过**」。

但本卡最重要的产出不是这三项中的任何一项，而是**发现 PROJECT-001I
误删了 `ForegroundHostService.kt` 的两个函数并已提交** ——
该文件无法编译，且因破坏成为基线、diff 为空，审阅者看不到任何变化。

---

## 1. **首要发现：PROJECT-001I 引入了一处生产缺陷**

### 1.1 现象

准备 R-38 改动时发现 `declaredRuntimePermissions()` 不存在。
比对提交后确认 `9b541b8`（PROJECT-001I）从 `ForegroundHostService.kt` 删除了：

| 被删 | 后果 |
|---|---|
| `declaredRuntimePermissions()` 定义 | `preflightApi34` 引用未定义符号 |
| `ensureStartedIfNeeded()` **整个函数** | `onStartCommand` 引用未定义符号（4 处调用） |

**该文件无法编译。**

### 1.2 根因

PROJECT-001I 的替换逻辑以「从 `fun preflightApi34` 之后**第一个** `}`」
为区间边界。改写后的函数**没有**闭合大括号，该边界一路吞到下一个函数结尾。

这是**脚本化文本编辑的典型失效**：用启发式边界代替语法感知边界。

### 1.3 三重防护为何都没抓到

| # | 防线 | 为什么失效 |
|---|---|---|
| 1 | 编译器 | **R-31**：`maven.google.com` 被封锁，androidApp 无法编译 —— 唯一能抓的防线本就不可用 |
| 2 | 门禁 | 无任何规则断言该文件的**结构** |
| 3 | 人工审阅 diff | 改动**已提交**，`git diff` 为空 —— **破坏成为基线** |

第 3 点最危险：它把「引入缺陷的那次改动」变成「看不出变化的基线」。

### 1.4 处置

从 PROJECT-001H 提交（`067c8e1`）恢复两个函数，重做 R-36 委托与 R-38 实现。
与 001H 的差异逐行核对，**只有 3 处**：`import` / `preflightApi34` / `declaredRuntimePermissions`。

### 1.5 同族事件（第三次）

| # | 何时 | 事件 | 损失 |
|---|---|---|---|
| 1 | PROJECT-001E | 报告声称加了依赖，实际未加 | 文档与实际不符 |
| 2 | PROJECT-001H | 注入 harness `rmtree` 删光两个冻结目录 | 仓库内容 |
| 3 | **PROJECT-001I** | **脚本化编辑误删 2 个生产函数并提交** | **可编译性** |

共同点：**没有第二实现或执行验证**。

> 对「无法编译验证」的代码做编辑，风险等级必须等同生产代码。
> 本项目此前把 androidApp 当作「反正编不了」的次要目标 —— 该认知已被证伪。

登记为 **R-39**。

---

## 2. A. R-37 全量闭环（11/11）

### 2.1 余下 5 个脚本已插桩

| 规则 | 脚本 | 内核 | id |
|---|---|---|---|
| `G02-060` | `tools/contract/fixtures/run-fixtures.sh` | bash | 3 |
| `G04-010` | `network/easytier/verify-topology.sh` | bash | 5 |
| `G11-030` | `tools/contract/check-reserved.sh` | Python | 4 |
| `G11-051` | `tools/contract/check-negative-contract.sh` | Python | 5 |
| `G12-040` | `tools/freeze/verify-freeze.sh` | Python | 5 |

运行时实测：**11/11**（含 PROJECT-001I 的 5 个 + 本卡 5 个 + 新增 `G05-072`）。

bash 脚本共用 `tools/gate/checks/_result.sh`（约束 28：不重复定义 helper）；
Python 内核的 emit 为 heredoc 内 3 行 print，格式一致性由
`G11-140` 的 `expect_assertions` 解析**强制**，不靠约定。

### 2.2 等价性证明（约束 26）

| 项 | 值 |
|---|---|
| 脚本 × 场景 | **10 × 30** |
| 捕获内容 | 退出码 + **全部 FAIL 行集合**（排序后逐行） |
| 判定 | **PASS：改造前后逐场景行为完全一致** |

基线 `framework/docs/PROJECT-001J/baseline-scripts.txt`（57 行，改造**前**捕获）。

新增的 `GATE_CHECK_RESULT` 行不是 FAIL 行，故不参与比对 ——
这正是「只追加、不改逻辑」的可验证形式。

**harness 自身抓出 3 个无效场景**（变异未真正移除被守卫的构造）：
`vector_expectation` 未赋值 `s`；两个 `check-reserved` 场景的锚点落在
**enum** 的 reserved 上（该脚本只扫 `message`）。

### 2.3 掏空检测 4 类形态全中

| 形态 | 捕获机制 |
|---|---|
| 首行加 `exit 0` | 退出码 0 但无结构化输出 |
| 删检查点登记 | 该 id 消失 -> 集合缩小 |
| 清空 `assertions` | 集合为空 |
| 移除输出定义 | 无结构化输出 |

### 2.4 **更正 CR-011 的一处不准确表述**

CR-011 称「helper 被掏空则**全部**脚本的 `assertions` 变空」。**该表述不准确。**

实测：`_result.sh` 只被 **bash** 脚本共用（5 个）；
**Python 内核**的 5 个脚本自带 emit，不经 helper。
掏空 helper 后，5 个 bash 规则捕获、5 个 Python 规则**不受影响**。

即「共用 helper 不覆盖 Python 内核脚本」此前未被记录。
更正写入 CR-012，避免后续据错误前提做设计。

### 2.5 残余

`check-negative-contract.sh` 在规则文件缺失时抛**未捕获的 traceback**，
退出码仍非 0（不构成静默通过），但信息不可读。修它需改 `load()` 错误处理，
超出本卡授权。

---

## 3. B. R-38 真实实现

### 3.1 实现

```kotlin
private fun declaredRuntimePermissions(): Set<String> {
    val states = HostServiceKind.permissionStates(HostServiceKind.entries.toList()) { perm ->
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) {
            HostServiceKind.PermissionState.GRANTED
        } else {
            HostServiceKind.PermissionState.DENIED
        }
    }
    return states.filterValues { it == HostServiceKind.PermissionState.GRANTED }.keys
}
```

| 约束 | 落实 |
|---|---|
| 27：用 `checkSelfPermission` | ✅ 平台 API，**零新增依赖** |
| 27：清单与 `requiredFor` 一一对应 | ✅ 7 项测试锁定 |
| 27：GRANTED 与 DENIED 两类语义 | ✅ 新增 `PermissionState` 枚举 |
| 27：无兜底路径 | ✅ `probe` 异常向上抛出，测试锁定 |
| B1：`preflightApi34` 委托形态不变 | ✅ |

### 3.2 为什么用平台 API 而非 `ContextCompat`

`ContextCompat` 来自 `androidx.core`，当前**不是** androidApp 的直接依赖；
按 Kotlin Toolchain 文档「依赖的依赖默认**不**进入编译类路径」，
它可能根本不在编译类路径上 —— 会产生一个**我无法发现**的编译错误。

平台 `Context.checkSelfPermission` 自 API 23 起可用（`minSdk = 29`），零新增依赖。

> **无法编译验证的环境下，新增依赖是不可接受的风险。**

### 3.3 为什么 GRANTED/DENIED 两类语义是必需的

只返回 granted 集合会**丢掉 DENIED 这一侧**：全部未授予与**根本没查**
都是 `emptySet()` —— 而后者正是原桩的形态。携带 DENIED 使两者在**类型上**不同。

### 3.4 职责切分

```
frontend-core（纯 JVM，无 Android SDK 依赖）
  PermissionState / allRuntimePermissions / permissionStates / grantedPermissions
        ▲ probe 注入
app/androidApp（平台查询）
  checkSelfPermission
```

`grantedPermissions` 由 `permissionStates` **派生**，保证「查过的集合」与
「判定使用的集合」永远一致 —— 两个独立来源必然漂移。

### 3.5 B3：Manifest 未修改

`AH3` 实测：Manifest **已**声明全部 4 个 `FOREGROUND_SERVICE_*` 权限，
且无重复 —— PROJECT-017 S4 的声明是完整的。

但此前**没有任何门禁断言**这一点。新增 `AH3` / `AH4` 使其成为常设约束。

### 3.6 B5：状态

| 项 | 状态 |
|---|---|
| 桩 -> 真实实现 / 语义 / 无兜底 / Manifest 一致性 | ✅ |
| 纯 JVM 测试 | ✅ 7 项 |
| **真机行为** | ❌ **未验证**（R-31 未闭环） |
| **R-38 状态** | **已修复（未真机验证）** |

---

## 4. C. R-31 编译可行性评估

### 4.1 连通性

| 目标 | 结果 |
|---|---|
| `maven.google.com` | **超时** |
| `dl.google.com/dl/android/maven2/` | **可达** |
| `repo1.maven.org` / `repo.maven.apache.org` | **可达（200）** |
| DNS `maven.google.com` | 正常解析 —— **不是 DNS 问题** |

### 4.2 关键发现：`dl.google.com` 能取到**真实** AndroidX 构件

```
androidx/core/core/1.13.0/core-1.13.0.pom           -> HTTP 200, 3654 bytes
androidx/activity/activity-compose/1.9.0/....pom   -> HTTP 200, 3196 bytes
androidx/appcompat/appcompat/1.6.1/....pom         -> HTTP 200, 5288 bytes
```

**构件完全可获取，只是官方入口的 hostname 被封。**

### 4.3 封锁类型：SNI 级

`SNI = maven.google.com` 超时；`SNI = dl.google.com` 成功。
DNS 正常而连接超时 —— 典型 **TLS SNI 过滤**。
因此 hosts 覆盖到 `dl.google.com` 的 IP **也无效**（SNI 不变）。
且无 root 权限（`/etc/hosts` 不可写、无免密 sudo）。

### 4.4 C4：官方覆盖机制，5 次尝试全部无效

文档给出的机制**语法正确且 schema 支持**：

```yaml
repositories:
  - id: mavenGoogle
    url: https://maven.google.com
    resolve: false        # 禁用默认仓库
  - id: mavenGoogleDl
    url: https://dl.google.com/dl/android/maven2/
```

| # | 尝试 | 结果 |
|---|---|---|
| 1 | `module.yaml` 加 `repositories` | 仍访问 maven.google.com |
| 2 | `project.yaml` 顶层 `repositories` | **`Unknown property`** —— 该键**只**在 `module.yaml` |
| 3 | `id` 写 URL 本身 + `resolve: false` | 仍访问 |
| 4 | 省略 `id`，仅 `url` + `resolve: false` | 仍访问 |
| 5 | **最小单依赖复现工程** | **dl.google.com 命中 0；maven.google.com 命中 25** |

**根因**：`mavenGoogle` 这个 id **在本构建全部 jar 中都不存在**
（grep 只有 `mavenCentral`），故 `resolve: false` 禁用的是**不存在的条目**。

> PROJECT-001G 的结论「amper 不支持 `repositories`」**部分不准确**：
> 它**支持**，但写在 `settings` 下确实无效（正确位置是 `module.yaml` 顶层）。
> 真正原因是**该机制对本场景无效**。

### 4.5 其它路径

| 路径 | 可行性 | 理由 |
|---|---|---|
| hosts 覆盖 | ❌ | 不可写；即使可写也无效（SNI 不变） |
| JVM 代理 | ❌ | HTTPS 经 CONNECT 隧道，**SNI 不经代理** |
| MITM + 自签 CA | ⚠️ | 污染整个信任链，与 ADR-005 冲突，**不采纳** |
| 离线预热缓存 | ⚠️ | 需导出完整传递闭包；脆弱且难以验证 |
| **可访问 `dl.google.com` 的 runner** | ✅ **推荐** | 唯一干净路径 |

### 4.6 结论

**R-31 仍 OPEN。本卡不声称 Android 外壳已编译验证。**

可访问环境下的验证命令：

```bash
./kotlin build -m androidApp      # 期望 Compilation successful for 'androidApp'
```

并建议把该步骤以 **fail-closed** 方式接入 `ci-entry.sh` 阶段 4
（目前只有 `server` 与 `frontend-core`）—— **本卡未做**（需可访问环境）。

探测的临时配置（`module.yaml` / `project.yaml`）已**全部还原**。

---

## 5. D. 门禁扩展

**走 FROZEN-CHANGE：CR-012**（CHANGELOG + ARCH-011/SEC-011 双签 + refresh-lock + gate.sh）

| 项 | 前 | 后 |
|---|---|---|
| 门禁断言 | 289 | **290**（GATE-05 22 → 23） |
| 新增规则 | — | `G05-072`（5 个冻结检查点） |
| 规则字段 | 5 条 | **11 条**（新增 5 条 `expect_assertions`） |
| 冻结检查点 id | 53 | **80** |
| 策略级注入 | 45 | **53**（+8） |
| 逐规则矩阵 | 289/289 | **290/290** |
| 测试 | 238 | **245/245** |

### 5.1 `G05-072`：Android 宿主结构与权限不变量

| 检查 | 断言 | 防的是什么 |
|---|---|---|
| **AH1** | 宿主服务 7 个必需入口点必须存在 | **PROJECT-001I 事故形态** |
| AH3 | Manifest 必须声明 4 个 `FOREGROUND_SERVICE_*` | 代码用到的权限未声明 |
| AH4 | Manifest 无重复 `<uses-permission>` | 重复声明 |
| AH5 | 权限查询必须是 `checkSelfPermission`；禁 `PermissionChecker`/`BuildConfig` 变体 | 约束 27 |
| AH6 | 权限查询不得以 `emptySet()` 兜底 | R-38 桩回归 |

**为什么不是「为看起来更严」**：PROJECT-001H 曾按约束 25 **撤销** W7
（「为一个已被覆盖的性质再加规则，只会让门禁更吵」）。AH1 全部五项
**无任何既有覆盖**，且其中一项已造成**实际生产损失**。

**6 项负向验证全部命中**，其中 3 项已注册为永久回归测试。

### 5.2 本卡新检查脚本自身的缺陷（被 PROJECT-001I 的守卫抓到）

首版 AH3 **打印 `FAIL:` 却退出 0** —— 内嵌 Python 只在 `except` 分支
`sys.exit(1)`，正常失败路径只 `print`。**检查脚本自己犯了它要检查的那类错误。**

它被 `self-test.sh` 的「断言是**哪个编号**捕获的」守卫发现：

```
[FAIL] 删掉精确类型权限声明 -> 被捕获但**预期的断言编号未出现**: G05-072
```

> 若只看退出码，该缺陷会以「注入被捕获」的面目通过 —— 而它根本没被捕获。
> 这是 PROJECT-001I 引入该守卫的直接回报。

---

## 6. 治理项

| ID | 事项 | 状态 |
|---|---|---|
| **E1 / R-21** | 门禁自身失效 | **累计 8 类，无新增**。但本卡新检查脚本自身发现并修复 1 处静默路径（打印 FAIL 却 `rc=0`） |
| **E2 / R-29** | Shamir 生产化 | **未擅自实现 BN256**；本卡未触及 |
| **E3 / R-31** | Android 编译 | **不声称已编译验证**。阻塞点已精确定位（SNI 级 + 工具机制无效） |
| **E4 / R-33** | allowBackup 厂商迁移 | 主/副防线均由 `G05-060` + `B10_r33_declared` 机械化。**真正收口条件仍是「不做可备份的持久化」** |
| **E5 / R-36** | API 34+ 限制 | **部分缓解（结构 + 委托）**；R-38 修复后 API 34+ 权限判定改为真实查询，但**真机验证仍待** |
| **E6 / R-37** | 掏空检测 | ✅ **已闭环（11/11）** |
| **E7 / R-38** | 权限桩 | ✅ **已修复（未真机验证）** |
| **E8 / G-01** | SEC 计数器签名 | **路径确认，未伪造**；CR-012 计数器栏 `PENDING` |
| **E9** | 法务 L-01..L-12 | 状态不变：`SUBMITTED`，**0/12 答复**。8b 仍阻塞 |
| **R-39**（新增） | 脚本化编辑缺乏语法边界校验 | **OPEN**。AH1 为定点守卫，**不是通用方案** |

---

## 7. 报告文件化

```
reports/PROJECT-001J.md                                       ★新增
reports/INDEX.md                                              ★更新
framework/docs/PROJECT-001J/01-r37-full-closure.md            ★新增
framework/docs/PROJECT-001J/02-r38-real-permissions.md       ★新增
framework/docs/PROJECT-001J/03-android-build-check.md        ★新增
framework/docs/PROJECT-001J/04-gate-delta.md                 ★新增
framework/docs/PROJECT-001J/05-risk-and-gates.md             ★新增
framework/docs/PROJECT-001J/baseline-scripts.txt             ★新增（等价性基线）
framework/freeze/CHANGELOG-frozen.md                         ★CR-012
tools/gate/checks/android-host-invariants.sh                 ★新增
tools/gate/rules/GATE-05.yaml                                ★G05-072
tools/gate/rules/GATE-02/04/11/12.yaml                      ★expect_assertions
tools/gate/self-test.sh                                       ★+8 注入
tools/gate/script-equivalence.py                              ★+15 场景
app/androidApp/src/ForegroundHostService.kt                   ★R-38 + 恢复 2 函数
app/frontend-core/src/HostPolicy.kt                          ★PermissionState
app/frontend-core/test/FrontendCoreTest.kt                   ★+7 测试
```

---

## 8. 风险与门禁刷新

| 项 | 前 | 后 |
|---|---|---|
| 门禁断言 | 289 | **290** |
| 冻结检查点 id | 53 | **80** |
| 策略级注入 | 45 | **53** |
| 逐规则矩阵 | 289/289 | **290/290** |
| `self-test.sh` | 46 / 0 | **54 / 0** |
| 等价性场景 | 15 | **30** |
| `server` 测试 | 193 | 193 |
| `frontend-core` 测试 | 45 | **52** |
| 测试合计 | 238 | **245/245** |
| `freeze.lock` | 57 | 57（已刷新） |
| CHANGELOG | CR-001..011 | CR-001..**012** |
| 风险 | 37 | **38**（新增 R-39） |

### 8.1 风险状态变化

| ID | 前 | 后 |
|---|---|---|
| R-21 | 已缓解（8 类） | 已缓解（8 类，**无新增**） |
| R-31 | OPEN（未探测阻塞点） | **OPEN（阻塞点已精确定位）** |
| R-36 | 部分缓解（结构 + 委托） | 同左，**真机验证仍待** |
| **R-37** | 部分闭环（5/10） | ✅ **已闭环（11/11）** |
| **R-38** | OPEN | ✅ **已修复（未真机验证）** |
| **R-39** | — | **新增 OPEN** |
| 其余 32 条 | — | 不变 |

---

## 9. 未做的事

1. **未编译验证 `app/androidApp`** —— R-31 仍 OPEN
2. **未在真机上验证前台服务行为** —— R-31 / R-36 / R-38
3. **未把 `build -m androidApp` 接入 `ci-entry.sh`** —— 需可访问环境
4. **未修 `check-negative-contract.sh` 的 traceback** —— 超授权
5. **未把 AH1 扩展到其它 androidApp 文件** —— R-39 残余
6. **未重命名 `declaredRuntimePermissions`** —— 命名债
7. **未推送远端 / 未注册 runner** —— 需组织权限
8. **未实现 8b 任何内容** —— R-07 未答复
9. **未实现 attestation / TEE 密钥 / 凭据轮换** —— 需 Android 硬件
10. **未做任何真实设备互操作测试** —— 0 台设备
11. **未验证 EasyTier 两种 NAT 链路**
12. **未实现 Shamir 的 BN256 常数时间版本** —— R-29
13. **未实现模块进程级沙箱隔离** —— R-12
14. **未收录 T2/T3/T4/T5 因子类** —— 等旁听泄漏实测
15. **未开放 P1 locale** —— 需母语审校
16. **未代签 SEC 计数器签名**
17. **未修改任何已冻结 ADR 或契约** —— 仅门禁规则，走 CR-012
18. **未启动 PROJECT-016** —— 依赖真机

---

## 10. 关联

`framework/docs/PROJECT-001J/01-r37-full-closure.md` ·
`framework/docs/PROJECT-001J/02-r38-real-permissions.md` ·
`framework/docs/PROJECT-001J/03-android-build-check.md` ·
`framework/docs/PROJECT-001J/04-gate-delta.md` ·
`framework/docs/PROJECT-001J/05-risk-and-gates.md` ·
`framework/freeze/CHANGELOG-frozen.md` CR-012 ·
`reports/PROJECT-001I.md` · `reports/INDEX.md` ·
风险 R-12 / R-21 / R-29 / R-31 / R-33 / R-36 / R-37 / R-38 / R-39

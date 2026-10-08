# PROJECT-001H 报告：技术债清理与门禁加固

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 执行 | 总架构 Agent（ARCH-009） |
| 授权来源 | PROJECT-001H：技术债清理 + 门禁加固 |
| 结论 | **发现并修复 17 条假门禁（历时 7 个项目阶段从未执行）**；逐规则矩阵 **287/287**；有效断言 268 → **287** |

---

## 0. 一句话结论

本阶段最重要的产出不是新规则，而是**发现 GATE-07 有 17 条规则从 PROJECT-001
起就从未真正执行过**（指向不存在的 `proto/dialog.proto` 这类路径）——
修好之后，这些规则当天就抓出了一个真实的契约拼写缺陷。

新增门禁只有 **2 条**；其余全是把「静默通过」变成「判失败」。

---

## 1. A：逐规则注入矩阵

### 1.1 覆盖率

| 项 | 值 |
|---|---|
| 门禁断言 | **287** |
| 注入用例 | **287**（每条规则 1 个） |
| 被捕获 | **287（100%）** |
| 需人工用例 | **0** |
| 失效用例 | **0** |

```
GATE-01 13/13 · GATE-02 34/34 · GATE-03 16/16 · GATE-04 10/10
GATE-05 20/20 · GATE-06 27/27 · GATE-07 43/43 · GATE-08 22/22
GATE-09 26/26 · GATE-10 26/26 · GATE-11 29/29 · GATE-12 21/21
```

### 1.2 首要发现：17 条假门禁

| 规则 | 声明 `files` | 实际路径 |
|---|---|---|
| G07-003/004/050/052 | `proto/dialog.proto` | `proto/dialog/v1/dialog.proto` |
| G07-005/063/064/065/066 | `proto/onboarding.proto` | `proto/onboarding/v1/onboarding.proto` |
| G07-006 | `proto/auto_register.proto` | `proto/auto_register/v1/auto_register.proto` |
| G07-007/043 | `proto/identification.proto` | `proto/identification/v1/identification.proto` |
| G07-008 | `proto/passive.proto` | `proto/passive/v1/passive.proto` |
| G07-020/021/022 | `proto/account_state.proto` | `proto/account_state/v1/account_state.proto` |
| G07-070 | `proto/storage.proto` | `proto/storage/v1/storage.proto` |

**机制**：`expand()` 对不存在的路径返回 `[]` → 循环体一次不执行 →
`missing` 保持为空 → 判 **PASS**。

契约在 ADR-018 / DECISION-001 里按 `proto/<domain>/v1/<name>.proto` 组织，
这批规则写的是未含版本层的短路径，契约搬进 `v1/` 时没跟着改。

### 1.3 修好之后：立刻抓出真实契约缺陷

16 条立即通过，第 17 条 `G07-064` 真实报错：

```
缺少字段 claims_revocable in ConsentRecord
```

契约 `onboarding.proto:118` 实为 `claims_revokable`（**k**），
而门禁规则 + `R-07-legal-review-checklist.md:24` + `LEGAL-R07.md:91`
三处都是 `revocable`（**c**）。同 message 的
`includes_irrevocability_notice` 用 `revocability`。

判定为**契约单方面拼错**，按 CR-010 更正。

### 1.4 两层用例的分工

| 层 | 位置 | 验证什么 | 数量 |
|---|---|---|---|
| 策略级 | `self-test.sh`（人写） | 规则背后的**意图**能不能被违反 | 38 |
| 机械级 | `injection-matrix.py`（自动反推） | **执行链路**通不通 / 会不会恒 PASS | 287 |

镜像注入由规则**自身参数**反推，因此**证明不了意图正确**——
若有人把 `G11-072` 的模式写反，反推器跟着写反，矩阵照样全绿。
那由策略级 38 项负责。反过来，策略级不可能为 287 条逐条手写。

### 1.5 fail-closed 三道

| # | 检查 | 未满足 |
|---|---|---|
| 1 | 变异前该规则必须 PASS | `BASELINE_FAIL` → 判失败 |
| 2 | 变异前后 sha256 必须不同 | `MUTATION_INEFFECTIVE` → **判失败** |
| 3 | 变异后该规则必须 FAIL | `NOT_CAUGHT` → 判失败 |

### 1.6 未覆盖清单（A5，显式列出）

矩阵**能**证明「每条规则会因内容变化而变化」，**不能**证明：

| 残余 | 说明 |
|---|---|
| 规则**意图**是否正确 | 机械层由规则自身参数反推，写反了照样全绿 → 策略级 38 项负责 |
| `run_script` 是否被**掏空** | 注入 `exit 1` 能证明规则活着，证明不了脚本改成 `exit 0` 时规则会发现 → **R-37** |
| 规则之间的**相互作用** | 矩阵按单条判定，不检查「两条规则互为反向」 |
| 真实攻击路径 | 反样本是人造违规形态，不等于真实攻击者行为 |

---

## 2. B：DECISION-006 §6 门禁规则落地

### 2.1 为什么是 1 条规则而不是 5 条

这一族的保证是「**三个通道全部排除**」——**集合完整性**断言。
正则能断言 `android:allowBackup="false"` 在，却断不出
`data_extraction_rules.xml` 是否**少了某一条** `<exclude domain=...>`。
少一条 = 该 domain 整体可备份，而 XML / 规则文件 / 门禁**都不会报错**。

依据约束 23「禁止为『看起来更严』而新增规则」，用 **1 条 `run_script`**
+ 解析式检查脚本。

### 2.2 `backup-rules.sh` 的 10 项检查

| # | 检查 |
|---|---|
| 1 | 三个文件都存在（缺文件 = 防线**不存在**） |
| 2 | `allowBackup == "false"` |
| 3 | `allowBackup` 出现次数 == 1（重复属性 / 变体写法） |
| 4 | `dataExtractionRules == @xml/data_extraction_rules` |
| 5 | `fullBackupContent == @xml/backup_rules`（**API ≤30 敞口**） |
| 6 | `<cloud-backup>` 排除 root/database/sharedpref/external/file |
| 7 | `<device-transfer>` 同上 |
| 8 | `<full-backup-content>` 同上 |
| 9 | 三处均**无** `<include>`（include 会覆盖 exclude） |
| 10 | manifest 含 **R-33 残留面声明**（防止将来误以为该风险已消失） |

### 2.3 4 类注入（先证规则会 fail，再落规则）

| 注入 | 结果 |
|---|---|
| `allowBackup="false"` → `"true"` | ✅ `G05-060` 捕获 |
| 删除 `data_extraction_rules.xml` | ✅ `G05-060` 捕获 |
| `<cloud-backup>` 少 2 个 `exclude` | ✅ `G05-060` 捕获 |
| 删除 `fullBackupContent` 引用 | ✅ `G05-060` 捕获 |
| （追加）`backup_rules.xml` 的 `exclude` 全被移除 | ✅ `G05-060` 捕获 |

### 2.4 走 FROZEN-CHANGE

CR-010：CHANGELOG + ARCH-009 / SEC-009 双签 + `refresh-lock.sh` + `gate.sh` 全通过。
`freeze.lock` 57 条目（哈希刷新）。

---

## 3. C：RegistrationCoordinator 接口修正

### 3.1 问题

此前调用方要触发见证冲突只能**自己重新解析一遍模板包**才能拿到 `account_id`。
那不只是啰嗦，而是**正确性风险**：重新解析依赖当下的 fixture / 派生器状态，
期间若漂移，传进去的就是**另一个**账户 id，而方法不会报错——
账户仲裁在错误的账户上进行。

### 3.2 落地

| 改动 | 说明 |
|---|---|
| `accountId: String?` | 未注册时 `null`（可空而非抛异常，让调用方当正常业务分支处理） |
| `requireAccountId()` | 内部编排用；未注册即抛 |
| `onWitnessConflict(nowUnixMs)` | 无参重载，用持有的 id |
| `onWitnessConflict(accountId, now)` | 显式重载保留（多账户 / 对账工具） |

### 3.3 约束未变

| 约束 | 结果 |
|---|---|
| 不改相变表语义（契约 `:47-56`） | ✅ `testTransitionTableUnchangedByInterfaceFix` 逐条复核 |
| 不改 8b 零内容四层断言 | ✅ `testNewOverloadDoesNotAddSegment8bContent` |
| 既有测试全绿 | ✅ 185 → 193（+8） |

新增 8 项测试：未注册为 null、注册后与独立解析一致、幂等重放不变、
状态相变不变、无参重载一致、未注册调用抛异常、8b 关键词、相变表复核。

---

## 4. D：`preflightFor(sdkInt)` 泛化（R-36）

### 4.1 落地

```kotlin
HostServiceKind.preflightFor(sdkInt, state, granted): List<String>
HostServiceKind.knownGates: List<Int>          // 已建模门槛
HostServiceKind.NEXT_UNMODELED_GATE_HINT = 35  // 下一个待观察版本
private val VERSION_GATES: Map<Int, (kinds, granted) -> List<String>>
```

**为什么显式化版本参数**：Android 每年给后台启动加新限制。
若继续用内联 `if (Build.VERSION.SDK_INT >= 34)`，每加一版要改多处调用点，
漏改一处**不编译失败、不测试失败**，只在真机上崩溃。

### 4.2 对 API 34 逐位等价

`testPreflightForBehavesIdenticallyToApi34Gate` 遍历 **sdk 26..38 × 6 状态**
共 78 个组合，与旧表达式的输出逐一比对，全部一致。

另 6 项：`29..33` 恒空、`34` 缺权限正确上报、`34..40` 与门槛一致
（未建模新门槛时**不得静默放行**）、`requiredFor` 交互、`knownGates == [34]`、
与 `missingRuntimePermissions` 交叉一致。

38 → **45**（+7），全绿。

### 4.3 必须显式声明的限制

> 1. `preflightFor` 目前**没有调用方**。androidApp 侧
>    `ForegroundHostService.preflightApi34()` 仍是自己的内联判断
>    ——**本命令只授权 `app/frontend-core/**`**，改 androidApp 超范围。
> 2. 因此目前存在**两份实现**，属 R-10 同族的「单一 oracle 会漂移」风险。
> 3. **真机行为未验证**（R-31 未闭环）。

`preflightFor` 的当前价值是：**把行为锁定在可测的纯函数里，
使后续 androidApp 委托时行为不会变**。这是「为一次安全的替换铺路」，
不是「已完成的迁移」。

---

## 5. E：门禁工具链加固

### 5.1 七处 fail-closed 守卫

| # | 守卫 | 修之前 | 触发后果 |
|---|---|---|---|
| E1 | 零条目门禁判失败 | `pass=0 fail=0` 却退出 0 | 假门禁 |
| E2 | 重复 id 判失败 | 后者静默覆盖前者 | 规则互相抵消 |
| E3 | `files` glob 零匹配判失败 | absence 类规则在空集合恒 PASS | **17 条假门禁** |
| E4 | `message`/`enum` 作用域不存在判失败 | `continue` 后恒 PASS | 契约改名后旧规则静默失效 |
| E5 | `regex_absent` 改整段扫描 | 逐行扫描使含 `\n` 的模式恒不命中 | `G11-072` 假门禁 |
| E6 | 新增 `--rule ID` | 无法定位单条规则的翻转 | 矩阵无法实现 |
| E7 | `regex_present` 清空全部匹配跨度 | 只删首个（矩阵侧） | 矩阵自身缺陷 |

### 5.2 修好 E3/E5 后立刻暴露的两条规则缺陷

| 规则 | 缺陷 | 方向 |
|---|---|---|
| `G11-072` | ①`-` 后 `\s*` 回溯使否定前瞻落在 `-` 与 `path` 的空格处 → 合法配置误判为违规；②`+` 只覆盖紧随其后的连续条目 → 第二条起非法条目漏检 | **误报 + 漏报** |
| `G03-016` | 模式 `\s*` 跨行 → 把 `exit_node:\n  enabled: false` 误判为「启用了 exit node」 | **误报** |

修正：\n- `G03-016`：`\s*` → `[ \t]*`
- `G11-072`：`\s*-\s*(?!path: proto).*\n` → `(?:\s*-[^\n]*\n)*?\s*-(?![ \t]*path: proto)[^\n]*\n`

均以**正样本 + 反样本**双向验证（正常配置通过；头部 / 尾部混入均捕获）。

### 5.3 `G11-140`：引擎自身完整性守卫

两层：

| 层 | 内容 |
|---|---|
| 层 1 | 静态扫描全部 12 个规则文件：零条目 / 重复 id / 零匹配 glob / 空作用域 / 未实现 check |
| 层 2 | 构造 **8 个反例实跑**，断言执行器退出码非 0 |
| **对照组** | 一条**合法**规则必须仍 PASS —— 证明守卫**没有过宽** |

> **没有对照组的守卫不是守卫，是噪声源。**
> 一个「所有输入都失败」的守卫会让人养成忽略红色输出的习惯。

### 5.4 注入 harness 自身的 8 处缺陷

| # | 缺陷 | 后果 |
|---|---|---|
| H1 | `rmtree(probe.parent)` | 对 `ADR-*.md` / `GATE-*.yaml` **删光了 `framework/docs/adr/` 与 `tools/gate/rules/`** |
| H2 | 只看已编辑文件判定变异生效 | `lock_covers_glob` / `toolchain_version` 误判失效 |
| H3 | `run_script` 变异**追加** `exit 1` | 脚本以 `exec` 收尾，`exec` 替换进程映像，追加行**永不执行** |
| H4 | `regex_present` 只删首个匹配行 | `R5` 等多处出现 → 规则仍 PASS |
| H5 | `yaml_key_equals` 按末段键名定位 | `easytier` 有多个 `enabled:` → 改错地方 |
| H6 | 未剥行尾注释定位 YAML 路径 | `application_layer:  # 注释` 被当作有值 |
| H7 | 正则反推器算子处理多处错 | 48 条 `regex_absent` 一开始 42 条失败 |

**H1 的教训**：注入 harness 自身必须先被测。
一个能删掉冻结资产目录的工具，和一条永远 PASS 的门禁一样危险。
已由 git 完整恢复并重新应用 3 处规则编辑。
修正后：只 `unlink` 自建文件 + 逐级 `os.rmdir`（**仅空目录成功**）。

### 5.5 `self-test.sh` 加固

| 改动 | 前 | 后 |
|---|---|---|
| 判定依据 | 退出码 ≠ 0 | 退出码 ≠ 0 **且预期断言编号出现** |
| 新建文件类变异 | 不支持 | `inject_new()` |
| 工具链定位 | 依赖调用方 | 自映射 `DSC_*` → `PROTOC`/`BUF` |
| 策略级用例 | 25 | **38** |

**为什么必须断言编号**：改动冻结面必然触发 `G12-040`，因此**任何**对冻结文件的
注入都会「看起来被捕获」。只看退出码，大部分用例可能根本没测到声称测的东西。

> 这条守卫当场抓到**我自己的 3 处错误预期**：
> `G02-001,G02-002` / `G07-001` / `G03-014,G03-015,G03-016` 全错，
> 实际捕获者是 `G02-010` / `G07-030` / `G03-007`。
> 门禁三次都「捕获了」，但捕获它的是**别的规则**。

---

## 6. 门禁与测试总账

| 项 | 前 | 后 |
|---|---|---|
| 名义断言 | 285 | **287** |
| **实际生效** | **268** | **287** |
| 策略级注入 | 25 | **38** |
| 逐规则矩阵 | 0 | **287** |
| `server` 测试 | 185 | **193** |
| `frontend-core` 测试 | 38 | **45** |
| 测试合计 | 223 | **238/238** |
| `freeze.lock` | 57 | 57（哈希刷新） |
| CHANGELOG | CR-001..009 | CR-001..**010** |
| 风险 | 35 | **36**（新增 R-37） |

`ci-entry.sh --with-self` 端到端 **EXIT=0**。

> **净增 19 条真实保障**（268 → 287），而名义数字只增 2。
> 因为 17 条原本是假绿。

---

## 7. 治理项

| ID | 事项 | 状态 |
|---|---|---|
| **R-21** | 门禁自身失效 | **已缓解（累计 7 类）**；第 6 类 17 条、第 7 类 1 条本轮收口 |
| **R-33** | allowBackup 厂商迁移 | **部分缓解**：`G05-060` 已把主/副防线机械化；**真正收口条件仍是「不做可备份的持久化」** |
| **R-34** | 工具链静默降级 | 已缓解；W3 守卫本轮**当场生效**（新建未入库脚本被捕获） |
| **R-35** | 配置注释吞掉规则 | 已缓解；本阶段未新增 ignore 规则 |
| **R-36** | API 34+ 限制持续加严 | **部分缓解（仅结构）**：`preflightFor` 已就位；androidApp 委托与真机验证**未做** |
| **R-37** | **`run_script` 无法检测内容掏空** | **新增 OPEN**；现有缓解：矩阵注入 + W3 可 diff + 引擎层 2 反例 |
| R-29 | Shamir 生产化 | 未擅自实现；本阶段未触及 |
| R-31 | Android 编译 | **不声称已编译验证** |
| R-12 | 模块进程级沙箱 | 本阶段未触及 |
| **G-01** | SEC 计数器签名 | **路径确认，未伪造**；CR-010 计数器栏 `PENDING` |
| **F8** | 法务 L-01..L-12 | 状态不变：`SUBMITTED`，**0/12 答复** |

---

## 8. 未做的事

1. **未编译验证 `app/androidApp`** —— R-31
2. **未把 androidApp 的 `preflightApi34()` 改为委托 `preflightFor`** —— 授权范围外（R-36）
3. **未在真机上验证任何前台服务行为** —— R-31 / R-36
4. **未推送远端 / 未注册 runner** —— 需组织权限
5. **未实现 8b 任何内容** —— R-07 未答复
6. **未实现 attestation / TEE 密钥 / 凭据轮换** —— 需 Android 硬件
7. **未做任何真实设备互操作测试** —— 0 台设备
8. **未验证 EasyTier 两种 NAT 链路**
9. **未实现 Shamir 的 BN256 常数时间版本** —— R-29
10. **未实现模块进程级沙箱隔离** —— R-12
11. **未把 `run_script` 的内容掏空做成机械守卫** —— R-37
12. **未覆盖规则之间的相互作用** —— 矩阵按单条判定
13. **未重写 `self-test.sh` 的 25 条既有用例** —— 只补 expect 编号 + 13 条新增
14. **未把 `app/androidApp/**` 纳入 `freeze.lock` coverage** —— `G05-060` 已按安全属性逐项断言；哈希锁会把无关属性编辑也变成冻结变更
15. **未收录 T2/T3/T4/T5 因子类** —— 等旁听泄漏实测
16. **未开放 P1 locale** —— 需母语审校
17. **未代签 SEC 计数器签名**
18. **未修改任何已冻结 ADR** —— 仅契约 1 个字段名 + 规则 19 条，走 CR-010
19. **未启动 PROJECT-016** —— 依赖真机

---

## 9. 关联

`framework/docs/PROJECT-001H/01-injection-matrix.md` ·
`framework/docs/PROJECT-001H/02-gate-hardening.md` ·
`framework/docs/PROJECT-001H/03-risk-and-gates.md` ·
`framework/freeze/CHANGELOG-frozen.md` CR-010 ·
`framework/freeze/freeze.lock`（57）·
`tools/gate/runner.py` · `tools/gate/injection-matrix.py` ·
`tools/gate/self-test.sh` · `tools/gate/checks/backup-rules.sh` ·
`tools/gate/checks/gate-engine-integrity.sh` ·
`tools/gate/rules/GATE-03.yaml` · `tools/gate/rules/GATE-05.yaml` ·
`tools/gate/rules/GATE-07.yaml` · `tools/gate/rules/GATE-11.yaml` ·
`proto/onboarding/v1/onboarding.proto` ·
`server/src/registration/RegistrationCoordinator.kt` ·
`server/test/AccountStateMachineTest.kt` ·
`app/frontend-core/src/HostPolicy.kt` · `app/frontend-core/test/FrontendCoreTest.kt` ·
`reports/PROJECT-001G.md` · `reports/INDEX.md`

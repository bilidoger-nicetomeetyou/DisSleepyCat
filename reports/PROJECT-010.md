# PROJECT-010 报告：模块加载

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER / 模块系统 |
| 授权 | PROJECT-001G：范围限 `server/src/module/**` |
| 依据 | ADR-010 §10.1 / §10.2 / §10.3 |
| 结论 | **验收 5 条全部通过** |

---

## 1. 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 注册 / 注销 / 发现正常 | ✅ | `testRegisterActivateDiscoverUnregister` |
| 2 | 未签名模块拒绝 | ✅ | 空签名 / 错签名 / 篡改字段 / 未知发布者 4 类均拒 |
| 3 | 扩权尝试被拒 | ✅ | `testAccountReqMutationRejected`（ADR-009 M4） |
| 4 | classpath 自动发现不存在 | ✅ | `testNoClasspathDiscoverySurface` |
| 5 | 与 PROJECT-011 的 L0 白名单协同 | ✅ | `testGradingCoherentWithL0Whitelist` |

---

## 2. 注册流程的顺序

```
module_id 反向 DNS → 烧毁检查 → 必需字段 → canonicalization
→ API 窗口 → 发布者信任集合 → 签名 → artifact 摘要 → account_req 不可变 → 重复检查
```

**先查烧毁是因为它最廉价且是最强的拒绝理由**——一个被烧毁的 id 无需再看其它。

### 2.1 12 项必需字段（ADR-010 §10.1.2）

```
module_id  version  framework_api  kind  account_req  entrypoint
artifact_digest  publisher_key_id  signature  canonicalization
manifest_schema_version
```

缺一即 `REQUIRED_FIELD_MISSING`。另校验 `account_req ∈ 0..3`。

### 2.2 签名：Ed25519 + `deterministic-v1`

规范字节按**字段名字典序**拼接 `name v name v ...`，**排除 `signature` 字段本身**。

用字典序而非声明序，使**重排字段声明不改变签名**。

`testCanonicalBytesExcludeSignatureField` 断言换签名不改变规范字节。

### 2.3 API 窗口：**拒绝，不兼容化**

ADR-010 §10.1.4：「窗口外的模块**拒绝，不兼容化**
（不反射式改写、不忽略字段）。」

**为什么不做兼容化**：反射式适配会把"不兼容"变成"行为不确定"。
模块作者以为自己用的是 v2 语义，实际跑的是 v1——
而 v2 可能**收紧了字段语义**，静默适配会绕过该收紧。

---

## 3. 三条关键纪律

### 3.1 `module_id` **永不复用**（§10.1.5）

**为什么是安全条款**：若 `module_id` 可复用，攻击者可：

1. 注册模块 A（合法签名）→ 下线
2. 注册同 `module_id` 的恶意模块 B
3. 若系统用缓存的 A 的信任决策去放行 B → **签名验证被完全绕过**

因此 `unregister` 时 `module_id` 进入 `burnedModuleIds` **永久烧毁**，
无论那个模块后来是被拒、下线还是删除。

`testModuleIdNeverReused` 断言**不同版本**也不得复用。

### 3.2 `account_req` 对 `module_id + version` **不可变**（§10.1.7 / ADR-009 M4）

`accountReqBinding` 记录首次注册值。后续同 key 改值即 `ACCOUNT_REQ_MUTATED` 拒绝。

**这是"模块不得自行扩权"的核心**：若模块能把 L0 声明改成 L2，
分级就失去意义。

### 3.3 TOCTOU 防护：注册时 **+ 每次加载时**

§10.1.3 要求两处都验签名。实现进一步**每次加载重算 artifact 摘要**。

**为什么只重验签名不够**：注册后磁盘上的 artifact 可能被替换，
而 manifest 本身没变。重算摘要才能发现替换。

`testToctouDetectionOnLoad`：注册后改 1 字节 → `ARTIFACT_DIGEST_MISMATCH`，
且模块被置为 `REJECTED`。

---

## 4. classpath 自动发现**不存在**（验收 4）

这是**结构性**的，不是靠检查：

| 不做 | 理由 |
|---|---|
| 类路径自动发现 | §10.2.1「Registry 是运行时权威，不以类路径为准」 |
| 从路径加载代码 | §10.1.6「entrypoint 是描述符，不是加载指令」 |
| 运行时反射扩权 | §10.3.4「模块不得直接写账户账本」 |

`ModuleLoader.preLoad` 返回的 `LoadPlan` 只有三个 **String** 字段
（`moduleKey` / `entrypointDescriptor` / `frameworkApi`），
`testLoadPlanCarriesNoExecutableReference` 用反射断言**无任何 Class 或方法引用**。

`ModuleLoader` 本身是 `object` 且无实例方法（仅 `preLoad` / `validateEntrypoint`），
**不持有任何类加载器引用**——因此**不可能**发生 classpath discovery。

`ModuleLoader.validateEntrypoint` 拒绝 `classpath:` / `file:` / `http:` / `jar:` / `..` 前缀。

---

## 5. 分级协同（验收 5）

`ModuleRegistry.evaluateAvailability` **委托**给 PROJECT-013 的 `TierAvailability`——
两处实现必然漂移，因此不复制决策表。

| 级别 | 无账户时 | 依据 |
|---|---|---|
| L0 | `ALLOWED` | ADR-015 白名单成员，断网仍完整可用 |
| L1 | `DEGRADED` | **不是** pending（ADR-015 R15-C1） |
| L2 | `PENDING_ACCOUNT` | 需账户归属 |

`testOfflineCapableModuleMustBeL0`：`com.example.wallet` 建议级别 L2，
**不得**无理由声明为 L0（PROJECT-000 GR-02）。

---

## 6. 状态机与注销

| 状态 | 触发 |
|---|---|
| `REGISTERED` | 注册成功 |
| `ACTIVE` | 前置条件齐备 |
| `INACTIVE` | 前置条件缺失（`INSUFFICIENT_PREREQUISITE`，**非模态**呈现） |
| `REJECTED` | 加载时发现篡改 |

`registry_version` 随每次变更递增（契约 §10.2.6，客户端据此判断视图新鲜度）。

**注销是可审计的移除**：不删除该模块产生的账本/模板数据
（那些属于**数据**，不属于模块）——§10.2.5。

---

## 7. 独立佐证

PROJECT-001G 负向验证中向契约注入 `rpc LoadModuleFromPath`：

```
[FAIL] G09-030  -- RPC 存在
[FAIL] G11-010/011  -- 编译失败
[FAIL] G12-040  -- 冻结文件被改动
```

即 **classpath discovery 在契约层已被缺席锁定**，不只是实现层不做。

---

## 8. 未做的事

1. **未实现进程级沙箱隔离** —— 本层是**元数据**校验；隔离属宿主运行时
2. **未实现模块间依赖解析**（`dependencies[].min_version`）—— §10.3.5
3. **未实现分布式 registry 同步**（`WatchModuleRegistry` + `STORE_MODULE` ledger）—— 需多副本
4. **未实现 `framework_api` 的 minor 协商** —— 只做 major 窗口判定
5. **未做真实 artifact 分发与加载** —— 需可执行 artifact
6. **未实现模块网络访问代理** —— §10.3.2 约束记录在案，无实现

---

## 9. 关联

ADR-010（§10.1 准入凭证 / §10.2 运行时可达性 / §10.3 加载约束 / §10.4 接口冻结 F-13）·
ADR-009（M4 `account_req` 不可变 / F-16 非模态 / F-17 账户非门槛）· ADR-006（F-05）·
`proto/module/v1/module.proto` · `proto/framework/v1/framework.proto`（`ApiVersion`）·
`server/src/module/ModuleManifest.kt` · `server/src/module/ModuleRegistry.kt` ·
`server/test/ModuleRegistryTest.kt` ·
GATE-09（26 断言）/ GATE-02（34 断言）· `reports/PROJECT-011.md` · `reports/PROJECT-013.md`

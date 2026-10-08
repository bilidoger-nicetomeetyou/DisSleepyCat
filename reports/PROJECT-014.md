# PROJECT-014 报告：节点能力

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | SERVER / 节点能力 |
| 授权 | PROJECT-001G：范围限 `server/src/capability/**` |
| 依据 | ADR-003（节点对等）+ ADR-004（capability 语义） |
| 结论 | **验收 5 条全部通过** |

---

## 1. 验收逐条结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 能力声明一致（握手侧与节点侧） | ✅ | `testTwoCapabilitySystemsAreDistinct` |
| 2 | capability 租约到期正确触发 | ✅ | `testLeaseExpiryReleasesClaim` |
| 3 | 伪造能力被拒绝 | ✅ | 4 类伪造形态均拒 |
| 4 | 与 PROJECT-013 的 tier 判定一致 | ✅ | `testTierMappingConsistentWith013` |
| 5 | 与 PROJECT-011 的 L0 白名单协同 | ✅ | `testCooperativeWithL0Whitelist` |

---

## 2. 两套能力系统**必须区分**（验收 1）

这是本卡最容易被做错的地方：

| | `FrontendCapability`（PROJECT-002） | `NodeCapability`（本卡） |
|---|---|---|
| 数量 | **恰好 5 项**，永久 | 按需注册，**数量不限** |
| 含义 | 前端**实现**了哪类交互能力 | 本节点**提供**哪项服务 |
| 绑定 | 契约枚举，编译期固定 | 运行时注册，带租约 |
| 编号空间 | 1..5，`reserved 100..199` | `capability_id` 字符串 |

**为什么不得混淆**：把 `NodeCapability` 当成前端能力集合，
会让"服务提供方"变成"能力白名单"——进而让路由**依赖某台设备的实现细节**。

`testTwoCapabilitySystemsAreDistinct` 断言：注册 2 项节点能力后，
握手**不新增也不删除**任何节点能力。

---

## 3. 六条不可让步的约束

| # | 约束 | 契约 | 实现 |
|---|---|---|---|
| 1 | `owner_node_id` **服务端填充**，客户端不得指定 | P3 | `claimedByNodeId != ownerNodeId` → `OWNER_MISMATCH` |
| 2 | 未探测的广告**不得被路由依赖** | P4 | `routable` 要求 `verified`；`requires` 只接受已验证 |
| 3 | 租约到期后 claim 失效 | P5 | `validAt` 过滤；**无需协调** |
| 4 | `NodeRole` 是**描述性**的，**不携带权限** | P1 | 仅从 `kind` 推导 |
| 5 | `registry_seq` 供反熵比对 | P6 | 单调递增 + `antiEntropyGap` |
| 6 | 隐含降级标记 | P1 | `degraded = !identity.hasTee` |

---

## 4. 租约：为什么有关键上下界（验收 2）

```kotlin
LeasePolicy.DEFAULT = LeasePolicy(
    minDurationMs = 5 * 60_000L,    // 下界
    maxDurationMs = 30 * 60_000L,   // 上界
)
```

| 边界 | 违反的后果 |
|---|---|
| **无上限** | 等价于"永久 claim" → 节点掉线后能力**永久悬挂** → 路由指向幽灵 owner |
| **下界 5 分钟** | 过短租约会让时钟偏移（R-11）导致的误判频繁发生 |
| **上界 30 分钟** | 掉线后最迟 30 分钟释放其能力 |

`testLeaseLengthBounded` 断言永久租约与 1 秒租约**均被拒**。

### 4.1 到期即失效，**无需协调**

```kotlin
assertTrue(reg.validAt(NOW + LEASE).isEmpty(), "到期即失效")
assertEquals(1, reg.expiredAt(NOW + LEASE).size, "记录仍在，供反熵比对")
```

记录**不删除**——P6 的反熵需要历史序号做比对。

### 4.2 租约过期后**他人可接管**

租约未过期时 B 抢 → `LEASE_ALREADY_HELD`；
过期后 → 允许。这是分布式能力转移的正常路径。

---

## 5. 伪造能力的四类形态（验收 3）

| 形态 | 拒绝码 | 依据 |
|---|---|---|
| **冒名**：声称者 ≠ 拥有者 | `OWNER_MISMATCH` | P3 |
| **依赖未验证能力** | `REQUIRED_CAPABILITY_MISSING` | P4 |
| **保留前缀** | `IllegalArgumentException` | P1 |
| **重复声明** | `DUPLICATE_CLAIM` | 应使用 `renew` |

---

## 6. 描述性角色不携带权限

```kotlin
enum class NodeRole {
    UNSPECIFIED, CAPTURER, INFERER, WITNESS, REPLICA, TRANSPORT_RELAY
}   // 6 个，无任何主控/管理员角色
```

契约 `:51` 永久保留 `ROLE_MASTER / ROLE_PRIMARY / ROLE_ADMIN / ROLE_LEADER / ROLE_ROOT`。

`testNoMasterRoleExists` 逐一断言这 5 个词**不出现在**任何角色名中。

**角色由 `kind` 推导**，不由 `priority` 或节点自述推导——
否则就成了"角色即权限"的滑坡。

`deriveRole` 只做 6 种固定映射，**无任何优先级参与**。

---

## 7. 降级标记（ADR-005 §5.1.4）

```kotlin
val degraded = !identity.hasTee
```

无 StrongBox 的软件密钥节点，其所有能力**必须**带 `degraded` 标记。

`testSoftwareKeyNodeMarkedDegraded` 断言软件密钥身份的能力确实带标记。

这与 PROJECT-003 的 `maySignAccountLevel = hasTee` 构成**同一纪律的两端**：
软件密钥节点不能声称账户级签名权，其**提供的能力**也必须自报降级。

---

## 8. 反熵（P6）

```kotlin
fun antiEntropyGap(capabilityId: String, remoteSeq: Long): Long? =
    if (local.registrySeq == remoteSeq) null else local.registrySeq - remoteSeq
```

`null` 表示无需同步。未知能力的缺口 = 对端持有的 seq。

---

## 9. 独立佐证

PROJECT-001G 负向验证中向契约注入 `ROLE_MASTER = 90`：

```
[FAIL] G08-010  -- 枚举值存在
[FAIL] G11-051  -- 缺席契约条目：ROLE_MASTER 出现
[FAIL] G12-040  -- 冻结文件被改动
```

即**节点对等**在契约层已被缺席锁定。

---

## 10. 未做的事

1. **未实现 capability 探测逻辑** —— `verified` 由调用方传入；探测属宿主运行时
2. **未实现 capability gossip / 反熵传输** —— 只有缺口计算
3. **未实现 capability 与 L0 白名单的双向联动** —— 仅测试中验证一致性
4. **未实现虚拟 IP 与 capability 的绑定** —— 归属 PROJECT-004/016
5. **未做多节点分布式验证** —— 0 台设备
6. **未实现 `WatchCapability` 流式订阅** —— 需传输层

---

## 11. 关联

ADR-003（节点对等 / 能力驱动 / 零权限角色）· ADR-004（F-10 网段 / mTLS）· ADR-005（F-01 TEE / §5.1.4 降级）·
ADR-015（断网 L0 白名单 / R15-C1）· ADR-009（F-17 账户非门槛）·
`proto/node_capability/v1/node_capability.proto`（`:8` 角色无权限 / `:38` reserved /
`:43` NodeRole / `:51` 主控类保留 / `:65` NodeCapability / `:78` verified P4 /
`:79` 租约 P5 / `:81` derived_role P1 / `:83` registry_seq P6）·
`server/src/capability/CapabilityRegistry.kt` · `server/test/CapabilityRegistryTest.kt` ·
GATE-08（22 断言）· `reports/PROJECT-002.md` · `reports/PROJECT-011.md` · `reports/PROJECT-013.md`

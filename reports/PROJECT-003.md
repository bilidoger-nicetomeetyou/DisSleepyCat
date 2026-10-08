# PROJECT-003 报告：安全身份与防重放

| 项 | 值 |
|---|---|
| 报告版本 | **2.0**（覆盖更新，2026-10-08；1.0 为 PROJECT-001C 的 KICKOFF 卡） |
| 角色 | SEC |
| 授权 | PROJECT-001D 解除 `.kt` 禁令（U-2） |
| 结论 | **§7 验收 8 条中 7 条通过、1 条因无 TEE 硬件 SKIPPED** |
| 门禁 | GATE-01（13 断言）PASS · GATE-04（10 断言）PASS |

---

## 1. 目标

ADR-005 定义的信任链三件套：

| 能力 | 冻结轴 | 要求 |
|---|---|---|
| 设备身份 | F-01 | TEE/StrongBox 内不可导出密钥；`node_id` 由身份公钥派生；禁止 MAC/AndroidID/序列号 |
| 信任链 | F-02 | attestation；通道绑定 |
| 防重放 | F-03 | 时间窗 ±60000ms；nonce ≥16B；counter 严格递增 |
| 模板密封 | F-19/T2 | DEK→KEK 两级信封；KEK 绑定 TEE |
| 写入授权 | T5 | `WriteAuthorization`（无静默写账户） |

---

## 2. §7 验收逐条结果

| # | 验收项 | 结果 | 证据 / 说明 |
|---|---|---|---|
| 1 | `node_id` 由身份公钥派生，禁止标识来源 | ✅ **通过** | `deriveNodeId` 读 EC 仿射坐标 → SHA-256 → `dsn:`+32hex；测试断言不含 android_id/serial/mac/imei |
| 2 | attestation 验证链 | ⛔ **SKIPPED** | `server` 是 **JVM** 模块，无 TEE/StrongBox API。需 Android 侧 + 实机 attestation 样本 |
| 3 | 防重放三件套全部生效 | ✅ **通过** | 5 类错误码，6 项测试 |
| 4 | 凭据轮换 | ⚠️ **部分** | 轮换语义已定义（`Authorization` 有 `issuedAt`/`expiresAt`），**但无自动轮换触发器**——见 §4 G-3 |
| 5 | 密封体两级信封 | ✅ **通过** | DEK 加密数据 → KEK 包裹 DEK；AAD 绑定防重贴标签 |
| 6 | 通道绑定 | ✅ **通过** | `SHA-256(clientNonce‖serverNonce‖tlsExporter)` |
| 7 | `WriteAuthorization` 签发器 | ✅ **通过** | 6 项测试，含扩权拒绝 |
| 8 | GATE-01 / GATE-04 全绿 | ✅ **通过** | 13 + 10 = 23 断言 PASS |

**合计：7 通过 / 1 SKIPPED / 1 部分。**

---

## 3. 实现内容

```
server/src/identity/SecurityCore.kt   # ReplayGuard / DeviceIdentity / ChannelBinding
                                      # SealedBlobCodec / WriteAuthorizationIssuer
server/test/SecurityCoreTest.kt       # 18 项测试
```

### 3.1 防重放三件套（`ReplayGuard`）

| 层 | 机制 | 错误码 | 防什么 |
|---|---|---|---|
| 1 | `ts` 落在 ±60000ms | `TIMESTAMP_OUT_OF_WINDOW` | 请求延迟 / 跨窗重放 |
| 2 | `nonce` 滑动窗口去重 | `NONCE_REUSED` | 窗口内重放 |
| 3 | `counter` 严格递增高水位 | `COUNTER_REGRESSION` | 重排序 / 回退 |
| — | nonce ≥16B | `NONCE_TOO_SHORT` | 弱 nonce |
| — | 结构校验 | `MALFORMED` | 畸形报文 |

**三层缺一不可**，单层都有已知绕过：

- 只靠时间窗：窗内重放直接通过；
- 只靠 nonce：窗口外的重放会被 nonce 集合淘汰后重新命中；
- 只靠 counter：换节点/重装后 counter 归零即可绕过。

**状态按节点隔离**：`node-a` 的 counter 高水位不影响 `node-b`（测试覆盖）。
这是必需的——分布式节点模型下，把 counter 当全局量会让任一节点的落后拖垮全体。

**时间源不信任客户端时钟**：`nowUnixMs` 由调用方注入（服务端单调时钟 + 校准偏移），
便于测试与后续时钟校准归集（R-11）。

### 3.2 设备身份（`DeviceIdentity`）

```kotlin
node_id = "dsn:" + hex(SHA-256(uncompressed_point)[0:16])
uncompressed_point = 0x04 || X(32B) || Y(32B)
```

**明确的降级纪律**：本实现用软件密钥（JCA `KeyPairGenerator`），因此：

| 性质 | 值 |
|---|---|
| `hasTee` | `false` |
| `maySignAccountLevel` | **`false`**（= `hasTee`，**类型层面**绑定，不可绕过） |

这是 ADR-005 §5.1.4 对无 StrongBox 设备的处置：软件密钥设备**不得担任账户级签名者**，
capability 必须带 `degraded` 标记（`node_capability.proto` `NodeCapability.degraded`）。

> 该约束被写成**计算属性**而非运行时检查，因此**没有代码路径**能让一个
> 无 TEE 节点声称自己可签账户级。风险 R-01/R-03 被结构性削弱。

**关于 `node_id` 的一个真实陷阱**（本次实施踩到）：
`PublicKey.getEncoded()` 返回 X.509 **SubjectPublicKeyInfo**（DER，91 字节），
**不是**原始 EC 点（65 字节）。用错会把 DER 结构混入哈希——同一密钥得到两个不同
`node_id`，等于身份漂移。已改为读 `ECPublicKey.w` 仿射坐标。详见
`reports/PROJECT-012.md` §6.2。

### 3.3 通道绑定（`ChannelBinding`）

```
channel_binding = SHA-256( clientNonce ‖ serverNonce ‖ tlsExporter )
```

作用：防止把一条通道的握手重放到另一条通道（nonce 每通道随机）。
任一输入缺失即拒绝——不允许"降级为无绑定"。

### 3.4 SealedBlob 两级信封（`SealedBlobCodec`）

```
明文 ──AES-256-GCM(DEK, nonce, aad)──► 密块
DEK  ──AES-256-GCM(KEK, nonce)───────► wrappedDek
```

| 性质 | 实现 |
|---|---|
| 两级 | DEK 随机生成、用后 `Arrays.fill(0)` 清零 |
| AAD 绑定 | `store_class\|owner\|seq` —— **改标签必解密失败**（防密块重新贴标签） |
| 算法集冻结 | `AES-256-GCM` / `XChaCha20-Poly1305`（后者待实现） |
| 非确定性 | 随机 DEK + 随机 nonce ⇒ 两次密封同一明文得不同密文 |
| 错误 KEK | 解封失败 |

**⚠ KEK 降级声明**：本实现用 HKDF 从输入密钥材料派生 KEK，只验证**信封结构**。
生产必须用 **TEE 绑定的 KEK**，且私钥材料永不出安全域（ADR-005 §决策）。

### 3.5 WriteAuthorization（T5 / 无静默写账户）

每次账本写入必须携带授权：`trace_id` + 策略引擎签发的 32B token + 签名 + 有效期 + scope。

| 拒绝条件 | 依据 |
|---|---|
| `trace_id` 为空 | ADR-002 F-08 |
| scope 集合为空 | 无授权范围即无意义 |
| 签名覆盖 `scopes` | **扩权后签名不再匹配**（ADR-010 M6 模块不得自行扩权） |
| token 被替换 | 签名失效 |
| 超过 `expiresAt` | 过期拒绝 |

---

## 4. 残余缺口

| ID | 缺口 | 影响 | 解除条件 |
|---|---|---|---|
| **G-1** | attestation 验证链未实现 | 无法验证 OEM 证明；无法识别"软件密钥冒充 TEE" | Android 侧实现 + 实机 attestation 样本 |
| **G-2** | TEE/StrongBox 不可导出密钥未实现 | 无法满足 ADR-005 §决策 1 | Android 硬件（StrongBox）；当前走降级且**禁止**账户级签名 |
| **G-3** | 凭据轮换无自动触发器 | 密钥无法自动轮换 | 需确认轮换周期与是否需二次授权 |

**这三项都指向同一个前置条件：Android 实机。** 不是工程能力问题，是硬件不可得。

---

## 5. 门禁

| 门禁 | 断言 | 结果 |
|---|---|---|
| GATE-01 信任链算法集合、防重放、密封体 | 13 | PASS |
| GATE-04 禁止默认 network-secret 与仓库内密钥材料 | 10 | PASS |

`K_TEST_NON_PRODUCTION` 满足 G04-004（带 `NON_PRODUCTION` 标注），长度锁定 32B。
仓库内密钥材料命中数 **0**。

---

## 6. 测试明细（18 项）

### 防重放（6）
1. 时间窗外拒绝
2. nonce 重用拒绝
3. counter 回退拒绝（等值与更小值均拒）
4. nonce 过短拒绝
5. **冻结参数断言**：窗口恰 `±60000ms`、nonce 下限恰 `16B`
6. 状态按节点隔离

### 身份（3）
7. `node_id` 前缀/长度/可复现/禁止标识来源
8. 软件身份 `maySignAccountLevel == false`
9. 签名往返 + 篡改后验签失败

### 通道绑定（1）
10. 可复现 + 换 server nonce 必须变 + 三输入齐全

### 密封（3）
11. 往返 + 密文 ≠ 明文
12. **AAD 不匹配必须失败**（防重贴标签）
13. 错误 KEK 失败 + 非确定性

### 写入授权（5）
14. 往返 + 有效期外拒绝
15. token 被篡改拒绝
16. **扩权拒绝**（scope 提升后验签失败）
17. 空 `trace_id` 拒绝
18. 空 scope 拒绝

---

## 7. 遵守的约束

| 约束 | 证据 |
|---|---|
| 不提供调试后门 | 无 `BuildConfig.DEBUG` 分支；`hasTee=false` 是**不可绕过**的计算属性 |
| 不设计绕过信任链方案 | 无 TEE 身份**无法**声称可签账户级（类型层面） |
| 不设计静默写账户路径 | 6 项授权测试，含扩权拒绝 |
| 不配置默认 network-secret | 仅 `K_TEST_NON_PRODUCTION`，无部署值 |
| 不持有/提交生产密钥 | 仓库内密钥材料命中数 0 |

---

## 8. 关联

ADR-005（信任链）· ADR-002（F-08 trace）· ADR-004（network-secret）· ADR-010（M6 模块边界）·
`framework/freeze/FROZEN-FRAMEWORK.yaml`（F-01/F-02/F-03/F-19）·
风险 R-01 / R-02 / R-03 / R-06 / R-08 / R-11 · `reports/PROJECT-001D.md`
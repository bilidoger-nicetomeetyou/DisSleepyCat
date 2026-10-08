# 派生函数冻结规范 — `deterministic-v1` + `account_id`

> 状态: FROZEN。权威来源。`tools/contract/fixtures/` 下的测试向量由本规范生成。
> 依据: ADR-006 §6.1 (F-04)、ADR-001 R5。
> 受众: 每一个实现 `account_id` 派生的节点（Kotlin / 未来其他语言）。

---

## 0. 为什么这份规范存在（R-10）

账户**永久不可撤销、不可重注册**（约束 7）。因此"同一个人在两个节点上算出不同的
`account_id`"不是 bug，而是**永久的、无法修复的数据损坏**：框架没有"合并两个账户"
的操作，因为合并就是删除其中一个。

这个文件的目的，是让 `account_id` 的计算**完全由内容决定**，从而与下列全部因素无关：

| 无关因素 | 为什么会无关 |
|---|---|
| 执行节点是谁 | 不读 `node_id` |
| 采集时间 | 不读时间戳 |
| 采集顺序 | 记录按 `template_id` 排序后编码 |
| 记录发现顺序 | 同上 |
| 设备型号 | 不读 |
| 网络分区/副本来源 | 不读 |
| 模板记录的插入顺序 | 排序消除 |
| 会话 id / 流水线 trace_id | 不读 |
| 辅助数据（活体标定等） | 显式排除 |

**任何把上表任一项纳入编码的实现，都会引入 R-10 缺陷。** 门禁
`tools/gate/gate-account-id.sh` 按本规范逐字符比对。

---

## 1. `deterministic-v1` 规范字节布局

长度前缀 TLV。所有长度与整数为大端序（network byte order）。
**不使用 protobuf 序列化作为输入**：protobuf 的默认值省略、map 顺序、
字段声明顺序都会引入实现差异风险；TLV 是显式的、可逐字节审计的。

```
uint32be 表示无符号大端 4 字节整数。
len      表示其后负载的字节长度。
```

### 1.1 Bundle 顶层

```
canonical_template_bundle :=
  TLV( 0x01, utf8("deterministic-v1") )      # 规范 ID
  TLV( 0x02, uint32be(1) )                    # bundle schema version
  TLV( 0x03, uint32be(record_count) )
  records                                   # 见 1.2，顺序固定
  TLV( 0x20, concat0(sorted_unique_modality_names) )   # 模态集合，0x00 连接，升序
```

### 1.2 Record

```
record :=
  TLV( 0x11, utf8(modality_name) )      # 枚举【名称】，不是数字（见 1.3）
  TLV( 0x12, utf8(algorithm_id) )       # 必须在白名单内（见 1.6）
  TLV( 0x13, utf8(quantisation_id) )    # 必须在白名单内（见 1.6）
  TLV( 0x14, template_ref_bytes )       # 量化后的模板记录本体（长度由 0x14 自身给出）
```

记录**不含**任何版本字段（§1.5），也**不含** `template_id`（§1.7）。
`template_ref` 必须是 `quantisation_id` 所声明方案的**量化后**字节串，
按该方案声明的定长小端布局；不得对其做任何再解释。

### 1.3 关键决策：模态与算法用**名称**而非**数字**

如果用枚举数值编码，那么一次"为了可读性而重排枚举"就会改变所有人的
`account_id` —— 而账户不可撤销、不可重注册，这类改动无法回滚。

因此：**标识类字段一律编码枚举/算法的稳定名称字符串。**
名称是语义标识，不是实现细节；数值是实现细节。

### 1.4 显式排除项（`EXCLUDED_FROM_DERIVATION`）

以下字段在任何情况下都**不得**出现在 `deterministic-v1` 的输入中：

```
node_id, virtual_ipv4, device_id, device_model, hardware_serial,
created_at_unix_ms, updated_at_unix_ms, first_linked_unix_ms,
capture_session_id, capture_frame_seq, trace_id, pipeline_stage,
sample_provenance_node_ids, seal_alg, wrapped_dek, blob_nonce, aad,
witnesses, registry_seq, ledger_version, commitment_value,
auxiliary_data (all kinds), retention_class, shard_index,
blinding (承诺开启因子), policy_version, policy_signature,
entry_digest, prev_entry_digest
```

注意 `auxiliary_data` 被整体排除：辅助数据按 ADR-006 A3 显式非身份性，
它变化不应改变账户身份（ADR-014 去标识化销毁辅助数据也不应影响身份）。

### 1.5 FIX-001：`record_version` 必须**不参与**身份派生

PROJECT-001 编写 D1 向量时，fixture 校验器报出规格自相矛盾：初稿 §1.2 把
`record_version` 编进了 record（tag `0x15`），而 D1-005 的意图却是"版本不参与身份"。
两条同时成立不可能。裁决如下：

> **`record_version` 属于 `EXCLUDED_FROM_DERIVATION`。tag `0x15` 从规范编码中移除。**

理由链（这是本 fixture 专项最有价值的一次发现）：

1. `AugmentAccount` 成功后会递增模板记录的 `version`（`account.proto`
   `TemplateRef.version`）。这是账户增强机制本身，不是异常。
2. 若版本参与派生，则**每次增强都会改变 `canonical_template_digest`，
   进而改变 `account_id`**。
3. 账户**不可撤销、不可重注册**（约束 7），系统里不存在"合并两个账户"的操作
   —— 合并即删除其中一个。
4. 因此版本参与派生 = 身份分叉 = 永久不可修复的数据损坏。

推广规则：**任何会随时间单调递增的字段都不得参与身份派生**。当前已确认属此类的
字段：`record_version`、`template_ref.version`、`auxiliary_data.*`、
`commitment_version`、`witnesses`、`registry_seq`、`ledger_version`。

fixture `account-id-vectors.json` 的 `D1-005-version-not-identity-bearing`
把 `record_version: 7` 放在 `annotations`（派生输入之外）来固化这条裁决。

---

## 1.6 FIX-002：派生输入的**定义域封闭**（PROJECT-001B 闭环审计）

PROJECT-001B 对本规范做了一次对抗性审计：向派生函数投喂各种"规范未定义"的输入，
观察是否会产生不可预期的 `account_id`。发现 **6 个缺口**，全部封闭。

审计的核心问题：**"接受一个规范未定义的输入"等同于"定义了它自己的行为"。**

### G-1（严重）排序键曾是非内容字段

| 项 | 值 |
|---|---|
| 原状 | 记录按 `template_id` 排序 |
| 缺口 | `template_id` 是**非内容字段**。两个节点为同一逻辑记录分配了不同的 `template_id`（例如节点 A 生成 `t-face-01`、节点 B 生成 `zzz-99`），排序结果不同 → 规范字节不同 → **digest 不同 → 身份分叉** |
| 裁决 | **排序键改为编码后的记录字节（升序）**。`template_id` 完全退出派生，既不编码也不排序 |
| 效果 | 派生结果**只由记录内容决定**，与任何标识符无关 |
| 固化 | fixture `D1-006-template-id-independent` |

> 这是 R-10 最隐蔽的一种形态：它在单节点测试中永远正确，只有跨节点才会暴露。

### G-2（严重）空 bundle 曾被接受

原状：`{"records": []}` 可以派生出一个 `account_id`。
缺口：意味着"什么都没有采到"也能产生身份。
裁决：**拒绝空集合**，模板至少含 1 条记录。固化：`D1-007`。

### G-3 重复记录曾被接受

两条编码字节完全相同的记录，语义歧义（算 1 条还是 2 条？不同实现可能不同处理 → 又是 R-10）。
裁决：**拒绝**，按编码后字节判重。固化：`D1-008`。

### G-4 未知 algorithm_id / quantisation_id / modality_name 曾被静默接受

缺口：换模型或换量化方案会**静默改变身份**。而"换模型"是产品上迟早会发生的事
（提升识别率），如果它隐式 fork 身份，将是灾难。
裁决：**冻结白名单**，不在白名单内一律拒绝：

| 白名单 | 当前取值 |
|---|---|
| `ALLOWED_MODALITY_NAMES` | `MODALITY_VIDEO_RGB`、`MODALITY_VIDEO_IR`、`MODALITY_AUDIO_PCM`、`MODALITY_IMU`、`MODALITY_DEPTH` |
| `ALLOWED_ALGORITHM_IDS` | `enc-arcface-r100-v1` |
| `ALLOWED_QUANTISATION_IDS` | `int8-symmetric-per-channel-v1` |

新增任一取值属**冻结面变更**：需 FROZEN-CHANGE + ARCH/SEC 双签 + 重跑全部 fixture。
固化：`D1-004`、`D1-009`、`D1-010`。

### G-5 无规模上限

裁决（上限值本身也是冻结参数）：

| 上限 | 值 |
|---|---|
| `MAX_RECORDS` | 256 |
| `MAX_RECORD_BYTES` | 65536 |
| `MAX_BUNDLE_BYTES` | 1 MiB |

超限**拒绝**，绝不截断（截断会静默改变身份）。固化：`D1-012`、`D1-013`。

### G-6 空 `template_ref` 曾被接受

一条没有任何内容的模板记录不应构成模板。裁决：**拒绝**。固化：`D1-011`。

### 1.6.1 永久承诺（Permanence Commitment）

以下三项一旦发布即**永久承诺**，变更等同破坏不可撤销性：

1. `CANONICALIZATION_ID = "deterministic-v1"` —— 若改用 `v2` 编码，
   同一模板会得到不同 digest → **全量身份分叉**。因此本规范**不得**演进出 v2。
2. `BUNDLE_SCHEMA_VERSION = 1`
3. `K_framework`（长度固定 32 字节，见 §3.1）

固化：`D4-05-key-length-pinned`（K 长度即安全参数）。

---

## 1.7 `template_id` 的地位

`template_id` 仍存在于契约（`account.proto` `TemplateRef.template_id`），
用途是**存储索引与审计**。它**不是**身份派生输入。

> 这一点值得强调：字段"存在于契约中"不等于"参与身份派生"。
> 二者的区别由 `EXCLUDED_FROM_DERIVATION` 与本节共同界定，并由门禁机械校验。

---

## 2. `canonical_template_digest`

```
canonical_template_digest = SHA-256( canonical_template_bundle )      # 32 bytes
```

算法冻结：`SHA-256`。不接受 `SHA-512`、`BLAKE3` 或"取更长再截断"的变体。

---

## 3. `account_id`

```
mac        = HMAC-SHA256( key = K_framework, msg = canonical_template_digest )   # 32 bytes
account_id = base64url_nopad( mac[0:16] )        # 恰好 128 bit
```

| 项 | 冻结值 |
|---|---|
| 密钥 | `K_framework`，32 字节，框架级冻结盐 |
| MAC | HMAC-SHA256 |
| 截断 | 恰好前 16 字节（128 bit） |
| 编码 | base64url **无填充**（`base64url(mac[0:16])`，去掉 `=`） |

### 3.1 `K_framework` 的处置

- **绝不进入仓库。** 仓库内只存在 `K_test`（fixture 用，非生产密钥）。
- 绝不进入构建产物可被读取的部分；构建期注入。
- 绝不随节点下发；节点在构建时静态获得。
- 门禁 `tools/gate/gate-no-secret-material.sh` 扫描仓库，出现 32 字节以上
  的 hex/base64 常量即 fail（`K_test` 在 `fixtures/` 下有显式白名单，
  且必须带 `NON_PRODUCTION` 标注）。

### 3.2 为什么截断到 128 bit

节点规模上限由 `10.144.144.0/24` 决定（253 个节点，`ADR-004`）。
生日碰撞概率 ≈ n²/(2·2¹²⁸)：n = 10⁶ 时约 1.5×10⁻²⁶。
128 bit 足够，同时避免把账户 ID 变成长度标识符。

---

## 4. 测试向量

见同目录：

| 文件 | 内容 |
|---|---|
| `account-id-vectors.json` | D1 基础向量 + 负例 |
| `same-person.json` | D2 同人多次独立采集 → 同一 `account_id` |
| `different-person.json` | D3 不同人 → 不同 `account_id` |
| `collision-boundary.json` | D4 截断边界与碰撞边界 |

执行：`tools/contract/fixtures/run-fixtures.sh`（GATE-02 的 fixture 部分）。
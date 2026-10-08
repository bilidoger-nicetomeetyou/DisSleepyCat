# ADR-016 append-only 账本 checkpoint 压缩策略

| 字段 | 值 |
|---|---|
| 状态 | **ACCEPTED**（PROJECT-001C 裁决 G-02） |
| 影响面 | `storage.proto`、`account.proto` |
| 冻结面 | 不新增；**严格受约束于** F-19（append-only）与 F-05（不可撤销） |
| 风险 | R-16（存储增长） |

## 背景

账本仅 append（F-19），永不删除、永不覆盖。这带来一个必然结果：
**存储随时间单调增长**。

`AugmentAccount` 每次成功都追加条目；每次注册、每次见证都追加。节点长期运行后，
单个 `ledger_key` 下的条目数会无界增长。

问题：如何在**不违反 append-only** 的前提下控制存储？

## 决策

### 1. 先明确被否掉的做法

| 做法 | 拒绝原因 |
|---|---|
| `Delete` / `Truncate` / `Compact` RPC | 直接破坏 F-19。契约中**不存在**（GATE-02 断言）。 |
| 保留最近 N 条，丢弃旧条目 | 删除路径。 |
| 只保留最新 Merkle root，丢弃中间 checkpoint | checkpoint 不是账本条目，但会丢失分歧证明能力（见下）。 |
| 用数据库层的自动归档/TTL | 后端实现不得改变账本语义（T1）。 |

**结论：条目一个都不能丢。** 那么压缩的对象只能是**索引与证明结构**。

### 2. 分层结构

```
逻辑条目 (append-only，永不删除)          <- 语义真相，不可动
    ↓ 索引
分段校验点 (Segment Checkpoint)           <- 可合并（不丢条目）
    ↓
全局 Merkle checkpoint                   <- 每个分段一个 root
```

#### 2.1 Segment Checkpoint（新增，可合并）

```proto
message SegmentCheckpoint {
  string ledger_key = 1;
  uint64 from_seq = 2;          // 覆盖区间下界（含）
  uint64 to_seq = 3;            // 覆盖区间上界（含）
  // 该区间所有条目 digest 的累积哈希（按 seq 升序链式）
  bytes segment_root = 4;
  uint32 entry_count = 5;
  // 该区间内所有 witness 的累积哈希
  bytes witness_aggregate = 6;
  int64 created_at_unix_ms = 7;
  repeated CryptoProof witnesses = 8;   // >= 2
}
```

关键：`segment_root` 是**累积**的，不是替代。合并两个分段只是把
`segment_root` 再链式哈希一次，条目本身与区间信息全部保留。

#### 2.2 折叠（Fold）而非删除

```
fold(C1, C2) -> C
  C.from_seq = min(C1.from_seq, C2.from_seq)
  C.to_seq   = max(C1.to_seq,   C2.to_seq)
  C.segment_root = H(0xF1 || C1.segment_root || C2.segment_root)   # 域分离标记
  C.entry_count  = C1.entry_count + C2.entry_count
  C.witness_aggregate = H(0xF2 || C1.witness_aggregate || C2.witness_aggregate)
```

折叠是**纯函数**：给定同样的分段集合，结果必然相同 → 任意节点可独立验证，
不需要协商。**这也意味着它不引入共识问题**（避免 LWW 类风险，ADR-003 P3）。

#### 2.3 读路径

- 近期条目：从明文条目直读。
- 远期条目：从分段校验点定位区间，若需要细节再按区间展开
  （`Read(from_seq, page_size)` 不变，分段只是索引加速）。

### 3. 触发策略

| 条件 | 动作 |
|---|---|
| 某 `ledger_key` 条目数 ≥ `fold_threshold`（建议 4096） | 生成 SegmentCheckpoint |
| 同区间已有分段且新区间紧邻 | 折叠（连续 ≥ 8 段时强制） |
| 存储压力告警 | 提高折叠频率（**只增加分段，不删条目**） |

阈值是**自适应轴**（`FROZEN-FRAMEWORK.yaml` 的 `adaptive_axes`），
变更需 POLICY 记录，**不影响存量条目**。

### 4. 永久性证明的更新

`PermanenceAttestation`（ADR-014 / `account.proto`）引用 `checkpoint_ref`。
折叠后该引用需要更新为**新的全局 checkpoint**。

这里有一个必须显式处理的张力：**永久性证明依赖 checkpoint，而 checkpoint 可被折叠。**

处理方式：
1. 折叠是纯函数且链式累积 → 历史 checkpoint 的 root **可以**从最新 root 验证
   （若保留折叠路径记录）。
2. 因此 `PermanenceAttestation` 必须记录**折叠链的根**而非某一次快照，
   或同时保留入口 checkpoint 与折叠链指针。
3. **永久性证明不得因为折叠而失效**——这是不可撤销性的证明基础，
   折叠只是压缩索引。

### 5. 与其它约束的相容性

| 约束 | 影响 |
|---|---|
| F-19 append-only | **条目零删除**；只折叠索引 |
| F-05 不可撤销 | 折叠链可验证 ⇒ 永久性证明持续成立 |
| F-04 唯一性 | 不涉及（`account_id` 由内容派生，与账本长度无关） |
| 分布式一致 | 折叠是纯函数 ⇒ 任意节点可独立得到相同结果，无共识需求 |

## 理由

- **语义与索引分离**是唯一出路：条目是语义真相（法律与审计需要），索引是实现细节
  （可以优化）。
- **折叠是纯函数**这一点是关键设计：它把"压缩"变成了可验证的确定性操作，
  不引入选主、不引入 LWW、不需要额外共识——完全符合 ADR-003 的对等模型。
- **域分离标记**（`0xF1`/`0xF2`）防止把折叠哈希误当条目哈希。
- 触发策略只调整**分段频率**，永不触碰条目，因此不存在"为了省空间删数据"的路径。

## 替代方案（被拒）

| 方案 | 拒绝原因 |
|---|---|
| 删除旧条目 | 破坏 F-19；且丢失审计与永久性证明能力。 |
| 保留最近 N 条 | 同上。 |
| 用 KV 的 TTL 特性 | 后端语义漂移；TTL 删除是删除路径。 |
| 选举一个节点做压缩协调者 | 破坏对等（ADR-003 P1）；且纯函数折叠根本不需要协调。 |
| 只保留 Merkle root 丢弃所有分段 | 丢失"某区间是否 settled"的可证明性。 |
| 压缩时重算并覆盖 root | 覆盖即删除路径；且不可验证。 |
| 把账本搬到中心存储 | 引入中心，且中心可篡改而无法证伪。 |

## 影响

**正面**
- 存储增长从"无界且线性"变为"条目线性 + 索引亚线性"。
- 压缩无需协调、无共识、无选主。
- 永久性证明通过折叠链保持可验证。

**负面 / 代价**
- 需要实现折叠与链验证逻辑（PROJECT-012）。
- 读远期条目多一层间接。
- 折叠是**永久性**的：一旦折叠，中间分段就不可区分了（但条目仍可通过区间定位）。
  这意味着**无法"撤销折叠"** → 因此折叠操作本身必须记录在全局 checkpoint 中。

**风险**
- 折叠实现缺陷导致永久性证明失效 → 需跨节点一致性测试（PROJECT-012）。
- 折叠链验证未实现 → 用户拿不到可验证的永久性证明（功能缺失而非安全问题）。
- 分段阈值设置不当 → 索引膨胀或折叠过度。

## 冻结与验证

- 不新增冻结面。
- 门禁需求（PROJECT-012 落地时新增）：
  - `GATE-02`：`Fold` 不得被实现为任何删除/覆盖；`StorageService` 无 `Compact`。
  - 折叠纯函数性测试：相同分段集合在任意节点产出相同 `segment_root`。
- 契约落点：`storage.proto` 追加 `SegmentCheckpoint` / `FoldSegmentCheckpoints`
  （**均为加性变更，不破坏现有契约**，符合契约规则 R2）。

## 关联

ADR-003 · ADR-006 · ADR-014 · 风险 R-16 · 任务卡 PROJECT-012

---

## 签署时固化的条件（PROJECT-001C，ARCH-001 裁决 G-02）

本 ADR 由 DRAFT 转 ACCEPTED。以下条件与决策段**同等冻结**，不是建议。


| 阶段 | 内容 | 门禁 |
|---|---|---|
| **P0（本次签署即刻生效）** | **只实现 `SegmentCheckpoint`（纯索引，零删除）。禁止实现 Fold。** | `storage.proto` 中必须不存在 `Fold` / `Compact` RPC |
| **P1（需 ARCH 二次裁决）** | 存储压力实测出现后才实现 Fold，且折叠操作必须记入全局 checkpoint | — |

**分阶段理由**：折叠是纯函数、任意节点可独立得到相同结果，因此不需要协调与共识——
与 ADR-003 对等模型天然契合。但**折叠不可撤销**意味着实现缺陷无法回滚。
因此在有实测存储压力数据之前不实现，是用工程纪律替代不可逆风险。


### 条件落实方式

| 项 | 落实门禁 | 状态 |
|---|---|---|
| P0 禁止 Fold | GATE-11 G11-091（`proto_rpc_absent` on `storage.proto` `Fold`/`Compact`） | **本次已落地并生效** |
| 折叠须记入全局 checkpoint | PROJECT-012 实现时验证；本 ADR 文本已固化该要求 | P1 |

> P0 的约束是**当前唯一可立即机械执行**的一条，故已落为门禁。
> P1 的两条为实现期要求，随 PROJECT-012 验证。

---

## 签署记录（PROJECT-001C）

| 角色 | 代号 | 结论 | 日期 |
|---|---|---|---|
| ARCH | ARCH-001 | **APPROVE** | 2026-10-08 |
| SEC | SEC-001 | **APPROVE** | 2026-10-08 |

- **SEC 安全审查证据**：GATE-07(39) 无模态/无阻断结论 · GATE-11(26) 契约兼容性 · GATE-12(11) 冻结面
- **状态**：DRAFT → **ACCEPTED**（2026-10-08，裁决 G-02）

**签署效力**：本 ADR 自签署起进入冻结区。修改必须新增 ADR 替代本 ADR，
并将本 ADR 标记 `SUPERSEDED`；**不得直接编辑决策段与上述固化条件**。
计数器签名（人类安全负责人）见 `reports/PROJECT-001C.md` 治理追踪项 G-01。

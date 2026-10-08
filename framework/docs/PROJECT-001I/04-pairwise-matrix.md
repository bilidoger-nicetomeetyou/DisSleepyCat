# PROJECT-001I · 04 规则相互作用检查（pairwise-matrix.py）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 工具 | `tools/gate/pairwise-matrix.py` |
| 静态层 | 真实规则集 **0 对**互为反向 |
| 动态层 | **289** 条规则全部采集；**自身被捕获率 289/289** |
| D4 负向验证 | 人为互为反向的规则对**必须**被检出 —— 实测检出 |
| 报告 | `framework/docs/PROJECT-001I/pairwise-report.md` |

---

## 1. 补的是哪个洞

PROJECT-001H 的逐规则注入矩阵按**单条规则**判定：
证明「每条规则会因内容变化而变化」。

它因此**看不到规则之间的关系**。本工具补两类信息：

| 层 | 检测什么 | 性质 |
|---|---|---|
| 静态 | **互为反向**：两条规则对**同一主体**要求相反，且文件范围重叠 | 真正的不可能同时满足 -> 值得人工审阅 |
| 动态 | **意外伴随触发**：A 的变异同时让 B 翻转 | B 可能在「搭便车」，或二者其实在测同一件事 |

---

## 2. 为什么静态层才是重点

指令描述的判据是「成对规则在多次变异中始终同时触发或始终不同时触发」。

**实测发现这个判据会产生大量噪声**：同一门禁内的规则共享 `files` 范围，
因此「始终同时触发」几乎必然成立（把它们当异常 = 满屏噪声）。

真正值得报警的是**互为反向**：

> 若 `regex_present(P)` 与 `regex_absent(P)` 同时存在且文件范围重叠，
> 则两条规则**不可能同时通过** —— 要么其中一条是历史遗留该删，
> 要么是意图矛盾该改。

这一条**静态可精确判定**，无需跑变异，且零误报。

### 2.1 判定的「同一主体」定义

| 主体类型 | 存在侧 | 不存在侧 |
|---|---|---|
| `regex` | `regex_present(P)` / `regex_present_raw(P)` / `constant_present(L)`（转义为正则） | `regex_absent(P)` |
| `rpc` | `proto_rpc_present(R)` | `proto_rpc_absent(R)` |
| `enumval` | `proto_enum_present(E, V)`（主体 `E::V`） | `proto_enum_value_absent(V)` |
| `field` | `proto_field_present(M, F)`（主体 `M::F`） | `field_absent(M, F)` |
| `message` | `message_present(M)` | 无对应侧 |

---

## 3. 静态层结果

| 项 | 值 |
|---|---|
| 真实规则集中的互为反向对 | **0** |
| D4 人为构造的互为反向对 | **1，已检出** |

### 3.1 精确性佐证：0 不是「检测器空转」

为证明 0 是真结论而非检测器失效，统计了**同文件 + 极性相反**（主体可不同）的规则对：

| 指标 | 值 |
|---|---|
| 同文件 + 极性相反的规则对 | **118** |
| 其中**共享同一主体**的 | **0** |

即 118 个候选里，检测器逐一比对后判定**无一对真正矛盾** ——
这正是精确过滤该有的行为。若不做主体过滤而只按「同文件 + 极性相反」报警，
会产出 **118 条噪声**。

---

## 4. D4 负向验证

构造一对人为互为反向的规则（同一文件、`regex_present(P)` + `regex_absent(P)`），
断言静态层**必须**报出：

```
[ok  ] 人为互为反向的规则对 -> 已被静态层检测
```

该验证在每次运行 `pairwise-matrix.py` 时都会执行（不只是本卡一次）。

---

## 5. 动态层结果

对每条规则施加其镜像变异（复用 `injection-matrix.py` 的 `synth`），
再跑**整门禁**，记录所有翻转的规则 id。

| 指标 | 值 |
|---|---|
| 采集规则数 | **289 / 289** |
| **自身被捕获** | **289 / 289（100%）** |
| 有伴随触发的规则 | 少数，全部可解释 |

### 5.1 伴随触发的可解释性

| 变异目标 | 伴随触发 | 解释 |
|---|---|---|
| `proto/**`、契约文件 | `G11-011`（buf lint）、`G11-012`/`G11-014`（lock 摘要） | 改冻结文件必然改哈希；语法/风格破坏会被 buf lint 抓到 |
| `buf.yaml` | `G11-011`、`G11-012`、`G11-014`、`G11-072` | 同上；`G11-072` 本身也在扫该文件 |
| `tools/contract/rules/*.yaml` | `G11-103`（lock 摘要）、`G12-040`（verify-freeze.sh） | 同上 |

**全部伴随触发都能用「共享冻结文件」解释**，无异常耦合。

### 5.2 动态层是有意的**提示层**，不是失败层

动态层输出的是「**人工审阅提示**」：

- 「B 的 PASS 可能只是因为 A 也在跑」值得看，但**不是缺陷**
- 因此 `pairwise-matrix.py` 的退出码只由**静态层**与 **D4 负向验证**决定

理由：把可解释的耦合判成失败，会让人习惯性忽略输出 —— 与 W8 这类
「总在报」的守卫是同一种失败模式。

---

## 6. 接入与互斥

`self-test.sh` 以 `--static` 模式接入（快，且静态层才是判定层）。

动态层需跑 289 次整门禁（约 10 分钟），**不接入常规自检**，
按需手工执行：

```bash
python3 tools/gate/pairwise-matrix.py                     # 全量（含动态层）
python3 tools/gate/pairwise-matrix.py --static            # 只跑静态层
python3 tools/gate/pairwise-matrix.py --gate GATE-07      # 单门禁
python3 tools/gate/pairwise-matrix.py --report <md-path>  # 出报告
```

### 6.1 共用互斥锁（R-21 第 8 类）

本工具会**临时改动仓库文件**，因此与 `injection-matrix.py`
**共用同一个锁** `REPO_MUTATION`（详见 `03-g11-140-extension.md` §7）。

实测事故：pairwise-matrix 变异 `buf.yaml` 期间并发跑了
`refresh-lock.sh + gate.sh`，被污染的字节哈希被写进 `freeze.lock`。
该事故促成了这把共用锁。

---

## 7. 未做的事

1. **未把动态层接入常规 CI** —— 289 次整门禁约 10 分钟；静态层已接入
2. **未对伴随触发做自动判罚** —— 有意：全部可解释，判罚即噪声
3. **未分析跨门禁的耦合** —— 门禁相互独立执行，跨门禁无共享状态
4. **未覆盖规则与 `expect_assertions` 的相互作用** —— 已在 R-37 的 4 类掏空测试中覆盖

---

## 8. 关联

`tools/gate/pairwise-matrix.py` · `tools/gate/injection-matrix.py`（`synth` 复用）·
`framework/docs/PROJECT-001I/pairwise-report.md` ·
`tools/gate/self-test.sh`（静态层接入）·
`framework/docs/PROJECT-001I/03-g11-140-extension.md` §7（并发互斥）·
`reports/PROJECT-001I.md` §D · 风险 R-21

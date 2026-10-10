# PROJECT-001O / 02 —— `eval_rule` 子进程异常分类（SUBKILL）

> 交付物：B（B1–B5）
> 日期：2026-10-10
> **状态：✅ 已落地。5 条负向用例 + 2 个变异全部命中。**

---

## 1. B1：问题分析

### 1.1 001M 的现象

同镜像两次跑出 `291/291` 与 `288/291`，失败条目：

| 规则 | 状态 | detail |
|---|---|---|
| G04-001 | `BASELINE_FAIL` | **（空字符串）** |
| G04-002 | `BASELINE_FAIL` | **（空字符串）** |
| G04-009 | `BASELINE_FAIL` | **（空字符串）** |

### 1.2 空 detail 的两种成因（旧代码混为一谈）

```python
rc, out = eval_rule(gate, rid)
if rc != 0:
    entry["status"] = "BASELINE_FAIL"
    entry["detail"] = "变异前就 FAIL：" + " ".join(out.split())[:200]
```

| 成因 | `rc` | `out` |
|---|---|---|
| ① 规则真判了 FAIL，但脚本被掏空 / 忘了 echo | **正数**（1） | 空 |
| ② **子进程被信号杀死** | **负数**（`-signum`） | 空（没写完就被杀） |

两种在旧代码里都是 `rc != 0` + 空 detail ⇒ **完全无法区分**。
这就是为什么每次复现都要靠人推断「更像子进程被信号杀掉」。

### 1.3 Python subprocess 的约定

`subprocess.run` 的 `returncode`：

- 正常退出 → 退出码（`0..255`）
- **被信号杀死 → `-signum`**（如 `SIGKILL` → `-9`）
- 超时（`timeout=`） → **抛 `TimeoutExpired`**，不返回

第三种旧代码**完全不捕获**：异常会冲出 `main()`，
整个矩阵中途死掉，**已跑完的结果全丢**。

---

## 2. B2：实现

### 2.1 新增两分类

| 分类 | 触发 | 返回 rc |
|---|---|---|
| **`SUBKILL`** | `returncode < 0`（被 `-N` 号信号杀） | 原值（负） |
| **`TIMEOUT`** | 捕获 `subprocess.TimeoutExpired` | `124`（`timeout(1)` 的约定码） |
| `OK` | `returncode == 0` | 0 |
| `NONZERO` | 其它非零 | 原值 |

`SUBKILL` 的 detail **显式带上信号名与输出长度**：

```
[SUBKILL] 规则 GATE-XX GXX-001 的子进程被信号 9 (SIGKILL) 杀死；输出长度 0（空输出 + 非零退出码的典型形态）
```

复现时**第一眼就能定性**，不必再像 001M 那样靠「detail 为空」去猜。

### 2.2 ⚠ 一处必须改的判定

```python
# 旧：变异后 rc != 0 一律记 CAUGHT
#     -> 子进程被杀会被计成「规则抓到了变异」，虚高通过率
# 新：
if cls in ("SUBKILL", "TIMEOUT"):
    entry["status"] = "SUBKILL" if cls == "SUBKILL" else "TIMEOUT"
    entry["detail"] = "变异后子进程异常终止，**不能**据此判定规则抓到了变异：…"
elif rc != 0:
    entry["status"] = "CAUGHT"
```

**基础设施抖动不是门禁通过率。** 记成 `CAUGHT` 会让矩阵在
系统内存紧张时依然显示全绿。

### 2.3 `--reproduce N`

```bash
python3 tools/gate/injection-matrix.py --reproduce 5 --json /tmp/repro.json
```

新增输出：

| 输出 | 作用 |
|---|---|
| `状态分布  BASELINE_FAIL=n  CAUGHT=n  SUBKILL=n  …` | 直方图，一眼分清「被信号杀」与「规则判 FAIL」 |
| `跨轮一致性` 段 | **哪几条规则在 N 轮之间结果不同**，逐轮列出 |
| `最后一轮 detail: …` | **完整 600 字符**（001M 缺的正是这个 —— 当时只有「总数 288」一个数字，没人知道是哪三条、两轮差在哪） |
| `--json` 落盘 | 中间轮另存 `.runN.json`，崩了也不至于什么都看不到 |

---

## 3. B3：负向用例（5 条 + 2 变异）

### 3.1 怎么测才算真测到

**不 monkeypatch `subprocess.run`** —— 那样测的是 mock 不是代码。

做法：把 `injection-matrix.ROOT` 指向临时沙箱，沙箱里放一个**真的**
`tools/gate/runner.py` 桩，让它按需要自杀 / 非零退出 / 挂死。
`eval_rule` 走的仍是真实的 subprocess 路径，只是被测进程换成了桩。

### 3.2 用例

| 用例 | 桩行为 | 期望 | 结果 |
|---|---|---|---|
| U1 | `os.kill(self, SIGKILL)` | `SUBKILL`，rc=-9 | ✅ |
| U2 | `sys.exit(1)` | `NONZERO`，rc=1 | ✅ |
| U3 | `time.sleep(3600)` | `TIMEOUT` | ✅ |
| U4 | `sys.exit(0)` | `OK`，rc=0（回归） | ✅ |
| U5 | `os.kill(self, SIGTERM)` | `SUBKILL`，rc=-15 | ✅ |

U1/U5 额外断言 detail **带信号名** —— 否则复现时仍要靠人猜。

### 3.3 两个变异（改坏实现，用例必须抓到）

| 变异 | 结果 |
|---|---|
| `if r.returncode < 0:` → `if False:` | ✅ U1/U5 失败（`cls=NONZERO rc=-9`） |
| `except subprocess.TimeoutExpired:` → `except ValueError:` | ✅ 异常直接冲出测试 |

### 3.4 为此做的一处结构调整

`eval_rule` 的 `timeout` 由字面量 `600` 抽成模块常量：

```python
EVAL_TIMEOUT = int(os.environ.get("DSF_EVAL_TIMEOUT", "600"))
```

**理由**：否则「超时 → TIMEOUT」那条负向用例要**真的等 10 分钟**，
在本项目的节奏下等于永远不会执行 —— 写了一条永远不会被跑的用例，
比不写更糟（它给人「已覆盖」的错觉）。

---

## 4. B4：对既有 291 条矩阵的影响

| 维度 | 影响 |
|---|---|
| 既有分类语义 | **不变**：`BASELINE_FAIL` / `MUTATION_INEFFECTIVE` / `NOT_CAUGHT` / `CAUGHT` / `NEEDS_MANUAL` 全部保留 |
| 判定口径 | `CAUGHT` 与 `NEEDS_MANUAL` 之外的**全部算未通过**（含新分类）—— 与旧口径一致，只是名字更准 |
| 正常路径 | 无 `SUBKILL` / `TIMEOUT` 时结果与旧版**逐条相同** |
| 规则数 | 291 → **296**（CR-015 新增 5 条，见 `05-gate-delta.md`） |

**门禁侧挂钩**：G11-160 要求这 5 条用例在每次门禁运行时都跑
（`tools/gate/checks/subkill-classification-test.sh` 封装，因
`run_script` 只支持 `bash <script>`、没有 `run_python`）。

---

## 5. 未做

1. **未把 `--reproduce` 接进 `ci-entry.sh`** —— 5 轮成本太高；
   它是**排查工具**，不是常规门禁步骤。
2. **未捕获其它异常类型**（如 `OSError`/`MemoryError`）——
   那些属于真崩溃，让它炸出来比吞掉好。
3. **未在容器里跑 `--reproduce`**（时间预算，见 `03-intermittent.md`）。
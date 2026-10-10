# PROJECT-001P / 06 —— `ci-entry.sh` 摘要显示 SUBKILL / TIMEOUT

> 交付物：F（F1–F4）
> 日期：2026-10-10

---

## 1. F1/F2：改了什么

### 1.1 动机

001M 的间歇性 288/291 里，失败条目 detail **为空字符串** ——
那恰恰是「子进程被信号杀」的典型形态。

但它被埋在几百行日志的中段，**没人会翻到那一行**。
001O 加了 `SUBKILL` 分类，001O 自己也点明了：
「分类做好了，但没人会看到它」。

⇒ 把它提到**摘要**里。

### 1.2 输出形态

正常：

```
==============================================
 GATES PASS  (无豁免 / 无软失败通道)
 SUBKILL=0  TIMEOUT=0   <- 子进程被信号杀/超时的次数
==============================================
```

非 0：

```
==============================================
 GATES PASS  (无豁免 / 无软失败通道)
 SUBKILL=3  TIMEOUT=0   <- 子进程被信号杀/超时的次数
 ⚠ 非 0：这不是「规则判了 FAIL」，而是**基础设施抖动**。
   规则: /tmp/dsc-matrix-latest.json 的 cls/status 字段可定位到具体条目。
==============================================
```

---

## 2. ⚠ 实施中发现的关键问题：数据源根本不存在

第一版摘要写完后我检查数据源，发现：

```bash
$ grep -n "injection-matrix" tools/gate/self-test.sh
357:  if "$PY" tools/gate/injection-matrix.py; then      # <- 没有 --json
```

**`self-test.sh` 跑注入矩阵时根本不落盘 JSON。**

⇒ 摘要永远读到「文件不存在」⇒ 永远显示 `0`。

**一个永远显示「正常」却其实没接数据源的指示灯，比没有更糟。**
它会让人以为「已检查、无异常」，而实际上什么都没查。

### 2.1 修法：先造数据源

`tools/gate/self-test.sh`：

```bash
DSF_MATRIX_JSON="${DSF_MATRIX_JSON:-${TMPDIR:-/tmp}/dsc-matrix-latest.json}"
if "$PY" tools/gate/injection-matrix.py --json "$DSF_MATRIX_JSON"; then
```

路径**不带时间戳**：避免 tmp 里堆一串过期副本，
也让 `ci-entry` 不必去猜「最近哪一份」。

---

## 3. 「没跑」与「跑了且是 0」必须分开说

```bash
if [[ -f "$LAST_MATRIX_JSON" ]]; then
  read -r _sk _to <<<"$(subkill_summary "$LAST_MATRIX_JSON")"
  echo " SUBKILL=${_sk}  TIMEOUT=${_to}   <- ..."
  ...
else
  echo " SUBKILL=n/a  TIMEOUT=n/a   <- 本次**未跑**注入矩阵（无 --with-self）"
fi
```

报 `0` 会让人以为**检查过了**。报 `n/a` 才是事实。

这一条直接来自 R-21 第 6 类（静默通过：引擎把「没跑」当「过了」）。

---

## 4. F3：退出码语义**完全未变**

| 环节 | 是否影响退出码 |
|---|---|
| `subkill_summary()` 读不到文件 | ❌ 只影响**报告**，不影响判定 |
| Python 解析 JSON 失败 | ❌ `except` 后 `print(0,0)`，不影响判定 |
| `_sk` / `_to` 非 0 | ❌ 只多打两行提示，`exit 1` 由上游阶段决定 |

摘要全部在脚本**末尾**、所有 `exit` 之后，不参与任何控制流。

`subkill_summary()` 对 JSON 的解析失败是 **fail-open 于报告**：
打 0 而不是崩 —— 因为「解析失败」不该把一次本来通过的 CI 变成失败。
但它**绝不** fail-open 于**退出码**。

---

## 5. F4：报告

本文件。验证结果见 §6。

---

## 6. 验证

### 6.1 单元级

```
造 4 条：1 CAUGHT + 2 SUBKILL + 1 TIMEOUT
读取结果: SUBKILL=2 TIMEOUT=1  (期望 2 1)
```

计数口径同时接受 `cls` 字段与 `status` 字段
（`BASELINE_SUBKILL` 是变异**前**的死，`SUBKILL` 是变异**后**的死，
两者都要计入）。

### 6.2 端到端

见 `reports/PROJECT-001P.md` 的执行摘要（宿主 `ci-entry.sh --with-self`
完整跑通后，摘要首行显示实测计数）。

---

## 7. 与 `--reproduce` 的关系

| 工具 | 用途 | 何时用 |
|---|---|---|
| 摘要 `SUBKILL=n` | **日常**：CI 每次跑都看 | 常规门禁 |
| `--reproduce N` 的 `跨轮一致性` 段 | **排查**：真出问题时定位到具体规则 | 偶发故障 |

两者共用同一份 JSON 字段（`cls` / `status`），
所以从摘要看到 `SUBKILL=3` 之后，直接跑
`injection-matrix.py --reproduce 5 --json …` 就能拿到逐规则的 `DIVERGE` 列表。

---

## 8. 未做

1. **未把 `SUBKILL` 计数写进门禁规则**（门禁不跑注入矩阵，那是 CI 入口的事；
   规则里加一条「期望 SUBKILL=0」需要规则侧能读到 JSON，
   属于扩大 `chk_run_script` 的能力，超范围）
2. **未统计历史 CI 日志**（本项目从未推远端，无历史 CI 日志）
3. **未做告警/上报**（无远端 runner，推远端前无处可发）
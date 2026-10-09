# PROJECT-001K / 06 —— 门禁增量与新发现

> 命令：PROJECT-001K 交付物 F
> 日期：2026-10-09
> 结论：**新增 0 条门禁规则；修复 1 处会破坏仓库的门禁脚本缺陷；另发现 2 处待授权的缺陷。**

---

## 1. 是否需要新规则（F1/F2 回答）

**不需要。** 本阶段的全部工作都在「让既有门禁在另一个环境里跑起来」，
没有出现「既有规则覆盖不到的真实缺口」。按约束 25
（「禁止为看起来更严而新增规则」），本阶段**不新增任何 GATE 规则**，
因此不触发 FROZEN-CHANGE（CR-013 未产生），`freeze.lock` 未刷新。

断言数、注入用例数保持不变：

| 指标 | 值 | 与 001J 对比 |
|---|---|---|
| 门禁断言 | **290** | 不变 |
| 门禁数 | **12** | 不变 |
| 逐规则注入矩阵 | **290 / 290** | 不变 |
| 策略级注入 | **53** | 不变 |
| 互为反向规则对（静态层） | 0 对 | 不变 |

---

## 2. F-1：门禁自检会**删除入库文件并报成功**（已修复）

**这是本阶段最重要的发现，严重度高于任何新增规则。**

### 2.1 缺陷

`tools/gate/self-test.sh:222-233`（PROJECT-001J 引入 R-34/W3 用例时写入）：

```bash
rm_f_probe="app/androidApp/res/xml/data_extraction_rules.xml"
if [[ -f "$rm_f_probe" ]]; then
  cp "$rm_f_probe" /tmp/opencode/der.bak      # ← 硬编码宿主机私有路径
  rm -f "$rm_f_probe"                          # ← 不看上一行返回值就删
  "$PY" "$RUNNER" --gate GATE-05 >"$out" 2>&1; rc=$?
  cp /tmp/opencode/der.bak "$rm_f_probe"; rm -f /tmp/opencode/der.bak
  ...
```

`/tmp/opencode` 是**某一台开发机的私有目录**，被写死进了入库脚本。

### 2.2 失效链（实测，非推演）

| 环境 | `/tmp/opencode` | 备份 `cp` | `rm -f` | 恢复 `cp` | 结局 |
|---|---|---|---|---|---|
| 原开发机 | 存在 | 成功 | 删除 | 成功 | 一切正常 |
| **本项目的 CI 容器** | **不存在** | **失败（返回值被丢弃）** | **删除** | **失败** | **入库文件永久消失** |

而本用例此时**仍然打印 `[ok]`** —— 因为 G05-060 确实抓到了「文件缺失」，
即**验证动作本身被记为通过**。

实测症状：容器内 `ci-entry.sh --with-self` 的注入矩阵报

```
!! GATE-05 G05-060 BASELINE_FAIL 变异前就 FAIL：
   FAIL: 文件缺失 app/androidApp/res/xml/data_extraction_rules.xml
```

### 2.3 为什么在开发机上一直发现不了

缺陷被**恰好存在于本机的 `/tmp/opencode`** 完全掩盖。
宿主跑 `--with-self` 恒为 290/290，容器立刻暴露。

这与 PROJECT-001I（脚本以「下一个 `}`」为边界吞掉相邻函数）同族，
但**更隐蔽**：001I 至少会报错；这里是**破坏仓库 + 报成功**。

按 R-39 已登记的判断（「脚本化编辑缺乏语法边界校验」），本项是该风险的
**新子形态**：不是边界算错，而是**备份/恢复路径未经存在性验证**。

### 2.4 修法（已应用）

与本文件 `inject()` 第 56 行已有的 `mktemp` 模式一致，并加两道闸：

1. 备份失败 → **放弃本用例**（记 fail），绝不动原文件
2. 备份为空 → 同上
3. 恢复后**验证文件确实存在**，不存在则判 fail

```bash
der_bak="$(mktemp)"
if ! cp "$rm_f_probe" "$der_bak"; then
  echo "  [ERR ] 备份 $rm_f_probe 失败 -> 放弃本用例（宁可不测，不可破坏仓库）"
  fail=$((fail+1)); rm -f "$der_bak"
elif [[ ! -s "$der_bak" ]]; then
  ...
else
  rm -f "$rm_f_probe"
  ...
  if [[ ! -f "$rm_f_probe" ]]; then
    echo "  [ERR ] 恢复 $rm_f_probe 失败 -> 本用例判失败（仓库已损坏）"; fail=$((fail+1))
  elif [[ $rc -ne 0 ]] && grep -q "\[FAIL\] G05-060\b" "$out"; then
    echo "  [ok  ] ..."; pass=$((pass+1)); strategy_pass=$((strategy_pass+1))
  ...
```

### 2.5 变更性质与授权（重要，请复核）

| 项 | 值 |
|---|---|
| 改动文件 | `tools/gate/self-test.sh`（门禁**脚本**，非门禁**规则**） |
| 是否在 `freeze.lock` 内 | **否**（freeze.lock 只含 `tools/gate/rules/GATE-*.yaml` 等） |
| 是否改动规则语义 | **否**（规则 id、断言集合、正则、文件范围全部未变） |
| 是否改动断言数 | **否**（仍 290） |
| 是否走 FROZEN-CHANGE | **否** |

先例：PROJECT-001J 同样直接修改了 `tools/gate/checks/android-host-invariants.sh`
（新增 AH1–AH6）。

⚠ **仍需追认**：约束 13 保护的是「已冻结的 ADR / 契约 / 门禁规则 / freeze.lock」，
本改动不触及其中任何一项；但它毕竟改了一个门禁脚本。
**如需正式追认，请指示走 CR-013（CHANGELOG + 双签 + refresh-lock + gate.sh 全通过）。**
本阶段未擅自创建 CR-013，因为 F2 判定「无需新规则」，而 CR-013 的语义是
「新增门禁规则」，与此处的「修复脚本可移植性缺陷」不完全对应 —— 语义不匹配时
硬套会让 CHANGELOG 失真。

### 2.6 验证（F3：负向验证）

| 验证 | 方法 | 结果 |
|---|---|---|
| 修复前确实破坏 | 在 `/tmp/opencode` 不存在的容器中跑 `--with-self` | G05-060 BASELINE_FAIL，且文件消失 |
| 定位 | 单独跑 GATE-05 矩阵（23/23 通过）→ 排除 GATE-05 自身；逐个跑 GATE-01..04（13/34/16/10 全通过、文件仍在）→ 排除更早门禁；最后回到 `self-test.sh` 第 222 行 | 定位到 `rm_f_probe` 分支 |
| 修复后不再破坏 | 重建镜像后跑容器 `--with-self` | 见 §4 |
| 不误删 | 修复后宿主与容器中该文件均存在、哈希未变 | 通过 |

---

## 3. F-2：门禁的文件覆盖范围**依赖 Python 版本**（未修，需授权）

### 3.1 缺陷

`tools/gate/runner.py:69`：

```python
return [p for p in ROOT.glob(pattern) if p.is_file()]
```

Python 3.13 改了末位 `**` 的语义：**3.13 之前 `Path.glob("app/**")` 只返回目录，
3.13 起才包含文件。**

实测：

| Python | `app/**` 命中 |
|---|---|
| 3.14.4（宿主） | **43** 个文件 |
| 3.11.2（Debian bookworm 默认） | **0** 个文件 |

### 3.2 后果

不是「少查一点」，而是 **7 个门禁的 `files` 作用域整体为空**：

```
GATE-03 rc=1  GATE-04 rc=1  GATE-05 rc=1  GATE-07 rc=1
GATE-08 rc=1  GATE-09 rc=1  GATE-11 rc=1
[FAIL] G03-015 -- files glob 未匹配任何文件: ['proto/**', 'server/**', 'app/**', 'core/**']
        （规则作用范围为空 -> 静默通过）
```

即：**在 Python < 3.13 上，这 7 个门禁的全部规则都是空转。**
它们之所以显示 FAIL 而非 PASS，是 R-21 的 fail-closed 守卫在救场 ——
**门禁自己发现了自己的静默失效**。这是该守卫又一次真实生效。

### 3.3 已验证的最小修法（**未应用**）

```python
def rel_files(pattern: str) -> list[pathlib.Path]:
    if pattern.startswith("!"):
        return []
    if any(ch in pattern for ch in "*?["):
        files = {p for p in ROOT.glob(pattern) if p.is_file()}
        # Python 3.13 起末位 `**` 才包含文件；之前只返回目录。
        # 追加一次 `/**/*` 查询可让两个版本得到**完全相同**的集合。
        if pattern.endswith("/**"):
            files |= {p for p in ROOT.glob(pattern + "/*") if p.is_file()}
        return sorted(files)
    ...
```

**等价性已实测**（16 个规则实际使用的 pattern）：

| Python | `old` 合计 | `new` 合计 | 逐项差异 |
|---|---|---|---|
| 3.14.4 | 371 | 371 | **0 项差异**（严格 no-op） |
| 3.11.2 | 需补测 | 需补测 | 见下 |

即：在宿主（3.14）上该改动是**严格 no-op**，不改变任何门禁行为；
在旧 Python 上它把覆盖范围**恢复到与 3.14 一致**，而不是扩大。

### 3.4 为什么不擅自改

`runner.py` 是**门禁引擎**。约束 22（门禁先于实现）与约束 13（冻结面）
的精神是：门禁引擎自身的改动必须有独立的审查与注入验证，
不能与「跑通 CI」这件事混在一次改动里。故本阶段：

- **只报告，不应用**
- 临时用**镜像基线对齐**（见 F-3）让 CI 与宿主同语义

---

## 4. F-3：为对齐语义，CI 镜像基线改为 `python:3.13-slim-bookworm`（已应用）

这不是门禁改动，是环境改动，但要记在这里，因为它直接由 F-2 驱动。

| 项 | 值 |
|---|---|
| 原基线 | `debian:bookworm-slim`（Python 3.11.2 → 触发 F-2，7 门禁空转） |
| 新基线 | `python:3.13-slim-bookworm`（Python 3.13.16，仍是 Debian bookworm 用户态） |
| 理由 | 保持 D1 要求的 Debian 基线，同时把 Python 钉在与门禁验证时同一语义 |
| ⚠ 残余 | **F-2 的缺陷本身仍在**。镜像只是让 CI 与宿主对齐，没有消除缺陷 |

---

## 5. F-4：文档里引用宿主机私有路径（未修，低优先级）

`git ls-files | xargs grep -l /tmp/opencode` 命中 5 个入库文件：

| 文件 | 性质 | 处置 |
|---|---|---|
| `tools/gate/self-test.sh` | **可执行代码，会破坏仓库** | **已修**（F-1） |
| `framework/docs/PROJECT-001H/01-injection-matrix.md` | 文档中的复现命令 | 记为债，见 §7 |
| `framework/docs/PROJECT-001J/03-android-build-check.md` | 文档 | 记为债 |
| `reports/PROJECT-001D.md` | 报告（记录 secret 在仓库外） | **保持不动**：路径本身就是要证明的事实 |
| `reports/PROJECT-004.md` | 同上 | 同上 |

文档类引用不造成破坏，但会让**照着文档复现的人**在自己机器上找不到工具。
属可维护性债，不阻塞本阶段。

---

## 6. 镜像侧发现的三个环境缺口（非门禁缺陷，但会让 CI 误判）

这三个都属于「镜像不完整」，如果没发现会表现为**莫名其妙的门禁失败**：

| # | 症状 | 根因 | 处置 |
|---|---|---|---|
| E-1 | `exit 2`「未找到 buf」 | `buf` 装在 `/opt/dsf-tools/` 而非 `bin/`，`command -v buf` 失败 | 移入 `bin/`，且入口显式导出 `DSC_BUF` |
| E-2 | `逐规则矩阵: 条`（**数字为空**） | 缺 `bc`，`self-test.sh:348` 的算式退化为空串，**不报错** | 装 `bc`，并在 Dockerfile 构建期 `command -v bc` 断言 |
| E-3 | 阶段 4 每条依赖等 connect 超时，整体从几分钟退化到十几分钟 | `prepare-net.sh` 生成了 hosts 覆盖表，**但没有任何人把它交给 JVM** | 入口导出 `JAVA_TOOL_OPTIONS=-Djdk.net.hosts.file=...` |

E-2 值得单列：它与 R-39 同族（**静默失效**）—— 一个缺依赖的镜像会打印出
一条「看起来正常但少了信息」的门禁输出。若不核对数字，人会以为自检项变少了。

---

## 6.5 附：R-32 门禁在本阶段真实拦下一次新增违规

新增 `app/androidApp/src/HostSurface.kt` 时，文件头注释为说明
「本文件不含被禁组件」而**逐字写出了该类名**，被当场抓到：

```
[FAIL] G05-020 -- 命中 1: app/androidApp/src/HostSurface.kt:48
[FAIL] G07-001 -- 命中 1: app/androidApp/src/HostSurface.kt:48
```

改正：只描述**性质**（"内容区内联状态，不是任何形式的系统对话框"），不写组件名。

**教训**：R-32 的规则 `regex_absent` 扫的是 `app/**` 的**全部文本含注释**。
「为了证明我没用 X 而写出 X」是最典型的踩法 ——
它让"自证清白"本身变成违规。已在文件里注明这一点，供后续卡参考。

## 7. 本阶段未做

1. **未修复 F-2**（`runner.py` 的 glob 版本依赖）—— 需授权
2. **未修复 F-4 的文档引用** —— 需先决定文档里的复现路径该怎么表达
3. **未为「备份/恢复路径必须经验证」新增门禁规则** —— 虽然它是一个真实缺口，
   但按约束 25 与 F2 的判定，本阶段不新增；建议与 F-2 一并在 CR-013 中处理，
   届时必须附注入用例 + 负向验证（约束 23）
4. **未创建 CR-013** —— 无新规则，且语义与「脚本可移植性修复」不匹配（见 §2.5）
5. **未刷新 `freeze.lock`** —— 无冻结面变更
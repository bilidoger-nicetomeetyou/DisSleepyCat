# PROJECT-001L / 01 —— F-1 追认：`self-test.sh` 破坏性缺陷修复

> 交付物：A（A1–A5）
> 日期：2026-10-09
> **裁决：正式追认。** 不设 CR 编号，理由见 §3。

---

## 1. 缺陷本体（回顾）

`tools/gate/self-test.sh` 的「删掉 `data_extraction_rules.xml` → 应被 G05-060 捕获」
这一自检用例，原实现把备份路径**硬编码成一台开发机的私有目录**：

```bash
rm_f_probe="app/androidApp/res/xml/data_extraction_rules.xml"
if [[ -f "$rm_f_probe" ]]; then
  cp "$rm_f_probe" /tmp/opencode/der.bak      # ← 宿主私有路径
  rm -f "$rm_f_probe"                          # ← 不检查上一行返回值
  "$PY" "$RUNNER" --gate GATE-05 >"$out" 2>&1; rc=$?
  cp /tmp/opencode/der.bak "$rm_f_probe"; rm -f /tmp/opencode/der.bak
  ...
```

### 失效链

| 环境 | `/tmp/opencode` | 备份 `cp` | `rm -f` | 恢复 `cp` | 结局 |
|---|---|---|---|---|---|
| 原开发机 | 存在 | 成功 | 删除 | 成功 | 一切正常 |
| **任何其它环境** | **不存在** | **失败（返回值被丢弃）** | **删除** | **失败** | **入库文件永久消失** |

而该用例此时**仍然打印 `[ok]`** —— 因为 G05-060 确实抓到了「文件缺失」，
即**验证动作本身被记为通过**。

### 为何长期未发现

缺陷被「恰好存在于本机的 `/tmp/opencode`」**完全掩盖**。
宿主上 `--with-self` 恒为 290/290 / pass=54，容器里第一次跑就暴露：

```
!! GATE-05 G05-060 BASELINE_FAIL 变异前就 FAIL：
   FAIL: 文件缺失 app/androidApp/res/xml/data_extraction_rules.xml
```

---

## 2. A2：变更性质 —— 改的是门禁**脚本**，不是门禁**规则**

| 检查项 | 值 |
|---|---|
| 改动文件 | `tools/gate/self-test.sh` |
| 是否在 `freeze.lock` 内 | **否**。`freeze.lock` 只覆盖 `tools/gate/rules/GATE-*.yaml`、契约、ADR、`CHANGELOG-frozen.md` 等（见 `tools/freeze/rules.yaml` 的 coverage） |
| 是否改动规则 id / 断言集合 / 正则 / `files` 范围 | **全部未改** |
| 是否改变断言数 | **否**，仍 290 |
| 是否改变 `expect_assertions` | **否** |
| 是否走 FROZEN-CHANGE | **否** |

**结论**：不触及冻结面，`freeze.lock` 未刷新。

### 2.1 先例

PROJECT-001J 同样直接修改过 `tools/gate/checks/android-host-invariants.sh`
（新增 AH1–AH6）。当时与本次一样：改**脚本实现**，不改**规则定义**。

---

## 3. A3：为什么**不**设 CR 013（说明理由并记录在案）

`CHANGELOG-frozen.md` 里 CR 的语义是「**冻结面的变更记录**」
（每条 CR 对应 `freeze.lock` 的一次刷新 + 一次 `refresh-lock.sh` 运行）。
本次没有冻结面变更，强行开 CR-013 会造成两个后果：

1. **CHANGELOG 失真**：读者会以为有哈希变化、需要 `refresh-lock`，
   而实际没有 —— 那正是 R-21 一类「看起来配了其实无效」的同族问题。
2. **双签无标的**：ARCH + SEC 双签的对象是「F-01..F-19 的安全属性变化」，
   本次改的是自检脚本的可移植性，不涉及任何 F 编号。

因此**不开 CR-013**，改以本文件作为正式记录，并纳入
`reports/PROJECT-001L.md` 与 `reports/INDEX.md` 的版本记录。
若后续要把它上升为流程要求（例如「门禁脚本改动必须双签」），
那是治理规则变更，需单独走 FROZEN-CHANGE。

**ARCH 签署**：本 Agent（总架构 Agent）作出本裁决。
**SEC 签署**：**未取得**。理由：本次改动不涉及 F-01..F-19 中任何一条的
实现或语义；`self-test.sh` 的备份/恢复路径与密钥材料、模板、账户均无关
（该文件只读写仓库里的 `.xml` 配置与门禁规则）。
⚠ 这是**已知的签署缺口**，如实登记而非忽略 —— 若 SEC 认为
「门禁自检的完整性」本身属于其安全属性范围，本记录应被升级为 CR-013
并补双签。

---

## 4. A4：验证（宿主 + 容器均 290/290、54/0）

| 环境 | 门禁 | 注入矩阵 | 自检 | 退出码 |
|---|---|---|---|---|
| 宿主（Python 3.14.4） | 12/12 PASS，失败 0 | **290/290** 捕获 | **pass=54 fail=0** | **0** |
| 容器（`dsf-gates:001L`，Python 3.13.16） | 12/12 PASS，失败 0 | **290/290** 捕获 | **pass=54 fail=0** | 见 §4.1 |

### 4.1 修复前后对照（同一条命令，同一镜像）

| | 注入矩阵 | 自检 | 仓库文件 |
|---|---|---|---|
| 修复前 | 289/290，`G05-060 BASELINE_FAIL` | `pass=53 fail=1` | `data_extraction_rules.xml` **被删除** |
| **修复后** | **290/290** | **`pass=54 fail=0`** | **完好** |

### 4.2 修法（已应用的最终形态）

```bash
der_bak="$(mktemp)"
if ! cp "$rm_f_probe" "$der_bak"; then
  echo "  [ERR ] 备份 $rm_f_probe 失败 -> 放弃本用例（宁可不测，不可破坏仓库）"
  fail=$((fail+1)); rm -f "$der_bak"
elif [[ ! -s "$der_bak" ]]; then
  echo "  [ERR ] 备份 $der_bak 为空 -> 放弃本用例（宁可不测，不可破坏仓库）"
  fail=$((fail+1)); rm -f "$der_bak"
else
  rm -f "$rm_f_probe"
  "$PY" "$RUNNER" --gate GATE-05 >"$out" 2>&1; rc=$?
  cp "$der_bak" "$rm_f_probe"; rm -f "$der_bak"
  if [[ ! -f "$rm_f_probe" ]]; then
    echo "  [ERR ] 恢复 $rm_f_probe 失败 -> 本用例判失败（仓库已损坏）"; fail=$((fail+1))
  elif [[ $rc -ne 0 ]] && grep -q "\[FAIL\] G05-060\b" "$out"; then
    echo "  [ok  ] ..."; pass=$((pass+1)); strategy_pass=$((strategy_pass+1))
  else
    echo "  [FAIL] ..."; fail=$((fail+1))
  fi
fi
```

三道闸：

1. **备份失败就不删**（宁可不测，不可破坏仓库）
2. **备份为空同样放弃**（`mktemp` 建了空文件、`cp` 失败时的组合场景）
3. **恢复后验证文件存在**，不存在则判失败 ——
   否则本用例可能在仓库已损坏的状态下报 `[ok]`

与本文件 `inject()` 第 56 行已有的 `mktemp` 模式一致，未引入新范式。

---

## 5. R-21 归类与未覆盖面

本缺陷登记为 **R-21 第 9 类**（宿主私有路径写死进入库脚本）。
其本质是「**验证动作本身是破坏性的，且破坏不影响它的成功判定**」。

与 R-39（脚本化编辑缺乏语法边界校验）的关系：

| 子形态 | 001I 的 | 001K/001L 的 |
|---|---|---|
| 表现 | 以「下一个 `}`」为替换边界，吞掉相邻函数 | 备份路径硬编码，备份失败后仍删除源文件 |
| 是否报错 | 会（文件不再是合法 Kotlin） | **不会，且报成功** |
| 破坏对象 | 生产函数 | **已入库的源文件** |

### 5.1 仍未覆盖的面

`git ls-files | xargs grep -l /tmp/opencode` 命中的其余 4 个文件都是**文档**
（不执行、不破坏），已在 001K 的 06 报告 §F-4 登记为可维护性债。

但**没有门禁**阻止下一个人再写死一个私有路径。这是真实缺口，
按约束 25（禁止为「看起来更严」加规则）本阶段不加 ——
若要加，必须同时给出注入用例与负向验证（约束 23），属 CR-013 范畴。

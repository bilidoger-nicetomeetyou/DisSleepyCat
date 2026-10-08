# PROJECT-001H · 01 逐规则注入矩阵（A）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 目标 | 对**每一条**门禁断言提供 ≥1 个注入用例，证明它们**会** fail |
| 结果 | **287 / 287 被捕获**（100%） |
| 需人工用例 | **0** |
| 失效用例 | **0** |

---

## 1. 为什么需要它

一个永远 PASS 的门禁比没有门禁更危险——它提供**虚假安全感**。

本项目至今已发生 6 类「门禁自身失效」（R-21）。PROJECT-001H 一上手就撞上
第 6 类，而且规模是历次最大：**17 条规则从未真正执行过**（见 §2）。

---

## 2. 首要发现：17 条假门禁

GATE-07 有 17 条规则声明的 `files` 指向**不存在的路径**：

| 规则 | 声明 | 实际 |
|---|---|---|
| G07-003/004/050/052 | `proto/dialog.proto` | `proto/dialog/v1/dialog.proto` |
| G07-005/063/064/065/066 | `proto/onboarding.proto` | `proto/onboarding/v1/onboarding.proto` |
| G07-006 | `proto/auto_register.proto` | `proto/auto_register/v1/auto_register.proto` |
| G07-007/043 | `proto/identification.proto` | `proto/identification/v1/identification.proto` |
| G07-008 | `proto/passive.proto` | `proto/passive/v1/passive.proto` |
| G07-020/021/022 | `proto/account_state.proto` | `proto/account_state/v1/account_state.proto` |
| G07-070 | `proto/storage.proto` | `proto/storage/v1/storage.proto` |

### 2.1 机制

```
expand(['proto/dialog.proto'])  ->  []        # 文件不存在
for f in []: ...                             # 循环体一次都不执行
missing = []                               # 保持为空
=> PASS                                    # 假门禁
```

契约按 `proto/<domain>/v1/<name>.proto` 组织（ADR-018 / DECISION-001），
而这批规则写的是**未含版本层**的短路径。契约搬到 `v1/` 子目录时，
这批规则的路径**没有跟着改**，于是静默失效。

### 2.2 为什么从未被发现

| 已有机制 | 为什么没抓到 |
|---|---|
| 门禁整体 PASS | 假门禁也判 PASS |
| 冻结哈希锁（G12-0xx） | 规则文件确实在 lock 内，但**内容正确** |
| `gate.sh` 逐条打印 | 打印的是 `[ok]`，看不出它什么都没查 |
| 人工审阅 | 路径写法「看起来对」 |

### 2.3 修好之后立刻抓出一个真实契约缺陷

路径修正后 16 条立即通过，第 17 条 **G07-064 真实报错**：

```
缺少字段 claims_revocable in ConsentRecord
```

实读 `proto/onboarding/v1/onboarding.proto:118`，字段名是 `claims_revokable`（**k**），
而门禁规则、`R-07-legal-review-checklist.md:24`、`LEGAL-R07.md:91` 三处都是
`claims_revocable`（**c**）。契约内拼写分布：`revocable` 1 处 / `revokable` 1 处，
同 message 的 `includes_irrevocability_notice` 用的是 `revocability`。

判定为**契约单方面拼错**，按 CR-010 更正。

> **本轮最有价值的产出**：一个从未执行过的门禁，在被修好的当天
> 就抓出了一个真实的契约缺陷。若矩阵没有铺开，这个错会一直留到
> 有人实现 `ConsentRecord` 写入路径时才暴露。

---

## 3. 两层用例的分工

| 层 | 位置 | 验证什么 | 数量 |
|---|---|---|---|
| 策略级 | `tools/gate/self-test.sh`（**人写**） | 规则背后的**意图**能不能被违反 | 38 |
| 机械级 | `tools/gate/injection-matrix.py`（自动反推） | 规则的**执行链路**通不通 / 会不会恒 PASS | **287** |

### 3.1 为什么必须分两层

镜像注入由规则**自身参数**反推（如 `regex_absent(pattern=P)` → 追加一行匹配 `P` 的文本）。
它因此**证明不了规则表达了正确的意图** —— 若有人把 `G11-072` 的模式写反，
反推器会自动跟着写反，矩阵照样全绿。

那由策略级 38 项负责。反过来，策略级不可能为 287 条规则逐条手写。

**两者都做，且都声称不了对方能声称的事** —— 这是本设计的全部要点。

### 3.2 机械级真正证明的三件事

| # | 证明 | 若缺失的后果 |
|---|---|---|
| 1 | `check` 函数真被接线到该规则 | 规则是 `<no-id>` 或未实现类型 |
| 2 | `files` glob 真匹配到文件 | **17 条假门禁就是缺这一条** |
| 3 | 该规则**会**因内容变化而变化 | 恒 PASS 的死规则 |

---

## 4. 覆盖率

| 门禁 | 断言 | 捕获 |
|---|---|---|
| GATE-01 | 13 | 13 |
| GATE-02 | 34 | 34 |
| GATE-03 | 16 | 16 |
| GATE-04 | 10 | 10 |
| GATE-05 | **20** | 20 |
| GATE-06 | 27 | 27 |
| GATE-07 | 43 | 43 |
| GATE-08 | 22 | 22 |
| GATE-09 | 26 | 26 |
| GATE-10 | 26 | 26 |
| GATE-11 | **29** | 29 |
| GATE-12 | 21 | 21 |
| **合计** | **287** | **287** |

### 4.1 按 check 类型

| check | 条数 | 反推手法 | 备注 |
|---|---|---|---|
| `constant_present` | 60 | 移除字面量 / 清空匹配跨度 | |
| `regex_absent` | 48 | 追加匹配行 | 47 自动 + 1 人工 |
| `regex_present` | 39 | 清空**全部**匹配跨度 | |
| `proto_rpc_absent` | 29 | 注入 rpc | |
| `field_absent` | 19 | 注入字段（作用域内） | |
| `yaml_key_equals` | 16 | 改写**路径精确**的那个键 | |
| `lock_digest` | 15 | 追加空行使摘要变化 | |
| `proto_field_present` | 14 | 重命名字段（作用域内） | |
| `proto_enum_value_absent` | 12 | 注入枚举值 | |
| `run_script` | 10 | 脚本**首行**加 `exit 1` | 见 §5.1 |
| `lock_covers_glob` | 7 | 新建未纳入 lock 的文件 | |
| `proto_rpc_present` | 5 | 重命名 rpc | |
| `message_present` | 3 | 重命名 message | |
| `regex_present_raw` | 3 | 清空全部匹配跨度 | |
| `proto_enum_present` | 3 | 重命名枚举值 | |
| `toolchain_version` | 2 | `PROTOC=/bin/true`（环境变量） | |
| `protoc_compile` | 1 | 注入语法错误 | |
| `buf_lint` | 1 | **人工**：非 `lower_snake_case` 字段名 | 见 §5.2 |

---

## 5. 两条需要人工的用例（A5：显式列出，不静默跳过）

### 5.1 `G11-011 buf_lint` —— 反样本需同时满足「protoc 过 / buf lint 报」

反推器无法构造：这类反样本与 `buf.yaml` 的 `lint.except` 豁免配置强耦合，
构造它要**读配置**而不是读规则。

人工用例：在 `message Meta` 内注入 `string BAD_FIELD_NAME = 90;`

```
protoc: [ok  ] G11-010          # 字段名合法，编译通过
buf:    [FAIL] G11-011  -- Field name "BAD_FIELD_NAME" should be lower_snake_case
```

### 5.2 `G11-072 regex_absent` —— 含否定前瞻且内容含空格

反推器不支持 `ASSERT_NOT`，生成的样本不会真的匹配 —— 与其放行一个
无效样本，不如显式登记人工用例（登记机制：`MANUAL_MUTATIONS` 表）。

人工用例：在 `buf.yaml` 的 `modules` 列表末尾追加 `- name: injected`。

---

## 6. fail-closed 纪律（R-21）

每条用例强制执行三道：

| # | 检查 | 未满足时 |
|---|---|---|
| 1 | 变异前该规则必须 PASS | `BASELINE_FAIL` → 判失败 |
| 2 | 变异前后 sha256 必须不同 | `MUTATION_INEFFECTIVE` → **判失败**（不判「通过」） |
| 3 | 变异后该规则必须 FAIL | `NOT_CAUGHT` → 判失败 |

### 6.1 策略级再加一道：断言**是哪个编号**捕获的

`self-test.sh` 的 `inject()` 现在接受 `expect` 参数：

```
[ok  ] 启用 exit_node (破坏网络底座) -> 被捕获 (exit=1, 编号: G03-007)
[FAIL] <标签> -> 被捕获但**预期的断言编号未出现**: G03-015（多半是别的规则捕获的）
```

**为什么需要**：改动冻结面必然触发 `G12-040`，因此**任何**对冻结文件的注入
都会「看起来被捕获」。若只看退出码，`self-test.sh` 里大部分用例其实
可能根本没测到它们声称测的东西。

> **这条守卫当场抓到了 3 处我自己的错误预期**：
> 我凭印象写的 `G02-001,G02-002` / `G07-001` / `G03-014,G03-015,G03-016`
> 全是错的，实际捕获者是 `G02-010` / `G07-030` / `G03-007`。
> 门禁三次都「捕获了」，但捕获它的是**别的规则**。

`exit_node` 那条尤其有意思：多行形态**本就不应**触发 `G03-016`，
因为 CR-010 刚给该规则加了 `[ \t]*` 同行守卫 —— 因此只期望 `G03-007`，
这同时**反向验证**了模式修正。

---

## 7. 本工具自身暴露的 8 个缺陷

矩阵在开发过程中把**自己的 harness** 也测出了问题，全部已修：

| # | 缺陷 | 后果 |
|---|---|---|
| H1 | `rmtree(probe.parent)` 清理探针 | 对 `ADR-*.md` / `GATE-*.yaml` 这类「通配符在文件名里」的 glob **删光了 `framework/docs/adr/` 与 `tools/gate/rules/`** |
| H2 | 变异「是否生效」只看已编辑文件 | `lock_covers_glob`（新建文件）与 `toolchain_version`（仅改环境变量）一律误判失效 |
| H3 | `run_script` 变异**追加** `exit 1` | 本仓多个脚本以 `exec` 收尾，`exec` 替换进程映像，追加行**永不执行** → 4 条规则误判 NOT_CAUGHT |
| H4 | `regex_present` 只删首个匹配行 | `R5`、`Meta meta = 1;` 等在文件中多处出现 → 删一处仍命中，规则仍 PASS |
| H5 | `yaml_key_equals` 按末段键名定位 | `easytier` 里有多个 `enabled:` → 改错地方 |
| H6 | 未剥离行尾注释定位 YAML 路径 | `application_layer:  # 注释` 被当作有值，子键路径永远定位不到 |
| H7 | 只补了含空格的 `\s` 未补换行样本 | — |
| H8 | 正则反推器的算子处理多处错误 | `MAX_REPEAT` 顺序、`IN` 为 list、`SUBPATTERN` 4 元组、`BRANCH`、`CATEGORY` —— 48 条 `regex_absent` 一开始 42 条反推失败 |

### 7.1 H1 的教训

**注入 harness 自身必须先被测。** 一个能删掉冻结资产目录的工具，
和一条永远 PASS 的门禁一样危险。

修正后的清理语义：只 `unlink` 自己创建的文件，再逐级 `os.rmdir`
且**仅在目录为空时成功**（非空目录 `rmdir` 抛错 → 自然中止）。

> 该事故已由 git 索引完整恢复（`git checkout --`），并重新应用了 3 处规则编辑。

---

## 8. 残余：矩阵证明不了什么

| 残余 | 说明 |
|---|---|
| 规则**意图**是否正确 | 机械层由规则自身参数反推，写反了照样全绿 → 由策略级 38 项负责 |
| `run_script` 是否被**掏空** | 注入 `exit 1` 能证明规则「会 fail」，但**证明不了**脚本被改成 `exit 0` 时规则会发现。内容掏空只能靠 review + diff |
| 「一次变异同时命中多条规则」 | 矩阵按单条规则判定，故**不检查**规则之间的相互作用（如两条规则互为反向） |
| 真实攻击路径 | 反样本是「人造的违规形态」，不等于真实攻击者的行为 |

---

## 9. 复现

```bash
export DSC_PROTOC=/tmp/opencode/dsc-tools/bin/protoc
export DSC_BUF=/tmp/opencode/dsc-tools/buf
python3 tools/gate/injection-matrix.py              # 全量
python3 tools/gate/injection-matrix.py --gate GATE-07   # 单门禁
python3 tools/gate/injection-matrix.py --report-only # 只出覆盖率
./tools/gate/self-test.sh                           # 策略级 38 + 机械级 287
```

退出码非 0 即表示存在**未被捕获**或**已失效**的用例。

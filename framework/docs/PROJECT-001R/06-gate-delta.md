# PROJECT-001R / 06 — 门禁扩展（FROZEN-CHANGE）

## 0. 结论

**CR-017 未开。本阶段未新增、未修改任何门禁规则。**

| 项 | 001Q | 001R | 变化 |
|---|---|---|---|
| 规则总数 | 296 | **296** | **0** |
| `freeze.lock` 条目数 | 57 | **57** | **0** |
| 门禁结果 | ALL GATES PASS | **ALL GATES PASS** | — |
| 新增文件被冻结 | — | **否**（`grep PeerDirectory freeze.lock` → 0） | — |

各门禁规则数（`tools/gate/rules/GATE-*.yaml` 中 `- id:` 计数）：

```
GATE-01: 13   GATE-02: 34   GATE-03: 16   GATE-04: 10
GATE-05: 23   GATE-06: 27   GATE-07: 43   GATE-08: 22
GATE-09: 26   GATE-10: 26   GATE-11: 31   GATE-12: 25
合计: 296
```

**GATE-12 通过即证明冻结面未被触碰**（`freeze.lock` 覆盖 ADRs / protos /
规则文件，由 `tools/freeze/verify-freeze.sh` 校验）。

---

## 1. 本阶段动了哪些面

| 文件 | 性质 | 是否冻结 |
|---|---|---|
| `server/src/capability/PeerDirectory.kt` | **新增**源码 | 否 |
| `server/src/capability/PeerDirectoryMain.kt` | **新增**源码 | 否 |
| `server/test/PeerDirectoryTest.kt` | **新增**测试 | 否 |
| `server/src/Application.kt` | **修改**：+3 行子命令分发 | 否 |
| `tools/ci/README.md` | **修改**：§6.1 更正 + §7.7 新增 | 否 |
| `reports/INDEX.md`、`reports/PROJECT-001R.md` | 文档 | 否 |
| `framework/docs/PROJECT-001R/*.md` | 文档 | 否 |
| `network/easytier/minimal-2node/*` | 未改动（001Q 已有） | 否 |

**未触碰**：`fixtures/*.json`、`derivation-spec.md`、
相变表、拒绝码表、握手顺序、绑定三输入、`HandshakeEngine.kt`、
`node_capability.proto`、`tools/gate/rules/*`、`freeze.lock`。

⇒ 无冻结面变更 ⇒ **无需 FROZEN-CHANGE** ⇒ CR-017 未开。

---

## 2. 为什么不需要新规则 —— 逐项自问

约束 22/23/24/25 的组合意思是：**先问「有没有真实缺口」，
只有确认有缺口才写规则**，且必须附注入用例 + 负向验证 + 规则文件 + 检查脚本。

### Q1：本阶段新增的 `PeerDirectory` 有无规则缺口？

**没有。** 理由：

- 它**不含任何判定逻辑**。所有有效性判断都委托给既有的
  `CapabilityRegistry.routableAt()`（P4 `verified` && P5 租约）。
- 它**不新增拒绝码、不新增能力种类、不新增租约语义**。
- 它的行为已由 `PeerDirectoryTest` 的 **11 个测试**锁定，
  包括 4 个路由资格状态（未声明 / 未验证 / 已验证+租约有效 / 已到期）。

> 001Q 的同类结论值得沿用：**测试本身就是规则的替代品**。
> `testVirtualIpMatchesLiveTwoNodeTopology` 把 001Q 实跑拓扑的 IP
> 钉进断言，派生规则一旦漂移立即失败 —— 这比一条静态正则更强。

### Q2：`Application.kt` 新增子命令分发有无缺口？

**没有。** `peer-resolve` 只读一个**调用者指定的**名册文件并打印解析结果，
**不开端口、不写状态、不发起连接**。
它不引入新的外部可达面，也不引入配置面。

> 对照 `mtls-responder`：那个会监听端口，因此 001Q 为它做了
> 四道 fail-closed（`bind_cidr` 拒 `0.0.0.0`、口令只走环境变量、
> 信任集合非空、信任库禁私钥条目）。
> `peer-resolve` 无需同类加固 —— 因为它**没有监听面**。
> 这正是「不为看起来更严而新增规则」的适用场合。

### Q3：Android 三条路径评估有无规则缺口？

**没有。** 本阶段在 Android 侧**一行代码都没写**。

特别地，001Q 曾因「删掉 F-2 修复后门禁在 Python ≥3.13 上照样全绿」
而开出 **CR-016 / W11**（结构守卫，锚定赋值语句形态）。
本阶段复核：**未触发同类缺口** —— 因为本阶段没有做任何
「注释里包含代码片段就能满足规则」的编辑。
新文件里的 KDoc 含代码块（`PeerDirectory.kt` 里有表格与调用示例），
但那些代码块**不是**任何规则的目标形态，W11 不受影响。

### Q4：`tools/ci/README.md` 的两处修改有无规则缺口？

**没有。** 约束 18（R-35「配置注释不得吞规则」）针对的是**规则文件内的注释**，
README 不是规则文件。本次修改只改散文与小节标题。

> 顺带复核 R-34（`.gitignore` 精确）：本阶段**未新增**任何 `.gitignore` 条目。
> 运行期物料继续走 `/tmp/opencode/dsc-state/`，不落仓库。

---

## 3. 已复核的既有守卫（无新增，但确认仍在生效）

| 规则/风险 | 复核方式 | 结果 |
|---|---|---|
| **W11**（CR-016）结构守卫 | `tools/gate/verify-w11.py` | 未受本阶段编辑影响 |
| **`--assert-no-empty`**（G01/G11-150） | `glob-coverage.sh` | 仍在门禁，未重复实现 |
| **R-32** 注释禁 denylist 字面量 | GATE-04 | 新文件 KDoc 通过 |
| **R-33** `allowBackup` 厂商迁移残余面 | GATE-05 | 未触及 `app/**` 清单 |
| **R-35** 配置注释不吞规则 | GATE-11 | 规则文件未改 |
| **G05-040** `app/**` 禁 `private[-_]?key` | GATE-05 | 本阶段未改 `app/androidApp/src/*.kt` 之外的文件 |
| **秘密脱敏** | `network/easytier/minimal-2node/redact.sh` | 本阶段所有 `docker logs` 均过 `redact.sh`；本次 SOCKS5 实验的容器已 `docker rm -f` |

---

## 4. 门禁执行结果

```console
$ ./tools/gate/gate.sh
[ok] G11-105 … [ok] G11-109 … [ok] G11-102 … [ok] G11-104
 -> pass=25 fail=0

================ 门禁汇总 ================
GATE-01:rc=0   GATE-02:rc=0   GATE-03:rc=0   GATE-04:rc=0
GATE-05:rc=0   GATE-06:rc=0   GATE-07:rc=0   GATE-08:rc=0
GATE-09:rc=0   GATE-10:rc=0   GATE-11:rc=0   GATE-12:rc=0
失败门禁数: 0
ALL GATES PASS
```

```console
$ ./kotlin test -m server
[       219 tests found           ]
[       219 tests successful      ]
[         0 tests failed          ]
```

---

## 5. 明确声明

- **未新增门禁规则**（296 → 296）
- **未修改门禁规则文件**
- **未刷新 `freeze.lock`**（57 → 57）
- **未走 FROZEN-CHANGE，CR-017 未开**
- **未建任何空目录**
- 本阶段不声称「新增了更严的门禁」。**没有新规则就是没有新规则**，
  不包装成正收益。
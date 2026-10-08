# PROJECT-005 报告：门禁持续维护与 CI 平台

| 项 | 值 |
|---|---|
| 报告版本 | **2.1**（覆盖更新，2026-10-08；2.0 为 PROJECT-001D） |
| 角色 | SEC / 工具链 |
| 授权 | PROJECT-001E：执行 E1–E4（CI 接线） |
| 结论 | **接线完成**；workflow + runner 文档 + 6 项负向验证全中 |

---

## 1. 交付对照

| # | 交付物 | 状态 |
|---|---|---|
| D1 | CI 平台选型报告（≥2 候选） | ✅ §2（2.0 已交付） |
| D2 | 接线方案 | ✅ §3 + **workflow 已写入** |
| D3 | 门禁持续维护流程 | ✅ §4（2.0 已交付） |
| D4 | 每条规则 ≥1 注入用例 | ⚠️ 策略级 13/13；逐规则矩阵仍未补齐（2.0 §4.3 已标注） |
| D5 | 负向验证：缺工具链 exit 2 | ✅ §5（**6 项**，新增 E4-e/f） |
| **E1** | **`.github/workflows/gates.yml`** | ✅ §6 |
| **E2** | **三条硬性要求** | ✅ §7 |
| **E3** | **runner 镜像文档（R-30）** | ✅ §8 |
| **E4** | **负向验证（缺 protoc/buf/kotlin/篡改 tag）** | ✅ §5 |

---

## 2. CI 平台选型（沿用 2.0）

**结论：GitHub Actions**（自托管 runner + `container:`）。

| 候选 | 自托管 | 配置可评审 | 维护成本 | 结论 |
|---|---|---|---|---|
| **GitHub Actions** | ✅ | ✅ 入库 | 低 | **选定** |
| GitLab CI | ✅ | ✅ | 低 | 备选（能力对等，切换只改平台声明） |
| Jenkins | ✅ | ✅ | **高**（含安全补丁） | 否 |
| CircleCI | ⚠️ | ✅ | 中 | 否 |

**关键需求**：冻结版本工具链（protoc 36.2 / buf 1.73.0 / JDK）不能随平台镜像漂移。

---

## 3. CI 入口：4 阶段（本阶段扩展为 4a/4b）

```
阶段 1/4   门禁全量                       274 条断言
阶段 2/4   注入式自检                     13 项（--with-self）
阶段 3/4   R-10 fixture 预言机（Python）  35 条断言
阶段 4/4-a R-10 独立实现交叉验证          ./kotlin test -m server          (97 测试)
阶段 4/4-b 前端决策内核                   ./kotlin test -m frontend-core   (38 测试)
```

### 3.1 本阶段新增 4/4-b

**为什么必须加**：契约要求的
「`SESSION_DEGRADED` 不产生用户可见错误」「首启只告知一次、之后不再提示」
若无人执行，就会退化为注释。

放在 JVM 模块里后，CI **无需 Android 设备**即可验证这两条。
负向验证 E4-e / E4-f 已证明它们真的会 fail。

### 3.2 退出码契约（不可协商）

| 码 | 含义 |
|---|---|
| 0 | 全通过 |
| 1 | 存在失败门禁 / 断言不一致 |
| 2 | **冻结工具链不可用**（缺 protoc / buf / kotlin） |

> 2 必须区别于 0。若把"工具链缺失"报成"通过"，CI 会在工具链坏掉时给绿灯。

---

## 4. 门禁持续维护流程（沿用 2.0 §4）

### 4.1 三条不可协商的原则

| 原则 | 已发生的实例 |
|---|---|
| **解析失败 = 失败** | PROJECT-001B：YAML 折行 inline list 使 `files` 范围悄悄缩小 |
| **条目数为 0 = 失败** | 同上 |
| **工具缺失 ≠ 通过** | 本阶段 E4-a/b/c |

### 4.2 本阶段新观察到的失效模式

**denylist 正则不区分代码与注释**（记为风险 **R-32**）。

本阶段实施中，门禁抓到 4 处违规——**全在注释里**：

| 规则 | 位置 | 违规内容 |
|---|---|---|
| G05-020 | `MainActivity.kt:30` | 注释里写了模态对话框组件名 |
| G07-001 | `MainActivity.kt:30` | 同上 |
| G05-031 | `app/frontend-core/module.yaml:20` | 注释里写了账户状态枚举字面量 |
| G05-040 | `DisSleepyCatApplication.kt:20` | 注释里写了英文网络密钥词 |

**结论**：在 `app/**` 里用注释说明"为什么不用某个东西"是**危险写法**。
必须用中文描述，或仅引用规则编号（`G05-020`）。已全部改写。

这不是误报——它证明门禁确实扫描 `app/**` 的**全部文本**。

---

## 5. 负向验证（6 项，全部命中）

| # | 注入 | 期望 | 实测 |
|---|---|---|---|
| E4-a | 缺 `protoc`（`PATH` 与 `DSC_PROTOC` 同时清） | exit **2** | ✅ `冻结工具链不可用 (fail-closed)` |
| E4-b | 缺 `buf` | exit **2** | ✅ 同上 |
| E4-c | `DSC_KOTLIN=/nonexistent` | exit **2** | ✅ `阶段 4 是 R-10 唯一的跨语言独立实现证据` |
| E4-d | 篡改 `TAG_TEMPLATE_REF` `0x14`→`0x15` | exit **1** | ✅ `tests failed` + 差异清单 |
| **E4-e** | **降级态改为 `SurfaceKind.BANNER`** | 测试 fail | ✅ `DEGRADED 不得有任何用户可见表面 ==> expected: <NONE> but was: <BANNER>` |
| **E4-f** | **`mayAsk` 改为 `return true`（允许二次索要）** | 测试 fail | ✅ `已问过相机，不得再问` |

### 5.1 为什么 E4-e / E4-f 重要

E4-a..d 验证**工具链与跨语言派生**。
E4-e / E4-f 验证**契约硬要求确实被守住**——
它们正是 ADR-008 / ADR-009 / 契约 `:234` 最容易被"顺手改坏"的地方。

若这两条是恒真的（例如写成 `assertTrue(true)`），
CI 会一直绿，而"降级时弹窗"会进入生产。

---

## 6. E1 — workflow 文件

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/.github/workflows/gates.yml
```

### 6.1 关键设计

| 项 | 值 | 理由 |
|---|---|---|
| `runs-on` | `[self-hosted, linux, dsf-gates]` | 冻结工具链必须自托管（§2） |
| 触发 | `pull_request` + `push: main` + `schedule`（每日 03:17 UTC） | 定时跑可发现"只在特定时段出现的门禁失效" |
| `timeout-minutes` | 45 | 阶段 4 首次要下载 Kotlin 工具链 |
| `fetch-depth` | 0 | `freeze.lock` 校验与审计需要完整历史 |
| `concurrency` | 按 ref 分组 + `cancel-in-progress` | 门禁结果必须对**最新**提交负责 |
| `permissions` | `contents: read` | 最小权限 |
| 工具链版本上报 | 独立 step | 版本漂移是 R-22；日志必须能看到实际版本 |
| 日志上传 | `if: always()` + 90 天保留 | 契约第 5 条：日志必须完整保留 |

### 6.2 定时任务为何用 `03:17`（不是整点）

整点是所有人都在跑 CI 的时刻。自托管 runner 资源有限，
错峰可避免与其它任务抢占。**这类细节写进配置**，避免后人"顺手改成 03:00"。

---

## 7. E2 — 三条硬性要求

### 7.1 不允许 allow-failure

workflow 中**没有**：

```yaml
continue-on-error: true      # ❌ 不存在
|| true                      # ❌ 不存在
allow_failure: true          # ❌ 不存在
```

文件内有显式注释记录这一点，防止后续有人"为了减少红灯"加入软化。

### 7.2 exit 2 必须失败

CI 默认行为即失败（job 红）。文件中**显式注释**说明
"不要加入 `if: always()` 之类的软化"，因为那会把环境问题
伪装成"门禁通过"。

### 7.3 日志完整保留

```yaml
- name: 上传门禁日志（审计用）
  if: always()          # ← 门禁失败时也上传
  uses: actions/upload-artifact@v4
  with:
    name: gates-log-${{ github.run_id }}
    path: build/logs/**
    retention-days: 90
```

---

## 8. E3 — runner 镜像文档（R-30）

**路径**
```
/home/user/AndroidStudioProjects/DisSleepyCat/framework/docs/PROJECT-001E/01-ci-runner-image.md
```

### 8.1 镜像内容清单

| 工具 | 冻结版本 | 路径 |
|---|---|---|
| `protoc` | libprotoc **36.2** | `/opt/dsf-tools/bin/protoc` |
| `buf` | **1.73.0** | `/opt/dsf-tools/buf` |
| JDK | **17+** | `java` on PATH |
| `./kotlin` | 仓库自带 | 仓库根 |

含安装脚本参考、runner 注册步骤（标签必须为 `dsf-gates`）。

### 8.2 ⚠ 已知环境限制：CI 不覆盖 Android 模块编译

若 runner 所在网络封锁 `maven.google.com`，
`./kotlin build -m androidApp` 会因 androidx 依赖无法解析而超时。

此时门禁 4 个阶段**仍可正常执行**——它们只涉及
`server` 与 `frontend-core` 两个 JVM 模块，不依赖 Android SDK。

| runner | 标签 | 用途 | 网络 |
|---|---|---|---|
| gates | `dsf-gates` | 门禁 4 阶段 | Maven Central |
| android（后续） | `dsf-android` | `./kotlin build -m androidApp` | Maven Central **+** `maven.google.com` |

**建议**：Android 构建验证用**独立 job / 独立 runner**——
否则 Android 网络问题会让门禁一起红。

已记为风险 **R-31**。

### 8.3 两种 exit 2 的区分（排障）

| 日志首行 | 含义 | 处理 |
|---|---|---|
| `FAIL: 冻结工具链不可用` | 缺 protoc / buf | 检查 `/opt/dsf-tools/` 与版本 |
| `ERROR: 未找到 Kotlin 运行器` | 缺 JDK 或 `./kotlin` | 检查 `java -version`；网络 |

**不要**用重试或临时跳过绕过——阶段 4 是 R-10 唯一的跨语言独立实现证据。

---

## 9. 遵守的约束

| 约束 | 证据 |
|---|---|
| 不建空目录假装有门禁 | 274 断言 / 12 门禁 / 24 wrapper 实跑；无新增规则 |
| 不提供调试后门 | workflow 无 `continue-on-error`；`ci-entry.sh` 无 `SKIP*`/`ALLOW*` 参数 |
| 门禁先于实现 | 6 项负向验证先跑通再改配置 |
| D4 未完全达成 | §1 明确标注，**不虚报** |

---

## 10. 未做的事

1. **未注册自托管 runner** —— 需 GitHub 组织权限与真实机器。
2. **未在 GitHub 上执行过 workflow** —— 本仓库**仍非 git repo**（无 commit / branch / push）。
3. **未配置 `dsf-android` runner** —— 需先解决 `maven.google.com` 可达性。
4. **未配置 artifact 存储的加密密钥** —— 日志含构建路径等环境信息。
5. **未补齐逐规则注入矩阵**（274 条各 1 个）—— 策略级 13/13 已覆盖。
6. **未新增门禁规则** —— GATE-10 / GATE-07 扩展因前置文件未产出而 SKIPPED
   （见 `framework/docs/PROJECT-001E/02-gate-backfill-pending.md`）。

---

## 11. 关联

`.github/workflows/gates.yml` · `tools/gate/ci-entry.sh` · `tools/gate/gate.sh` ·
`tools/gate/self-test.sh` · `tools/gate/runner.py` · `tools/gate/rules/GATE-*.yaml` ·
`app/frontend-core/**`（阶段 4/4-b）·
`framework/docs/PROJECT-001E/01-ci-runner-image.md` ·
风险 R-20 / R-21 / R-22 / R-30 / R-31 / R-32 · `reports/PROJECT-001E.md`
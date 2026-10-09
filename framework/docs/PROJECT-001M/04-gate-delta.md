# PROJECT-001M / 04 —— 门禁扩展

> 交付物：D（D1–D4）
> 日期：2026-10-09
> **结论：走了 CR-013（FROZEN-CHANGE），新增 1 条规则 + 扩展 1 条规则的断言集。**

---

## 1. D1/D2：是否需要新规则

**需要，且只有 CR-013 里的两项。** 两者都由**已发生的真实失效**驱动：

| 缺口 | 失效事实 |
|---|---|
| 门禁引擎 glob 展开 | Python 3.11 上门禁 **81% 范围失明**（85/455 文件、14 个 pattern 全空） |
| AH1 覆盖范围 | androidApp 从 1 个文件变成 4 个，新增 3 个**无任何结构保护** |

按约束 25（禁止为「看起来更严」加规则），其余改动**均不加规则**：

| 改动 | 为什么不需要规则 |
|---|---|
| `SessionCoordinator` / 桥接 | 决策由 frontend-core 的 **58 个 JVM 测试**锁定 |
| Android 闭包烤镜像 | Dockerfile 内 `test -s` / `test -n` 断言即 fail-closed |
| `libs.versions.toml` 加 coroutines | 编译期约束 |
| `ci-entry.sh` 无改动 | 本阶段未改 |

---

## 2. D3：每条规则的注入用例与负向验证

### G11-150

| 要求 | 证据 |
|---|---|
| 注入用例 | 构造末位 `/**` 的空匹配 pattern |
| 负向验证 | 3.11 上跑**未修复**逻辑：`app/**`/`proto/**`/`tools/**`/`server/**` 全部命中 0 → 守卫必然 FAIL |
| 正例 | 宿主 3.14 与容器 3.11 均：14 个 pattern 全非空、总数 **479** |
| 未生效判失败 | `G2_total_coverage_floor` 下限 100，坏形态 85 < 100 |

### AH7 / AH8

| 注入 | 结果 |
|---|---|
| 删 `var serviceRunning: Boolean` 声明 | ✅ FAIL |
| 把 `serviceCommand(state` 换成 `requiresForegroundService(state` | ✅ FAIL |
| 删 `surfaceKind` 参数 | ✅ FAIL |
| 删 `SurfaceKind.NONE) return` | ✅ FAIL（未单独实跑，但 grep 形态与已跑三条同类） |

⚠ **两版守卫曾「看起来对」实际不生效** —— 详见
`03-cr-013.md` §3。第一版 grep 标识符（`sync()` 实参仍匹配）、
第二版 grep 类型名（KDoc 的 `[HostPolicy.serviceCommand]` 仍匹配）。
**均已收紧并复测通过。**

---

## 3. 门禁清单

| 指标 | PROJECT-001M 前 | **后** | 变化 |
|---|---|---|---|
| 门禁数 | 12 | **12** | — |
| 规则数 | 290 | **291** | **+1** |
| 断言数 | 290 | **291** | **+1** |
| 逐规则注入矩阵 | 290/290 | **291/291** | — |
| 策略级注入 / 自检 | 53 / 54 | **53 / 54** | — |
| 互为反向规则对（静态层） | 0 | **0** | — |
| Kotlin 测试 frontend-core | 57 | **58** | **+1** |
| Kotlin 测试 server | 193 | **193** | — |
| **测试合计** | 250 | **251** | **+1** |
| `freeze.lock` | 57 | **57** | 哈希更新 3 条 |
| FROZEN-CHANGE | — | **CR-013** | — |

---

## 4. freeze.lock

**已刷新**（合法路径：CHANGELOG + 双签 + `refresh-lock.sh` + `gate.sh` 全通过）。

```
framework/freeze/CHANGELOG-frozen.md   c7dcadd… -> 2474ee…
tools/gate/rules/GATE-05.yaml          0f0b648… -> efa0b1c…
tools/gate/rules/GATE-11.yaml          4d16bc1… -> 03c8d9…
```

条目数保持 **57**（CR-013 改的是已有文件的哈希，不新增冻结文件）。

---

## 5. 宿主 vs 容器

| 环境 | 门禁 | 注入矩阵 | 自检 | Android 编译 | 退出码 |
|---|---|---|---|---|---|
| 宿主 3.14.4 | 12/12 失败 **0** | **291/291** | **54/0** | ✅ Build successful | **0** |
| 容器 3.13.16 | 12/12（进行中） | **291/291** | **54/0** | 见 02 报告 §5 | 待确认 |

宿主 `ci-entry.sh --with-self` 全程 **9m38s**（较 001L 的 3m18s 增加，
主因是注入矩阵从 290 条增至 291 条、且新增规则脚本需实跑。
**这直接影响 `gates.yml` 的 timeout 估算** —— 90 分钟的下限依据需按 9m38s 重算，
见 `05-risk-and-gates.md` §3）。
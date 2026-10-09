# PROJECT-001N / 04 —— `gates.yml` timeout 注释更新

> 交付物：D（D1–D4）
> 日期：2026-10-10

---

## 1. D1/D2：依据数字更新，值保持 90

`timeout-minutes` **保持 90 不变**；仅更新注释里的依据数字
（原为 001L 时的 3m03s，已过时）：

| 环境 | 数字 | 说明 |
|---|---|---|
| 宿主（缓存已热，全阶段） | **9m38s** | 001L 时是 3m03s；增长主因：CR-013 新增 G11-150（每次注入都解析 47 pattern 并 glob）、CR-014 新增 AH9、注入矩阵 290→291 条 |
| 容器（每次全新）阶段 1–3 | 约 **7m** | — |
| 容器阶段 4（Kotlin + Android） | **未单独计时**（全程容器 EXIT=0） | — |

**90 分钟 = 宿主实测值的约 9 倍余量**，仍在 GitHub Actions 单 job
常规范围内（默认上限 6 小时），未触发平台限制 ⇒ 不调整值。

⚠ 同时把「容器侧阶段 4 尚无完整实测」写进注释：
001M/N 阶段 1–3 早已在容器内全过，阶段 4 的 `kotlin test -m server`
曾因 `server` 未声明 `mavenLocal` 而停滞（001N 已修并复跑 EXIT=0）。
远端首跑若超 90 分钟，应**先量化再调整**，不要盲目调大。

## 2. D3：YAML 合法性

```
$ python3 -c "import yaml; d=yaml.safe_load(open('.github/workflows/gates.yml'))"
YAML 合法 ✓
timeout-minutes: 90
steps: ['检出', 'Android 构件闭包可用性（诊断，不设门禁）',
        '报告工具链版本', '门禁', '上传门禁日志（审计用）']
```

契约复查（不得有 `continue-on-error` / `allow-failure` / `|| true`）：
**干净**，仅注释中出现这些词说明禁令。

## 3. 未做

未调整 `timeout-minutes` 的值本身 —— 无数据支持。

# modules/registry — 模块注册规则

本目录**只有规则，没有运行时**。

| 文件 | 作用 |
|---|---|
| `registry-rules.yaml` | 模块注册/发现/沙箱/分级的准入规则唯一权威源 |
| `README.md` | 本文件 |

依据：ADR-010（M1–M8）、ADR-009（F-12）。

## 为什么先建规则而不是代码

PROJECT-001 的指令是"不写业务实现代码"。但**规则文件不是代码**——
它是模块准入的规格，且必须早于实现存在，理由有三：

1. **规则先于实现，评审才能对抗**。如果先写 host 实现再补规则，规则会退化成
   对实现的追认（"代码已经这么写了，那就把它写成规则"）。
2. **规则进冻结区**。`registry-rules.yaml` 会被 `freeze.lock` 覆盖
   （`tools/freeze/rules.yaml` 的 coverage）。改动它需要 FROZEN-CHANGE。
3. **PROJECT-010 的验收标准直接引用本文件**。没有规则文件，PROJECT-010
   就没有可验证的验收基准。

## 运行时归属

模块宿主运行时属于 **PROJECT-010（MOD）**，落地时预计位于 `modules/registry/`：

```
modules/registry/
  registry-rules.yaml     本目录已有（规则，冻结）
  README.md               本目录已有
  # 以下为 PROJECT-010 产出（当前不存在）:
  host/                   沙箱宿主
  loader/                 manifest 解析 + 双验签 + API 窗口
  registry/               ModuleRegistry（分布式同步）
```

当前状态是**有意**的：目录里没有代码，不是遗漏，而是 PROJECT-001 的范围边界。

## 门禁映射

| 规则条目 | 门禁 |
|---|---|
| 签名 / artifact digest / 双验签 | GATE-09 |
| API 窗口 / 拒绝而非兼容化 | GATE-09 |
| manifest-only / 无类路径发现 | GATE-09 |
| account_req 声明式不可改写 | GATE-10 |
| 可用性由 host 判定 | GATE-10 |
| 模块不得产生模态 | GATE-07 |
| 模块不得直写账户账本 | GATE-02, GATE-09 |
| 分级刻度在 framework 级（CR-002） | GATE-09 (G09-051) |
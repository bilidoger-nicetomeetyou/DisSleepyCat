# tools/contract — 契约工具链

## DECISION-001：契约源位置（需 ARCH 确认）

PROJECT-001 指令要求"proto 契约写入 `tools/contract/`"。但 PROJECT-000 已把
`proto/**` 定为契约根，并写入了 `freeze.lock`（14 条哈希）与 20+ 份文档引用。

| 选项 | 说明 | 代价 |
|---|---|---|
| **A（本次采用）** | `proto/**` 保持权威源；`tools/contract/` 承载工具链、规则、fixture、脚本 | 0。freeze.lock 路径稳定；文档零改动 |
| B | 迁移到 `tools/contract/proto/**` | 需重写 freeze.lock、20+ 文档引用路径、`06-repo-layout.md` 目录规范，并按 FROZEN-CHANGE 双签 |

**采用 A。** 理由：契约**源位置**本身已是冻结面（freeze.lock 逐文件哈希）。
在本阶段移动它，等于用一次工具链交付顺带改动冻结面，破坏"冻结面只经 FROZEN-CHANGE
变更"这条最关键的纪律。若 ARCH 要求 B，应作为独立变更执行，而不是搭在 PROJECT-001 上。

`tools/contract/` 的职责（无歧义）：

```
tools/contract/
  README.md                 本文件
  buf.yaml                  buf workspace + lint + breaking 配置（冻结）
  buf.gen.yaml              代码生成目标语言与路径（冻结配置，本阶段不执行）
  rules/
    contract-rules.yaml     C1 契约校验规则（门禁 GATE-11 的唯一规则源）
    fixture-rules.yaml      D 一致性 fixture 规则（GATE-02 的 fixture 部分）
  compile.sh                契约编译校验（protoc --fatal_warnings -> 描述符集到临时目录）
  generate.sh               代码生成（默认 dry-run，双闸门）
  gate-contract.sh          GATE-11 执行器
  fixtures/
    README.md               fixture 语义与使用方式
    derivation-spec.md      派生函数冻结规范（确定性序列化 + account_id 派生）
    account-id-vectors.json D1 跨节点账户派生一致性测试向量
    same-person.json        D2 同人多次采集 -> 同一 account_id
    different-person.json   D3 不同人 -> 不同 account_id
    collision-boundary.json D4 碰撞与截断边界
    verify-vectors.py       校验器（测试预言机，非产品代码路径）
    run-fixtures.sh         fixture 执行入口（GATE-02 fixture 部分）
```

## 工具链冻结（B1/B2）

| 工具 | 冻结版本 | 二进制 sha256 |
|---|---|---|
| protoc | 36.2 | 见 `framework/freeze/freeze.lock` |
| buf | 1.73.0 | 见 `framework/freeze/freeze.lock` |

`compile.sh` 会**校验实际使用版本与冻结版本一致**，不一致即 fail。
这防止"本地 protoc 是旧的、CI 是新的"这类隐性差异。

## 生成代码（B3）

本阶段**不生成**。`generate.sh` 有两道闸：

1. 必须 `DSF_ALLOW_CODEGEN=1`
2. 必须显式传入 `--out`，且 `--out` 不得位于冻结区（`proto/`、`framework/freeze/`）

默认执行是 dry-run，只打印将执行的 protoc 调用。

## 契约规则入口（C1）

规则的唯一权威源是 `rules/contract-rules.yaml`。门禁脚本
`gate-contract.sh` 只做"加载规则 → 执行检查 → 汇报"，不在脚本里硬写规则条目。
这样规则变更本身可被审查（规则文件进 freeze.lock）。
# tools/e2e — 端到端干跑

| 文件 | 作用 |
|---|---|
| `rules.yaml` | 场景与不变量定义（`no-account` / `fault-injection` + 7 条不变量） |
| `dryrun.sh` | 干跑骨架执行入口 |

依据：ADR-002（五级管道）、ADR-009（账户非门槛）、ADR-008（渐进式无感）。

## 干跑验证的是"无账户时可用"

这是刻意的设计选择。账户需要数小时到数天才能就绪（ADR-008 §8.3）。
如果干跑依赖账户，它验证的是**用户在最初几天根本碰不到的路径**。
因此干跑的主场景固定为 `no-account`：在 `ACCOUNT_ABSENT` 下全流程可用、
无任何打扰。

## 诚实性纪律（重要）

`dryrun.sh` 在缺少实现时**报告 SKIPPED，而不是 PASS**。

理由：一个永远 PASS 的干跑脚本比没有干跑更危险——它会在实现根本不存在时
给团队虚假的安全感。同样的纪律也适用于 `network/easytier/verify-topology.sh`：
没有设备时报 SKIPPED，**绝不用默认 secret 让检查"通过"**。

## 不可跳级带来的测试约束

ADR-002 禁止跳级，因此不能用"伪造中间结果"的方式做端到端联调
（例如伪造一个 `IdentificationResult` 直接喂给 `AccountService`）。
干跑必须使用**固定 fixture** 作为推理输入。fixture 的确定性由
`tools/contract/fixtures/` 的机制保证。

## 场景与负责卡

| 场景 | 负责卡 |
|---|---|
| `no-account` | PROJECT-015（QA），依赖 PROJECT-002 + PROJECT-006 |
| `fault-injection` | PROJECT-015（QA），依赖 PROJECT-004（网络故障注入） |
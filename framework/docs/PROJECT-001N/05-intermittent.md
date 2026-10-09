# PROJECT-001N / 05 —— 间歇性 288/291 定位

> 交付物：E（E1–E4）
> 日期：2026-10-10
> **结论：未复现。明确声明为「未定位」，而非「已修复」。**

---

## 1. E1：复现尝试

计划连续跑 5 次容器内 `--with-self`。

**实际只完成 1 次有效复跑**：单次容器跑约 **40 分钟**
（含 Kotlin/JDK 自举、291 条注入、Android 编译）。
5 次连续复跑约 3.5 小时，超出本阶段时间预算。

## 2. 已获得的证据

| 次 | 镜像 | 结果 |
|---|---|---|
| 001M 第 5 轮 | 001M（691 坐标） | **288/291**，G04-001/002/009 `BASELINE_FAIL`，detail **为空** |
| 001M 第 6 轮 | **同一镜像** | **291/291**，54/0 |

⇒ 同镜像两次结果不同，**确属间歇性**，不是确定性回归。

## 3. E2：未取到完整 detail（已知信息缺口）

日志里 `entry["detail"] = "变异前就 FAIL：" + " ".join(out.split())[:200]`
—— 而 `out` 为**空**，所以截断不是问题：
`eval_rule` 拿到的是「**非零退出码 + 空 stdout/stderr**」。

这更像**子进程被信号杀掉**（而非超时异常 —— 超时会抛
`subprocess.TimeoutExpired`，那会让矩阵崩掉而不是记 `BASELINE_FAIL`）。

## 4. 一个已被实测**否证**的假设

> 假设：`tools/ci/vendor/` 的 875 MB tarball 被 COPY 进 `/opt/dsc`
> （`.gitignore` 对 Docker 无效），GATE-04 的 glob 是 `tools/**`，
> 每次把这 875 MB 当文本读，超过 600 s 子进程超时 → 被 kill → 无输出。

**否证**：在含 vendor 的容器里实测
`python3 tools/gate/runner.py --gate GATE-04` 全量只要 **34 s**
（limit 600 s）。且按该假设给 `.dockerignore` 加 `tools/ci/vendor/*`
会让 Dockerfile 的 protoc/buf/gradle 显式 COPY **直接失败**
（修法本身 breaking，也是它不对的信号）。已还原。

## 5. E3：结论

**未复现，未定位。** 已知的触发条件线索：

| 线索 | 说明 |
|---|---|
| 同一镜像两次结果不同 | 与代码/规则无关 |
| detail 为空 | 子进程被信号杀，不是超时异常 |
| 仅 G04 的 3 条 `regex_absent`（globs 覆盖 `tools/**`）命中 | 与扫大量二进制相关 |
| 001N 容器复跑（同 691 坐标镜像）通过 | 低频 |

**未做的机械守卫**：给 `injection-matrix.py` 的 `eval_rule` 区分
「子进程被信号杀」与「正常非零退出」—— 前者应明确报为
`SUBKILL` 而不是含糊的 `BASELINE_FAIL`。
那会让下次复现时**第一眼就能定性**，而不是要靠人推断。

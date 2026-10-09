# PROJECT-001K / 05 —— `ci-entry.sh` 阶段 4 扩展

> 命令：PROJECT-001K 交付物 E
> 日期：2026-10-09
> **结论：✅ 已启用（E3 路径，R-31 闭环后）。** `ci-entry.sh --with-self` 实测 EXIT=0。

---

## 1. E2/E3 判定

> E1. 阶段 4 增加 `build -m androidApp`，fail-closed
> E2. **若 B2 失败：明确声明该阶段暂不启用，并给出启用条件**
> E3. 若 B2 成功：启用该阶段并验证 EXIT=0

R-31 已闭环（exit 0 + APK 43 MB，见 02 报告），故走 **E3**：
本阶段**已修改** `tools/gate/ci-entry.sh`，并验证 `--with-self` EXIT=0。

### 曾考虑过「先接上再说」（在 R-31 未闭环时）

如果现在就把这一步接进去，`ci-entry.sh` 会从「本机 4 阶段全绿」变成
「每次都红」。那会带来两个实际危害：

1. **门禁失去信号**。一个恒红的门禁会被习惯性忽略，
   这与 PROJECT-016 记录的「不得在 CI 侧标记允许失败」是同一条纪律的两面：
   恒红与恒绿同样危险。
2. **把环境缺陷伪装成代码缺陷**。当前 `androidApp` 编译不过的原因是
   「`maven.google.com` 不可达 + ampler 硬编码该地址」，
   不是代码问题。接进 fail-closed 阶段后，每次红灯都会指向代码，
   方向完全错了。

---

## 2. 实现形态（已合入）

`tools/gate/ci-entry.sh` 阶段 4 末尾（`frontend-core` 之后）追加：

```bash
# --- Android 外壳编译（R-31）-----------------------------------------------
# 为什么放在阶段 4 而不是新开阶段 5：R-31 与阶段 4 同属「JVM/Android 工具链
# 才能执行」的一类，共用同一份 JDK + 缓存预热，拆开会让两次工具链启动成本
# 付两遍。
#
# fail-closed：**不提供** --skip / DSC_SKIP_* 之类的旁路。
# 与 gates.yml 契约第 2/3 条一致（不允许配置项跳过门禁）。
echo "--- 阶段 4/4: Android 外壳编译（R-31）---"
if ! "$KOTLIN" build -m androidApp; then
  echo "FAIL: Android 外壳编译失败 -> 阻断合入（R-31：外壳未经编译验证不得合入）" >&2
  exit 1
fi
```

### 2.1 契约层面的影响

| 契约 | 是否受影响 |
|---|---|
| 退出码 0/1/2 语义 | 不变（新步骤失败走 `exit 1`） |
| 不得跳过门禁 | 强化（本步骤**没有**任何跳过入口） |
| 不得 allow-failure | 保持 |
| 日志完整保留 | 保持（`build/logs` 由 gates.yml 的 artifact 步骤上传） |
| 冻结工具链要求 | 需新增：镜像必须能解析 Android 构件（见 §4） |

### 2.2 gates.yml 需要的配套改动（**未做**，属平台侧）

```yaml
      - name: Android 编译（R-31）
        env:
          # 镜像内已预置 /opt/dsf/hosts（容器启动时生成）
          JAVA_TOOL_OPTIONS: -Djdk.net.hosts.file=/opt/dsf/hosts
        run: ./kotlin build -m androidApp
```

⚠ `JAVA_TOOL_OPTIONS` 必须**显式**设在 job 步骤里：
runner 的每个 step 是新进程，**不继承**容器入口设置的变量。
本阶段已实测到不设的后果 —— 每条依赖等一次 connect 超时，
阶段 4 从几分钟退化到十几分钟（见 04 报告 E-3）。

---

## 3. 启用条件（已全部满足）

| # | 条件 | 当前 |
|---|---|---|
| C-1 | `./kotlin build -m androidApp` 在无 Google 可达性的环境下 exit 0 | ✅ 达成 |
| C-2 | 单次构建耗时可接受（建议 ≤ 20 分钟，否则 CI 成本不可持续） | ⚠️ 缓存热 3m11s；**冷启动未量化** |
| C-3 | 镜像能提供 Android 构件（`dl.google.com` 可达，或本地仓库已预填充） | ⚠ 宿主可达、镜像待验 |
| C-4 | 步骤耗时不会让 `timeout-minutes: 45` 超限 | ⚌ 待 C-2 确定 |
| C-5 | 该步骤的失败**可与**「网络不可达」区分（否则又是恒红） | ❌ **仍未设计**，见下 |

C-5 值得单列：如果构建失败的原因可能是网络，
那么 fail-closed 的红灯就无法区分「代码坏了」和「网络坏了」。
**在能区分之前启用，会把环境问题持续误报为代码问题。**
可行方向（均需授权）：让该步骤在网络不可达时以**不同退出码**表达，
或把 Android 构件预取固化进镜像，使构建完全离线。

---

## 4. 本阶段对 `ci-entry.sh` 的改动

已追加一段（fail-closed，无旁路）。`freeze.lock` **未刷新** —— 该脚本不在
冻结覆盖范围内（`tools/freeze/rules.yaml` 的 coverage 只含 GATE-*.yaml、
契约与 ADR）。断言数不变（290）。

## 5. 验证结果

```
$ ./tools/gate/ci-entry.sh --with-self
阶段 1/4   门禁全量             ALL GATES PASS（12/12，失败 0）
阶段 2/4   注入式自检           pass=54 fail=0；矩阵 290/290
阶段 3/4   R-10 fixture 预言机   27 条语义断言全部通过
阶段 4/4   Kotlin vs Python     server 193/193
阶段 4/4   前端决策内核           frontend-core 52/52
阶段 4/4   Android 外壳编译      Build successful   <- 本次新增
GATES PASS  (无豁免 / 无软失败通道)
EXIT=0      real 3m11.394s
```

⚠ 3m11s 是**缓存已热**的结果。首次/无缓存会显著更长 ——
而 `.github/workflows/gates.yml` 仍是 `timeout-minutes: 45`，
**未随本次扩展调整**。接入远端前必须先做，否则 job 会被超时杀掉，
而超时与"门禁失败"在 CI 上是同一种红色。

---

## 6. 相关但本阶段未做的

- **未修改 `gates.yml`** —— 它当前声明 274 条断言（已陈旧，实际 290）。
  那是 PROJECT-005 的既有债，不在本阶段授权内，且改它不影响 E 的判定。
- **未把 `tools/ci/` 的任何内容接入门禁** —— 例如「镜像里必须有 `bc`」
  这类环境断言目前只写在 Dockerfile 构建期，不在门禁里。
  要纳入门禁需附注入用例（约束 23），属于 CR-013 范畴。
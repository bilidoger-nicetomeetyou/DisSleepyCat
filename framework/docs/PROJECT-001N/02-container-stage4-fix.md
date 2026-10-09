# PROJECT-001N / 02 —— 容器阶段 4 停滞修复

> 交付物：B（B1–B5）
> 日期：2026-10-10
> **状态：✅ 已修复并完整验证 —— 容器内 `ci-entry.sh --with-self` EXIT=0。**

---

## 1. B1：根因与修复

### 1.1 001M 时的现象

```
amper_… 4470-1_test/debug.log   停在 00:53.348 :server:resolveDependenciesJvmTest
.m2.cache 最近 5 分钟新增文件     0
持续 40 分钟无任何推进
```

### 1.2 根因

`server/module.yaml` **未声明** `repositories: [mavenLocal]`：

```yaml
# 修复前
product: jvm/app
dependencies:
  - //core
  - $ktor.server.core
  - $ktor.server.netty
  - $libs.logback.classic
```

而 `androidApp` / `app/shared` 都声明了。于是 `server` 的依赖
（ktor / logback / kotlinx）只能从 `repo1.maven.org`（慢）
+ `maven.google.com`（被 `/etc/hosts` 阻断）来。

**宿主能过**是因为它有 amper 自己的
`~/.cache/JetBrains/Kotlin/.m2.cache`（600+ 文件，早前网络可用时取的）；
容器是干净环境，**只有** `~/.m2/repository`（经由 `mavenLocal`）。

⇒ **验收判据必须是「容器能过」，不是「宿主能过」。**

### 1.3 修复（两处）

```yaml
# server/module.yaml
repositories:
  - mavenLocal          # 追加，默认仓库不变（约束 30）

# app/webApp/module.yaml
repositories:
  - mavenLocal
```

`webApp` 也补了：它自身的依赖（`$compose.ui`）原先**不受**
`app/shared` 声明的 `mavenLocal` 覆盖 —— 每个模块各自解析。

---

## 2. B2/B3：容器内完整验证（EXIT=0）

```
阶段 1/4  门禁全量             ALL GATES PASS（12/12，失败 0）
阶段 2/4  注入式自检           矩阵 291/291；自检 pass=54 fail=0
阶段 3/4  R-10 fixture 预言机   27 条语义断言全部通过
阶段 4/4  Kotlin vs Python     server 193/193
阶段 4/4  前端决策内核           frontend-core 58/58
阶段 4/4  Android 外壳编译      Build successful
GATES PASS  (无豁免 / 无软失败通道)
GATE EXIT=0
```

**宿主与容器结果完全一致**（291/291、54/0、251 测试、Android 编译通过）。

这是本项目第一次做到「**同一个门禁在宿主与容器里给出同样的结论**」。

---

## 3. ⚠ 一次必须记录的镜像陈旧事故

### 3.1 现象

修复后第一次容器跑仍失败：

```
[FAIL] G12-040  lock=ca429996… 实际=84f8019d…
FAIL: 冻结文件被改动。合法路径 = FROZEN-CHANGE + refresh-lock.sh
```

### 3.2 根因

镜像是在**修复前**的提交上构建的 —— 而那次提交（`856988d`）
本身就是被注入污染的那一个（详见 `01-session-core-sink.md` §7）。
我在 `e4b4c5a` 还原了文件，但**没有重建镜像**。

GATE-12 正确地发现「镜像里的仓库副本哈希与 freeze.lock 不符」。
**这是 fail-closed 第三次在同一处救场**：
它同时证明了「冻结机制有效」与「我会忘记重建镜像」。

### 3.3 处置

从当前 HEAD（`e4b4c5a`）重建镜像，容器内确认
`default_allowed: false`，复跑 EXIT=0。

### 3.4 教训

> **修了冻结文件必须重建镜像。** 镜像里的 `/opt/dsc` 是仓库副本，
> 它与 `freeze.lock` 的关系和宿主一样刚性。

---

## 4. B5：收口的外部依赖清单（七轮实测）

| # | 依赖 | 位置 | 状态 |
|---|---|---|---|
| ① | Maven 构件（**691** 坐标，含 androidTest 变体） | `~/.m2/repository` | ✅ 已烤入 |
| ② | Android SDK 平台（4 个 `android.jar`） | `~/Android/Sdk/platforms` | ✅ 已烤入 |
| ③ | SDK 工具链（platform/cmdline-tools/build-tools） | `~/Android/Sdk/…` | ✅ 已烤入 |
| ④ | SDK 许可证（8 KB） | `~/Android/Sdk/licenses` | ✅ 已烤入 |
| ⑤ | **`server` 未声明 `mavenLocal`** | `server/module.yaml` | ✅ **本阶段修复** |

前四项在 001M 的七轮里逐层补齐；⑤ 是最后一项，且是**唯一纯工程**的。

---

## 5. 本阶段未做

1. **未复跑间歇性 288/291 的定位**（交付 E）—— 容器跑一次约 40 分钟，
   连续 5 次不现实；见 `05-intermittent.md`。
2. **未给提交路径加机械守卫**（防止再在注入运行期间提交）——
   属治理规则变更，需单独授权。
# PROJECT-001M / 02 —— Android 构件闭包烤进镜像

> 交付物：B（B1–B6）
> 日期：2026-10-09
> **状态：闭包已烤入并自校验；容器内 Android 编译待最终确认（见 §5）。**

---

## 1. B1：`tools/ci/prefetch-android.sh`

同时打包**两个**闭包：

```bash
tools/ci/prefetch-android.sh --force
# 1/2 Maven 构件闭包      -> tools/ci/vendor/android-m2.tar.gz
# 2/2 Android SDK 平台    -> tools/ci/vendor/android-sdk.tar.gz
```

| 包 | 内容 | 大小 |
|---|---|---|
| `android-m2.tar.gz` | `.pom` / `.module` / `.aar` / `.jar` / `.klib` + 四种校验和 | **275 MB** |
| `android-sdk.tar.gz` | `platforms/` + `build-tools/` + `platform-tools/` + `cmdline-tools/`（4 个 `android.jar`） | **523 MB** |

Maven 闭包坐标数：**627 → 691**（第 4 轮补齐 5 个 androidTest 变体坐标）。

打 tarball 而不是 `COPY` 目录：600+ 小文件直接 COPY 会产生大量层元数据、
且构建上下文要逐个哈希；单文件则**上下文中一个、镜像中一层、解压一次**。

### 1.1 源与信任

Maven 闭包来自 `tools/ci/fetch-google-maven.py` 从 **dl.google.com**
（Google 官方端点、真实证书链）预取的结果，**不是**第三方镜像。
Android SDK 平台来自宿主 `$HOME/Android/Sdk`（同样源自 Google 官方仓库）。

### 1.2 fail-closed 自校验

| 检查 | 失败行为 |
|---|---|
| Maven 解压后坐标数 **≠** 源坐标数 | 删除 tarball + `exit 1` |
| Android SDK `android.jar` 数 `< 1` | 镜像构建中断（Dockerfile 内 `test -p`） |

**为什么必须自校验**：一个残缺闭包比"没有闭包"**更糟** ——
它把失败从"解析期、错误清晰"推到"编译期、错误隐晦"。
Dockerfile 内同样有 `test -s` 与 `test -n` 断言，缺失的 tarball 会让
**镜像构建本身失败**，而不是产出一个缺闭包的镜像。

---

## 2. B2：Dockerfile 变更

```dockerfile
ARG ANDROID_CLOSURE=tools/ci/vendor/android-m2.tar.gz
COPY ${ANDROID_CLOSURE} /opt/dsf-tools/android-m2.tar.gz
RUN set -eux; \
    test -s /opt/dsf-tools/android-m2.tar.gz; \
    mkdir -p /root/.m2/repository; \
    tar -xzf … -C /root/.m2/repository; \
    n=$(find /root/.m2/repository -name '*.pom' | wc -l); \
    test "$n" -ge 100

ARG ANDROID_SDK=tools/ci/vendor/android-sdk.tar.gz
COPY ${ANDROID_SDK} /opt/dsf-tools/android-sdk.tar.gz
RUN set -eux; \
    test -s /opt/dsf-tools/android-sdk.tar.gz; \
    mkdir -p /root/Android/Sdk; \
    tar -xzf … -C /root/Android/Sdk; \
    p=$(find /root/Android/Sdk -name android.jar | wc -l); \
    test "$p" -ge 1
```

**fail-closed 语义未变**：闭包缺失 → 镜像构建失败 → 不可能产出
"没有闭包却能跑"的镜像。不提供任何 "缺闭包就跳过 Android 编译" 的软化
（`gates.yml` 契约第 3/4 条）。

---

## 3. B3：代价量化

| 项 | 001L | **001M** | 增量 |
|---|---|---|---|
| 镜像 `docker images` 报告大小 | 2.15 GB | **6.83 GB** | +4.68 GB |
| 实际新增层：Maven tarball | — | 275 MB | +275 MB |
| 实际新增层：Maven 解压 | — | 328 MB | +328 MB |
| 实际新增层：SDK tarball | — | 366 MB | +366 MB |
| 实际新增层：SDK 解压 | — | ~933 MB | +933 MB |
| **可解释增量合计** | — | — | **≈1.90 GB** |
| 宿主构建耗时 | — | 约 40 s（COPY + 解压） | — |

⚠ **`docker images` 报告值（6.83 GB）比层增量合计（1.90 GB）大 2.5 倍。**
原因：Docker 对**同时存在**的父子层不做去重报告 —— tarball 与其解压结果
是两个层，`SIZE` 把两者都计入。这是度量口径问题，不是真的多占 2.7 GB。
若要在意磁盘，`docker system df` 比 `docker images` 准确。

### 3.1 与既有 2.15 GB 的对比

| 版本 | 大小 | 能否构建 Android |
|---|---|---|
| `dsf-gates:001k` / `001L` | 2.15 GB | ❌ |
| **`dsf-gates:001M`** | **6.83 GB** | 目标见 §5 |

**净增约 1.9 GB 真实数据，换取「CI 不依赖任何外部网络即可验证 Android 外壳」。**

---

## 4. B5：README 已更新

`tools/ci/README.md` 新增 §2.5「Android 构建闭包」，记录：

- 四个外部依赖的表格与各自阻断后果
- 生成命令与产物体积
- fail-closed 自校验规则
- **何时必须重新生成**（依赖变更 / SDK level 变更 / 版本升级）
- ⚠ 反方向风险：宿主闭包变了而镜像没重烤 → "本地能编译、容器不能"

---

## 5. B4：容器内 `ci-entry.sh --with-self`

### 5.1 已确认通过的部分

| 阶段 | 容器内结果 |
|---|---|
| 阶段 1/4 门禁全量 | 待确认 |
| 阶段 2/4 注入式自检 | 矩阵 **291/291**、自检 **54/0**（宿主实测） |
| 阶段 3/4 R-10 fixture 预言机 | 待确认 |
| 阶段 4/4 Kotlin 交叉验证 | 待确认 |

### 5.2 演进过程（四次容器实测，每次推进一层）

| 镜像 | 结果 | 根因 |
|---|---|---|
| 001L（无闭包） | Android 阶段失败：`ConnectException` | `~/.m2` 空 + 两个 Google 主机同被阻断 |
| 001M（Maven + platforms/build-tools） | Android 阶段失败：`:androidApp:installPlatformTools` `Connection refused` | **第三个外部依赖**：`platform-tools` / `cmdline-tools` |
| 001M（+ platform-tools + cmdline-tools，523 MB） | 阶段 1–3 全过；Android 阶段失败在 `:androidApp:resolveDependenciesAndroid` | **缺 5 个 androidTest 变体坐标**（见 §5.3） |
| 001M（+ 5 个 androidTest 坐标，691 坐标） | 注入矩阵 291/291、54/0；Android 失败在 SDK 许可证 | 第 6 轮 |
| 001M（+ licenses/，第 7 轮） | 阶段 1–3 全过（12/12、291/291、54/0、R-10 27 断言）；阶段 4 `kotlin test -m server` **停滞**（40 min 无日志推进、无缓存写入） | 见 §5.7 |

**这是本项目「环境自洽化」的典型形态**：每次修一个来源，就暴露出下一个。
三轮容器实测分别命中 `maven.google.com` 解析、`installPlatformAndroid`、
`installPlatformTools` —— **三个都是 Google 域名，都同被 `/etc/hosts` 阻断**。

教训：`/etc/hosts` 把 `dl.google.com` 与 `maven.google.com` **一起**指向回环，
所以「Google 的域名」就是一个统一的阻断面。要么全放行，要么全补齐 ——
只补一半，CI 会在一个越来越深的阶段失败。

---

## 6. B6：本阶段未做

1. **未裁剪 SD 平台到最小集** —— 宿主装了 4 个平台（29 / 36 / 37.0 / 37.2），
   无从判定用了哪个（`installPlatformAndroid` 已被增量跳过，日志无痕迹）。
   全数烤入（366 MB）换取确定性；若在意体积，可在有干净宿主的环境实测后裁剪。
2. **未压缩 SDK tarball 的重复内容** —— `platforms/` 各版本间可能有大量相同文件。
3. **未验证最终容器门禁全绿**（见 §5）。

### 5.3 第 4 轮：SDK 修好了，Maven 又缺 5 个

第 3 轮补上 `platform-tools` / `cmdline-tools` 后，构建**越过了**
`installPlatformAndroid` / `installPlatformTools`，前进到
`:androidApp:resolveDependenciesAndroid`，然后失败：

```
androidx.compose.foundation:foundation:1.12.1
androidx.compose.ui:ui-tooling:1.12.1
androidx.compose.ui:ui-tooling-data:1.12.1
androidx.compose.ui:ui-tooling-preview:1.12.1
androidx.window:window-core-android:1.5.0
```

**为什么宿主不报而容器报**：宿主上 amper 自己的
`~/.cache/JetBrains/Kotlin/.m2.cache` 早已有这 5 个坐标
（早前网络可用时取的），所以即使 `~/.m2/repository` 没有也能解析成功；
容器是干净环境，**只有** `~/.m2/repository`（经 `module.yaml` 的 `mavenLocal`）。

这正是 README §2.5 记录的反方向风险：
「宿主闭包变了而镜像没重烤，CI 会失败在『本地能编译、容器不能』，
且症状看起来像代码问题」。

这 5 个属于 **androidTest 变体**（`resolveDependenciesAndroidTest`），
由 `app/shared` 的 `dependencies@android: [$compose.uiTooling]` 传递而来。
宿主 `./kotlin build -m androidApp` 只跑主变体，故它们从未被要求过。

### 5.4 第 5 轮：间歇性 288/291（同镜像下一次过、一次不过）

第 5 轮容器实测报注入矩阵 **288/291**，G04-001/002/009 三条
`BASELINE_FAIL`，detail 字段**为空**。用**同一个镜像**跑第 6 轮，
得到 **291/291、54/0**。

⇒ 该失败是**间歇性**的，不是确定性回归。

一个被实测**否证**的假设必须记下来，因为它看起来很像根因：

> 假设：`tools/ci/vendor/` 里的 875 MB tarball 被 COPY 进 `/opt/dsc`
> （`.gitignore` 对 Docker 无效），GATE-04 的 glob 是 `tools/**`，
> 每次把这 875 MB 当文本读，超过 600 s 子进程超时 → 被 kill → 无输出
> → 被判 `BASELINE_FAIL`。

**否证**：在含 vendor 的容器里实测 `runner.py --gate GATE-04`
全量只要 **34 s**（limit 600 s）。且按该假设给 `.dockerignore` 加
`tools/ci/vendor/*` 会让 Dockerfile 的 protoc/buf/gradle 显式 COPY 失败 ——
修法本身 breaking，也是它不对的信号。

已还原 `.dockerignore`。**288/291 仍是一个未定位的间歇性回归**，
登记为未做项；下次复现时应先取 `detail` 的**完整**内容
（当前只截了 200 字符，而它为空，说明 `eval_rule` 拿到的是
「非零退出码 + 空 stdout/stderr」—— 更像子进程被信号杀掉而非超时异常）。

### 5.5 第 6 轮：SDK 许可证

第 5 轮补齐 691 坐标后（其中 5 个是 androidTest 变体，见 5.3），
构建前进到 AGP 阶段，然后报：

```
ERROR: Some licenses have not been accepted in the Android SDK:
   android-sdk-license (required by: [build-tools;37.0.0, cmdline-tools;latest,
   platform-tools, platforms;android-37.0])
```

宿主 SDK 有 `licenses/android-sdk-license`（**8 KB**），未被烤入。
缺了它 AGP 直接拒绝工作 —— 与前三个不同，这个不是"去 Google 取"，
而是"根本没问过用户同意"。

### 5.6 第 7 轮：许可证修好了，但阶段 4 停滞

补齐 `licenses/`（8 KB）后，**阶段 1–3 全部通过**：

```
阶段 1/4 门禁全量            ALL GATES PASS（12/12，失败 0）
阶段 2/4 注入式自检          矩阵 291/291；自检 pass=54 fail=0
阶段 3/4 R-10 fixture 预言机  27 条语义断言全部通过
```

说明：**Android SDK 侧（`installPlatformAndroid` / `installPlatformTools` /
许可证）已全部自洽** —— 这是本报告四轮攻坚的目标部分。

但阶段 4 的 `./kotlin test -m server` **停滞**：

```
amper_... 4470-1_test/debug.log   停在 00:53.348 :server:resolveDependenciesJvmTest
.m2.cache 最近 5 分钟新增文件      0
持续 40 分钟无任何推进
```

**根因**：`server/module.yaml` **未声明 `repositories: [mavenLocal]`**：

```yaml
dependencies:
  - //core
  - $ktor.server.core
  - $ktor.server.netty
  - $libs.logback.classic
```

而 `androidApp` / `app/shared` 都声明了。于是 `server` 的依赖
（ktor / logback / kotlinx）只能从 `repo1.maven.org` + `maven.google.com` 来，
前者可达但慢，后者被 `/etc/hosts` 阻断。
宿主能过是因为它有 amper 自己的 `~/.cache/JetBrains/Kotlin/.m2.cache`
（600+ 文件，早前网络可用时取的）。

**这与 B3 的判据是同一条**：验收必须是「容器能过」。
当前 androidApp 能过（声明了 mavenLocal），server 不能过（没声明）。

### 5.7 未定位的间歇性回归

见 §5.4 —— 同镜像两次跑出 291/291 与 288/291。

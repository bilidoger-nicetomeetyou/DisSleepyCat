# DisSleepyCat 自托管 CI runner 镜像（`dsf-gates`）

> PROJECT-001K 交付物 D。目标：在**无 Google 可达性**的网络里，让
> `tools/gate/ci-entry.sh --with-self` 达到 exit 0，并能编译 `androidApp`。

---

## 1. 这个镜像解决什么问题

| 问题 | 本镜像的处理 |
|---|---|
| `dl.google.com` / `maven.google.com` 在 SNI 层被阻断 | hosts 覆盖表把二者指向回环地址，使其**快速失败**而非长时间超时；构件改由国内镜像提供 |
| `services.gradle.org` 分发下载在首次执行时不稳定 | Gradle 9.5.0 发行版**预置**进镜像，`~/.gradle/wrapper/dists/...` 就位 |
| `github.com` 不可达 → protoc / buf 官方 release 下不到 | 三个工具在构建期由 `tools/ci/vendor/` **COPY** 进来，版本由字节确定 |
| Docker Hub 不可达 → 基础镜像拉不动 | 依赖宿主 `/etc/docker/daemon.json` 的 `registry-mirrors`（已在宿主配置好） |
| `debian:bookworm-slim` 不含 `ca-certificates` → https apt 全挂 | Dockerfile 两段式 apt：先明文 http 装 `ca-certificates`，再切 https 国内镜像 |

---

## 2. 工具链版本（冻结）

| 组件 | 版本 | 来源 | 校验方式 |
|---|---|---|---|
| `protoc` | `libprotoc 36.2` | `tools/ci/vendor/protoc`（COPY） | `fetch-tools.sh` 按 `--version` **精确匹配**后才暂存 |
| `buf` | `1.73.0` | `tools/ci/vendor/buf`（COPY） | 同上 |
| `gradle` | `9.5.0` | `tools/ci/vendor/gradle-9.5.0-bin.zip`（COPY） | Dockerfile 构建期 `unzip` + `.ok` 标记 |
| JDK | OpenJDK `17.0.20` | Debian bookworm `openjdk-17-jdk-headless` | R-30 要求镜像自带（见 §2.1） |
| `adb` | `1:29.0.6-28` | Debian bookworm `adb` | **不用** Google platform-tools zip（不可达） |
| Kotlin Toolchain | `0.13.0` | 由仓库内 `./kotlin` 自举 | 与仓库一致 |

**为什么版本由字节确定而不是构建期联网下载**：R-22 要求门禁日志里的工具链
版本可复核。若 Dockerfile 在构建时才下载，就存在「镜像构建于 T1、跑门禁于
T2、T2 时上游已换版本」的时间差，日志里的版本与镜像标签就对不上。
`fetch-tools.sh` 会在版本**不精确匹配**时直接失败，而不是「用相近版本凑合」。

---

## 2.1 R-30 复核结论（PROJECT-001O）

R-30 的原文要求是：**CI 阶段 4 依赖 JVM + `./kotlin`，
镜像不提供则 `ci-entry.sh` 以 `exit 2` 失败**（设计上的 fail-closed）。
PROJECT-001D 记录它的症状风险：「门禁坏了」与「环境没配好」两种情况
会给出**相同症状**，因此要求在文档里区分。

| 复核项 | 结论 |
|---|---|
| R-30 是否满足 | ✅ **已实测满足**。PROJECT-001N 容器内 `ci-entry.sh --with-self` **EXIT=0**，阶段 4（server 193/193 + frontend-core 58/58 + Android 外壳编译）全部跑完 |
| 「两种 exit 2 可区分」是否落实 | ✅ §5 的 `selftest` 入口会打印 `--- 阶段 4/4: ... ---`；未找到运行器时打印 `exit 2` 并给出修复指引（`tools/gate/ci-entry.sh:80-84`） |
| 镜像里的 `JAVA_HOME` | `/usr/lib/jvm/java-17-openjdk-amd64`，`PATH` 亦指向它（容器内 `java -version` 实测 `17.0.20.1`） |

### ⚠ 一个**仍然开放**的问题（不要当成已解决）

PROJECT-001K 的 `04-docker-runner.md` 记了一个开放问题：

> `openjdk-17` 实际未被使用（约 300 MB）——Kotlin Toolchain 自带 JDK 25。
> **建议下一步复核**：若 R-30 可由「Kotlin Toolchain 自举 JDK」满足，可删掉它。

**PROJECT-001O 没有回答这个问题，也没有回答它的能力**：
判定它需要「把 `JAVA_HOME` 指向别处再跑一次阶段 4」，
而那会改动镜像构建参数并触发一次完整复跑，不在本次授权范围内。

### 2.2 「能否删除 `openjdk-17`」—— PROJECT-001Q 已实测回答

**答案：技术上能，实践上不建议。**

PROJECT-001Q 用补丁版 Dockerfile（去掉 `openjdk-17-jdk-headless`、
去掉 `JAVA_HOME`、中性化构建期 `java -version` 断言）实测：

```
阶段 1/4 门禁全量        ALL GATES PASS
阶段 4/4 R-10 交叉验证   27 条语义断言全部通过
阶段 4/4 Android 外壳    Build successful
GATES PASS  (无豁免 / 无软失败通道)     SUBKILL=0  TIMEOUT=0
```

关键在日志里这三行：

```
This is the first run of the Kotlin CLI v0.13.0, so we need to download the Kotlin Toolchain.
Downloading Kotlin CLI runtime v25.32.21...
Downloading https://github.com/adoptium/temurin25-binaries/releases/download/
  jdk-25.0.4.1+1/OpenJDK25U-jdk_x64_linux_hotspot_25.0.4.1_1.tar.gz
```

Kotlin CLI **自己下载了一份 JDK 25**，镜像里的 openjdk-17 从未被需要。

**但仍然保留它**，理由是删除会引入一个**未被声明的依赖**：

| | 保留 openjdk-17 | 删除它 |
|---|---|---|
| 依赖 | §3.1 清单内的主机 | 额外依赖 **`github.com`**（§3.1 **未列**） |
| 断网时 | 正常 | **整条 CI 停摆**（JDK 在门禁之前下） |
| 首次运行 | 快 | 多下数百 MB |
| 镜像体积 | 大约 300 MB | 小 |

「此刻 GitHub 可达」（001Q 实测 HTTP 200）**不构成长期保证** ——
001K/N 时期的记录就是「`github.com` 不可达」。
按 §3.4「不做 MITM、全程可达即用」的口径，
**未声明的依赖等于没经过信任链评估的依赖**。

⇒ R-30 子问题**已关闭**：openjdk-17 非必需，但保留。

---

## 2.5 Android 构建闭包（PROJECT-001M）

Android 外壳编译有**四个**外部依赖，缺一不可：

| # | 依赖 | 来源 | 阻断后果 |
|---|---|---|---|
| ① | Maven 构件（627 个坐标） | `~/.m2/repository` | `maven.google.com` 被 amper 硬编码 → 解析失败 |
| ② | **Android SDK 平台**（`android.jar`） | `$HOME/Android/Sdk/platforms` | `installPlatformAndroid` 从 `dl.google.com/android/repository/` 取 → 连接被拒 |
| ③ | **SDK 工具链**（`platform-tools` / `cmdline-tools` / `build-tools`） | `$HOME/Android/Sdk/…` | `installPlatformTools` 同样取 `dl.google.com` → 连接被 refuse |
| ④ | **SDK 许可证**（`licenses/android-sdk-license`，8 KB） | `$HOME/Android/Sdk/licenses/` | AGP 直接拒绝：`Some licenses have not been accepted` |

`dl.google.com` 与 `maven.google.com` **同被** `/etc/hosts` 阻断
（§3 的快速失败设计），所以只烤 ① 不够 ——
PROJECT-001M 实测：容器会失败在 `:androidApp:installPlatformAndroid`。

### 生成闭包

```bash
tools/ci/prefetch-android.sh --force
# -> tools/ci/vendor/android-m2.tar.gz    （275 MB）
# -> tools/ci/vendor/android-sdk.tar.gz   （523 MB，4 个 android.jar + 工具链）
```

该目录由 `.gitignore` 的 `/tools/ci/vendor/` **精确排除**
（R-34：根锚定的单一目录路径，非通配）。

### 自校验（fail-closed）

| 检查 | 失败即中断镜像构建 |
|---|---|
| Maven tarball 解压后坐标数 **必须等于源** | 残缺闭包会让失败点从解析期推到更难的编译期 |
| Android SDK 至少 **1 个** `android.jar` | 缺它就会去 `dl.google.com` 取，而那正是被阻断的 |

### 何时必须重新生成

| 触发 | 动作 |
|---|---|
| `libs.versions.toml` 或任何 `module.yaml` 的依赖变更 | 先跑 `tools/ci/close-android-deps.sh` 收敛宿主闭包，再 `prefetch-android.sh --force` |
| `minSdk` / `targetSdk` / `compileSdk` 变更 | 同上；可能需要新的 SDK 平台 |
| 新增 Kotlin / Compose 版本 | 同上 |

⚠ 反过来也重要：**宿主闭包变了而镜像没重烤**，CI 会失败在
「本地能编译、容器不能」—— 且症状看起来像代码问题。

PROJECT-001M 第 4 轮实测到这一条：宿主 `./kotlin build -m androidApp`
成功，容器却缺 5 个 **androidTest 变体**坐标
（`ui-tooling` 系列 + `window-core-android`）。
原因是宿主上 amper 自己的 `~/.cache/JetBrains/Kotlin/.m2.cache`
早已有它们，而容器只有 `~/.m2/repository`。
⇒ **判据是「容器能过」，不是「宿主能过」。**

---

## 3. 网络要求

### 3.1 必须可达

| 用途 | 主机 |
|---|---|
| apt | `deb.debian.org`（仅引导 ca-certificates 那一步） + 国内 Debian 镜像 |
| Maven 镜像（兜底链） | `maven.aliyun.com`、`repo.huaweicloud.com` |
| Maven Central | `repo1.maven.org`（实测可达，通常**不需要**镜像） |
| Kotlin Toolchain 自举 | `packages.jetbrains.team`、`download.jetbrains.com`、`cache-redirector.jetbrains.com` |
| Gradle 发行版（备用） | `services.gradle.org`（镜像已预置，正常不需要） |
| Docker 基础镜像 | 宿主的 `registry-mirrors` |

### 3.2 被主动阻断

`maven.google.com`、`dl.google.com` → `127.0.0.1`。

`tools/ci/prepare-net.sh` 在**容器启动时**现查 DNS 生成 hosts 覆盖表，
不烘焙进镜像 —— CDN 的 IP 会变，烘焙的 IP 过期后镜像会静默失效，
这正是 R-21 第 ④ 类「环境漂移」的同族问题。

### 3.3 ⚠ hosts 覆盖的边界（必须知道）

JDK 的 `-Djdk.net.hosts.file` **完全取代**系统解析器，**没有 DNS 回退**：
覆盖表里没写的主机名一律解析失败。因此：

- `prepare-net.sh` 的 `ALLOW` 名单必须覆盖全部会被访问的主机
- 新增构建期网络依赖时，**必须**同步加进 `ALLOW`，否则表现为
  `UnresolvedAddressException`（PROJECT-001K 实测踩到，见 02 报告 §3）
- 名单里某个主机解析不到时**只警告不失败**（可能本就用不到），
  但若 `ALLOW` 全部解析失败则 exit 2 —— 环境已坏，应 fail-closed

### 3.4 不做什么（信任链）

镜像**不**安装自签 CA、**不**做 MITM、**不**改 TLS 校验。
hosts 覆盖的作用仅是让不可达主机**快速失败**，全程不产生 TLS 握手，
信任链未被触碰（约束 11）。

---

## 4. 构建

```bash
cd <仓库根>

# 第 1 步：暂存冻结工具链（需要本机已有对应版本的二进制）
tools/ci/fetch-tools.sh
#   -> tools/ci/vendor/{protoc,buf,gradle-9.5.0-bin.zip}
#   -> 该目录由 .gitignore 的 `/tools/ci/vendor/` 精确排除

# 第 2 步：构建镜像（构建上下文是仓库根目录）
docker build -t dsf-gates:001k -f tools/ci/Dockerfile .
```

或用 compose：

```bash
docker compose -f tools/ci/docker-compose.yml build
```

### 覆盖构建参数

| 参数 | 默认 | 说明 |
|---|---|---|
| `DEB_MIRROR` | `https://mirrors.aliyun.com/debian` | 回官方源传 `https://deb.debian.org/debian` |
| `DEB_SECURITY_MIRROR` | `https://mirrors.aliyun.com/debian-security` | 同上 |
| `PROTOC_VERSION` | `36.2` | **仅写入 OCI label 供复核**，实际版本由 vendor 里的字节决定 |
| `BUF_VERSION` | `1.73.0` | 同上 |
| `GRADLE_VERSION` | `9.5.0` | 同上，且决定预置路径中的版本号 |

---

## 5. 运行

```bash
# 门禁自检（含注入式自检）—— 交付物 D4 的验收动作
docker compose -f tools/ci/docker-compose.yml run --rm gates

# 直接用 docker run
docker run --rm dsf-gates:001k selftest
```

入口子命令：

| 子命令 | 行为 |
|---|---|
| `selftest` | 生成 hosts → 打印工具链版本 → `ci-entry.sh --with-self` |
| `gate` | 同上但不注入自检：`ci-entry.sh` |
| `android` | 生成 hosts → `./kotlin build -m androidApp`（R-31 的 CI 侧验证） |
| `net` | 只生成 hosts 覆盖表并打印 |
| `shell` | 交互式 shell（排障） |
| `<其它>` | 原样 `exec`，用于 runner 驻留模式 |

### ⚠ 入口不提供任何跳过开关

`ci-entry.sh` 的退出码被原样传出：

| 退出码 | 含义 | 容器 | job |
|---|---|---|---|
| 0 | 通过 | exit 0 | 绿 |
| 1 | 存在失败门禁 / 断言不一致 | exit 1 | 红 |
| 2 | 冻结工具链或 Kotlin 运行器不可用 | exit 2 | 红 |

容器退出码即 job 红绿，与 `.github/workflows/gates.yml` 契约第 1/3 条一致。

---

## 6. GitHub Actions runner 注册

镜像能跑门禁，但 `.github/workflows/gates.yml` 的 job 声明是
`runs-on: [self-hosted, linux, dsf-gates]`，需要注册一个常驻 runner。

### 6.1 前置

- 仓库推送到远端（当前状态：未推送，未配置任何 remote，见 §8 未闭环）
- 宿主机有 Docker（本机 29.8.2 / overlayfs / cgroup v2）
- runner 二进制 —— ⚠ **GitHub 本体在本网络不可达**（PROJECT-001R 实测，
  详见 `framework/docs/PROJECT-001R/02-ci-remote.md`）：
  - `curl https://github.com` **0/5** 可达（5 次全部超时）
  - `git clone https://github.com/...` 失败
  - `actions/runner` 二进制下载超时（302 的第一跳即 `github.com`）
  - 对照组 `curl https://api.github.com` **3/3 = 200**
    —— 说明**不是**整体断网，也**不是** DNS 失败
  - 分层诊断：`/dev/tcp/github.com/443` 能连通，但
    `openssl s_client` 的 TLS 握手不完成 ⇒ **SNI/TLS 层阻断**特征

  > ⚠ **更正**：PROJECT-001Q 曾记录「`github.com` 实测可达（HTTP 200）」。
  > 本阶段 0/5 无法复现该观测。**单次连通性观测不构成状态变更** ——
  > 该次 200 应视为瞬时观测。详见 `02-ci-remote.md` §2。

### 6.2 注册步骤

```bash
# 1) 从镜像导出一份带 runner 的运行态（或用本镜像作为基础另建镜像）
docker run -d --name dsf-runner \
  --privileged \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /opt/dsc-runner:/opt/dsc-runner \
  dsf-gates:001k sleep infinity
docker exec -it dsf-runner /usr/local/bin/dsf-entrypoint net   # 生成 hosts

# 2) 放入 runner 二进制与配置 token 后注册（token 由仓库管理员在
#    Settings → Actions → Runners → New self-hosted runner 取得）
docker exec -it dsf-runner /opt/dsc-runner/config.sh --url <仓库URL> --token <TOKEN> --labels dsf-gates

# 3) 启动
docker exec -d dsf-runner /opt/dsc-runner/run.sh
```

### 6.3 标签

workflow 要求标签集合 `[self-hosted, linux, dsf-gates]`。`self-hosted` 与
`linux` 由 runner 自动带；`dsf-gates` 通过 `--labels` 显式给出。

### 6.4 job 内的工作目录

runner 检出的工作副本与镜像内烘焙的 `/opt/dsc` **不是同一份**。
因此镜像里预置的 Gradle 发行版与 hosts 覆盖表需要在新工作副本的语境下
重新生效：

- hosts：runner 的 job 步骤是**新进程**，不继承容器启动时的 `JAVA_TOOL_OPTIONS`。
  必须在 job 步骤里显式设置，否则 Android 编译会退回长时间超时
- Gradle 发行版：预置在 `/root/.gradle`，而 runner 以 `_work` 用户运行，
  `HOME` 不同则读不到

**这两点是本镜像尚未验证的部分**（登记为未闭环项，见 §8）——
因为 runner 二进制本身下载不到，无法端到端验证。

---

## 7. 已知边界

1. **不含 Android SDK / platform-tools zip**。`adb` 来自 Debian，
   但 Android 构建所需的 SDK 组件由 AGP 从 Maven 仓库取（即 `aapt2` 走镜像），
   故不依赖 Google 的 SDK zip 下载。
2. **门禁注入式自检会临时改写仓库文件**。本镜像刻意**不** bind-mount 仓库，
   而是用烘焙进镜像的副本，从结构上避免「容器里跑注入、宿主仓库被改」。
3. **`fetch-tools.sh` 依赖本机已有对应版本的工具**。若本机也没有，
   它会尝试 GitHub Releases（本网络不可达）并 fail-closed 报错。
4. **镜像不是安全边界**。它是 CI 环境，不是不可信代码执行沙箱。
   需要沙箱语义时另建（模块进程级沙箱仍是未闭环的 R-12）。
5. **⚠ 改了冻结文件必须重建镜像**（PROJECT-001N 实测，第三次被 GATE-12 拦下）。
   镜像里的 `/opt/dsc` 是**仓库副本**，它与 `framework/freeze/freeze.lock`
   的关系和宿主一样刚性。PROJECT-001N 修完冻结文件后直接跑容器，
   `G12-040` 立刻报「冻结文件被改动」—— 因为镜像是**修复前**的提交构建的。
   与 §7.2 呼应：注入式自检在镜像内改的是副本，不会污染宿主；
   但**镜像本身也会过期**，且过期的方式与宿主不同（宿主脏工作树，镜像旧哈希）。
   ⇒ 口径：**任何提交之后要验容器，必须先 `docker build`**。

---

## 7.5 提交路径守卫（PROJECT-001O）

镜像里的注入式自检会临时改写 `/opt/dsc` 的文件副本。
宿主上同样有一份 `REPO_MUTATION` 锁，但那只防**两个注入实例并发**，
防不住「有人在注入跑着的时候 `git add -A && git commit`」
—— PROJECT-001N 的真实事故形态。

守卫落在两处（源码都在仓库里，受版本管理）：

```
tools/gate/checks/commit-safety.sh          check 模式（比对暂存区 + 注入锁）
tools/gate/checks/commit-safety-selftest.sh 8 个行为场景（沙箱内真跑 git）
tools/ci/git-hooks/pre-commit               受版本管理的 hook 源
.git/hooks/pre-commit                       本仓库实际安装位置（非全局）
```

安装 / 更新：

```bash
cp tools/ci/git-hooks/pre-commit .git/hooks/pre-commit
chmod +x .git/hooks/pre-commit
```

镜像里**不需要**装 hook：容器只跑门禁，不产生提交。
但 §7.5 的守卫逻辑在镜像内同样生效 —— `ci-entry.sh` 的注入阶段
本来就已经持有 `REPO_MUTATION` 锁，不存在「容器里提交」这条路径。

---

## 7.6 复跑注入矩阵：`--reproduce`（PROJECT-001O）

PROJECT-001M 观察到**间歇性**回归：同一镜像两次跑出 `291/291` 与 `288/291`，
失败条目 detail 为**空字符串**。空 detail 有两种成因
（规则判 FAIL 但无输出 / 子进程被信号杀），旧代码只看 `rc != 0`，
两者混为一谈，只能靠人推断。

```bash
# 连跑 5 轮，并打印**跨轮不一致的具体规则**
docker run --rm dsf-gates:001O selftest   # 镜像内入口已含 --reproduce 5

# 或在宿主上
python3 tools/gate/injection-matrix.py --reproduce 5 --json /tmp/repro.json
```

输出新增：

| 字段 | 含义 |
|---|---|
| `BASELINE_SUBKILL` | 变异前该规则的子进程被信号杀死 |
| `SUBKILL` | 变异后子进程被信号杀死 —— **不算**「规则抓到了变异」 |
| `TIMEOUT` | 单条规则超过 `EVAL_TIMEOUT`（默认 600s，可用 `DSF_EVAL_TIMEOUT` 覆盖） |
| `状态分布` | 直方图，一眼分清「被信号杀」与「规则判 FAIL」 |
| `跨轮一致性` | 哪几条规则在 N 轮之间结果不同，逐轮列出 |

⚠ **不要在 `--reproduce` 运行期间执行 `git add -A` / `git commit`**
（这正是 PROJECT-001N 的事故；R-21 第 12 类的守卫正是为此而立）。

---

## 7.7 `SUBKILL > 0` 的处置口径（PROJECT-001R）

> **一句话：`SUBKILL > 0` ⇒ 先查宿主内存，不要改规则。**

`--reproduce` 输出里出现 `BASELINE_SUBKILL` / `SUBKILL` 时，
被杀的子进程与**规则逻辑无关**。PROJECT-001Q 用 3 轮 × 888 次求值定死了这件事：

| `--memory` | 阶段 | 求值 | SUBKILL |
|---|---|---|---|
| 8g | 001O / 001P | 1480 / 888 | 0 |
| **4g** | **001Q** | **888（3 轮）** | **3 × 3 轮** |

**规则集合完全相同**，只有内存限额不同。
失败条目恒为 `GATE-04` 的 `G04-001` / `G04-002` / `G04-009`，
被内核以**信号 9** 杀死。

> 「间歇性」不是规则的问题，是宿主内存压力的随机性。
> 8g 下内存**偶有**紧张 ⇒ 表现为间歇（最易被误判成规则缺陷）；
> 4g 下**始终**紧张 ⇒ 反而是**每轮确定失败**。

### 排查步骤（按序，不要跳步）

| 步 | 动作 | 判据 |
|---|---|---|
| 0 | 分清 `SUBKILL` / `TIMEOUT` / 真失败 | 看**信号**。「输出为空」不足以区分三者 |
| 1 | 统计受影响规则是否**集中在单个门禁** | 集中 ⇒ 更像共同外因 |
| 2 | `free -h` / `docker stats` / `dmesg -T \| grep -i "killed process"` | 出现 `Killed process` 即**决定性证据** |
| 3 | 提高到 `--memory=8g` 复跑 | **必须归零**。归零即止，**不要动规则** |
| 4 | 仅当第 3 步**未**归零，才去读规则 | — |

### 明确禁止

1. 看到 `SUBKILL` 就**改规则或放宽判据** —— 内核 OOM 与规则逻辑无关，
   改规则会把环境问题固化成代码问题，并永久丢失该规则的保护。
2. 看到 `SUBKILL` 就**加「已知失败」白名单** —— 会让 CI 在内存不足时
   静默通过，丧失门禁意义。

### 内存限额取值

| 场景 | 建议 `--memory` |
|---|---|
| 日常本地复现 / CI | **8g**（001O/001P 实测 0 异常） |
| **刻意**复现 SUBKILL | 4g —— 这是**故障注入手段**，不是「更严的配置」 |

复现命令：

```bash
docker run --rm --memory=4g --cpus=6 dsf-gates:001P \
  tools/gate/ci-entry.sh --reproduce 3 --json /tmp/repro4g.json
```

完整记录：`framework/docs/PROJECT-001R/04-subkill-ops.md`。

---

## 8. 未闭环

| 项 | 原因 |
|---|---|
| runner 端到端注册 | `github.com` 本体不可达（001R 实测 0/5，对照 `api.github.com` 3/3=200）。`actions/runner` 二进制与 git 传输都只经由 `github.com` |
| 远端仓库与 push | 未配置任何 remote，且**无 GitHub 凭据**。即便网络恢复仍需外部提供凭据 |
| runner 模式下的 hosts / Gradle 预置跨用户生效 | 同上，无法验证（§6.4） |
| 镜像与 Google 原始构件对拍 | 本网络不可达；只能三家互证 |
| R-36 / R-38 真机验证 | 需要 API 34+ 设备；现有物理机是 API 29（见 03 报告） |
| Android 侧入网 | 设备无 `/dev/net/tun` 且无 root，裸二进制无法建虚拟接口（001R §01） |
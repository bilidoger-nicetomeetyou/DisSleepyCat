# PROJECT-001K / 04 —— docker 自托管 runner

> 命令：PROJECT-001K 交付物 D
> 日期：2026-10-09
> **状态：D1–D5 全部完成。** `ci-entry.sh --with-self` 在容器内 **exit 0**。

---

## 1. D4 验证结果（验收项）

```
$ docker run --rm --memory=6g --cpus=4 dsf-gates:001k selftest
...
================ 门禁汇总 ================
GATE-01..GATE-12: 全部 rc=0
失败门禁数: 0
ALL GATES PASS

--- 阶段 2/4: 注入式自检 ---
  自检结果: pass=54 fail=0
  逐规则注入矩阵: 总 290 条 / 被捕获 290 / 需人工用例 0 / 未通过 0

--- 阶段 3/4: R-10 fixture 预言机 ---
  R-10 跨语言一致性：27 条语义断言全部通过（Kotlin vs Python 预言机）

--- 阶段 4/4 ---
  server         : 193 tests found / 193 successful / 0 failed
  frontend-core  :  52 tests found /  52 successful / 0 failed

==============================================
 GATES PASS  (无豁免 / 无软失败通道)
==============================================

GATE EXIT=0        real 14m34.864s
```

**245 个测试**（193 + 52）与宿主一致，**290 条断言**、**12 门禁**、
**290/290 注入捕获**、**54 项自检**全部与宿主同结果。

---

## 2. D5 指标

| 指标 | 值 |
|---|---|
| 镜像大小 | **2.15 GB** |
| 冷构建（首次，含 apt 与 Gradle 发行版解压） | **27m43s** |
| 增量构建（仅 COPY 层变化） | **约 1.5 min** |
| 容器启动（ENTRYPOINT 到门禁开始） | **< 2s**（`net` 子命令实测 1.6s） |
| `selftest` 全程 | **14m35s**（其中 Kotlin 工具链 + JDK 25 自举下载占大头） |
| 空闲容器内存 | **956 KiB** |
| 运行期资源上限（compose 声明） | 8 CPU / 8 GiB（实测用 4 CPU / 6 GiB 可过） |
| 宿主 | 12 vCPU / 14.86 GiB / overlayfs / cgroup v2 / Docker 29.8.2 |

### 2.1 2.15 GB 的构成与可压缩空间

| 层 | 说明 | 大小量级 |
|---|---|---|
| 基础镜像 + apt | `python:3.13-slim-bookworm` + JDK 17 + adb + 工具 | ~1.6 GB |
| Gradle 9.5.0 发行版 | 预置解压（140 MB zip → ~350 MB） | ~350 MB |
| 冻结工具链 | protoc 10 MB + buf 54 MB | ~64 MB |
| 仓库副本（含 `.git`） | 269 文件 | ~15 MB |

**最大头是 JDK 17 与预置 Gradle。** 二者都是刻意保留的：
- JDK 17 是 R-30 的硬要求（缺 JDK 时 `ci-entry.sh` 以 exit 2 失败）
- 预置 Gradle 让首次执行不依赖 `services.gradle.org`

⚠ 但 `openjdk-17` 实际**未被使用** —— Kotlin Toolchain 自己会下载 JDK 25。
保留它是满足 R-30 契约（镜像必须自带 JDK），
代价是约 300 MB。**是否保留待定**，见 §7。

---

## 3. D1 镜像内容

| 组件 | 版本 | 来源 |
|---|---|---|
| Python | **3.13.16** | 基础镜像（**关键**，见 §4） |
| protoc | `libprotoc 36.2` | `tools/ci/vendor/`（COPY） |
| buf | `1.73.0` | `tools/ci/vendor/`（COPY） |
| Gradle | `9.5.0` | 预置到 wrapper 期望的 hash 目录 |
| JDK | OpenJDK 17.0.20 | Debian `openjdk-17-jdk-headless` |
| adb | 1:29.0.6-28 | Debian `adb`（不用 Google 的 platform-tools zip） |
| git / jq / bc / unzip / zip / xz-utils / python3 | 发行版 | Debian |

### 3.1 交付文件

```
tools/ci/Dockerfile                    D1  镜像定义
tools/ci/docker-compose.yml            D2  编排（gates / netcheck 两个服务）
tools/ci/README.md                     D3  镜像/工具链/网络/启动/注册步骤
tools/ci/docker-entrypoint.sh          子命令：selftest/gate/android/net/shell/<exec>
tools/ci/fetch-tools.sh                暂存 protoc/buf/Gradle（版本精确匹配）
tools/ci/prepare-net.sh                网络准备（/etc/hosts 阻断项）
tools/ci/gradle-init-mirrors.gradle     Gradle 官方 init 脚本（国内镜像，追加式）
tools/ci/fetch-google-maven.py         从 dl.google.com 预取构件到本地仓库
tools/ci/vendor/                       工具暂存区（.gitignore 精确排除）
.dockerignore                          构建上下文裁剪
```

---

## 4. 为什么基镜像必须是 Python ≥ 3.13（本阶段最硬的约束）

**这不是偏好，是实测出来的门禁正确性问题。**

`tools/gate/runner.py:69` 用 `pathlib.Path.glob(pattern)` 展开规则的
`files:` 范围。Python 3.13 改了末位 `**` 的语义：

| Python | `app/**` 命中 |
|---|---|
| **3.14.4（宿主）** | **43 个文件** |
| 3.11.2（`debian:bookworm-slim` 默认） | **0 个文件** |

在 3.11 上，**7 个门禁的规则作用域整体为空**：

```
GATE-03/04/05/07/08/09/11 rc=1
[FAIL] G03-015 -- files glob 未匹配任何文件: ['proto/**','server/**','app/**','core/**']
        （规则作用范围为空 -> 静默通过）
```

即：这些门禁的全部规则**空转**。它们显示 FAIL 而不是 PASS，
是 R-21 的 fail-closed 守卫在救场 —— **门禁自己发现了自己的静默失效**。

因此基线改为 `python:3.13-slim-bookworm`（仍是 Debian bookworm 用户态）。

⚠ **缺陷本身未修**，详见 06 报告 F-2。镜像只是让 CI 与宿主对齐。

---

## 5. 网络处理（D1 的「允许访问国内 Maven 镜像」）

### 5.1 做法：只往 `/etc/hosts` 写 2 行

```
dsf-gates-block-begin
127.0.0.1 maven.google.com
127.0.0.1 dl.google.com
dsf-gates-block-end
```

不产生 TLS 握手，**不碰信任链**（约束 11）。幂等（连跑 3 次仍只有 1 段）。

### 5.2 为什么不用 `-Djdk.net.hosts.file`（换成 `/etc/hosts` 的原因）

先用的是 JDK 的 hosts 文件机制。它**完全取代**系统解析器、**没有 DNS 回退**：
表里没写的主机名一律解析失败。为此连踩三次：

| # | 漏掉的主机 | 现象 |
|---|---|---|
| 1 | `packages.jetbrains.team` | `UnresolvedAddressException` |
| 2 | `jetbrains.com` | `UnresolvedAddressException` |
| 3 | `download.jetbrains.com` → **302 跳到** `download-cdn.clf.jetbrains.com.cn` | `UnresolvedAddressException` @ `JdkListProvider.fetchAndConvertWithTelemetry`，阶段 4 直接崩 |

第 3 条最值得记：**入口域名在表里，但真正要访问的是重定向落点。**
靠枚举主机名维持的白名单，在有 CDN 重定向的网络里必然漏。

`/etc/hosts` 没有这个问题：只对明确列出的条目生效，其余照常走 DNS。
**枚举白名单 → 枚举阻断项**，问题类别从「漏一个就崩」降为「漏一个只是没优化」。

### 5.3 国内 Maven 镜像（约束 30 合规）

`tools/ci/gradle-init-mirrors.gradle`（Gradle 官方 init 脚本）把
阿里云 / 华为云**追加**在既有仓库之后。实测 Gradle 会正确回退：

```
ERROR Could not resolve com.android.tools.build:aapt2:9.3.1-15703166.
ERROR Could not get resource 'https://maven.aliyun.com/repository/google/...aapt2-...pom'.
```

即主仓库不可达 → 落到镜像 → 解析成功。
`dl.google.com` / `maven.google.com` **仍在仓库列表首位**，可达时会被优先使用。

---

## 6. 途中修掉的 5 个「镜像不完整」缺陷

这些如果没发现，症状会表现为**莫名其妙的门禁失败**，很容易被误判成代码问题：

| # | 症状 | 根因 | 修法 |
|---|---|---|---|
| E-1 | `exit 2`「未找到 buf」 | `buf` 装在 `/opt/dsf-tools/` 而非 `bin/`，`command -v buf` 失败 | 移入 `bin/`，且入口显式导出 `DSC_BUF` |
| E-2 | `逐规则矩阵: 条`（**数字为空**） | 缺 `bc`，`self-test.sh:348` 算式退化为空串，**不报错** | 装 `bc`，构建期 `command -v bc` 断言 |
| E-3 | 每条依赖等 connect 超时，整体 13 分钟 | 生成的 hosts 表**没交给 JVM** | （已被 §5.2 的 `/etc/hosts` 方案取代） |
| E-4 | 阶段 4 崩在 JDK 自举 | `download.jetbrains.com` 的 302 落点未放行 | 改用 `/etc/hosts` 阻断方案后自然解决 |
| E-5 | `shell -c '...'` 参数被静默丢弃 | 入口 `shell` 分支不传参 | `exec /bin/bash "$@"` |

⚠ **E-2 是最阴的一个**：缺依赖的镜像会打印出一条「看起来正常但少了信息」的
门禁输出。若不核对数字，人会以为自检项变少了 —— 这正是 R-39
「静默失效」家族的新实例。

---

## 7. 途中发现的门禁脚本缺陷（不属于镜像，但由本阶段暴露）

`tools/gate/self-test.sh` 有一处**会删除入库文件并报成功**的缺陷
（硬编码 `/tmp/opencode/der.bak`）。**已修复**，详见 06 报告 F-1。

修复前后对比（同一条命令）：

| | 注入矩阵 | 自检 | 结论 |
|---|---|---|---|
| 修复前 | 289/290，`G05-060 BASELINE_FAIL` | `pass=53 fail=1` | 仓库文件被删 |
| **修复后** | **290/290** | **`pass=54 fail=0`** | 通过 |

---

## 8. 未闭环 / 未做

| 项 | 原因 |
|---|---|
| **runner 端到端注册** | `github.com` 不可达 → `actions/runner` 二进制下不到。`README.md` §6 给出了完整步骤但**未经实测** |
| runner 模式下的网络准备是否生效 | 同上。⚠ 已知要点：runner 的 job 步骤是**新进程**，容器入口的 `/etc/hosts` 写入是**全局**的（不受此限），但 `DSC_PROTOC/DSC_BUF` 需要在 job 里显式设 —— README §6.4 已写明 |
| `openjdk-17` 是否保留 | 实际未被使用（约 300 MB）。R-30 要求镜像自带 JDK，但 Kotlin Toolchain 自带 JDK 25。**建议下一步复核**：若 R-30 可由「Kotlin Toolchain 自举 JDK」满足，可删掉它 |
| 与 Google 原始构件对拍 | 本网络不可达；只能三家镜像互证（01 报告 §4.2） |
| 镜像内的 Android 编译 | 未验证。宿主都还没编译成功（02 报告），`android` 子命令已实现但未跑通 |
| 镜像安全边界 | 它是 CI 环境，不是不可信代码沙箱。模块进程级沙箱仍是未闭环的 R-12 |
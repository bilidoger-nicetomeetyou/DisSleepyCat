# PROJECT-001Q / 06 —— R-30 子问题实测：删掉 `openjdk-17` 后还能跑吗

> 交付物：F（F1–F5）
> 日期：2026-10-10
> **结论：✅ 能跑（实测 EXIT=0）。但代价是引入一个**未被文档记录**的 GitHub 依赖 —— 建议维持现状。**

---

## 1. F1/F2：实验怎么做

**没有改仓库里的 Dockerfile**，而是生成一份补丁版放在 `/tmp`：

| 改动 | 内容 |
|---|---|
| apt | 去掉 `openjdk-17-jdk-headless` |
| 构建期断言 | `java -version` → `echo 'EXPERIMENT: …'`（否则构建必失败） |
| `ENV` | 去掉 `JAVA_HOME=/usr/lib/jvm/java-17-…` 与 PATH 里的对应项 |

```bash
docker build -t dsf-gates:001Q-nojdk17 -f /tmp/opencode/Dockerfile.nojdk17 .
docker run --rm dsf-gates:001Q-nojdk17 selftest
```

### 1.1 实验镜像的确认

```
$ docker run --entrypoint sh dsf-gates:001Q-nojdk17 -c 'command -v java'
  java: 不存在
  JAVA_HOME=            （空）
  /usr/lib/jvm: 空      （目录都没有）
```

---

## 2. F2：实测结果 —— **EXIT=0**

```
== 冻结工具链 ==
protoc: libprotoc 36.2
buf:    1.73.0
java:   /usr/local/bin/dsf-entrypoint: 49: java: not found      <-- 预期内
adb:    Android Debug Bridge version 1.0.41
runner: Linux …

--- 阶段 1/4: 门禁全量 ---
ALL GATES PASS
--- 阶段 2/4: 注入式自检 ---
（54 项全过）
--- 阶段 3/4 + 阶段 4/4 ---
R-10 跨语言一致性：27 条语义断言全部通过（Kotlin vs Python 预言机）
--- 阶段 4/4: Android 外壳编译（R-31）---
Build successful

==============================================
 GATES PASS  (无豁免 / 无软失败通道)
 SUBKILL=0  TIMEOUT=0   <- 子进程被信号杀/超时的次数
==============================================
```

**四个阶段全过。** R-30 的子问题「`openjdk-17` 是否被真正使用」——
**答案：不是必需的**。

### 2.1 为什么能跑：Kotlin 自带 JDK

日志里有关键三行：

```
This is the first run of the Kotlin CLI v0.13.0, so we need to download the Kotlin Toolchain.
Downloading Kotlin CLI runtime v25.32.21...
Downloading https://github.com/adoptium/temurin25-binaries/releases/download/
  jdk-25.0.4.1+1/OpenJDK25U-jdk_x64_linux_hotspot_25.0.4.1_1.tar.gz
  to /root/.cache/JetBrains/Kotlin/download.cache/…
```

Kotlin CLI **自己下载了一份 JDK 25**，于是镜像里的 openjdk-17 从未被需要。
001K 当时的推断（「Kotlin Toolchain 自带 JDK 25」）**方向正确**。

---

## 3. ★ F3/F4：**不建议**据此删掉 openjdk-17

### 3.1 实验引入了一个**未被文档记录**的依赖

删除 openjdk-17 后，Kotlin CLI 需要从
**`github.com/adoptium/temurin25-binaries`** 拉 JDK。

而 `tools/ci/README.md` §3.1「必须可达」清单是：

```
apt / maven.aliyun.com / repo.huaweicloud.com / repo1.maven.org /
packages.jetbrains.team / download.jetbrains.com /
cache-redirector.jetbrains.com / services.gradle.org / registry-mirrors
```

**`github.com` 不在其中。** 这意味着：

- 删掉 openjdk-17 会让 CI **隐式依赖 GitHub**，而 GitHub 从未被声明为可用；
- 001K/N 时期记录的是「`github.com` 不可达，runner 二进制下不到」；
- 本次实测可达（HTTP 200）只说明**此刻**可达，不构成长期保证。

⇒ 删掉 openjdk-17 = 用一个**未声明的长期依赖**换约 300 MB 镜像体积。
按 README §3.4「不做 MITM、全程可达即用」的口径，
未声明的依赖等于**没有经过信任链评估的依赖**。

### 3.2 另外两笔成本

| 成本 | 量级 |
|---|---|
| 首次运行额外下载 | Kotlin Toolchain + JDK 25 + junit-platform-standalone，**数百 MB** |
| 网络抖动 | 多一个下载点 = 多一类失败；且它**在门禁之前**，失败形态是「工具链下不到」而非门禁红 |

### 3.3 决策：**维持现状**

| | |
|---|---|
| R-30 子问题 | ✅ **已回答**：openjdk-17 非必需 |
| 是否删 | ❌ **不删** —— 引入未声明的 GitHub 依赖，收益（300 MB）不足以抵消 |

保留 `openjdk-17` 的代价是镜像更大；
删除的代价是**把一个「必须可达」清单之外的主机变成硬依赖**。
前者可逆、可量化；后者在断网时会**整条 CI 停摆**。

---

## 4. F5：README 更新

`tools/ci/README.md` §2.1 已补记本结论（见交付 D）：

| 项 | 状态 |
|---|---|
| R-30 本身 | ✅ 已实测满足（001P 起） |
| 「能否删 `openjdk-17`」 | ✅ **已回答**：能，但**不建议**（引入未声明的 GitHub 依赖） |

---

## 5. 本实验未覆盖

| 项 | 原因 |
|---|---|
| 断网场景 | 本环境可联网；断网下 Kotlin 能否用镜像里的 JDK 兜底未测 |
| 下载失败的错误形态 | 未构造 |
| 镜像体积实际减少量 | 未构建正式版（实验镜像用了 `/tmp` 的 Dockerfile），体积差未精确测量 |

**实验镜像 `dsf-gates:001Q-nojdk17` 仅用于本次验证，未纳入交付物，
仓库里的 `tools/ci/Dockerfile` 一行未改。**
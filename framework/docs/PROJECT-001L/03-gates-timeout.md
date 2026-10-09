# PROJECT-001L / 03 —— `gates.yml` timeout 裁决与阶段 4 扩展

> 交付物：C（C1–C4）
> 日期：2026-10-09
> **结论：`timeout-minutes` 45 → 90（依据实测）；Android 编译步骤已随
> `ci-entry.sh` 进入 CI；但发现一个 runner 前置条件缺口，容器内该步骤必然失败。**

---

## 1. C1：CI 成本量化

### 1.1 实测数据

| 环境 | 配置 | 耗时 | 说明 |
|---|---|---|---|
| 宿主 | 缓存已热，含 Android 编译 | **3m03s** | `ci-entry.sh --with-self` exit 0 |
| 容器 | 每次全新（Kotlin Toolchain + JDK 25 自举下载） | **14m35s** | 阶段 1–4 全过，**不含** Android |
| 容器 | 全新 + Android 编译尝试 | **17m30s** | Android 阶段约 3 分钟后**失败** |

### 1.2 容器的 14m35s 花在哪

因为 `docker run --rm` 每次都是干净容器，以下每次都要重做：

| 项 | 性质 |
|---|---|
| Kotlin Toolchain v0.13.0 分发下载 | 每次重复 |
| Kotlin CLI runtime v25.32.21 下载 | 每次重复 |
| JDK 25 自举（amper 自己挑 JDK 主版本 25） | 每次重复 |
| Gradle 9.5.0 | 已在镜像内预置，不重复 |

**这是自托管 runner 与 CI 的关键差异**：CI 上 runner 常驻，
工具链下载只发生一次；`docker run --rm` 则每次重付。
所以 **14m35s 是容器口径的上界，不是 runner 口径的典型值**。

---

## 2. C2：timeout 裁决 —— **90 分钟**

### 2.1 推导

```
宿主缓存热（下限）                    3m03s
容器全新（上界，不含 Android）        14m35s
容器全新 + Android 失败              17m30s

Android 编译在 CI 上的真实成本估算：
  - 依赖解析：约 600 个坐标，每个要探测
    repo1.maven.org + maven.google.com(快速失败) + mavenLocal
    X .pom/.module/.klib/.aar × 4 种校验和
  - 宿主实测：首轮解析 >40 分钟（网络探测为主，非下载）
  - 预热后：约 1–3 分钟
  ⇒ 冷启动按 20–45 分钟估

取 90 分钟 = 实测最坏值(17m30s) 的约 5 倍余量
```

### 2.2 为什么不能调小

**超时在 CI 上与"门禁失败"是同一种红色。**

一个总是被超时杀掉的 job 会训练团队忽略红灯 —— 这比慢更糟。
90 分钟仍在 GitHub Actions 单 job 的常规范围内
（默认上限 6 小时），没有触发任何平台限制。

### 2.3 ⚠ 一个被本阶段实测推翻的假设

我原以为「容器 14m35s + Android ≈ 20 分钟」。
实测发现 **Android 在容器里根本编译不过**（见 §4），
所以 17m30s 里的 3 分钟是**失败前的无谓等待**。
这个数字因此**低估**了 Android 成功时的成本。

---

## 3. C3：阶段 4 的 Android 编译步骤（已落地）

`tools/gate/ci-entry.sh` 末尾（PROJECT-001K 已加，本阶段未再改动）：

```bash
echo "--- 阶段 4/4: Android 外壳编译（R-31）---"
if ! "$KOTLIN" build -m androidApp; then
  echo "FAIL: Android 外壳编译失败 -> 阻断合入" >&2
  echo "      （R-31：外壳未经编译验证不得合入；若本 runner 无法解析" >&2
  echo "       Android 构件，应修 runner，而不是跳过本步骤）" >&2
  exit 1
fi
```

- **fail-closed**：无 `--skip`、无 `DSC_SKIP_*`、无任何旁路
- 退出码契约不变（0 / 1 / 2）
- `gates.yml` 侧配套（本次新增）：
  - `timeout-minutes: 90`
  - `JAVA_TOOL_OPTIONS: -Djdk.net.hosts.file=/etc/hosts`
    —— 必须在 **job 步骤**里显式设置：runner 的每个 step 是新进程，
    **不继承**容器入口的环境变量（PROJECT-001K 实测踩到）
  - 新增一个**只报告不阻断**的诊断步骤，把「本地 Maven 坐标数」
    打在日志最前面

---

## 4. ⚠ 重要发现：CI 目前**无法**构建 Android

### 4.1 实测

容器内 `ci-entry.sh --with-self`（阶段 1–3 全过：290/290、54/0）之后：

```
--- 阶段 4/4: Android 外壳编译（R-31）---
WARN  https://maven.google.com: Failed to download .../activity-compose-1.13.0.pom.sha512
Caused by: java.net.ConnectException
...
FAIL: Android 外壳编译失败 -> 阻断合入
GATE EXIT=1
```

### 4.2 根因（三个条件同时成立）

| # | 条件 | 值 |
|---|---|---|
| 1 | `maven.google.com` 被 `/etc/hosts` 指向 127.0.0.1 | **是**（这是刻意的快速失败设计） |
| 2 | `dl.google.com` **同样**被指向 127.0.0.1 | **是**（同一条 hosts 规则） |
| 3 | 容器内 `~/.m2/repository` 的坐标数 | **0**（镜像未预置） |

⇒ amper 硬编码的 `maven.google.com` 不可达，而唯一可达的 `dl.google.com`
也被同一条规则阻断，本地仓库又是空的 —— **三个来源全断**。

### 4.3 这是 fail-closed 按设计工作，不是 bug

`ci-entry.sh` 正确地 exit 1，并且错误信息直指处置方向：

```
（R-31：外壳未经编译验证不得合入；若本 runner 无法解析
 Android 构件，应修 runner，而不是跳过本步骤）
```

这正是 PROJECT-001K §E 里我预判的 **C-5 条件**
（「该步骤的失败必须可与网络不可达区分」）—— 当时判它「未设计」，
现在有了诊断步骤，至少能让运维第一眼看到「本地 Maven 坐标数: 0」。

### 4.4 但更深的问题仍在

**「代码坏了」与「runner 没配好」仍然都是 exit 1。**
诊断步骤缓解了排查成本，没有消除歧义。
彻底消除需要让 Android 步骤在环境不满足时以**不同的退出码**表达
（例如 exit 3「runner 前置条件不满足」）—— 那是 `ci-entry.sh` 的契约变更，
超出本次授权范围，登记为下一步。

### 4.5 三条可选修法（需授权，均未实施）

| 方案 | 代价 | 效果 |
|---|---|---|
| **(a) 把 Android 构件闭包烤进镜像** | 镜像 +约 600 坐标（估 0.8–1.5 GB） | CI 完全自洽，不依赖任何外部网络 |
| (b) runner 放行 `dl.google.com` | 改 `prepare-net.sh` 的阻断名单 | 依赖 CI 网络可达 Google，与「国内网络」前提冲突 |
| (c) 挂载持久卷承载 `~/.m2` | runner 编排改动 | 首跑后即热，但首次仍要外网 |

**(a) 是唯一与「无 Google 可达性」前提相容的方案**，也是下一步的首选。

---

## 5. 本阶段未做

1. **未把 Android 闭包烤进镜像**（§4.5 方案 a）—— 镜像体积代价大，需先确认可接受
2. **未引入 exit 3 区分环境失败与代码失败** —— `ci-entry.sh` 退出码契约变更，超授权
3. **未在远端实跑 workflow** —— runner 二进制来源未解决
4. **未调小 timeout** —— 无数据支持

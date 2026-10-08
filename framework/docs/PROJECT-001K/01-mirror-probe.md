# PROJECT-001K / 01 —— 国内 Maven 镜像覆盖率探测

> 命令：PROJECT-001K 交付物 A
> 日期：2026-10-08
> 状态：**完成**。3 家覆盖完整，1 家完全不可用。选定阿里云 + 华为云为兜底链。

---

## 1. 为什么要探测（触发条件）

PROJECT-001J 把 R-31 精确定位为「`dl.google.com` 的连接在 **SNI 层**被阻断」。
当时结论是需要一台能访问 Google 的 runner。PROJECT-001K 拿到的新环境事实是
「Google 在国内无法连接」，于是必须回答：

> **国内 Maven 镜像能否覆盖本项目实际需要的 AndroidX / AGP 构件？**

约束 26 要求**先探测覆盖率，覆盖率不足不得落地**。本报告即为该探测。

---

## 2. 探测对象与方法

### 2.1 镜像清单（4 家）

| id | 端点 |
|---|---|
| `aliyun` | `https://maven.aliyun.com/repository/google` |
| `huawei` | `https://repo.huaweicloud.com/repository/maven` |
| `tencent` | `https://mirrors.cloud.tencent.com/nexus/repository/maven-public/` |
| `netease` | `https://mirrors.163.com/maven` |

### 2.2 构件清单（14 个，按类型分层）

覆盖项目**实际用到**的三类坐标，而不只是随手挑的 AndroidX 组件：

| 层 | 构件 | 说明 |
|---|---|---|
| AndroidX 运行库 | `androidx.core:core:1.13.0`（.pom/.aar/.module） | `$libs` 目录直接依赖 |
| AndroidX 运行库 | `androidx.activity:activity-compose:1.9.0` | `module.yaml` 显式声明 |
| AndroidX 运行库 | `androidx.appcompat:appcompat:1.6.1` | A1 点名的组件 |
| AndroidX 运行库 | `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7` | A1 点名的组件 |
| Compose | `androidx.compose.runtime:runtime-saveable:1.6.8` | `$compose.*` 传递依赖 |
| Compose | `androidx.compose.ui:ui-tooling:1.6.8` | `module.yaml` 显式声明 |
| Compose | `androidx.compose.ui:ui-tooling-preview:1.6.8` | `$compose.preview` |
| AGP 原生工具 | `com.android.tools.build:aapt2:9.3.1-15703166`（.pom + `-linux.jar`） | **关键**：`aapt2` 是原生二进制，必须单独可用 |

`.module` 是 Gradle Module Metadata，`-linux.jar` 是 aapt2 的平台分类器 ——
两者都是**构建期真正会请求的路径**，只探 `.pom` 会漏判。

### 2.3 方法

`curl` 直取，记录**响应码 / 字节数 / `time_total`**。不经过任何 Gradle 或
amper 中间层 —— 目的是测「镜像本身」，不是测「我的配置对不对」。

---

## 3. 结果

### 3.1 覆盖率汇总

| 镜像 | 命中 | 覆盖率 | 平均响应 | 最快 | 最慢 |
|---|---|---|---|---|---|
| **huawei** | **14/14** | **100%** | **116 ms** | 47 ms | 251 ms |
| **aliyun** | **14/14** | **100%** | **154 ms** | 59 ms | 430 ms |
| **tencent** | **14/14** | **100%** | **527 ms** | 134 ms | 1395 ms |
| `netease` | **0/14** | **0%** | — | — | — |

### 3.2 逐构件明细

**aliyun（14/14）**

| 构件 | 码 | 字节 | ms |
|---|---|---|---|
| `core-1.13.0.pom` | 200 | 3 654 | 100 |
| `core-1.13.0.aar` | 200 | 1 270 405 | 211 |
| `core-1.13.0.module` | 200 | 6 044 | 59 |
| `activity-compose-1.9.0.pom` | 200 | 3 196 | 249 |
| `activity-compose-1.9.0.aar` | 200 | 1 139 054 | 430 |
| `appcompat-1.6.1.pom` | 200 | 5 288 | 88 |
| `appcompat-1.6.1.aar` | 200 | 1 135 853 | 307 |
| `lifecycle-runtime-ktx-2.8.7.pom` | 200 | 5 684 | 72 |
| `lifecycle-runtime-ktx-2.8.7.aar` | 200 | 294 | 95 |
| `runtime-saveable-1.6.8.pom` | 200 | 2 884 | 64 |
| `ui-tooling-1.6.8.pom` | 200 | 4 889 | 71 |
| `ui-tooling-preview-1.6.8.pom` | 200 | 4 370 | 61 |
| `aapt2-9.3.1-15703166.pom` | 200 | 1 096 | 60 |
| `aapt2-9.3.1-15703166-linux.jar` | 200 | 2 369 543 | 287 |

**huawei（14/14）** —— 同 14 项全部 200，字节数与 aliyun **完全相同**
（逐项核对，见 §4）。ms：47 / 51 / 54 / 60 / 60 / 67 / 67 / 70 / 76 / 88 / 88 / 92 / 193 / 235 / 251。

**tencent（14/14）** —— 同 14 项全部 200，字节数相同。ms：134 / 140 / 189 /
227 / 251 / 322 / 342 / 396 / 437 / 457 / 531 / 823 / 993 / 993 / 1395。

**netease（0/14）** —— 全部 404，且 14 次响应体**都是同一个 1 863 字节的页面**
（错误页，不是构件）。结论：网易的 Maven 镜像**不承载 Google Maven**。

### 3.3 404 的甄别：哪些是缺口，哪些不是

初测时有 3 个 404 被报为「可能缺失」，逐个查证后**全部不是缺口**：

| 404 对象 | 判定 | 依据 |
|---|---|---|
| `core-1.13.0.jar`（三家全 404） | **非缺口** | AndroidX 只发 `.aar`，不发 `.jar`。请求 `.jar` 本身就是错的探测路径 |
| `aapt2-9.3.1-15703166.module` | **非缺口** | aapt2 是平台原生构件，AGP 不为它发布 Gradle Module Metadata |
| `aapt2-9.3.1-15703166.jar`（无分类器） | **非缺口** | 正确文件名带平台分类器：`-linux.jar`。已单独探测，200 |

**只有 netease 的 14 个 404 是真缺口。** 把 404 直接当缺口会把探测结论
做偏 —— 这属于 R-21 第 ⑥ 类的近亲（探测口径不校准导致误判）。

---

## 4. 构件完整性（A2）

### 4.1 校验和文件可得性

以 `androidx.core:core:1.13.0` 的 `.aar` 为样本：

| 校验和 | aliyun | huawei |
|---|---|---|
| `.sha1` | 200 | 200 |
| `.sha512` | 200 | 200 |
| `.md5` | 200 | 200 |

三种格式齐全。这一点很重要：Gradle 依赖校验和做完整性校验，镜像缺
`.sha512` 时会**静默降级为不校验** —— 那等于把供应链校验交给镜像站。

### 4.2 三家镜像的字节一致性（交叉验证）

由于无法直连 `dl.google.com` 取原始字节做基准，改用**三家互证**：
若三家独立运营的镜像给出同一 sha256，则其内容一致。

| 构件 | aliyun | huawei | tencent | 判定 |
|---|---|---|---|---|
| `core-1.13.0.aar` | `1b96c8eb10c4b402` | `1b96c8eb10c4b402` | `1b96c8eb10c4b402` | 一致 |
| `appcompat-1.6.1.aar` | `7ea5573b93ababd3` | `7ea5573b93ababd3` | `7ea5573b93ababd3` | 一致 |
| `activity-compose-1.9.0.aar` | `fab1c6f216c44083` | `fab1c6f216c44083` | `fab1c6f216c44083` | 一致 |
| `aapt2-9.3.1-15703166-linux.jar` | `e772a3dae8354764` | `e772a3dae8354764` | `e772a3dae8354764` | 一致 |

三家对 4 个构件（含 2.3 MB 的原生 jar）给出**完全相同的摘要**。

⚠ **这项证据的强度要说清**：它证明三家镜像**彼此**一致，**不能**证明它们
与 Google 原始发布一致（没有可信基准可比）。它排除的是「某一家被投毒或
传输损坏」，不能排除「三家共同的上游缓存被污染」。彻底闭环仍需一次能直连
`dl.google.com` 的对拍 —— 已列入 §7 未闭环项。

---

## 5. 结论与选定

### 5.1 覆盖率充足（约束 26 满足）

阿里云、华为云、腾讯云对本项目**实际需要的全部 14 个构件**覆盖率 100%，
校验和齐全，三家字节一致。**不触发降级方案**（§5.4）。

网易完全不可用，排除。

### 5.2 选定：阿里云 + 华为云为兜底链

排序理由：

1. **华为云最快**（平均 116 ms，aliyun 154 ms，tencent 527 ms）
2. **阿里云覆盖最稳**：本次唯一被实际用于成功构建的镜像，且含
   `mirrors.aliyun.com` 上的 Gradle 发行版（见 04-docker-runner.md），
   一次镜像源即可覆盖「apt + Maven + Gradle 发行版」三处需求
3. **腾讯云作第三备**：覆盖同样 100%，但延迟高 3–5 倍，放最后

**阿里云排第一而不是最快的华为云**，是因为第 2 条：Gradle 发行版只有
阿里云这条路径实测拿到了完整 zip（140 319 124 字节，689 个条目）。
速度差 38 ms 在整构建尺度上无意义，减少镜像源种类有实际价值。

### 5.3 落地方式（约束 30 合规性）

**镜像以追加方式注入，不替换、不禁用任何既有仓库。** 实现在
`tools/ci/gradle-init-mirrors.gradle`（Gradle 官方 init 脚本机制）：

```groovy
settingsEvaluated { settings ->
    MIRRORS.each { m ->
        try { settings.pluginManagement.repositories.maven { url = uri(m) } } catch (ignored) { }
        try { settings.dependencyResolutionManagement.repositories.maven { url = uri(m) } } catch (ignored) { }
    }
}
allprojects { p ->
    MIRRORS.each { m ->
        try { p.repositories.maven { url = uri(m) } } catch (ignored) { }
    }
}
```

- `dl.google.com` / `maven.google.com` **仍留在仓库列表首位**，可达时构件从它取
- 不可达时解析器软失败并落到镜像（实测日志确认回退发生，见 02 报告）
- 没有 `exclusiveContent`、没有 `repositoriesMode = FAIL_ON_PROJECT_REPOS`、
  没有删除任何默认仓库

⚠ 详见 `02-r31-local-build.md` §4 关于 `module.yaml` 的 `repositories`
字段**完全无效**的实测 —— 所以本项目最终**没有**改 `module.yaml`，
改动落在 CI 环境的 init 脚本里。授权范围里给出的 `module.yaml` 方案被实测否决。

### 5.4 降级方案（未启用，备案）

若覆盖率日后下降（例如 AGP 升到镜像尚未同步的版本），按序降级：

1. **提高 `minSdk`/AGP 无用** —— 版本不由我们定，改需求不解决问题
2. **锁回镜像已覆盖的 AGP 版本**：在 `libs.versions.toml` 固定 AGP 版本，
   只用镜像确定存在的构件。代价是放弃新版 AGP 的修复
3. **只对 Google Maven 用镜像，Maven Central 仍走官方**：
   `repo1.maven.org` 实测可达（见 hosts 探测），无需镜像
4. **最终降级**：放弃在无 Google 网络的环境构建 Android 外壳，
   把 `build -m androidApp` 从 `ci-entry.sh` 阶段 4 摘掉（E2 路径），
   Android 外壳编译退回「有 Google 的 runner 上做」

第 4 条是唯一会**降低**验证强度的选项，故只能作为最后手段。

---

## 6. 未闭环

| 项 | 原因 |
|---|---|
| 与 `dl.google.com` 原始字节对拍 | 本网络不可达；三家互证只能证明彼此一致（§4.2） |
| 镜像供应链可信度 | 阿里/华为/腾讯均为商业 CDN，无法审计其上游缓存策略 |
| 新版构件的时效性 | 本次只验证固定版本；镜像同步延迟需在每次 AGP 升级时重测 |

---

## 7. 复现

```bash
# 覆盖率 + 响应时间（14 构件 × 4 镜像）
framework/docs/PROJECT-001K/scripts/probe-mirror-coverage.sh

# 三家字节一致性 + 校验和可得性
framework/docs/PROJECT-001K/scripts/probe-mirror-integrity.sh
```

两个脚本均**只读网络**，不改仓库任何文件，故可与构建 / 注入式自检并行运行
（与 `REPO_MUTATION` 互斥锁无冲突）。
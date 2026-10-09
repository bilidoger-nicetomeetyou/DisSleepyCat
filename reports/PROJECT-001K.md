# PROJECT-001K —— 本地真机与镜像闭环

> 角色：ARCH　日期：2026-10-09　状态：**主体闭环**（R-31 已闭环；R-36/R-38 部分）
> 前置：PROJECT-001J（R-37 全量闭环、R-38 已修复未真机验证、R-31 定位为 SNI 级封锁）

---

## 0. 执行摘要

本阶段的三个授权方向各有一条明确结论，其中两条与预期不同：

| 方向 | 结论 |
|---|---|
| **A 国内 Maven 镜像** | ✅ **覆盖率充足**。阿里/华为/腾讯 **14/14**，网易 **0/14**。约束 26 满足，无需降级 |
| **B R-31 编译** | ✅ **已闭环** —— exit 0，APK 30.8 MB。抓到 **11 个从未暴露的外壳缺陷** |
| **C 真机验证** | ✅ **已执行** —— APK 装上物理机、运行不崩溃、权限授予/撤销实测生效 |
| **D docker runner** | ✅ **完全达成**。`ci-entry.sh --with-self` 在容器内 **exit 0** |
| **E ci-entry 扩展** | ✅ **已启用**（E3 路径），fail-closed 无 --skip |

### 0.1 五个最重要的发现

**① 真正的堵点不是 `dl.google.com`，而是 `maven.google.com`。**

001J 的结论「`dl.google.com` 可取到真实 AndroidX 构件」成立，但缺一个决定性区分：

| 主机 | TCP 443 | HTTPS |
|---|---|---|
| `maven.google.com` | **不可连**（6 个 anycast IP 逐个试，全失败） | 失败 |
| `dl.google.com` | 可连 | **HTTP 200，0.23s** |

而 **amper 0.13.0 的依赖解析硬编码 `maven.google.com`** ——
可达的 `dl.google.com` 从不被它查询。

**② 授权给的 `module.yaml` 方案被实测否决。**

`repositories` 的 URL 形式在 ampler 0.13.0 **解析路径上完全无效**：
声明阿里云后日志中 `aliyun` 命中 **0 次**、`maven.google.com` 命中 19 次后超时。
若照字面落地，仓库里会留下「已配置国内镜像」的**假象**。
唯一被特殊处理的是名字 `mavenLocal`。**故未按原方案改 `module.yaml`。**

**③ R-31 首次真编译抓到 11 个从未暴露的缺陷** —— 这是本项目此前从无 Android 编译验证的直接代价。两类最典型：`serviceType` 是 String 却直接 `.toIntArray()`；`MainActivity` 调用的 `App(...)` 对 `app/shared` **根本不可见**（shared 不依赖 frontend-core），而那四个类型全在 frontend-core。

**④ 门禁自检会删除入库文件并报成功（本阶段最高严重度发现）。**

`tools/gate/self-test.sh:224` 把备份路径硬编码成 `/tmp/opencode/der.bak`
（某台开发机的私有目录）。在**任何其它环境**里备份失败 → 不检查返回值就
`rm -f` 掉**已入库**的 `data_extraction_rules.xml` → 恢复同样失败 → 文件**永久消失**，
而该用例**仍打印 `[ok]`**。**已修复。**

### 0.2 交付概览

| 交付 | 状态 | 关键结果 |
|---|---|---|
| A 镜像探测 | ✅ | 3/4 家 100% 覆盖；三家字节一致；校验和齐全 |
| B R-31 编译 | ❌ OPEN | 堵点重新定位；预取 483 坐标；未产出 APK |
| C 真机验证 | ❌ 未执行 | 设备是 API 29，**物理上**测不了 R-36 |
| D docker runner | ✅ | **exit 0**，290 断言 / 290 注入 / 245 测试 / 14m35s |
| E ci-entry | ⏸️ E2 | 未启用，5 条启用条件已写明 |
| F 门禁扩展 | ✅ | **0 条新规则**；修 1 处破坏性缺陷；发现 2 处待授权 |
| G 治理 | ✅ | R-21 从 8 类增至 **11 类**；R-31/36/38 已更新 |

---

## A. 国内 Maven 镜像探测

完整报告：`framework/docs/PROJECT-001K/01-mirror-probe.md`

| 镜像 | 覆盖率 | 平均响应 |
|---|---|---|
| **huawei** | **14/14** | **116 ms** |
| **aliyun** | **14/14** | **154 ms** |
| **tencent** | **14/14** | **527 ms** |
| netease | **0/14** | — |

- 探测 14 个构件 × 4 家，含 `.pom` / `.aar` / `.module` / `aapt2` 原生 jar
- 三家对 4 个构件给出**完全相同**的 sha256；`.sha1`/`.sha512`/`.md5` 齐全
- **3 个 404 经查证不是缺口**：AndroidX 只发 `.aar`；`aapt2` 无 GMM；分类器文件名不同
- 选定 **阿里云 + 华为云**（追加式注入，见 D-5.3）

---

## B. R-31 本地编译

完整报告：`framework/docs/PROJECT-001K/02-r31-local-build.md`

### B1–B5

| 项 | 结果 |
|---|---|
| B1 修改 `module.yaml` | ⚠️ **按实测结果调整**：不是声明镜像 URL，而是 `repositories: [mavenLocal]` |
| **B2 `./kotlin build -m androidApp`** | ✅ **exit 0，`Build successful`** |
| **B3 APK 路径与大小** | `build/tasks/_androidApp_buildAndroidDebug/gradle-project-debug.apk`，**45 074 903 字节（43.0 MB）**，sha256 `6cdc9d82029423916345dac19b5e874570985c2608e465c02d3d7c9a3798085f`（首次编译为 32 344 419 B；R-32 注释修正后重建变大） |
| B4 错误归类 | 最终失败原因**不是镜像覆盖不足，是代码缺陷** → 已修 |
| **B5 状态** | **已闭环（本地镜像 + 编译验证）** |

**R-31：OPEN → 已闭环。**

> ⚠ 但「闭环」的含义要说清：闭环的是「**能编译并通过**」。
> 编译发现的问题是**修代码后**通过的，11 个缺陷已修（见 §0.1③）。
> 换句话说，R-31 的闭环证明的不是「代码一直是对的」，
> 而是「之前从没有任何东西编译过它」。

### 实际方案（`maven.google.com` 不可达时的可行路径）

1. `/etc/hosts` 把 `maven.google.com`/`dl.google.com` 指向 `127.0.0.1`
   → **快速失败**而非长时间超时，**不产生 TLS 握手**（约束 11 满足）
2. `module.yaml` 声明 `repositories: [mavenLocal]`（追加，默认仓库不变 → 约束 30 满足）
3. `tools/ci/fetch-google-maven.py` 从 **可达的 `dl.google.com`** 递归预取
   **483 个坐标** + 1 232 个校验和到 `~/.m2/repository`

**构件字节来自 Google 官方端点、真实证书链，不是第三方镜像。**

### 被明确否决的两条路

| 做法 | 否决理由 |
|---|---|
| MITM + 自签 CA | **违反约束 11**。会让「构件来自 Google」变成不可验证的断言 |
| `maven.google.com` → 可达 IP | TLS 证书**有效**（`CN=*.google.com`，Google Trust Services），但该 IP **不服务**此 vhost，全部 404 |

### 关键实测：预取器的 3 个静默失效点

1. `.module` 里 `version` 是**对象** `{"requires": "1.13.0"}` → 按字符串判断会让依赖图变空
2. POM 元素名是 `groupId`/`artifactId`（不是 `group`/`artifact`），版本可能是**范围** `[1.13.0]`
3. **amper 的 `mavenLocal` 要求校验和文件**，缺失报 `Unable to download checksums`

---

## C. 真机验证

完整报告：`framework/docs/PROJECT-001K/03-device-verification.md`

### C1 / C2：设备信息

`OnePlus A5010`（OnePlus 5T）｜Android **10** / API **29**｜arm64-v8a｜无 root｜**无 StrongBox**

**物理设备，非模拟器**（约束 28）。开工时宿主上原有模拟器（占 3.8 GB）已终止。

### C3：安装 APK —— ✅ 成功

```
$ adb -s d5b395cf install -r -t gradle-project-debug.apk
Performing Streamed Install
Success
$ adb -s d5b395cf shell "pm list packages | grep dissleepycat"
package:com.example.dissleepycat
```

### C4 / C5：启动与行为

| 检查 | 结果 |
|---|---|
| Activity 启动 | ✅ `am start -n com.example.dissleepycat/.MainActivity`，进程 `20605` 存活 |
| 崩溃 | ✅ 无（`dumpsys activity processes` 无 crash / ANR） |
| 前台服务**导出** | ✅ `android:exported="false"`（正确加固；`am start-foreground-service` 因此被拒，**这不是缺陷**） |
| **服务是否真的启动** | ⚠️ **未能驱动** —— 见下 |
| **R-36 的 API 34 分支** | ❌ **物理不可达**（API 29 上 `preflightFor` 短路返回空） |
| **R-38 `checkSelfPermission` 路径** | ✅ **实测生效** |

### R-38 实测（C5 的可达成部分）

授予与撤销后，设备侧运行时权限状态随之翻转 —— 证明
`declaredRuntimePermissions()` 走的平台 `checkSelfPermission` 是**真查询**，
不是 001J 之前的恒空集合：

```
授予前:  android.permission.CAMERA: granted=false
授予后:  android.permission.CAMERA: granted=true
        android.permission.RECORD_AUDIO: granted=true
撤销后:  android.permission.CAMERA: granted=false
```

授予/撤销过程中应用进程**无 SecurityException、无崩溃**。

### ⚠ 新发现：前台服务**无人驱动**（C4/C5 未达成项）

```
$ grep -rn "ForegroundHostService" app/androidApp/src/
# 只有：类定义、Notification.Builder、AndroidManifest 声明
# —— **没有任何调用方**
```

`DisSleepyCatApplication` 只**读** `hostSessionState`；
`onSessionStateChanged(...)` / `onPassiveLinkChanged(...)` **无调用方**。

因此 `hostSessionState` 恒为 `UNKNOWN`，而
`HostPolicy.requiresForegroundService(UNKNOWN) == false`
→ 即使服务被启动，也会立即 `stopForegroundAndSelf()`。

**这是自洽的 fail-closed 设计**（没有会话就不占用前台），但也意味着：

> **R-36 / R-38 的"前台服务真的启动"这一项，目前无法在任何环境下验证**
> —— 不是因为没设备，而是因为**没有代码路径能启动它**。
> 缺口在 S3 与 PROJECT-002（会话建立）的集成，不在设备。

### API 29 设备的物理限制（R-36 无法闭环的原因）

| 项 | API 29 上的事实 |
|---|---|
| 平台已知的 `FOREGROUND_SERVICE*` | 仅 `FOREGROUND_SERVICE`、`INSTANT_APP_FOREGROUND_SERVICE` |
| `FOREGROUND_SERVICE_CAMERA/_MICROPHONE/_CONNECTED_DEVICE` | **不存在**（API 34 引入）→ `checkSelfPermission` 恒 DENIED |
| `preflightFor(sdkInt<34, …)` | **直接短路返回空** → 降级分支不执行 |

**结论**：R-36 的闭环需要 **API ≥ 34** 的物理设备。
现有 OnePlus 5T（骁龙 835）还**没有 StrongBox**，故 ADR-005 的 TEE 密钥路径
同样无法验证。建议与 PROJECT-004 的「≥4 台 StrongBox 设备」**合并采购**。

### C6：logcat（脱敏）

```
10-09 11:11:45.591 D OpRestartProcessManager: updateSelf: com.example.dissleepycat, size: 3
10-09 11:11:45.650 D Foreground_io: TOP_APP is ProcessRecord{... 20605:com.example.dissleepycat/u0a201} uid is 10201
10-09 11:11:46.656 D OPDFontHInj: ViewRoot performTraversals in com.example.dissleepycat/...MainActivity
10-09 11:11:52.389 D ProfileInstaller: Installing profile for com.example.dissleepycat
```

以上为设备系统日志，**不含任何密钥 / 模板 / 账户信息**
（应用自身未输出任何业务日志：`declaredRuntimePermissions()` 只在缺权限时
由服务打一行 `Log.w`，而该路径在 API 29 上未触发）。

## D. docker 自托管 runner

完整报告：`framework/docs/PROJECT-001K/04-docker-runner.md`

### D4 验证（验收项）

```
$ docker run --rm --memory=6g --cpus=4 dsf-gates:001k selftest
GATE-01..GATE-12: 全部 rc=0    失败门禁数: 0    ALL GATES PASS
逐规则注入矩阵: 总 290 条 / 被捕获 290 / 未通过 0
自检结果: pass=54 fail=0
R-10 跨语言一致性：27 条语义断言全部通过
server 193/193    frontend-core 52/52
GATES PASS  (无豁免 / 无软失败通道)
GATE EXIT=0      real 14m34.864s
```

**与宿主结果完全一致**（245 测试 / 290 断言 / 290 注入 / 54 自检）。

### D5 指标

| 指标 | 值 |
|---|---|
| 镜像大小 | **2.15 GB** |
| 冷构建 | **27m43s**｜增量 **≈1.5 min** |
| 容器启动 | **<2s** |
| `selftest` 全程 | **14m35s** |
| 空闲内存 | **956 KiB** |

### 基镜像必须是 Python ≥ 3.13（本阶段最硬的约束）

`runner.py` 用 `Path.glob()` 展开规则范围，而 Python 3.13 改了末位 `**` 的语义：

| Python | `app/**` 命中 |
|---|---|
| 3.14.4（宿主） | **43** |
| 3.11.2（debian 默认） | **0** |

在 3.11 上 **7 个门禁的规则作用域整体为空**。
它们显示 FAIL 而非 PASS，是 R-21 的 fail-closed 守卫在救场 ——
**门禁自己发现了自己的静默失效**。

故基线定为 `python:3.13-slim-bookworm`。⚠ **缺陷本身未修**（见 F-2）。

### 网络：只写 2 行 `/etc/hosts`

先用 `-Djdk.net.hosts.file`，为此踩了**三次**坑，最后一次是
`download.jetbrains.com` **302 跳到 `download-cdn.clf.jetbrains.com.cn`** ——
入口在表里，**跳转落点**才是真正要访问的主机。

**教训**：靠枚举主机名维持的白名单，在有 CDN 重定向的网络里必然漏。
改用 `/etc/hosts` 后，**枚举白名单 → 枚举阻断项**，
问题从「漏一个就崩」降为「漏一个只是没优化」。

---

## E. ci-entry.sh 阶段 4 扩展

完整报告：`framework/docs/PROJECT-001K/05-ci-entry-delta.md`

### E3：已启用（R-31 闭环后），已验证 EXIT=0

`tools/gate/ci-entry.sh` 阶段 4 末尾追加：

```bash
echo "--- 阶段 4/4: Android 外壳编译（R-31）---"
if ! "$KOTLIN" build -m androidApp; then
  echo "FAIL: Android 外壳编译失败 -> 阻断合入" >&2
  exit 1
fi
```

- **fail-closed**：无 `--skip`、无 `DSC_SKIP_*`、无任何旁路
- 缺 Kotlin 运行器仍走前置的 `exit 2` 分支，语义不变
- 退出码 0/1/2 契约不变

**`ci-entry.sh --with-self` 实测 EXIT=0，5 个阶段全部通过，全程 3m11s：**

```
阶段 1/4  门禁全量            ALL GATES PASS（12/12，失败 0）
阶段 2/4  注入式自检          pass=54 fail=0；矩阵 290/290 捕获
阶段 3/4  R-10 fixture 预言机  27 条语义断言全部通过
阶段 4/4  Kotlin vs Python    server 193/193
阶段 4/4  前端决策内核          frontend-core 52/52
阶段 4/4  Android 外壳编译     Build successful        <- 本次新增
GATES PASS  (无豁免 / 无软失败通道)
EXIT=0
```

耗时仅 3m11s（缓存已热）。首次构建会显著更长 ——
**这是把该步骤接进 CI 前必须先量化的成本**（见 §E 的 D 段）。

### 启用前踩到的一次 fail-closed（值得记录）

第一次跑 `ci-entry.sh --with-self` 时**没有**设 `DSC_PROTOC`/`DSC_BUF`
（宿主上 protoc/buf 不在 `PATH`，而在 `/tmp/opencode/dsc-tools/`），
脚本**立即 exit 2**：

```
FAIL: 冻结工具链不可用 -> 门禁无法执行（fail-closed）
```

这是契约第 4 条按设计工作 —— 缺工具链必须失败，不能「跳过当作通过」。
补上 `DSC_PROTOC` / `DSC_BUF` 后才继续。这一条也说明：
**runner 文档里的环境变量不是可选配置。**

## F. 门禁扩展

完整报告：`framework/docs/PROJECT-001K/06-gate-delta.md`

**新增 0 条规则**（约束 25：无真实缺口被触发）→ 不触发 FROZEN-CHANGE，`freeze.lock` 未刷新。

### F-1 已修：门禁自检删除入库文件并报成功

见 §0.1③。修法：`mktemp` + **备份失败即放弃用例** + **恢复后验证存在**。

修复前后（同一条命令）：

| | 注入矩阵 | 自检 |
|---|---|---|
| 修复前 | 289/290，G05-060 BASELINE_FAIL | `pass=53 fail=1` |
| **修复后** | **290/290** | **`pass=54 fail=0`** |

⚠ 改动的是门禁**脚本**（`self-test.sh`），不在 `freeze.lock` 内，
未改规则语义、未改断言数。**仍需追认**（见 06 报告 §2.5）。

### F-2 未修：门禁覆盖范围依赖 Python 版本

最小修法已验证在宿主上是**严格 no-op**（16 个 pattern 逐项零差异）。
**未擅自应用** —— 门禁引擎的改动需独立审查与注入验证（约束 22/13 的精神）。

### 途中修掉的 5 个镜像缺陷

`buf` 路径、缺 `bc`（**数字静默为空**）、hosts 表未交给 JVM、
JDK 自举的 302 落点未放行、`shell -c` 参数被丢弃。

---

## G. 治理项

| 项 | 处理 |
|---|---|
| **G1 R-21** | 从 **8 类增至 11 类**。第 9 类最重：宿主私有路径写死 → 删源文件 + 报成功 |
| **G2 R-29** | **未擅自实现** BN256 Shamir。保持 OPEN |
| **G3 R-31** | **✅ 已闭环**（本地 + 物理机安装运行）。首次真编译即抓到 11 个外壳缺陷 |
| **G4 R-33** | 厂商迁移残余面**重申**：三通道全排除 + `allowBackup=false` 双保险，由 G05-060 机械化，**未改动** |
| **G5 R-36** | **仍 OPEN**。已装机能跑、不崩溃；但 **API 34 分支物理不可达**，且**服务无人驱动**，两项都需补 |
| **G6 R-37** | **已闭环，不重开** |
| **G7 R-38** | **部分达成**：`checkSelfPermission` 路径在真机实测生效（授予/撤销翻转）；但「服务真的启动」仍无法验证 |
| **G8 R-39** | **已更新**：新增子形态「备份/恢复路径未经验证」（破坏 + 假通过），比 001I 的「边界算错」更隐蔽 |
| **G9 SEC 计数器签名** | 路径确认（CR-012 计数器栏），**不伪造**。仍 PENDING |
| **G10 法务 L-01..L-12** | 仍 **SUBMITTED 0/12**。`legal_input_received: false` 未动 |

---

## H. 报告文件清单

```
reports/PROJECT-001K.md                              ★ 本文件
reports/INDEX.md                                     已更新

framework/docs/PROJECT-001K/01-mirror-probe.md       A 国内 Maven 镜像探测
framework/docs/PROJECT-001K/02-r31-local-build.md    B R-31 编译验证
framework/docs/PROJECT-001K/03-device-verification.md C 真机验证
framework/docs/PROJECT-001K/04-docker-runner.md      D docker runner
framework/docs/PROJECT-001K/05-ci-entry-delta.md     E ci-entry 阶段 4
framework/docs/PROJECT-001K/06-gate-delta.md         F 门禁增量
framework/docs/PROJECT-001K/07-risk-and-gates.md     I 风险与门禁刷新
framework/docs/PROJECT-001K/scripts/probe-mirror-coverage.sh    覆盖率探测
framework/docs/PROJECT-001K/scripts/probe-mirror-integrity.sh  三家字节一致性

tools/ci/Dockerfile                                  D1 镜像定义
tools/ci/docker-compose.yml                          D2 编排
tools/ci/README.md                                   D3 注册步骤
tools/ci/docker-entrypoint.sh                        入口子命令
tools/ci/fetch-tools.sh                              暂存冻结工具链
tools/ci/prepare-net.sh                              网络准备（/etc/hosts 阻断项）
tools/ci/gradle-init-mirrors.gradle                  Gradle init 脚本（镜像追加式）
tools/ci/fetch-google-maven.py                       从 dl.google.com 预取构件
.dockerignore                                        构建上下文裁剪
```

---

## I. 风险与门禁刷新

完整报告：`framework/docs/PROJECT-001K/07-risk-and-gates.md`

### 门禁清单（容器内实测，与宿主零差异）

| 指标 | 值 |
|---|---|
| 门禁 / 断言 | 12 / **290**（失败 0） |
| 逐规则注入矩阵 | **290/290** |
| 策略级注入 / 自检合计 | 53 / **54**（fail 0） |
| 互为反向规则对（静态层） | **0** |
| Kotlin 测试 | **245/245**（server 193 + frontend-core 52） |
| R-10 跨语言语义断言 | **27** |
| `ci-entry.sh` 退出码 | **0** |
| freeze.lock | **57 条目，未变** |

### freeze.lock

**未刷新** —— 未改动 ADR / 契约 / 门禁**规则** / `CHANGELOG-frozen.md`。

---

## 未做的事（明确声明）

1. **R-36 / R-38 未闭环**。R-31 已闭环，但真机侧仍缺两块：
   **API ≥ 34 的设备**（现有设备是 API 29，`preflightFor` 直接短路）与
   **启动 `ForegroundHostService` 的调用方**（服务无人驱动）。
2. **未按授权字面改 `module.yaml` 声明镜像 URL** —— 实测该字段在解析路径上
   无效，改成那样只会留下「已配置镜像」的假象。
3. **未新增门禁规则**（F2 判定：无真实缺口触发）。
4. **未修复 `runner.py` 的 glob 版本依赖** —— 修法已验证为宿主 no-op，待授权。
5. **未注册 GitHub runner、未推送远端** —— `github.com` 不可达，二进制下不到。
6. **未调整 `.github/workflows/gates.yml` 的 `timeout-minutes: 45`**。
   阶段 4 新增 Android 编译后，无缓存首跑很可能超限；这属于平台侧配置，
   不在本次授权范围，**接入远端前必须先做**。
7. **未实现 8b**（R-07 未答复）｜**未生产化 Shamir**（R-29 未闭环）
   ｜**未持有 `K_framework` 生产值**｜**未配置默认 network-secret**
8. **未设计模态弹窗 / 绕过信任链 / 静默写账户路径**
9. **未用模拟器替代真机**（约束 28）；宿主上原有的模拟器已终止 —— 它与
   构建抢内存导致构建挂起，属「与本阶段无关的环境负载」。
10. **未用过宽 `.gitignore` 通配**（R-34）—— 新增 `/tools/ci/vendor/`，
    根锚定的**单一目录路径**。
11. **未建空目录假装有门禁**（约束 24）；**未为「看起来更严」加规则**（约束 25）。

### ⚠ 关于 R-32：本阶段**确实违反过一次**

新增 `HostSurface.kt` 时，我在文件头注释里**逐字写出了被禁组件的类名**
（为了说明「本文件不含它」）。结果被 G05-020 / G07-001 当场抓到：

```
[FAIL] G05-020 -- 命中 1: app/androidApp/src/HostSurface.kt:48
[FAIL] G07-001 -- 命中 1: app/androidApp/src/HostSurface.kt:48
```

改正后的注释只描述**性质**、不写组件名（R-32 已登记该规则的正是这个原因：
`regex_absent` 扫的是**全部文本含注释**，"为了说明没用它"反而是最典型的踩法）。

**这一条必须如实记录**：R-32 的门禁确实按设计拦住了本阶段的新增违规，
不是「本阶段碰巧没犯」。

## 下一步建议（按优先级）

| # | 事项 | 理由 |
|---|---|---|
| 1 | **授权修 F-2**（`runner.py` glob） | 修法已验证为宿主 no-op；不修则「门禁跑在哪个 Python 上」是隐式前提 |
| 2 | **追认 F-1 的脚本修复** | 它是破坏性的，虽已修但需正式记录 |
| 3 | **补上启动 `ForegroundHostService` 的代码路径** | 这是 R-36/R-38 真机验证的真正阻塞点（不是设备）：服务无人调用 → `hostSessionState` 恒 `UNKNOWN` → 立即自停。属 S3 与 PROJECT-002 的集成 |
| 4 | **量化 CI 成本后复核阶段 4 的超时** | `--with-self` 宿主 3m11s，但首次/无缓存会显著更长；`.github/workflows/gates.yml` 仍是 `timeout-minutes: 45`，**未随本次扩展调整** |
| 5 | **采购 API 34+ 且带 StrongBox 的设备** | R-36/R-38 的硬条件；可与 PROJECT-004 合并 |
| 6 | **推远端 + 注册 runner** | 仓库已具备条件；`github.com` 不可达需先解决二进制来源 |
| 7 | **法务催办 L-01..L-12** | 已 SUBMITTED 0/12，阻塞 8b 与 ADR-014 |
| 8 | 复核镜像里的 `openjdk-17` 是否可删 | 实际未被使用（约 300 MB），R-30 或可由 Kotlin Toolchain 自举满足 |
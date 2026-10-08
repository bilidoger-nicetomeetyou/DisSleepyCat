# PROJECT-001J · 03 Android 编译可行性评估（R-31）

| 项 | 值 |
|---|---|
| 日期 | 2026-10-08 |
| 结论 | **R-31 仍 OPEN** —— 但阻塞性质已从「未探测」变为「已精确定位且不可绕过」 |
| 探测范围 | DNS / 连通性 / SNI / 默认仓库 id / 官方覆盖机制 / 最小复现 |
| 副作用 | 探测用的临时配置已**全部还原**（`git status` 干净） |

---

## 1. C1：连通性探测结果

| 目标 | 结果 | 结论 |
|---|---|---|
| `https://maven.google.com/` | **超时** | **被封锁** |
| `https://dl.google.com/dl/android/maven2/` | **HTTP 404**（响应即存活） | **可达** |
| `https://repo1.maven.org/maven2/` | **HTTP 200**（3.5s） | **可达** |
| `https://repo.maven.apache.org/maven2/` | **HTTP 200**（1.6s） | **可达** |
| DNS `maven.google.com` | 正常解析（142.250.69.174） | **不是 DNS 问题** |
| 代理环境变量 | 无 | — |

### 1.1 关键发现：`dl.google.com` 能取到**真实** AndroidX 构件

```
https://dl.google.com/dl/android/maven2/androidx/core/core/1.13.0/core-1.13.0.pom
  -> HTTP 200, 3654 bytes
https://dl.google.com/dl/android/maven2/androidx/activity/activity-compose/1.9.0/activity-compose-1.9.0.pom
  -> HTTP 200, 3196 bytes
https://dl.google.com/dl/android/maven2/androidx/appcompat/appcompat/1.6.1/appcompat-1.6.1.pom
  -> HTTP 200, 5288 bytes
```

**即：AndroidX 构件在本环境完全可获取，只是官方入口的 hostname 被封。**

---

## 2. 封锁类型：SNI 级

| 测试 | 结果 |
|---|---|
| `SNI = maven.google.com` | **超时** |
| `SNI = dl.google.com` | **成功** |

DNS 正常解析，连接超时 —— 典型的 **TLS SNI 过滤**（按 ClientHello 中的 hostname 丢弃）。
因此把 `maven.google.com` 解析到 `dl.google.com` 的 IP **也无用**：
SNI 仍是 `maven.google.com`，仍被丢弃。

**无 root 权限**（`/etc/hosts` 不可写、无免密 sudo），无法做本地 hosts 覆盖。

---

## 3. C4：尝试官方覆盖机制 —— 全部失败

### 3.1 机制存在且语法正确

Kotlin Toolchain 0.13.0 官方文档
（`kotlin-toolchain.org/0.13/user-guide/dependencies/#managing-maven-repositories`，
本环境**可访问**，HTTP 200）给出：

```yaml
# 默认仓库
#   Maven Central  id=mavenCentral  https://repo1.maven.org/maven2
#   Google          id=mavenGoogle   https://maven.google.com

repositories:
  - id: mavenGoogle
    url: https://maven.google.com
    resolve: false        # 禁用默认仓库
  - id: mavenGoogleDl
    url: https://dl.google.com/dl/android/maven2/
```

Schema 侧也已确认：`frontend-api-jvm.jar` 的 `Base.class` 含 `repositories`，
`Repository` 的属性恰为 `credentials` / `id` / `publish` / `resolve` / `url`。

### 3.2 五次尝试全部无效

| # | 尝试 | 结果 |
|---|---|---|
| 1 | `module.yaml` 加 `repositories`（`id: mavenGoogle` + `resolve: false`） | 仍访问 maven.google.com |
| 2 | `project.yaml` 顶层 `repositories` | **`Unknown property`** —— 该键**只**在 `module.yaml` 有效 |
| 3 | `id` 写 URL 本身（`id: https://maven.google.com`）+ `resolve: false` | 仍访问 |
| 4 | 省略 `id`，仅 `url` + `resolve: false`（id 默认取 URL） | 仍访问 |
| 5 | **最小单依赖复现工程**（`androidx.core:core:1.13.0`，声明镜像） | **dl.google.com 命中 0 次；maven.google.com 命中 25 次** |

### 3.3 根因

`mavenGoogle` 这个 id **在本构建的全部 jar 中都不存在**
（`grep` 结果只有 `mavenCentral`）。因此 `resolve: false` 禁用的是**一个不存在的条目**。

而用 URL 形式作 id 同样无效 —— 说明**默认仓库列表并不通过 `repositories`
的 id 匹配机制参与覆盖**，即 0.13.0 的 `repositories` 覆盖/禁用语义
与文档所述不一致（至少对默认 Google 仓库如此）。

> PROJECT-001G 的结论「amper 不支持 `project.yaml`/`settings` 下的 `repositories`」
> **部分不准确**：它**支持**，但写在 `settings` 下确实无效（正确位置是 `module.yaml` 顶层）。
> 真正的原因是**该机制对本场景无效**。

### 3.4 失败形态是 WARN 而非 ERROR

日志显示的是 `WARN https://maven.google.com: Failed to download ...`，
解析**继续进行**。因此构建不是卡死，而是**极慢**：
每个构件的连接超时 × 构件数量。实测 `timeout 2400` 仍未完成。

---

## 4. 其它替代路径评估

| 路径 | 可行性 | 理由 |
|---|---|---|
| `/etc/hosts` 覆盖 | ❌ | 不可写；且**即使可写也无效**（SNI 过滤，hostname 不变） |
| 本地 HTTP 镜像 + `repositories` 指向 | ❌ | 需 ampler 接受自定义 URL —— §3.2 已证该机制无效 |
| JVM 代理（`-Dhttps.proxyHost`） | ❌ | HTTPS 经 CONNECT 隧道，**SNI 不经代理**，隧道内仍被丢 |
| MITM 代理 + 自签 CA | ⚠️ 技术可行 | 需信任自定义 CA 并改 SNI；**污染整个信任链**，与 ADR-005 冲突，**不采纳** |
| 预热 ampler 缓存（离线） | ⚠️ 理论可行 | 需从 dl.google.com 预下**完整传递闭包**（含 Compose/AndroidX/AGP 数百构件）到内部缓存布局；脆弱且需长期维护 |
| **可访问 `dl.google.com` 的 CI runner** | ✅ **推荐** | 这是唯一**干净**的路径：仓库已就绪，workflow 在库中，`dsf-android` runner 注册即可 |

---

## 5. C2/C3：结论与可访问环境下的验证命令

**R-31 仍 OPEN。本卡不声称 Android 外壳已编译验证。**

### 5.1 可访问环境下的验证命令

```bash
export DSC_PROTOC=/path/to/protoc      # libprotoc 36.2
export DSC_BUF=/path/to/buf           # 1.73.0
export JAVA_HOME=/path/to/jdk
export PATH="$JAVA_HOME/bin:$PATH"

./kotlin build -m androidApp          # 期望：Compilation successful for 'androidApp'
./kotlin test  -m frontend-core       # 期望：52 tests successful

# 并把该步骤接入 ci-entry.sh 的阶段 4（目前只有 server + frontend-core）
```

### 5.2 接入建议（**本卡未做**）

`ci-entry.sh` 的阶段 4 目前跑 `server` 与 `frontend-core`，**不含 `androidApp`**。
在具备 `dl.google.com` 可访问性的 runner 上，应追加：

```bash
if ! "$KOTLIN" build -m androidApp; then
  echo "FAIL: Android 外壳编译失败 -> 阻断合入" >&2
  exit 1
fi
```

**fail-closed**：与阶段 4 其余部分一致，不接受 `--skip`。

### 5.3 若必须在本环境完成编译

唯一现实路径是**离线预热缓存**：

1. 用可访问环境（或 `dl.google.com`）导出完整依赖闭包
2. 落到 ampler 的本地缓存布局
3. 以离线模式构建

**未实施**：闭包规模与缓存布局未确认，且缺乏验证手段
（缓存不全时的表现与 §3.4 的慢失败难以区分）。

---

## 6. 探测的副作用

| 文件 | 状态 |
|---|---|
| `app/androidApp/module.yaml` | 已还原（`git status` 干净） |
| `project.yaml` | 已还原 |
| `/tmp/opencode/probe/` | 已删除 |

探测产生的构建中间产物位于 `.build/`（已被 `.gitignore` 排除）。

---

## 7. 可推广结论

> **「无法编译」与「不知道为何无法编译」是不同的状态。**
>
> 本卡把 R-31 从后者推进到前者：
>
> | 项 | 之前 | 现在 |
> |---|---|---|
> | 阻塞点 | 「maven.google.com 不可达」 | 「SNI 级封锁，且工具链的仓库覆盖机制对该场景无效」 |
> | 构件可得性 | 未知 | **已验证可从 `dl.google.com` 取得** |
> | 官方机制 | 「工具不支持」 | 「**支持但无效**」（5 次尝试 + 最小复现） |
> | 可行路径 | 不明确 | **明确的 runner 要求**（§4 末行） |
>
> 这直接改变了后续决策的性质：不再是「再试几种绕过」，而是「准备一个 runner」。

---

## 8. 关联

`tools/gate/ci-entry.sh`（阶段 4 未含 androidApp）·
`app/androidApp/module.yaml` · `project.yaml` · `buf.yaml` ·
Kotlin Toolchain 0.13.0 依赖文档（`kotlin-toolchain.org/0.13/user-guide/dependencies/`）·
`.github/workflows/gates.yml` ·
`reports/PROJECT-001G.md` §C1（R-31 首次评估）·
`reports/PROJECT-001I.md` §D（androidApp 委托）·
`reports/PROJECT-001J.md` §C · 风险 R-31

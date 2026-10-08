# 自托管 Runner 镜像要求 —— PROJECT-005 交付物 E3（风险 R-30）

| 项 | 值 |
|---|---|
| 状态 | **需运维执行**（本仓库无法完成） |
| 风险 | **R-30**（PROJECT-001D 登记） |
| 触发 | 阶段 4 缺 JDK 时 `ci-entry.sh` 以 `exit 2` 失败 |

---

## 1. 为什么必须是自托管

门禁需要**冻结版本**的工具链。若依赖托管 runner 的镜像：

- 平台随时可能升级镜像中的 `protoc` / `buf`；
- 版本漂移会让门禁结果不可复现，而门禁是**冻结面变更的唯一裁判**；
- 契约兼容性判定（R3 / buf breaking）依赖特定 buf 版本的语义。

因此 runner 的工具链必须**由本项目固定**，不随平台变化。

---

## 2. 镜像内容清单

### 2.1 必需（缺任一项 -> `exit 2`）

| 工具 | 冻结版本 | 路径 | 说明 |
|---|---|---|---|
| `protoc` | **libprotoc 36.2** | `/opt/dsf-tools/bin/protoc` | 契约编译用 `--fatal_warnings` |
| `buf` | **1.73.0** | `/opt/dsf-tools/buf` | 契约 lint + breaking 检测 |
| JDK | **17+** | `java` on PATH | `./kotlin` 需要；阶段 4 依赖 |
| `./kotlin` | 仓库自带 wrapper | 仓库根 | 首次执行会下载工具链（约 700MB 缓存） |

### 2.2 网络要求

| 目标 | 用途 | 缺失后果 |
|---|---|---|
| Maven Central | `./kotlin` 首次下载 Kotlin 工具链 | 阶段 4 失败 |
| `maven.google.com` | **Android 依赖**（androidx / compose） | **Android 模块构建失败** |

> ⚠ **已知环境限制**：若 runner 所在网络封锁 `maven.google.com`，
> `./kotlin build -m androidApp` 会因 androidx 依赖无法解析而超时。
> 此时门禁的 4 个阶段**仍可正常执行**（它们只涉及 `server` 与
> `frontend-core` 两个 JVM 模块，不依赖 Android SDK），
> 但**无法在本 CI 中验证 Android 模块编译**。
>
> 这一点必须让维护者知道：当前 CI 覆盖的是**门禁 + 派生 + 会话 + 前端决策**，
> **不覆盖** Android 外壳编译。Android 编译验证需另配可访问
> `maven.google.com` 的 runner（见 §5）。

---

## 3. 安装脚本参考

```bash
#!/usr/bin/env bash
# 在自托管 runner 镜像上执行一次
set -euo pipefail

# --- protoc 36.2 ---
PROTOC_VER=36.2
mkdir -p /opt/dsf-tools/bin
curl -fsSL -o /tmp/protoc.zip \
  "https://github.com/protocolbuffers/protobuf/releases/download/v${PROTOC_VER}/protoc-${PROTOC_VER}-linux-x86_64.zip"
unzip -qo /tmp/protoc.zip -d /opt/dsf-tools
mv /opt/dsf-tools/bin/protoc /opt/dsf-tools/bin/protoc
chmod +x /opt/dsf-tools/bin/protoc

# --- buf 1.73.0 ---
BUF_VER=1.73.0
curl -fsSL -o /opt/dsf-tools/buf \
  "https://github.com/bufbuild/buf/releases/download/v${BUF_VER}/buf-Linux-x86_64"
chmod +x /opt/dsf-tools/buf

# --- 校验（版本必须精确匹配）---
/opt/dsf-tools/bin/protoc --version   # 期望: libprotoc 36.2
/opt/dsf-tools/buf --version          # 期望: 1.73.0

# --- JDK 17+ ---
apt-get update && apt-get install -y openjdk-17-jdk-headless
java -version                        # 期望 17+

echo "OK"
```

---

## 4. Runner 注册

```bash
# 在 runner 机器上（一次性）
mkdir -p /opt/actions-runner && cd /opt/actions-runner

# 下载 runner（版本与组织要求匹配）
curl -fsSL -o config.sh \
  https://github.com/actions/runner/releases/download/v2.321.0/actions-runner-linux-x64-2.321.0.tar.gz
tar xzf config.sh

# 注册为自托管 runner，标签必须与 .github/workflows/gates.yml 的
# runs-on: [self-hosted, linux, dsf-gates] 完全一致
./config.sh --url https://github.com/<owner>/<repo> --token <token> \
            --labels dsf-gates --unattended --no-default-labels

./run.sh
```

> **标签 `dsf-gates` 必须与 workflow 中的 `runs-on` 一致**，
> 否则 job 会一直 pending。标签拼写错误是最常见的接线故障。

---

## 5. 两类 runner 的建议

| runner | 标签 | 用途 | 网络要求 |
|---|---|---|---|
| **gates** | `dsf-gates` | 门禁 4 阶段（JVM） | Maven Central |
| **android**（可选，后续） | `dsf-android` | `./kotlin build -m androidApp` | Maven Central **+** `maven.google.com` |

当前 workflow 只用 `dsf-gates`。Android 构建验证留待 `dsf-android` 就绪后
追加一个独立 job（**不得**放进同一个 job——否则 Android 网络问题会让门禁一起红）。

---

## 6. 排障：两种 exit 2 的区分

`ci-entry.sh` 的 `exit 2` 有两个来源，日志首行即可区分：

| 日志首行 | 含义 | 处理 |
|---|---|---|
| `FAIL: 冻结工具链不可用 -> 门禁无法执行（fail-closed）` | 缺 `protoc` 或 `buf` | 检查 `/opt/dsf-tools/` 是否存在、版本是否匹配 |
| `ERROR: 未找到 Kotlin 运行器` | 缺 JDK 或 `./kotlin` | 检查 `java -version`；或网络不通导致 `./kotlin` 无法下载 |

**不要**用"重试"或"临时跳过"来绕过——阶段 4 是 R-10 唯一的跨语言独立实现证据，
跳过它等于放弃该防线（见 `reports/PROJECT-005.md` §5.1）。

---

## 7. 未做的事

1. **未实际注册 runner** —— 需要 GitHub 组织权限与真实机器。
2. **未验证 workflow 在 GitHub 上的执行** —— 本仓库尚非 git repo。
3. **未配置 `dsf-android` runner** —— 需先解决 `maven.google.com` 可达性。
4. **未配置 artifact 存储的加密密钥** —— 日志含构建路径等环境信息。
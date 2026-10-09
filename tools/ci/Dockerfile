# ============================================================================
# DisSleepyCat 自托管 CI runner 镜像（PROJECT-001K 交付物 D1）
#
# 目标：在**无 Google 可达性**的网络里，让 tools/gate/ci-entry.sh --with-self
# 能够 exit 0，并且（启用后）还能编译 androidApp。
#
# ## 为什么基镜像是 python:3.13-slim-bookworm 而不是 debian:bookworm-slim
#
# **实测到的真实缺陷，不是偏好问题**：tools/gate/runner.py 的 `rel_files()`
# 用 `pathlib.Path.glob(pattern)` 展开规则的 `files:` 范围。Python 3.13 改了
# 末位 `**` 的语义 —— 3.13 之前 `Path.glob("app/**")` **只返回目录**，
# 3.13 起才包含文件。
#
#   宿主 Python 3.14.4 -> `app/**` 命中 43 个文件
#   Debian python 3.11.2 -> `app/**` 命中 **0** 个文件
#
# 后果不是"门禁少查一点"，而是 **7 个门禁的 rules 作用域整体为空**，
# 全部因 R-21 的 fail-closed 守卫而报 FAIL。镜像与宿主行为不一致 = CI 结论不可信。
#
# 选 python:3.13-slim-bookworm：保持 Debian bookworm 用户态（与 D1 要求一致），
# 同时把 Python 钉在与门禁验证时**同一个 >= 3.13 语义**上。
# ⚠ runner.py 的版本依赖本身仍是一个未修复缺陷，见 06-gate-delta.md 的 F-2。
#   本镜像只是让 CI 与宿主对齐，**没有**消除缺陷；真正的修法是让 glob 与
#   Python 版本无关，那需要单独授权改门禁引擎。
#
# 设计约束：
#   1. **版本由字节确定**：protoc / buf / Gradle 全部从 tools/ci/vendor/ COPY，
#      不在构建期联网下载。R-22（工具链漂移）要求日志里的版本可复核；
#      联网下载会让「今天构建的镜像」和「日志里的版本」之间失去绑定。
#   2. **不引入任何调试后门 / 跳过开关**：本文件不产生任何
#      "允许失败""跳过门禁""降级退出码"的入口（gates.yml 契约第 2/3 条）。
#   3. **不改 TLS 信任链**：hosts 覆盖只把 Google Maven 指向回环地址使其
#      快速失败，不安装自签 CA、不做 MITM（约束 11）。
#   4. **镜像不强制只走国内镜像**：Gradle init 脚本把国内镜像**追加**在
#      主仓库之后，主仓库可达时不会被用到（约束 30）。
#
# 构建：
#   tools/ci/fetch-tools.sh          # 先暂存冻结工具链
#   docker build -t dsf-gates:001k -f tools/ci/Dockerfile .
#
# ⚠ 构建上下文是**仓库根目录**（Dockerfile 在子目录），因为要 COPY 仓库内容
#   到 /opt/dsc 以便容器内直接跑门禁。
# ============================================================================
FROM python:3.13-slim-bookworm

# 国内 Debian 源（阿里云）。可用 --build-arg DEB_MIRROR= 覆盖回官方源。
ARG DEB_MIRROR=https://mirrors.aliyun.com/debian
ARG DEB_SECURITY_MIRROR=https://mirrors.aliyun.com/debian-security

# 冻结工具链版本（与 tools/ci/fetch-tools.sh 中的常量一致）
ARG PROTOC_VERSION=36.2
ARG BUF_VERSION=1.73.0
ARG GRADLE_VERSION=9.5.0

ENV DEBIAN_FRONTEND=noninteractive

# --- 系统依赖 ---------------------------------------------------------------
#   openjdk-17-jdk-headless : R-30 要求镜像自带 JDK，否则 ci-entry.sh exit 2
#   adb                    : Debian 自带（1:29.0.6-28），**不**依赖 Google 的
#                             platform-tools zip（本网络不可达）
#   git / curl / unzip / jq / python3 : 门禁与注入工具链
#
# 两段式 apt（**实测踩到**）：debian:bookworm-slim 不含 ca-certificates，
# 直接用 https 源会全部因「证书签发者未知」失败 —— 先在**明文 http** 下装上
# ca-certificates，再切回 https 国内镜像。少了第一段，第二段一律 E: Unable
# to locate package。
RUN set -eux; \
    printf 'deb http://deb.debian.org/debian bookworm main\n' > /etc/apt/sources.list; \
    rm -f /etc/apt/sources.list.d/debian.sources; \
    apt-get update -qq; \
    apt-get install -y -qq --no-install-recommends ca-certificates; \
    printf 'deb %s bookworm main\n' "$DEB_MIRROR"  > /etc/apt/sources.list; \
    printf 'deb %s bookworm-updates main\n' "$DEB_MIRROR" >> /etc/apt/sources.list; \
    printf 'deb %s bookworm-security main\n' "$DEB_SECURITY_MIRROR" >> /etc/apt/sources.list; \
    apt-get update -qq; \
    apt-get install -y -qq --no-install-recommends \
        git curl unzip zip xz-utils jq bc python3 python3-venv \
        openjdk-17-jdk-headless adb tini; \
    rm -rf /var/lib/apt/lists/*; \
    # 门禁日志含中文，locale 不稳会乱码，故固定
    echo 'LANG=C.UTF-8' > /etc/default/locale; \
    # bc 不是可选项：tools/gate/self-test.sh:348 用它汇总规则条数。
    # 缺失时该行退化成空串（`逐规则矩阵: 条`）—— **不报错但信息丢失**，
    # 与 R-39 的失效形态同族，故在构建期直接断言它存在。
    command -v bc > /dev/null; \
    command -v jq > /dev/null; \
    command -v adb > /dev/null; \
    java -version 2>&1 | head -1

ENV LANG=C.UTF-8 \
    JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
    PATH=/opt/dsf-tools/bin:/usr/lib/jvm/java-17-openjdk-amd64/bin:$PATH

# --- 冻结工具链（COPY，不联网）---------------------------------------------
# 两个工具都放进 /opt/dsf-tools/bin（该目录在 PATH 中），而不是把 buf 单独
# 放在 /opt/dsf-tools/ —— 放在外面会导致 `command -v buf` 失败，
# ci-entry.sh 以 exit 2 结束（PROJECT-001K 实测踩到：入口必须让工具"既在
# PATH 上、又有 DSC_* 显式指向"，只满足其一会漏）。
COPY tools/ci/vendor/protoc              /opt/dsf-tools/bin/protoc
COPY tools/ci/vendor/buf                 /opt/dsf-tools/bin/buf
COPY tools/ci/vendor/gradle-9.5.0-bin.zip /opt/dsf-tools/gradle-9.5.0-bin.zip

# Gradle 发行版预置到 wrapper 期望的位置。哈希目录名由 Gradle wrapper 按
# distributionUrl 计算，稳定为 bvnork1r7n8i6kp5cnkibsc9q（与 9.5.0 绑定）。
# 预置的意义：门禁首次执行不再依赖 services.gradle.org 可达。
RUN set -eux; \
    chmod 0755 /opt/dsf-tools/bin/protoc /opt/dsf-tools/bin/buf; \
    d="/root/.gradle/wrapper/dists/gradle-${GRADLE_VERSION}-bin/bvnork1r7n8i6kp5cnkibsc9q"; \
    mkdir -p "$d"; \
    cp "/opt/dsf-tools/gradle-${GRADLE_VERSION}-bin.zip" "$d/"; \
    cd "$d"; unzip -q "gradle-${GRADLE_VERSION}-bin.zip"; \
    touch "gradle-${GRADLE_VERSION}-bin.zip.ok"; \
    rm -f "/opt/dsf-tools/gradle-${GRADLE_VERSION}-bin.zip"; \
    /opt/dsf-tools/bin/protoc --version; \
    /opt/dsf-tools/bin/buf --version

# --- Android 构件闭包（PROJECT-001M 交付 B）--------------------------------
#
# 为什么必须烤进镜像：ci-entry.sh 阶段 4 现在会跑 `./kotlin build -m androidApp`。
# 容器里三个 Android 构件来源**全断**：
#   maven.google.com -> 127.0.0.1（刻意快速失败）
#   dl.google.com    -> 127.0.0.1（同一条规则）
#   ~/.m2/repository -> 空（此前从未预置）
# 详见 framework/docs/PROJECT-001M/02-ci-android-closure.md。
#
# 闭包由 tools/ci/prefetch-android.sh 从 dl.google.com（Google 官方端点、
# 真实证书链）预取后打成单个 tarball —— COPY 一个文件而非 600+ 个小文件，
# 避免大量层元数据与逐个哈希的上下文传输。
#
# ⚠ fail-closed 保持不变：tarball 缺失或为空时**构建直接失败**，
#   不做"缺闭包就跳过 Android 编译"的软化（gates.yml 契约第 3/4 条）。
ARG ANDROID_CLOSURE=tools/ci/vendor/android-m2.tar.gz
COPY ${ANDROID_CLOSURE} /opt/dsf-tools/android-m2.tar.gz
RUN set -eux; \
    test -s /opt/dsf-tools/android-m2.tar.gz; \
    mkdir -p /root/.m2/repository; \
    tar -xzf /opt/dsf-tools/android-m2.tar.gz -C /root/.m2/repository; \
    rm -f /opt/dsf-tools/android-m2.tar.gz; \
    # 自校验：坐标数必须达到量级，否则是个残缺闭包 ——
    # 那会比"没有闭包"更糟（失败点从解析期推到更难查的编译期）。
    n=$(find /root/.m2/repository -name '*.pom' | wc -l); \
    echo "Android 构件闭包坐标数: $n"; \
    test "$n" -ge 100

ARG ANDROID_SDK=tools/ci/vendor/android-sdk.tar.gz
COPY ${ANDROID_SDK} /opt/dsf-tools/android-sdk.tar.gz
RUN set -eux; \
    test -s /opt/dsf-tools/android-sdk.tar.gz; \
    mkdir -p /root/Android/Sdk; \
    tar -xzf /opt/dsf-tools/android-sdk.tar.gz -C /root/Android/Sdk; \
    rm -f /opt/dsf-tools/android-sdk.tar.gz; \
    # 自校验：至少要有 android.jar。缺它则 installPlatformAndroid 会
    # 去 dl.google.com 取 —— 而那个地址正是被 /etc/hosts 阻断的。
    p=$(find /root/Android/Sdk -name android.jar | wc -l); \
    echo "Android SDK 平台数: $p"; \
    test "$p" -ge 1

# --- 国内镜像注入（Gradle 官方 init 脚本机制）------------------------------
# 追加在主仓库之后：dl.google.com 可达时不会被使用（约束 30）。
# 只作用于本机环境，不进仓库配置。
RUN mkdir -p /root/.gradle/init.d
COPY tools/ci/gradle-init-mirrors.gradle /root/.gradle/init.d/dsc-domestic-mirrors.gradle

# --- 仓库内容 ---------------------------------------------------------------
WORKDIR /opt/dsc
COPY . /opt/dsc
RUN chmod +x /opt/dsc/tools/gate/*.sh /opt/dsc/tools/ci/*.sh /opt/dsc/tools/contract/*.sh /opt/dsc/tools/freeze/*.sh 2>/dev/null || true

# --- 网络准备（启动时执行，见 prepare-net.sh 注释）--------------------------
COPY tools/ci/prepare-net.sh /opt/dsf-tools/prepare-net.sh
RUN chmod +x /opt/dsf-tools/prepare-net.sh

# --- 默认入口 ---------------------------------------------------------------
# 直接 `docker run` 时跑一次门禁自检并打印版本，方便 D4 验收。
COPY tools/ci/docker-entrypoint.sh /usr/local/bin/dsf-entrypoint
RUN chmod +x /usr/local/bin/dsf-entrypoint

# tini 保证 `docker stop` 时子进程（Gradle daemon / runner）被正确回收
ENTRYPOINT ["/usr/bin/tini", "--", "/usr/local/bin/dsf-entrypoint"]
CMD ["selftest"]

# 校验点写入 OCI label，`docker inspect` 即可复核版本绑定
LABEL org.opencontainers.image.title="dsf-gates" \
      org.opencontainers.image.description="DisSleepyCat 自托管门禁 runner" \
      dsf.protoc.version="${PROTOC_VERSION}" \
      dsf.buf.version="${BUF_VERSION}" \
      dsf.gradle.version="${GRADLE_VERSION}"
#!/bin/sh
# ============================================================================
# tools/ci/docker-entrypoint.sh —— 镜像入口
#
# 子命令：
#   selftest   生成 hosts 覆盖表 -> 打印工具链版本 -> 跑 ci-entry.sh --with-self
#   gate       同上，但只跑 tools/gate/ci-entry.sh（不带 --with-self）
#   android    同上，但跑 ./kotlin build -m androidApp（R-31 的 CI 侧验证）
#   net        只生成 hosts 覆盖表，打印结果后退出
#   shell      交互式 shell（排障用）
#   <其它>     原样 exec（GitHub Actions runner 模式用）
#
# ⚠ 入口**不提供**任何跳过门禁的开关。
#   tools/gate/ci-entry.sh 的退出码被原样传出（0=通过，1=断言失败，
#   2=环境/工具链不可用），容器退出码即 job 红绿。gates.yml 契约第 1/3 条。
# ============================================================================
set -eu

NET="${DSC_NET_HOSTS:-/etc/hosts}"

# 显式导出冻结工具链路径。
#
# 为什么不能只依赖 PATH：ci-entry.sh 的判据是
#   `${DSC_PROTOC:-}` 非空  **或**  `command -v protoc` 成功
# 两个都在时才算通过。把工具放进 PATH 只满足后者；而 gates.yml 同样显式
# 设 DSC_PROTOC/DSC_BUF，理由相同（R-22 工具链漂移）：
# 防止 PATH 上偶然存在的其它版本被取用。两条路都设，才能既 fail-closed 又不误报。
export DSC_PROTOC="${DSC_PROTOC:-/opt/dsf-tools/bin/protoc}"
export DSC_BUF="${DSC_BUF:-/opt/dsf-tools/bin/buf}"
export DSC_KOTLIN="${DSC_KOTLIN:-./kotlin}"

# ⚠ 这里**故意不设** JAVA_TOOL_OPTIONS / -Djdk.net.hosts.file。
#   见 prepare-net.sh 的注释：JDK 的 hosts 文件会**取代**系统解析器且无 DNS
#   回退，漏一个主机名（含 302 跳转落点）就会让整个构建崩在
#   UnresolvedAddressException。改用 /etc/hosts 后只阻断 2 个名字，
#   其余主机照常走 DNS。PROJECT-001K 为此踩了三次坑才换掉。
export DSC_NET_HOSTS="$NET"

prepare_net() {
  # prepare-net.sh 在任一放行主机解析成功时返回 0；全失败返回 2。
  # 这里**不放宽**：生成不了 hosts 就无法构建/解析，让它失败。
  /opt/dsf-tools/prepare-net.sh "$NET"
}

report_versions() {
  echo "== 冻结工具链 =="
  echo "protoc: $("$DSC_PROTOC" --version)"
  echo "buf:    $("$DSC_BUF" --version)"
  echo "java:   $(java -version 2>&1 | head -1)"
  echo "adb:    $(adb version 2>/dev/null | head -1 || echo '未安装')"
  echo "runner: $(uname -a)"
  echo
}

CMD="${1:-selftest}"
shift 2>/dev/null || true

case "$CMD" in
  net)
    prepare_net
    exit 0
    ;;
  selftest|gate)
    prepare_net
    report_versions
    if [ "$CMD" = selftest ]; then
      exec ./tools/gate/ci-entry.sh --with-self
    fi
    exec ./tools/gate/ci-entry.sh
    ;;
  android)
    prepare_net
    report_versions
    exec ./kotlin build -m androidApp
    ;;
  shell)
    prepare_net
    # 把参数透传给 bash：`docker run ... shell -c '...'` 必须能工作。
    # 实测踩到：不透传时 `-c` 被静默丢弃，容器立刻退出且看不到任何输出，
    # 表现为「命令好像没执行」而不是明确报错。
    if [ "$#" -gt 0 ]; then
      exec /bin/bash "$@"
    fi
    exec /bin/bash
    ;;
  *)
    # GitHub Actions runner 模式：宿主已装好 runner，入口只做网络准备。
    # 注意：**不执行**任何门禁 —— 门禁由 runner 拉起的 job 步骤执行。
    prepare_net
    exec "$CMD" "$@"
    ;;
esac
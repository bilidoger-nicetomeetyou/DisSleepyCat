#!/usr/bin/env bash
# ============================================================================
# tools/ci/prepare-net.sh —— 让 Google Maven「快速失败」，而不破坏其余 DNS
#
# 背景（PROJECT-001K 实测）：
#   1. `maven.google.com` / `dl.google.com` 的 443 在本网络不可达。
#      不做处理时，每个构件都要等一次 TCP connect 超时 —— 实测阶段 4
#      从几分钟退化到 13 分钟以上。
#   2. 修法**不是** MITM、不是自签 CA、不是换 IP —— 那些都会破坏 TLS
#      信任链（约束 11）。这里只把这两个主机名指向 127.0.0.1，让连接
#      **立刻 refused**，解析器软失败并落到下一个仓库。
#      全程不产生 TLS 握手，信任链未被触碰。
#
# ## 为什么用 /etc/hosts，而不是 -Djdk.net.hosts.file
#
# 先用的是 JDK 的 `-Djdk.net.hosts.file`。它有个致命性质：
# **完全取代**系统解析器，**没有 DNS 回退** —— 表里没写的主机名一律
# 解析失败。本阶段为此连踩三次：
#   ① `packages.jetbrains.team` 漏了        -> UnresolvedAddressException
#   ② `jetbrains.com` 漏了                 -> UnresolvedAddressException
#   ③ `download.jetbrains.com` 会 **302 跳到**
#      `download-cdn.clf.jetbrains.com.cn`，而**跳转落点**才是真正要访问的
#      主机，它不在入口名单里                -> UnresolvedAddressException
#      （表现为 JdkListProvider 崩溃 —— ampler 自举 JDK 时要拉 JDK 列表）
#
# 教训：靠枚举主机名维持的「白名单」，在有重定向的网络里必然漏。
# `/etc/hosts` 没有这个问题 —— 它只对**明确列出**的条目生效，
# 其余主机照常走 DNS。所以：
#   - 只往 /etc/hosts 写 **2 行**阻断项
#   - 不设任何 JVM 网络参数
#
# 用法：prepare-net.sh            # 追加写入 /etc/hosts
# 退出码：0 = 阻断项已写入；1 = /etc/hosts 不可写（fail-closed）
# ============================================================================
set -euo pipefail

TARGET="${1:-/etc/hosts}"
# 标记里**不能含 '#'**：否则 `sed "/#MARK#/d"` 的分隔符自撞（PROJECT-001K 实测）。
BEGIN="dsf-gates-block-begin"
END="dsf-gates-block-end"

# 阻断名单：指向回环地址，使其快速失败而非长时间挂起。
BLOCKED="maven.google.com dl.google.com"

if [[ ! -w "$TARGET" ]]; then
  # fail-closed：写不进去就意味着构建会退化成超时挂起，必须让容器失败，
  # 而不是让它「慢慢跑完」——那会掩盖真实耗时并拖垮 CI。
  echo "ERROR: $TARGET 不可写 —— 无法阻断 Google Maven，构建将退化为 connect 超时" >&2
  exit 1
fi

# 幂等：先删掉上一次写入的整段（BEGIN..END），避免重复累积。
#
# ⚠ 必须**覆盖写同一 inode**，不能用 `sed -i`：容器里的 /etc/hosts 是
#   bind-mount，`sed -i` 靠 rename 替换，跨设备会报
#   `cannot rename /etc/sedXXXX: Device or resource busy`（PROJECT-001K 实测）。
tmp="$(mktemp)"
sed "/${BEGIN}/,/${END}/d" "$TARGET" > "$tmp"
cat "$tmp" > "$TARGET"
rm -f "$tmp"

{
  echo "$BEGIN"
  for h in $BLOCKED; do printf '127.0.0.1 %s\n' "$h"; done
  echo "$END"
} >> "$TARGET"

echo "已向 $TARGET 写入阻断项：$(echo $BLOCKED | wc -w) 个（其余主机照常走 DNS）"
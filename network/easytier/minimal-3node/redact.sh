#!/usr/bin/env bash
# PROJECT-001Q：日志脱敏。
#
# ## 为什么需要它（001Q 实测）
#
# EasyTier 的启动横幅会把**完整配置**打到 stdout，其中包含
# `network_secret = "..."`。也就是说 `docker logs <container>` **含明文 secret**。
#
# 这不是本脚本能「配置掉」的（那是 easytier 自身的行为），
# 唯一可靠的防线是：**任何要落盘或贴进报告的日志都必须先过这里**。
#
# 用法：... 2>&1 | redact.sh
set -uo pipefail
SECRET="${ET_NETWORK_SECRET:-}"
if [[ -n "$SECRET" ]]; then
  # 用 sed 的字面量匹配（secret 含 / + = 等正则元字符，必须转义）。
  esc=$(printf '%s' "$SECRET" | sed -e 's/[][\.*^$\/&]/\\&/g')
  sed -e "s/${esc}/<REDACTED-secret>/g"
else
  # 没拿到 secret 也**照样**把形如 network_secret 的行整行打码 ——
  # 宁可多遮一点，也不要在「环境没带上 secret」时把明文漏出去。
  sed -E 's/(network_secret[[:space:]]*=[[:space:]]*")[^"]*(")/\1<REDACTED-secret>\2/g'
fi

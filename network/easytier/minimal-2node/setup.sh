#!/usr/bin/env bash
# PROJECT-001Q / A2：2 节点最小拓扑的**带外物料**准备。
#
# ## 产出（全部在**仓库外**，0700 目录 / 0600 文件）
#
#   ${DSC_STATE}/deployment.env      网络名 + network-secret（0600）
#   ${DSC_STATE}/node-a-identity.p12 节点 A 身份密钥（EC P-256）
#   ${DSC_STATE}/node-a-tls.p12      节点 A TLS 证书
#   ${DSC_STATE}/node-b-identity.p12 节点 B 身份密钥
#   ${DSC_STATE}/node-b-tls.p12      节点 B TLS 证书
#
# ## 为什么物料必须在仓库外
#
# 冻结参数 `security.secret.distribution: out-of-band-manual` 要求带外分发。
# 把 .p12 或 secret 提交进仓库 = 提交密钥材料。
# 本脚本**拒绝**在仓库内创建任何物料（见下面的 cwd 断言）。
#
# ## secret 的形态
#
# | 冻结键 | 值 |
# |---|---|
# | mode | per-deployment —— 每次 setup 重新生成 |
# | min_entropy_bytes | 32 —— `openssl rand -base64 48` 得 48 字节，远超 |
# | default_allowed | false —— 本脚本**不提供**任何默认/示例 secret |
# | 禁止命令行传参 | 一律走 `ET_NETWORK_SECRET` 环境变量 |
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"

# keytool 不在默认 PATH 上（JDK 由 JAVA_HOME / amper 管理，不装进系统路径）。
# 实测漏掉这一步会让脚本在 keytool 处静默中止（输出被 >/dev/null 吞掉），
# 只留下「生成完 secret 就没了」的现象。
KEYTOOL="${KEYTOOL:-}"
if [[ -z "$KEYTOOL" ]]; then
  if command -v keytool >/dev/null 2>&1; then
    KEYTOOL="$(command -v keytool)"
  elif [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/keytool" ]]; then
    KEYTOOL="$JAVA_HOME/bin/keytool"
  else
    echo "FAIL: 找不到 keytool（设置 KEYTOOL=... 或 JAVA_HOME=...）" >&2
    exit 1
  fi
fi
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-2node}"

# fail-closed：物料目录绝不能落在仓库内。
case "$(cd "$STATE" 2>/dev/null && pwd || echo "$STATE")" in
  "$repo"|"$repo"/*) echo "FAIL: DSC_STATE 指向仓库内（$STATE）—— 密钥材料不得入库" >&2; exit 1 ;;
esac

umask 077
mkdir -p "$STATE"
chmod 700 "$STATE"

echo "== 物料目录: $STATE"

# --- 1. per-deployment 网络名 + secret -------------------------------------
# 网络名同样是 per-deployment：固定的共享网络名会让两个互不相关的部署
# 「看起来」在同一张网上（拓扑探测就会看到对方）。
NET_NAME="dsc-$(openssl rand -hex 6)"
NET_SECRET="$(openssl rand -base64 48)"
# 熵断言：base64 48B -> 64 字符，解码后 48 字节 >= 冻结下限 32。
echo "$NET_SECRET" | base64 -d | wc -c | grep -qxE '([4-9][0-9]|[1-9][0-9]{2,})' \
  || { echo "FAIL: secret 熵不足 32 字节" >&2; exit 1; }

umask 077
cat > "$STATE/deployment.env" <<EOF
# PROJECT-001Q 部署物料 —— 带外，勿提交
export ET_NETWORK_NAME='$NET_NAME'
export ET_NETWORK_SECRET='$NET_SECRET'
export DSC_STATE='$STATE'
EOF
chmod 600 "$STATE/deployment.env"
echo "== 网络名/secret 已生成（per-deployment，0600，不打印 secret）"

# --- 2. 两节点的 EC P-256 身份密钥 ------------------------------------------
# 用 keytool 而不是代码生成：纯 JVM 无法便捷地自签证书，而身份密钥与
# TLS 证书虽是两份，这里用同一份材料减少偏差面（各自用途不同：
# 身份 -> node_id；TLS -> 双向认证）。
gen_identity() {
  local alias="$1" path="$2" pw="$3"
  [ -f "$path" ] && { echo "   已存在，跳过: $path"; return; }
  # `-ext bc=ca:true` —— JDK 26 的语法是 key:value；
  # 旧写�� `bc:c=ca` 在这里报 "Illegal value"（PROJECT-001Q 实测）。
  # CA:true 的必要性：两节点互为信任锚（2 节点最小拓扑没有第三方 CA），
  # 少了它 PKIX 校验会把自签证书当叶证书而拒绝。
  # 判据是**退出码**，不是输出是否为空 —— keytool 会往 stderr 打
  # "Generating 256-bit EC…"，按输出判空会把成功误判成失败（001Q 实测）。
  if ! "$KEYTOOL" -genkeypair -alias "$alias" -keyalg EC -groupname secp256r1 \
      -dname "CN=dsc-minimal-2node-$alias,OU=PROJECT-001Q,O=DisSleepyCat,C=CN" \
      -validity 365 -storetype PKCS12 -keystore "$path" -storepass "$pw" -keypass "$pw" \
      -ext bc=ca:true >/dev/null 2>"$STATE/.keytool.err"; then
    echo "FAIL: keytool 生成 $path 失败：" >&2
    cat "$STATE/.keytool.err" >&2
    exit 1
  fi
  rm -f "$STATE/.keytool.err"
  [[ -f "$path" ]] || { echo "FAIL: $path 未生成（keytool 返回 0 但无产物）" >&2; exit 1; }
  chmod 600 "$path"
}

PW_IDENTITY="$(openssl rand -base64 24 | tr -d '\n')"
gen_identity node-a "$STATE/node-a-identity.p12" "$PW_IDENTITY"
gen_identity node-b "$STATE/node-b-identity.p12" "$PW_IDENTITY"

# --- 3. TLS 证书（自签，供双向 TLS 使用）------------------------------------
# 冻结参数 mtls.client_auth: true —— 两端互相认证，因此两节点都要有证书。
PW_TLS="$(openssl rand -base64 24 | tr -d '\n')"
gen_identity node-a-tls "$STATE/node-a-tls.p12" "$PW_TLS"
gen_identity node-b-tls "$STATE/node-b-tls.p12" "$PW_TLS"

umask 077
cat > "$STATE/identities.env" <<EOF
export DSC_MTLS_IDENTITY_PW='$PW_IDENTITY'
export DSC_MTLS_TLS_PW='$PW_TLS'
EOF
chmod 600 "$STATE/identities.env"
echo "== 身份/TLS 密钥已生成（0600）"

# --- 4. 节点自身的 p12 路径（供 responder / 客户端取用）-------------------
cat > "$STATE/paths.env" <<EOF
export DSC_MTLS_IDENTITY_P12='$STATE/node-a-identity.p12'
export DSC_MTLS_TLS_P12='$STATE/node-a-tls.p12'
export DSC_NODE_B_IDENTITY_P12='$STATE/node-b-identity.p12'
export DSC_NODE_B_TLS_P12='$STATE/node-b-tls.p12'
EOF
chmod 600 "$STATE/paths.env"
echo "OK"
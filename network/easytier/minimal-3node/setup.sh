#!/usr/bin/env bash
# CARD-DIST-001：3 节点拓扑的**带外物料**准备。
#
# ## 与 2 节点（PROJECT-001Q）的差异
#
# 只有一处实质差异：**trust.p12 必须包含全部 3 张证书**。
# 2 节点时每方只需信任对方 1 张；3 节点时每方要信任另外 2 张，
# 而 PKCS12 信任库是**一份**文件，所以三份证书必须合并进同一个库。
# 合并用 keytool 的 `-importcert`，逐张导入并**逐张校验别名**。
#
# 其余（per-deployment 网络名与 secret、密钥在仓库外、口令只走环境变量、
# `-ext bc=ca:true`、`bc:c=ca` 在 JDK 26 已废弃）全部沿用 001Q 已验证的写法。
#
# ## 产出（全部在**仓库外**，0700 目录 / 0600 文件）
#
#   ${DSC_STATE}/deployment.env      网络名 + network-secret
#   ${DSC_STATE}/node-{a,b,c}-identity.p12
#   ${DSC_STATE}/node-{a,b,c}-tls.p12
#   ${DSC_STATE}/trust.p12           **三张** TLS 证书的合并信任库
#   ${DSC_STATE}/identities.env / paths.env
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"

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
STATE="${DSC_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/dsc-minimal-3node}"

# fail-closed：物料目录绝不能落在仓库内。
case "$(cd "$STATE" 2>/dev/null && pwd || echo "$STATE")" in
  "$repo"|"$repo"/*) echo "FAIL: DSC_STATE 指向仓库内（$STATE）—— 密钥材料不得入库" >&2; exit 1 ;;
esac

umask 077
mkdir -p "$STATE"
chmod 700 "$STATE"

echo "== 物料目录: $STATE"

# --- 1. per-deployment 网络名 + secret ---------------------------------------
NET_NAME="dsc-$(openssl rand -hex 6)"
NET_SECRET="$(openssl rand -base64 48)"
echo "$NET_SECRET" | base64 -d | wc -c | grep -qxE '([4-9][0-9]|[1-9][0-9]{2,})' \
  || { echo "FAIL: secret 熵不足 32 字节" >&2; exit 1; }

cat > "$STATE/deployment.env" <<EOF
# CARD-DIST-001 部署物料 —— 带外，勿提交
export ET_NETWORK_NAME='$NET_NAME'
export ET_NETWORK_SECRET='$NET_SECRET'
export DSC_STATE='$STATE'
EOF
chmod 600 "$STATE/deployment.env"
echo "== 网络名/secret 已生成（per-deployment，0600，不打印 secret）"

# --- 2. 三节点的 EC P-256 身份密钥 -------------------------------------------
gen_identity() {
  local alias="$1" path="$2" pw="$3"
  [ -f "$path" ] && { echo "   已存在，跳过: $path"; return; }
  # 判据是**退出码**，不是输出是否为空（001Q 实测：keytool 会往 stderr 打
  # "Generating 256-bit EC…"，按输出判空会把成功误判成失败）。
  if ! "$KEYTOOL" -genkeypair -alias "$alias" -keyalg EC -groupname secp256r1 \
      -dname "CN=dsc-minimal-3node-$alias,OU=CARD-DIST-001,O=DisSleepyCat,C=CN" \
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
for n in a b c; do gen_identity "node-$n" "$STATE/node-$n-identity.p12" "$PW_IDENTITY"; done

# --- 3. TLS 证书（自签，供双向 TLS 使用）------------------------------------
PW_TLS="$(openssl rand -base64 24 | tr -d '\n')"
for n in a b c; do gen_identity "node-$n-tls" "$STATE/node-$n-tls.p12" "$PW_TLS"; done

cat > "$STATE/identities.env" <<EOF
export DSC_MTLS_IDENTITY_PW='$PW_IDENTITY'
export DSC_MTLS_TLS_PW='$PW_TLS'
EOF
chmod 600 "$STATE/identities.env"
echo "== 三节点身份/TLS 密钥已生成（0600）"

# --- 4. 合并信任库：把三张 TLS 证书导入同一个 PKCS12 -------------------------
# 这是 3 节点相对 2 节点的**唯一实质新增物料**。
#
# 每方要信任另外两方，而 PKCS12 信任库只有一份 ⇒ 三张证书必须合并。
# `keytool -importcert` 要求**目标库已存在**且口令已知，所以先用
# `-genkeypair` 建一个占位条目再逐张导入证书。
TRUST="$STATE/trust.p12"
rm -f "$TRUST"
if ! "$KEYTOOL" -genkeypair -alias "__placeholder__" -keyalg EC -groupname secp256r1 \
    -dname "CN=dsc-3node-trust-bootstrap,OU=CARD-DIST-001,O=DisSleepyCat,C=CN" \
    -validity 1 -storetype PKCS12 -keystore "$TRUST" -storepass "$PW_TLS" \
    -keypass "$PW_TLS" -ext bc=ca:true >/dev/null 2>"$STATE/.kt.err"; then
  echo "FAIL: 建信任库失败：" >&2; cat "$STATE/.kt.err" >&2; exit 1
fi
for n in a b c; do
  "$KEYTOOL" -exportcert -alias "node-$n-tls" -keystore "$STATE/node-$n-tls.p12" \
    -storepass "$PW_TLS" -rfc -file "$STATE/.node-$n-tls.pem" >/dev/null 2>&1 \
    || { echo "FAIL: 导出 node-$n-tls 证书失败" >&2; exit 1; }
  if ! "$KEYTOOL" -importcert -alias "trust-node-$n" -file "$STATE/.node-$n-tls.pem" \
      -keystore "$TRUST" -storepass "$PW_TLS" -noprompt \
      >/dev/null 2>"$STATE/.kt.err"; then
    echo "FAIL: 导入 node-$n 证书到信任库失败：" >&2; cat "$STATE/.kt.err" >&2; exit 1
  fi
  rm -f "$STATE/.node-$n-tls.pem"
done

# ★ 必须删掉 bootstrap 占位条目 —— 这不是洁癖，是硬性要求。
# keytool **无法创建空的 PKCS12**，所以只能用 -genkeypair 先占位。
# 但占位条目是 PrivateKeyEntry，而 MtlsResponder.loadTrust 有 fail-closed 断言：
#   require(ks.aliases().toList().none { ks.isKeyEntry(it) })
#     "信任库里出现私钥条目 —— 信任库只应含证书（fail-closed）"
# 不删它，responder 启动时直接 IllegalArgumentException（001R 实测：
# up.sh 的可达性等待超时后才从日志里翻出这个异常）。
# 顺带一提：信任库里出现私钥**本身**就该是事故 —— 那是私钥的错放位置。
if ! "$KEYTOOL" -delete -alias "__placeholder__" -keystore "$TRUST" \
    -storepass "$PW_TLS" >/dev/null 2>"$STATE/.kt.err"; then
  echo "FAIL: 删除 bootstrap 占位条目失败：" >&2; cat "$STATE/.kt.err" >&2; exit 1
fi
rm -f "$STATE/.kt.err"
chmod 600 "$TRUST"

# 校验最终形态：**恰好 3 个** trustedCertEntry，且 **0 个**私钥条目。
# 两个都要查 —— 只查前者会漏掉占位条目残留。
list_out="$("$KEYTOOL" -list -keystore "$TRUST" -storepass "$PW_TLS")"
n_trusted="$(printf '%s\n' "$list_out" | grep -c 'trustedCertEntry' || true)"
n_priv="$(printf '%s\n' "$list_out" | grep -c 'PrivateKeyEntry' || true)"
[[ "$n_trusted" -eq 3 ]] \
  || { echo "FAIL: 信任库里 trustedCertEntry = $n_trusted，期望 3" >&2; exit 1; }
[[ "$n_priv" -eq 0 ]] \
  || { echo "FAIL: 信任库里仍有 $n_priv 个 PrivateKeyEntry —— loadTrust 会 fail-closed 拒绝" >&2; exit 1; }
echo "== 信任库已合并（trustedCertEntry=3, PrivateKeyEntry=0，口令与 TLS 库同）"

# --- 5. 路径清单 -------------------------------------------------------------
cat > "$STATE/paths.env" <<EOF
export DSC_MTLS_TRUST_P12='$STATE/trust.p12'
export DSC_MTLS_IDENTITY_P12='$STATE/node-a-identity.p12'
export DSC_MTLS_TLS_P12='$STATE/node-a-tls.p12'
export DSC_MTLS_CLIENT_TLS_P12='$STATE/node-b-tls.p12'
export DSC_NODE_B_IDENTITY_P12='$STATE/node-b-identity.p12'
export DSC_NODE_B_TLS_P12='$STATE/node-b-tls.p12'
export DSC_NODE_C_IDENTITY_P12='$STATE/node-c-identity.p12'
export DSC_NODE_C_TLS_P12='$STATE/node-c-tls.p12'
EOF
chmod 600 "$STATE/paths.env"
echo "OK"
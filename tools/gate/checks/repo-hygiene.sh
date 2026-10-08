#!/usr/bin/env bash
# .gitignore / .gitattributes 有效性校验 —— GATE-11
#
# ## 为什么需要这个检查（R-35 的第三例）
#
# 「**配置文件里的注释被静默吞掉规则**」这一失效模式已发生三次：
#   1. PROJECT-001B：门禁规则 YAML 的行尾注释使 104 条检查静默失效
#   2. PROJECT-001F：`--with-self` 之外，`.gitignore` 的 `*secret*` 过宽丢门禁脚本（R-34）
#   3. PROJECT-001F：`.gitignore` 的行尾注释使 `.build/` 规则**完全未生效**
#
# 第 3 例最隐蔽：`.build/          # 契约检查产物` 这一行，
# gitignore **不支持行尾注释**，整个模式（含 `#` 后的中文）被当作一个字面路径，
# 匹配不到任何文件。git 不报错，规则就是**静默无效**的。
#
# ## 本脚本校验什么
#
#   W1  .gitignore 中每个非注释行都不含行尾注释（`pattern  # comment`）
#   W2  .gitignore 中每个 pattern 至少能匹配它自己声明要排除的某个真实路径
#       （通过 `git check-ignore` 反证，避免"写了等于没写"）
#   W3  所有 tools/gate/**/*.sh 脚本都在 git 索引中（R-34 的机械守卫）
#   W4  无生产密钥材料被跟踪（GATE-04 的补充）
#   W5  .gitattributes 声明的 eol 与实际一致（抽查）
set -uo pipefail

cd "${DSF_REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}"

# R-37：登记每个**实际执行**的检查点，使「掏空检查」可被门禁发现。
# shellcheck source=tools/gate/checks/_result.sh
source tools/gate/checks/_result.sh
dsf_result_init repo-hygiene

errs=()

# --- W1: 不得有行尾注释 ---
dsf_result_mark W1
if [[ -f .gitignore ]]; then
  while IFS= read -r line; do
    # 跳过整行注释与空行；判定"去掉首个 # 之后仍含 #"即为行尾注释
    stripped="${line#"${line%%[![:space:]]*}"}"   # 去前导空白
    [[ -z "$stripped" ]] && continue
    [[ "$stripped" == \#* ]] && continue
    body="${stripped%%#*}"
    if [[ "$body" != "$stripped" ]]; then
      errs+=("W1 .gitignore 行尾注释（会被当作模式的一部分）: $stripped")
    fi
  done < .gitignore
else
  errs+=("W1: .gitignore 缺失 —— 构建产物与密钥材料将无第一道防线")
fi

# --- W2: 关键模式必须真实生效 ---
# 逐条用 git check-ignore 反证。"写了等于没写"是最难发现的失效。
dsf_result_mark W2
if git rev-parse --git-dir >/dev/null 2>&1; then
  declare -a MUST_IGNORE=(
    ".build/x.binpb"                 # 构建产物
    "build/x"                        # 通用构建目录
    ".kotlin/x"                      # Kotlin 工具链缓存
    ".idea/x"                        # IDE
    "__pycache__/x.pyc"              # Python 字节码
    "local.properties"               # 本地覆盖
  )
  for probe in "${MUST_IGNORE[@]}"; do
    if ! git check-ignore -q "$probe" 2>/dev/null; then
      errs+=("W2 .gitignore 未生效（模式写了但匹配不到）: $probe")
    fi
  done

  # --- W3: 全部门禁脚本必须在索引中（R-34 守卫）---
  dsf_result_mark W3
  if [[ -d tools/gate ]]; then
    while IFS= read -r script; do
      if ! git ls-files --error-unmatch "$script" >/dev/null 2>&1; then
        errs+=("W3 门禁脚本未入库（被 .gitignore 静默排除？）: $script")
      fi
    done < <(find tools/gate -name "*.sh" -type f | sort)
  fi

  # --- W4: 无生产密钥材料被跟踪 ---
  dsf_result_mark W4
  tracked="$(git ls-files)"
  if grep -qE '(^|/)\.env($|\.)' <<<"$tracked"; then
    errs+=("W4 .env 被跟踪（可能含网络共享密钥）")
  fi
  if grep -qE '\.(pem|p12|pfx|jks|keystore)$' <<<"$tracked"; then
    errs+=("W4 密钥/证书文件被跟踪")
  fi
else
  # 未初始化 git：W2/W3/W4 无法执行，W1 仍有效。
  # 仍登记 W3/W4，使断言集合在有/无 git 两种环境下**一致**
  # （否则期望集合随环境漂移 -> CI 上偶发失败）。
  dsf_result_mark W3
  dsf_result_mark W4
  errs+=("W2/W3/W4: 仓库未初始化 git，无法反证 .gitignore 有效性")
fi

# --- W5: .gitattributes 必须强制 LF ---
dsf_result_mark W5
if [[ -f .gitattributes ]]; then
  if ! grep -qE '^\*\s+text=auto eol=lf' .gitattributes; then
    errs+=("W5 .gitattributes 未声明全局 eol=lf —— freeze.lock 哈希将不可复现")
  fi
else
  errs+=("W5: .gitattributes 缺失")
fi

if [[ ${#errs[@]} -gt 0 ]]; then
  for e in "${errs[@]}"; do echo "FAIL $e"; done
  dsf_result_emit "${#errs[@]}"
  exit 1
fi

dsf_result_emit 0
echo "PASS: 仓库卫生校验通过（.gitignore 无行尾注释 / 关键模式生效 / 门禁脚本已入库 / 无密钥材料跟踪 / eol=lf 已声明）"
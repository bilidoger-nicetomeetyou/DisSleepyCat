# PROJECT-GIT-001 报告：仓库初始化与首次提交

| 项 | 值 |
|---|---|
| 报告版本 | 1.0（2026-10-08，首次写入） |
| 角色 | ARCH / 工具链 |
| 授权 | PROJECT-001F G1–G7 |
| 结论 | **完成**；224 文件 / 34777 行；泄漏命中 **0** |

---

## 1. 交付对照

| # | 交付 | 结果 |
|---|---|---|
| G1 | `git init` | ✅ |
| G2 | `.gitignore`（排除 build/.gradle/.idea/secrets 等） | ✅ **修正过一次过宽规则** |
| G3 | `.gitattributes`（强制 LF） | ✅ `*.bat` 例外（CRLF） |
| G4 | 首次提交 | ✅ `41d0a79` |
| G5 | workflow 入库 | ✅ `.github/workflows/gates.yml` |
| G6 | **不提交**任何 secret / `K_framework` 生产值 / 生产密钥 | ✅ 命中数 **0** |
| G7 | 本报告 | ✅ |

---

## 2. 发现的真实缺陷：`.gitignore` 过宽会**静默丢文件**（R-34）

### 2.1 现象

初版 `.gitignore` 含：

```gitignore
*secret*
```

结果把 **`tools/gate/gate-no-secret-material.sh`** —— 一条**门禁脚本** —— 整条排除出仓库。

### 2.2 为什么这很危险

过宽的 ignore 规则**不报错**。它只是让该文件"看起来不存在"：

- 提交时无提示；
- 协作者 clone 后发现文件缺失，但 git 不解释原因；
- **某天有人会重新创建它**，而重新创建的实现可能与冻结版本不同；
- 门禁脚本缺失 → 某条 GATE-04 断言的 `script:` 路径失效 → 若门禁规则因此被"修好"以便通过，
  就是**安全保证被静默降级**。

### 2.3 修复

改为**只按扩展名与显式文件名**匹配，不做子串通配：

```gitignore
*.pem  *.key  *.p12  *.pfx  *.jks  *.keystore
id_rsa  id_ed25519
network-secret.*
K_framework
K_framework.*

!tools/gate/gate-no-secret-material.sh
!tools/gate/rules/**
!tools/contract/fixtures/**
!framework/**
```

### 2.4 方向性说明

`.gitignore` 的失效方向是**"漏拦"**（该忽略的没忽略）或
**"误拦"**（不该忽略的忽略了）。前者被 GATE-04 独立覆盖（第二道防线）；
后者**没有**第二道防线——因为被排除的文件根本不会出现在仓库里，门禁也扫不到。

**因此 `.gitignore` 的密钥规则必须保持精确，宁可漏拦也不误拦。**

---

## 3. `.gitignore` 内容

```
# 构建产物
build/  */build/  .gradle/  .kotlin/  out/  amper-*

# IDE
.idea/  *.iml  *.ipr  *.iws  .vscode/  .settings/  .project  .classpath

# 本地覆盖（关键：本地 .env 可能含 network-secret）
.env  .env.*  !.env.example  local.properties  *.local

# 密钥材料（双保险，按扩展名 + 显式名，不做子串通配）
*.pem *.key *.p12 *.pfx *.jks *.keystore
id_rsa id_ed25519 network-secret.* K_framework K_framework.*

# 系统
.DS_Store  Thumbs.db  *~

# 测试输出
*.tap /coverage/ test-results/
```

---

## 4. `.gitattributes`：为什么强制 LF

```gitattributes
* text=auto eol=lf
*.bat text eol=crlf          # Windows 批处理必须 CRLF
*.sh *.kt *.proto *.yaml *.json *.md *.xml *.toml *.py text eol=lf
freeze.lock text eol=lf
```

**强制 LF 的理由**：`freeze.lock` 是**所有后续 PR 的自动裁判**（GATE-12）。
若 Windows 上 checkout 时转 CRLF，换行差异会让 GATE-12
**在不同机器上给出不同结论** —— 冻结哈希校验将不可复现。

二进制类型（png/jar/keystore 等）显式标 `binary`。

---

## 5. 泄漏检查（暂存区 + 提交后）

| 检查 | 结果 |
|---|---|
| 生产 network-secret（dev）值命中 | **0** |
| 生产 network-secret（ci）值命中 | **0** |
| `.env` / `*.pem` / `*.keystore` / `*.jks` / `*.p12` 入库 | **0** |
| `test-key-NON_PRODUCTION` 引用 | 3（测试用常量，带标注，GATE-04 G04-004 要求） |
| `network-secret` / `K_framework` **术语**引用 | 29 / 34（均为规则与文档中的**术语**，非取值） |

**区分**：术语出现在门禁规则与 ADR 中是**必需的**——
门禁必须能引用被禁术语才能检测它们。真正的泄漏是**取值**入库，命中数为 0。

---

## 6. 提交内容统计

```
224 files changed, 34777 insertions(+)
commit 41d0a79
```

| 类别 | 文件数（approx） |
|---|---|
| 契约（`proto/**`） | 12 |
| ADR + DECISION | 25 |
| 门禁规则 + 脚本 + 检查器 | 34 |
| 实现（Kotlin） | 20 |
| 报告 | 16 |
| 冻结资产（policy / text / lock） | 4 |
| 配置（CI、lock 文件、.gitignore/.gitattributes） | 12 |
| 其他（LICENSE 类、图标、资源） | 其余 |

---

## 7. 提交信息涵盖的关键事实

提交信息显式记录：

- 冻结面 54 → 57
- R-10 跨语言闭环与其暴露的 3 个缺陷
- 8b 未放行（R-07 棘轮锁定）
- 各条约束的机械守卫
- **5 条已知限制**（R-29/R-30/R-31/R-32/R-33）
- **不含任何密钥材料**的声明

理由：首次提交的信息是后续所有历史查询的起点，
把"未闭环事项"写进去比让人从代码里推断更可靠。

---

## 8. 提交后验证

| 检查 | 结果 |
|---|---|
| `git status` 干净 | ✅ |
| 门禁仍绿 | ✅ 284 断言 / 12 门禁 PASS |
| 换行符抽查（5 个关键文件） | ✅ 全部 LF，CR 数 0 |

---

## 9. 未做的事

1. **未推送到远端** —— 无远端仓库配置
2. **未创建远端仓库** —— 需组织权限
3. **未配置 CODEOWNERS / 分支保护** —— 需仓库设置权限
4. **未写 `.env.example`** —— 当前无环境变量需求；后续引入时须同步
5. **未配置 pre-commit hook** —— 门禁在 CI 执行；本地 hook 属后续优化
6. **未做 CI 首次实跑** —— 需远端 + runner（R-30）
7. **未做 git-lfs 配置** —— 当前无大二进制文件

---

## 10. 关联

DECISION-007 · 风险 R-30 / R-31 / R-34 ·
`framework/freeze/CHANGELOG-frozen.md` CR-008 ·
`framework/docs/PROJECT-001E/01-ci-runner-image.md`（R-30 镜像需求）·
`.github/workflows/gates.yml` · `reports/PROJECT-005.md` · `reports/PROJECT-001F.md`

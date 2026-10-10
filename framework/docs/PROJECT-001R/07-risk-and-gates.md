# PROJECT-001R / 07 — 风险与门禁刷新

## 1. R-21 —— 13 类，**无新增**

001P 登记第 13 类「薄封装盖掉断言集」，并**刻意不加守卫**。
本阶段复核该判断仍然成立，且本阶段没有引入第 14 类。

### 1.1 本阶段的注入矩阵运行纪律

| 纪律 | 执行情况 |
|---|---|
| 注入运行期间**绝不** `git add -A` / `git commit` | ✅ 全程未在 `--reproduce` / 注入矩阵运行期间提交 |
| 变异若被提交进冻结文件由 pre-commit hook 拦截 | ✅ hook 仍在位 |
| 工作树漂移与索引漂移分开判定 | ✅ `commit-safety.sh` 比索引而非工作树（001O 结论） |

本阶段**未运行**注入矩阵（`gate.sh` 不含注入矩阵，注入是 `ci-entry` 的阶段）。
但纪律同样适用：`gate.sh` 与 `kotlin test` 运行期间未做任何提交操作。

### 1.2 为什么仍然不加第 14 类

001P 的第 13 类（薄封装盖掉断言集）刻意不设守卫，理由是：
**能盖掉断言集的封装，本质上就是「没有断言」**，
而「有没有断言」是可测的（注入矩阵会因断言消失而通过率异常），
再加一条结构规则只会得到「用另一种方式盖掉新规则」的对手。

本阶段新增的 `PeerDirectory` 恰好验证了这个立场：
它**只做编排**，11 个测试覆盖 4 个路由资格状态，
而**规则数不变**。若当初为「每个新类都配一条结构规则」，
现在就是 296 → 297，且规则本身仍可被绕过。

---

## 2. R-36 —— 仍 OPEN，子项状态刷新

### 2.1 阻塞项拆分后的状态

| 子项 | 001Q | **001R** | 说明 |
|---|---|---|---|
| ① API≥34 + StrongBox | 需采购 | **不变** | API 29 上 `preflightFor` 短路 → API 34 分支物理不可达 |
| ③ attestation 链验证 | 未实现 | **不变** | 需 TEE 样本 |
| ④ mTLS 通道 | Host 侧已解除 | **仍 OPEN（Android 侧）** | 决定性阻断：设备无 `/dev/net/tun` |
| ⑤ 对端能力注册 | 未显式化 | **host 侧 ✅ 已落地 / Android 侧 OPEN** | 本阶段主要产出 |
| ⑤ `hostSessionState` 首次变非 UNKNOWN | 未完成 | **未完成** | 依赖 ④ 与 Android 入网 |

### 2.2 ①的采购建议：本阶段新增一条

001R 的路径分析（`01-android-easytier.md` §6）显示：

> **D2（root 设备）与 ①（API≥34 + StrongBox）可以合并采购。**

一台同时具备 root 能力与 API≥34/StrongBox 的设备
**一次解决两个阻塞**：root 使路径②成立（Magisk），
API≥34 使 `preflightFor` 的 API 34 分支可达。

这是本阶段对项目排期最有价值的一条建议 ——
它把两个独立采购合并为一个，周期最长的一条被合并掉了。

**注意**：这**不意味着**当前设备采购规格要改。
R-36① 的采购规格是法务/安全侧决定的；
本阶段只登记「若规格可调，root 能同时解另一条阻塞」这一事实。

### 2.3 未声称闭环的声明

- 真机 `hostSessionState` **仍为 `UNKNOWN`**
- 本阶段**未**在任何文档中把 R-36 写成「基本闭环」
- `SessionCoordinator.kt:147` **仍传空串**

---

## 3. R-38 —— 仍 OPEN

阻塞同 R-36 ①④。本阶段**未触及** R-38 的任何验证面：

- ❌ 未在真机上运行任何权限检查的新场景
- ✅ `checkSelfPermission` 的既有真机实测结论仍然有效（001N）
- ✅ `ServiceCommand` 决策仍由 67 个 frontend-core JVM 测试锁定

API 29 上平台不认识 `FOREGROUND_SERVICE_*` 子类型权限 → 恒 DENIED，
**属预期非缺陷**（001N 结论，未变）。

---

## 4. R-30 —— 子问题已关闭，001R 未重开

001Q 已回答子问题「能否删 `openjdk-17`」：**能跑但不建议**
（会引入 README §3.1 清单外的 `github.com` 硬依赖）。

001R 的实测**反过来说明了这个建议的份量**：
本阶段 `github.com` **0/5 不可达**。
若当初删掉了 `openjdk-17` 而依赖 GitHub，**整条 CI 会当场停摆**。

> 这是一个用「当时的网络状态」无法预判、但用**架构原则**
> （依赖必须在清单内、不能靠外部可达性）可以避免的故障。
> 001Q 的决定是对的，001R 的实测是**事后印证**，不是**事前理由**。

001R **未重开** R-30。

---

## 5. 门禁刷新

### 5.1 规则与冻结面

| 项 | 001Q | 001R | 变化 |
|---|---|---|---|
| 规则总数 | 296 | **296** | **0** |
| `freeze.lock` 条目 | 57 | **57** | **0** |
| GATE-12（冻结校验） | PASS | **PASS** | — |
| CR-017 | 未开 | **未开** | — |

**GATE-12 通过即证明未改任何冻结面**（`freeze.lock` 覆盖 ADR / proto / 规则文件）。

### 5.2 执行结果

```console
$ ./tools/gate/gate.sh
GATE-01..GATE-12 全部 rc=0
失败门禁数: 0
ALL GATES PASS

$ ./kotlin test -m server
[       219 tests found           ]
[       219 tests successful      ]
[         0 tests failed          ]

$ ./kotlin test -m frontend-core
[        67 tests found           ]
[        67 tests successful      ]
```

### 5.3 已复核的既有守卫

| 守卫 | 状态 |
|---|---|
| **W11**（CR-016）结构守卫 | ✅ 未受本阶段编辑影响（新增 KDoc 含代码块，非规则目标形态） |
| **`--assert-no-empty`**（G01/G11-150） | ✅ 仍在门禁，未重复实现 |
| **R-32** 注释禁 denylist 字面量 | ✅ 新文件 KDoc 通过 |
| **R-34** `.gitignore` 精确 | ✅ 本阶段未新增任何条目；物料继续在 `/tmp/opencode/dsc-state/` |
| **R-35** 配置注释不吞规则 | ✅ 规则文件未改 |
| **R-33** `allowBackup` 残余面 | ✅ 未触及 `app/**` |
| **秘密脱敏** | ✅ 本阶段所有 `docker logs` 均过 `redact.sh`；实验容器已 `docker rm -f` |

---

## 6. 新登记的阻塞项

### 6.1 `B-CI-REMOTE` —— CI 远端化

| 条件 | 状态 | 谁能解除 |
|---|---|---|
| `github.com` TLS 可达（**持续**，非瞬时） | ❌ 0/5 | 外部（网络） |
| GitHub 凭据（token / SSH key） | ❌ 未配置 | 用户 |
| 远端仓库存在或授权创建 | ❌ 无 remote | 用户 |
| 能持续连通 Actions 控制面 | ❌ 依赖条件 1 | 外部 |

**四项均不可由本阶段自行解除。**

### 6.2 `B-ANDROID-NET` —— Android 入网

见 `01-android-easytier.md` §6 的 D1–D5。
**关键路径 = D1（官方 Android APK + 用户授予 VPN 权限）**。

---

## 7. 本阶段明确未做的事

| # | 未做 | 原因 |
|---|---|---|
| 1 | 未让 Android 设备入网 | 设备无 `/dev/net/tun` 且无 root（01 §1） |
| 2 | **未执行** `cargo build --target aarch64-linux-android` | 两条独立理由，见 01 §2.3；**已在报告中写明** |
| 3 | 未从第三方镜像取 EasyTier 源码 | 信任链绕过（约束 11） |
| 4 | 未注册 runner / 未 push / 未触发 workflow | 前置条件不成立（02 §3） |
| 5 | 未把 `hostSessionState` 写成非 UNKNOWN | 无真机证据 |
| 6 | 未接线 Android 侧 `peerNodeId` | 依赖 ①；否则等于编造（001Q 已否决） |
| 7 | 未实现动态发现（gossip/DHT） | 非本阶段最小范围 |
| 8 | 未采纳 SOCKS5 传输 | 未授权的传输偏离（01 §4.3） |
| 9 | 未实现 Fold/Compact、Delete/Update/Truncate/Tombstone、8b | 约束 3/4/5 |
| 10 | 未实现 BN256 / 未让 Shamir 保护真实秘密 | R-29 未闭环 |
| 11 | 未改 `fixtures/*.json` / `derivation-spec.md` | 约束 1 |
| 12 | 未引入 protobuf 序列化作为编码输入 | 约束 2 |
| 13 | 未新增/修改任何门禁规则 | 无真实缺口（06 §2） |
| 14 | 未刷新 `freeze.lock` | 无冻结面变更 |
| 15 | 未提供任何调试后门 | 约束 8（含 `adb reverse`） |
| 16 | 未配置默认 network-secret | 约束 9 |
| 17 | 未设计模态弹窗路径 | 约束 10 |
| 18 | 未建空目录假装有门禁 | 约束 24 |

---

## 8. 已知覆盖缺口

| 缺口 | 说明 |
|---|---|
| **完整 `ci-entry.sh --with-self` 未跑** | 本阶段只跑了 `gate.sh`（ALL GATES PASS）与两个 `kotlin test`。001Q 同样只跑了 `gate.sh`。**这是已声明的覆盖缺口**，不是遗漏 |
| Android 侧编译未验证 | 本阶段未改 `app/androidApp/**`，`kotlin build -m androidApp` 未跑 |
| SOCKS5 完整 mTLS 握手未验证 | 仅验证到 TLS 层（`tlsv13 alert certificate required` 证明连接到达且双向 TLS 生效） |
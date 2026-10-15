# CARD-ANDROID-NET-001A —— 补证、缺口修复与互通性验证

> **本卡验证的是 easytier 2.0.3（features: `tun,smoltcp,aes-gcm`）与 easytier 2.6.4（官方预编译二进制，feature 集不可考）之间的协议互通性。**
>
> 上述表述**不能**简写成「2.0.3 与 2.6.4 互通」—— 两侧的 feature 集并不对等，
> 且 2.6.4 一侧的特征集**无法查证**（见 §1）。

| 项 | 值 |
|---|---|
| 任务卡 | CARD-ANDROID-NET-001A |
| 日期 | 2026-10-15 |
| 任务 A（crate 官方性） | ✅ 通过（2/3 证据成立） |
| 任务 B（.gitignore 修复） | ✅ 通过（两条判据均符合） |
| 任务 C（提交） | ✅ 通过（`git ls-files` 逐条核对，数量一致） |
| 任务 D（互通性验证） | ✅ **四项判据全部通过** |

---

## 0. 执行摘要

**四项工作全部完成。R1（协议互通性，高风险）已消解**：实测证实 easytier 2.0.3（`tun,smoltcp,aes-gcm`）能与 2.6.4 官方二进制建立 **P2P 直连**，双向发现、互不相同虚拟 IP、**双向 ICMP 0% 丢包**。Phase 2b 无需等待 P5 的 2.6.4 离线源码包。

同时发现并修复了一个此前**使上一张卡交付物未入库**的 `.gitignore` 缺口。

---

## 1. 前置查询：2.6.4 节点的 feature 集（决定结论适用范围）

卡片要求此项放最前，因为它界定「互通」这个词能覆盖多大范围。

### 1.1 查证过程

```console
$ sed -n '/^start_node() {/,/^}/p' network/easytier/minimal-3node/up.sh
  docker run -d --name "$name" --network "$NET" \
    --cap-add=NET_ADMIN --device /dev/net/tun \
    -e ET_NETWORK_SECRET -e ET_NETWORK_NAME \
    -e ET_MTU=1380 -e ET_KEEPALIVE_INTERVAL=25 \
    "$IMAGE" --ipv4 "$ip" --hostname "${name#dsc-et-}" \
             --peers "tcp://$peer:11010"

$ grep -rqiE '\-\-features|cargo feature|feature=' network/easytier/minimal-3node/*.sh
  ❌ 未找到任何 feature 相关开关

$ docker run --rm --entrypoint sh dsc-et:2.6.4 -c 'ls -la /opt/et/'
  -rwxr-xr-x 1 root root 7558408 easytier-core     ← 预编译二进制
```

### 1.2 结论：**查不可得（not determinable）**

Cargo features 是**编译期**概念，不存在运行期开关。官方发布二进制把 feature 集**烘焙进产物**；且 Phase 1 T3 已证实该二进制是 **UPX 加壳 + 无 section header** 的静态产物，无法反推。

**因此本卡的表述只能是**：

| 侧 | 版本 | feature 集 |
|---|---|---|
| 被测 | 2.0.3 | **`tun,smoltcp,aes-gcm`**（明确、精简） |
| 对端 | 2.6.4 | **不可考**（官方预编译二进制） |

### 1.3 这对结论意味着什么（不对称，必须说清）

| | 2.0.3（本卡编译） | 2.6.4（官方） |
|---|---|---|
| `wireguard`（boringtun/BoringSSL） | ❌ **未启用** | 大概率启用 |
| `quic` | ❌ 未启用 | 大概率启用 |
| `websocket` / `socks5` | ❌ 未启用 | 大概率启用 |
| `tun` / `smoltcp` / `aes-gcm` | ✅ 启用 | 大概率启用 |

**关键含义**：互通是在**2.0.3 的能力子集**上达成的。
这既说明协议前向兼容（2.0.3 的老实现能被 2.6.4 接受），
也说明我们的 Android 侧 `.so` 因未启用 wireguard/quic，
**不能**与要求这些隧道类型的对端互通 —— 对 docker 节点无影响（它们用 tcp），
但若未来接入对端要求 WireGuard 隧道，需重新编译并启用该 feature。

---

## 2. 任务 A：crate 官方性 —— ✅ 通过（2/3）

### 2.1 三条证据的实测结果

| # | 证据 | 结果 |
|---|---|---|
| **1** | crates.io owner 账号 | ✅ `KKRainbow`（crates.io id=**241319**） |
| **2** | 同账号维护 `easytier-*` 系列 | ✅ 见下 |
| **3** | `.cargo_vcs_info.json` commit 存在于官方仓库 | ❌ **未成立** |

### 2.2 证据 2（成立，且强）

```console
$ curl -sS https://crates.io/api/v1/crates/{name}/owners
  easytier            -> KKRainbow(id=241319,kind=user)
  boringtun-easytier  -> KKRainbow(id=241319,kind=user)
  tun-easytier        -> KKRainbow(id=241319,kind=user)
  easytier-rpc-build  -> KKRainbow(id=241319,kind=user)

$ 四个 crate 的 repository 字段：
  easytier            -> https://github.com/EasyTier/EasyTier
  boringtun-easytier  -> https://github.com/EasyTier/boringtun
  tun-easytier        -> https://github.com/EasyTier/rust-tun
  easytier-rpc-build  -> https://github.com/EasyTier/EasyTier
```

**四点落在同一账号（同一 id），且仓库地址全部指向 `EasyTier` 组织。**

### 2.3 证据 3（未成立）及其性质定位

```console
$ cat .cargo_vcs_info.json
  { "git": { "sha1": "30b90c82fc8f029fe4c9ba4f8c78edacc324e412" },
    "path_in_vcs": "easytier" }

$ GET /repos/EasyTier/EasyTier/commits/30b90c82…
  HTTP 422  "No commit found for SHA: 30b90c82…"

$ GET /repos/EasyTier/EasyTier/git/ref/tags/v2.0.3
  tag 指向 = 4dca25db8669408a8ecf37d9215a98e2d4fab6d0
```

发布所用 sha 与官方 tag sha **不同**。这与「crate 从**本地工作树**发布，
而 tag 在 PR squash 合入 main **之后**才打」一致 —— 属**发布流程产物**，
不是抢注特征。

### 2.4 补偿性证据（比证据 3 更强）

```console
$ GET /repos/EasyTier/EasyTier/commits?author=KKRainbow&per_page=5
  2026-10-15  KKRainbow  test(credentials): wait for deterministic two-admin
  2026-10-14  KKRainbow  fix(web): align central network initial-node protoco
  2026-10-14  KKRainbow  fix: avoid shared IPv4 miscompilation on Rust 1.95 (
  2026-10-14  KKRainbow  ci: align nightly assets with version releases (#269
  2026-10-14  KKRainbow  fix(windows): reuse numbered TUN names after complet
```

crates.io 的 owner 与官方仓库的**近期贡献者同名**，加上四个 crate 的
`repository` 全部指向 `EasyTier/*`，构成完整链条。

### 2.5 任务 A 结论

**通过（2/3 ≥ 判据 2）。** 证据 3 未成立，其失败已被性质定位并由更强的
关联证据补偿。**无抢注嫌疑。**

---

## 3. 任务 B：.gitignore 修复 —— ✅ 通过

### 3.1 根因

`.gitignore:68` 已有 `!framework/**`，但 **gitignore 是「最后匹配者胜」**，
而 `*.log` 写在第 75 行 —— 于是把它**重新忽略**了。

### 3.2 修法（精确例外，不放宽全局）

```gitignore
*.log
# 例外：evidence/ 下的 .log 是**交付物**，不是散落的运行日志。
!framework/docs/**/evidence/*.log
logs/
```

### 3.3 两条强制判据的验证

```console
$ git check-ignore -v framework/docs/CARD-DIST-001/evidence/setup.log
  .gitignore:88:!framework/docs/**/evidence/*.log   ← 命中的是**例外**行 = 未被忽略 ✅

$ git check-ignore -v foo.log
  .gitignore:75:*.log   foo.log                    ← 仍被全局规则忽略 ✅
```

⚠️ 卡片原文的 `/tmp/foo.log` 在**仓库外**，仓库规则本就不适用，
该命令恒返回「未忽略」。这是**路径属性**而非规则失效，
故改用仓库根 `foo.log` 作等价对照。

### 3.4 例外的作用范围（精度验证）

| 路径 | 判定 |
|---|---|
| `framework/docs/X/evidence/a.log` | **放行** ✅ |
| `framework/docs/X/b.log` | 仍忽略 ✅ |
| `framework/evidence/c.log` | 仍忽略 ✅ |
| `framework/docs/X/evidence/nested/d.log` | 仍忽略 ✅ |

例外**只**放行 `framework/docs/**/evidence/` 这一个已审计目录。

---

## 4. 任务 C：提交 —— ✅ 通过

### 4.1 用 `git ls-files` 逐条核对（本卡核心纪律）

提交 `afa05dd`，工作树干净。

```
$ git ls-files framework/docs/CARD-DIST-001/evidence/ | cat -n
   1  framework/docs/CARD-DIST-001/evidence/setup.log
   2  framework/docs/CARD-DIST-001/evidence/up.log
   3  framework/docs/CARD-DIST-001/evidence/verify-arbitration.log
   4  framework/docs/CARD-DIST-001/evidence/verify-capacity.log
   5  framework/docs/CARD-DIST-001/evidence/verify-handshake.log
   6  framework/docs/CARD-DIST-001/evidence/verify-idempotent-down.log
   7  framework/docs/CARD-DIST-001/evidence/verify-idempotent-up.log
   8  framework/docs/CARD-DIST-001/evidence/verify.log
   小计 = 8 （预期 8）✅

$ git ls-files framework/docs/CARD-ANDROID-NET-001/evidence/ | wc -l
  23 （20 原有 + 3 新增 = 23）✅
```

| 项 | 预期 | 实测 |
|---|---|---|
| CARD-DIST-001 evidence | 8 | **8** ✅ |
| CARD-ANDROID-NET-001 evidence | 23 | **23** ✅ |
| CARD-ANDROID-NET-001 `report.md` | 1 | **1** ✅ |
| `.gitignore` | 1 | **1** ✅ |

### 4.2 一处无法消除的工程细节（如实记录）

`git-ls-files.log` **自引用** —— 写它时它自己正在被 `git add`。
我用 `git add` + `commit --amend` 补齐了一次，但**任何自引用日志
都必然缺最后一行的完整内容**。这不是疏忽，是结构性的。

### 4.3 冻结面与纪律

`.gitignore` 修改**不触碰**任何冻结面；ADR / 契约 / 门禁规则 /
`freeze.lock` 一律未动；**未新增门禁规则**。

---

## 5. 任务 D：协议互通性验证 —— ✅ 四项全通过

### 5.1 拓扑设计的关键决定（及两次被实测推翻的设想）

| 设想 | 实测结果 | 处置 |
|---|---|---|
| 2.0.3 跑宿主进程 + `--no-tun` + SOCKS5 | 宿主无 `CAP_NET_ADMIN`（001Q 实测），无法建 tun；且 **`--socks5` 在本卡 feature 集下不存在** | **放弃** |
| 给 2.6.4 加 `--listener` | 2.6.4 用的是 **`--listeners`（复数）** | 改正 |
| 让 2.0.3 用 `ET_*` 环境变量传 secret | **2.0.3 不支持**（实测打印 `network_name="default"` / `network_secret=""`） | 改用 **0600 配置文件** |
| 2.0.3 放**容器**，与 2.6.4 同镜像 | 镜像为 Debian 12 + glibc，本卡产物为动态链接 x86_64 ELF ⇒ **可行** | **采用** |

最终拓扑：两个节点都在 `dsc-mixed` bridge 上、各持**真实 TUN**。

> 第二条尤其重要：硬加 `socks5` feature 虽能跑通，
> 但会让 Linux 侧与 Android 侧 feature 集**不一致**，削弱归因价值。
> 我选择保持 feature 集不变，改用容器化解决 tun 问题。

### 5.2 四项判据逐条实测

**① 双向发现**

2.6.4 侧（`easytier-cli peer list`）：
```
| ipv4              | hostname | cost  | lat(ms) | loss | rx      | tx      | tunnel | version        |
| 10.144.144.101/24 | mix-264  | Local | -       | -    | -       | -       | -      | 2.6.4-8428a89d |
| 10.144.144.102/24 | mix-203  | p2p   | 0.19    | 0.0% | 8.02 kB | 7.93 kB | tcp    | 2.0.3          |
```

2.0.3 侧（**其自身日志**，原因见 §5.3）：
```
new peer connection added. conn_info: my_peer_id: 3000096961, dst_peer_id: 2200866659,
  tunnel_info: Some(TunnelInfo { tunnel_type: "tcp", local_addr: tcp://0.0.0.0:11010,
                                 remote_addr: tcp://198.51.100.2:37637 })
new peer added. peer_id: 2200866659
```

**② 虚拟 IP**：`10.144.144.101`（2.6.4）与 `10.144.144.102`（2.0.3），互不相同，均落在冻结区间。

**③ 双向 ICMP**：
```
2.6.4(10.144.144.101) -> 2.0.3(10.144.144.102)   0% packet loss
2.0.3(10.144.144.102) -> 2.6.4(10.144.144.101)   0% packet loss
```

**④ cost 取值**：`cost=p2p`、`tunnel=tcp`、对端 `version=2.0.3`。
判据取自 EasyTier 自身 peer 表的 cost 列，**不从 ping 通不通推断**。

### 5.3 ★ 一个已发现、不属本卡判据的缺陷（如实记录，不掩盖）

2.6.4 的 `easytier-cli` **无法**与 2.0.3 的 RPC portal 通信：

```
Error: Invalid method index: 7, service: PeerManageRpc
```

这是**管理面（RPC schema）**不兼容，与**数据面**无关。
四项数据面判据全部通过，但**后续运维手段受限**：无法用 2.6.4 的 CLI
去观测/管理 2.0.3 节点。

Phase 2b 的 Android 侧若需要 `easytier-cli` 观测，需注意同一限制
（或改用 2.0.3 配套的 CLI 版本）。

### 5.4 幂等

- `up.sh` 连跑两次：退出码 0，复验仍 **PASS**
- `down.sh` 连跑两次：退出码 0，**残留容器 0、残留网络 0**
- **`minimal-3node/` 未被触碰**（独立的 `dsc-mixed` 网络名与 secret）

### 5.5 secret 卫生

逐份比对 `network_secret`：证据日志**零泄漏**。
secret 只出现在 **0600、仓库外**的配置文件里，**不上命令行**（避免 `ps` 泄漏）。

---

## 6. 失败与成功的据实记录

### 6.1 任务 D 的 4 次失败

| # | 失败 | 精确原因 | 处置 |
|---|---|---|---|
| 1 | 容器立即退出 | `--listener` 不存在，2.6.4 用 **`--listeners`** | 改正 |
| 2 | `--no-tun` + SOCKS5 方案作废 | 宿主无 `CAP_NET_ADMIN`；`--socks5` **不在本卡 feature 集内** | 改用容器化，保持 feature 集不变 |
| 3 | secret 用环境变量传入无效 | **2.0.3 不支持 `ET_*` 环境变量**（实测 `network_name="default"`） | 改用 0600 配置文件 |
| 4 | `easytier-cli` 在 2.0.3 侧不可用 | RPC portal 未启用 → 补 `rpc_portal`；启用后仍报 **RPC schema 不兼容** | ②改用 2.0.3 自身日志取证；④记为管理面缺陷 |

### 6.2 成功的关键路径

- 源码：crates.io 官方 crate（任务 A 已证明官方性）
- 工具链：宿主 Linux 目标无交叉编译复杂度，**一次编译通过**
- 镜像复用：`dsc-et:2.6.4` 是 Debian 12 + glibc，动态链接的 2.0.3 产物可直接挂载运行，**无需新拉基础镜像**
- 配置 schema：由 **easytier 自 dumps 的 TOML** 确认（`network_name`/`network_secret` 在 `[network_identity]` 下），未靠猜

### 6.3 放弃的方案与原因

| 方案 | 放弃原因 |
|---|---|
| P5（索取 2.6.4 离线源码） | **不再需要** —— 2.0.3 已证实可互通 |
| 硬加 `socks5` feature | 会使 Linux 侧与 Android 侧 feature 集不一致 |
| 宿主进程 `--no-tun` | 宿主无 `CAP_NET_ADMIN`，且无法实现双向 ICMP |
| 用官方 EasyTier APK | 卡片明令 |
| `adb reverse` | 卡片明令 |

---

## 7. 未做的部分与原因

| # | 未做 | 原因 |
|---|---|---|
| 1 | **Android 侧任何验证** | 本卡明确「不涉及 Android / VpnService / 真机」 |
| 2 | **Android `.so` 与 Linux 二进制的行为一致性** | 本卡只证明 Linux 侧互通。同源同 feature 集，但**平台不同**，不能推断 `.so` 行为一致 —— 需 Phase 2b |
| 3 | 虚拟 IP 由 `node_id` 派生 | 两版本 node_id 独立生成，启动前无法预知；本卡判据是「能否互通」，不要求派生一致。**已在拓扑脚本与报告中标注该偏离** |
| 4 | 管理面（RPC）互通 | 2.0.3 的 RPC schema 与 2.6.4 的 CLI 不兼容（§5.3），属上游版本差异；修它需要改上游，超出本卡授权 |
| 5 | `easytier-cli` 观测 2.0.3 节点 | 同上 |
| 6 | 修复上游 `ring`/`parking_lot` feature 门控缺陷 | 记录并反馈，不擅自改上游（Phase 1 §5.1 第 4 条） |
| 7 | 任何门禁规则 / 冻结面改动 | 未发现需改的门禁缺口 |
| 8 | 4+ 节点、跨宿主机、NAT 穿透 | 卡片非目标 |

---

## 8. 下一步建议（2a 通过 → 2b）

### 8.1 结论先行：Phase 2b 无需等待 P5

**R1（协议互通性，高风险）已消解。** 可以直接进入 2b，
**不必**索取 2.6.4 离线源码包。

### 8.2 2b 的具体建议

| # | 事项 | 说明 |
|---|---|---|
| 1 | 在 2.0.3 源码中加 JNI 入口层（`extern "C"`） | `launcher_start` / `set_tun_fd` / `stop`；复用已验证的 feature 集与 cdylib 配置 |
| 2 | 实现 `DscVpnService : VpnService` | `establish()` 取得 tun fd → `dup` → JNI 交给 native；无需改 easytier（Phase 1 §3.1 已证 `create_dev_for_android(raw_fd)` 存在） |
| 3 | **虚拟 IP 单一真源** | `VirtualIpDeriver.derive(node_id)`（走 `//core-session`），同一值**同时**喂给 `VpnService.addAddress` 与 easytier 配置 |
| 4 | 真机验证四项 | 地址一致性、双向 ping、`peer list`、脱敏 logcat |
| 5 | **预留管理面限制** | `easytier-cli` 观测 Android 侧节点会遇到与本卡相同的 RPC schema 问题，需预备替代观测手段（读 logcat） |
| 6 | 记录 EasyTier peer id ≠ 我们的 node_id | 本卡已观察到 peer id 为十进制整数（如 `2200866659`），而我们的 node_id 形如 `dsn:...` —— **映射层留给 2b 或下一张卡** |

### 8.3 建议向上游反馈的两件事

1. **feature 门控缺陷**：`src/tunnel/mod.rs:20` `pub mod ring;` 无 `#[cfg]`，
   而 `ring.rs:32` 依赖 optional 的 `parking_lot` ⇒ `--no-default-features` 永远构建失败。
2. **Android 支持未在 README 中如实反映**：第 25 行称支持 Android，
   第 223 行又称 Android 不支持；而源码里 `create_dev_for_android` 是真实实现
   （需要外部传入 fd，不像桌面端开箱即用）。

---

## 9. 诚实性声明

- **未伪造任何结论**：任务 D 四项判据全部有实测输出
- **未笼统写「2.0.3 与 2.6.4 互通」**：报告开头与全文均标注 feature 集，且说明 2.6.4 侧**不可考**
- **未掩盖管理面缺陷**：`Invalid method index: 7` 明确记录为已知缺陷
- **未走 P5**：2.0.3 已证实可互通，不需要 2.6.4 源码
- **验证入库用 `git ls-files` 不用 `ls`**：§4.1 为逐条列举输出
- **未新增门禁规则、未修改任何冻结面**（GATE-12 覆盖范围未触碰）
- **未使用 root / `--privileged`**：容器仅 `--cap-add=NET_ADMIN`（沿用 001Q 做法，已在 Phase 1 §2.2 声明偏离）
- **未使用官方 APK、未使用 `adb reverse`、未使用第三方镜像取源码**
- **secret 零泄漏**：逐份比对 network_secret；仅存于 0600 仓库外文件，不上命令行
- **未改动 `minimal-3node/`**：独立 `dsc-mixed` 网络名与 secret，幂等测试后确认无残留、无互相干扰
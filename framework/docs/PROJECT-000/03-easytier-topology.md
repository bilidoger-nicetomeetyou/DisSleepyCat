# EasyTier 多设备测试拓扑与网络参数冻结清单

> 依据 ADR-004（F-10/F-11 冻结面）。参数值唯一权威来源：
> ```
> network/easytier/easytier.frozen.params.yaml
> ```
> 本文只描述拓扑与验证方法，不重复参数值（避免两处漂移）。

---

## 1. 参数冻结清单（摘要 + 权威位置）

| 键 | 冻结值 | 变更 |
|---|---|---|
| `network.backend` | `easytier`（唯一） | 需 `FROZEN-CHANGE` |
| `network.virtual_ipv4_cidr` | `10.144.144.0/24` | 需 `FROZEN-CHANGE` + ARCH 双签 |
| `network.virtual_ipv4_range` | `.2 - .254`（`.1` 保留） | 同上 |
| `network.mtls.required` | `true` | 禁止修改 |
| `network.tunnel.encryption` | 强制（传输层 + 应用层 AEAD 双层） | 禁止修改 |
| `network.nat.traversal` | hole punching + 内部 relay 兜底 | 禁止关闭 |
| `network.relay.allowed_cidr` | `10.144.144.0/24`（仅网内中继） | 禁止修改 |
| `network.exit_node` | **禁止启用** | 禁止修改 |
| `network.subnet_proxy` | **禁止启用** | 禁止修改 |
| `network.secret.mode` | `per-deployment` | 禁止修改 |
| `network.secret.min_entropy_bytes` | `32` | 禁止下调 |
| `network.secret.default_allowed` | `false` | 禁止修改 |
| `network.mtu` | `1380` | 需 `FROZEN-CHANGE` |
| `network.hostname_pattern` | `dsc-<node_id 前 8 位>` | 可扩展 |
| `network.keepalive` | 见冻结文件 | 需 `FROZEN-CHANGE` |

---

## 2. 拓扑 T1：三设备最小可用（必测基线）

```
                     公网 / 家庭宽带 / 4G-5G
        ┌───────────────────────────────────────────────┐
        │            （仅有 EasyTier 加密隧道）            │
        └───────────────────────────────────────────────┘
             │                    │                    │
      ┌──────┴──────┐      ┌──────┴──────┐      ┌──────┴──────┐
      │  Phone A    │      │  Phone B    │      │  Node C     │
      │ .11         │      │ .12         │      │ .13         │
      │ Android 前端│      │ Android 前端│      │ 家庭常驻节点 │
      │ + 节点能力  │      │ + 节点能力  │      │ (无摄像头)   │
      │ NAT: 家用   │      │ NAT: 对称   │      │ NAT: 无      │
      └─────────────┘      └─────────────┘      └─────────────┘
```

**验证目标**

| # | 检查项 | 期望 |
|---|---|---|
| T1-1 | 三节点虚拟 IP 均落在 `.2-.254`，无重复 | pass |
| T1-2 | 两两之间存在 mTLS 通道（3 条 peer 关系） | pass |
| T1-3 | Phone B（对称 NAT）在打洞失败时经**网内** relay 通信 | pass，relay 端点 IP 在 `10.144.144.0/24` |
| T1-4 | 无任何 exit node / 子网代理路由（路由表检查） | pass |
| T1-5 | 抓包：节点间流量无可读明文（隧道外） | pass |
| T1-6 | `Handshake.channel_binding` 在两端一致且每次不同 | pass |
| T1-7 | 断开 Node C 后 A/B 仍可识别（账本副本仍可用） | pass |
| T1-8 | 三节点同时断网后恢复，账本 `merkle_root` 收敛一致 | pass |

---

## 3. 拓扑 T2：四设备 + 异构 NAT（对抗场景）

```
      ┌──────────┐        ┌──────────┐        ┌──────────┐
      │ Phone A  │        │ Phone B  │        │ Phone D  │
      │ .11      │        │ .12      │        │ .14      │
      │ 全 Cone  │        │ 对称 NAT │        │ 运营商级  │
      │ Wi-Fi    │        │ 4G       │        │ CGNAT     │
      └────┬─────┘        └────┬─────┘        └────┬─────┘
           │                   │                   │
           │            ┌──────┴──────┐            │
           │            │  Node C     │            │
           │            │ .13         │            │
           │            └──────┬──────┘            │
           │                   │                   │
           └───────────────────┴───────────────────┘
                        Node E（笔记本/家庭常驻，可选）
                              .15（无 StrongBox → 软件密钥标记）
```

**为什么需要 Node E**：必须覆盖"无 StrongBox 设备的降级路径"（ADR-005 5.1.4 / R-03）。Node E 的 `ResourceProfile.has_strongbox = false`，其 capability 广告必须带降级标记，且**不得**被选为账户级签名持有者。

**验证目标**

| # | 检查项 | 期望 |
|---|---|---|
| T2-1 | CGNAT 节点（.14）能入网（打洞或 relay） | pass |
| T2-2 | 无 StrongBox 节点 capability 带 `verified=false` / 降级标记 | pass |
| T2-3 | 账户级签名未被分配到无 StrongBox 节点 | pass |
| T2-4 | 任一节点离线，其余节点仍能完成 L0/L1 功能 | pass |
| T2-5 | 节点能力所有权在分区恢复后**无双写** | pass（first-witness 胜出） |
| T2-6 | 虚拟 IP 冲突时该节点拒绝上线并以非模态状态提示 | pass |

---

## 4. 拓扑 T3：secret 轮换（网络运维，不得影响账户）

```
   Step 1: 生成 per-deployment secret v2（≥32B CSPRNG，离线分发）
   Step 2: 逐节点更新 secret（滚动：先叶子节点，后 Node C）
   Step 3: 验证账本在轮换期间保持可达（账户不受影响）
   Step 4: 作废 v1 secret，验证旧 secret 无法入网
```

| # | 检查项 | 期望 |
|---|---|---|
| T3-1 | 轮换期间无账户不可用、无 `AccountState` 退化 | pass |
| T3-2 | 旧 secret 无法建立任何 peer 关系 | pass |
| T3-3 | secret 不出现在日志、崩溃报告、`--help`、配置快照 | pass |
| T3-4 | secret 与部署绑定：另一部署的 secret 无法入本部署 | pass |

---

## 5. secret 管理规范（强制）

```
生成:  csprng(32 bytes) → base64            # 每次部署独立生成
存放:  受控介质 / 带外输入                    # 不进仓库、不进 CI 默认值
分发:  首节点安装时人工输入                   # 禁止命令行参数（会进 shell history）
禁止:
  - 使用 EasyTier 默认/示例 secret
  - 使用跨部署共享 secret
  - 出现在 README、截图、录屏、日志、崩溃栈、单元测试常量
  - 为了"测试方便"降级为默认值
测试:
  - CI 必须使用 CI 专用 secret（运行时注入）
  - 若 CI 无 secret → 该网络相关测试 skip 并明确标注（不得用默认值"跑通"）
```

> **GATE-04 无豁免**：扫描命中任何默认 secret 模式即 fail，包括测试代码与文档示例。

---

## 6. 网络参数一致性检查点

| 检查点 | 何时 | 方法 |
|---|---|---|
| 生成配置 vs 冻结文件 | CI 每次构建 | `gate-network-params.sh` 逐键比对 |
| 路由表无 exit node | T1/T2 验收 | `ip route` / EasyTier 状态检查 |
| relay 端点在网段内 | T1/T2 验收 | peer 表检查 |
| mTLS 强制 | T1/T2 验收 | 尝试明文端口连接应失败 |
| 无 `network-secret` 默认值 | 每次 CI | `gate-no-default-secret.sh` |

---

## 7. 与任务卡的关系

| 任务卡 | 负责范围 |
|---|---|
| PROJECT-003 | mTLS 通道 + 设备身份 + secret 注入路径 |
| PROJECT-004 | EasyTier 部署、拓扑搭建、冻结参数落地、轮换演练 |
| PROJECT-015 | 端到端干跑中的网络故障注入 |
| PROJECT-016 | 把本节所有检查点接入 CI 门禁 |
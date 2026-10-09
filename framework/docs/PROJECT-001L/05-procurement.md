# PROJECT-001L / 05 —— 设备采购需求（R-36 / R-38）

> 交付物：E（E1–E4）
> 日期：2026-10-09
> 用途：把「还缺什么硬件」写成可执行的采购单，而不是报告里的一句待办。

---

## 1. E1：需求定义

### 1.1 硬性要求（缺一不可）

| # | 要求 | 为什么必须有 |
|---|---|---|
| H-1 | **Android API ≥ 34** | `preflightFor` 在 `sdkInt < 34` 时**直接短路返回空** → API 34+ 的权限前置与降级分支**物理上不可达**。这是 R-36 闭环的硬条件 |
| H-2 | **StrongBox（StrongBox Keymaster）** | ADR-005 F-01 的 TEE 密钥路径。**没有 StrongBox 只能退到普通 TEE**，而 ADR-005 的可证明性依赖 StrongBox 的独立安全域 |
| H-3 | **bootloader 可解锁** | 验证 attestation 需要能重刷与自定义固件 |
| H-4 | **可获取 Google Play 认证 / 或已 root** | attestation 验证链的一部分；若不可 root 至少要能装 Play 服务 |

### 1.2 数量

| 数量 | 用途 | 解锁 |
|---|---|---|
| **≥1 台** | 本阶段目标：R-36 / R-38 真机闭环 | R-36（API 34 降级分支）、R-38（服务真的启动） |
| **≥4 台** | PROJECT-004 全量实测 | PROJECT-003 attestation / TEE、PROJECT-004 全部实测、PROJECT-016 e2e |

> 现有设备 OnePlus 5T（骁龙 835 / API 29 / **无 StrongBox**）**两台需求都不满足**，
> 只能用于「能装、能跑、不崩溃」这一层的回归验证。

---

## 2. E2：候选机型

> ⚠ 下表为**基于公开规格的初筛**，不是实测结论。
> 「StrongBox 支持情况需查证」的项必须在采购前用
> `adb shell ls /vendor/lib/hw/ | grep -i keymaster` +
> `adb shell getprop | grep -i strongbox` 逐台确认 —— 厂商固件差异很大，
> 公开规格表经常不一致。

| # | 机型 | API / StrongBox | 优点 | 风险 |
|---|---|---|---|---|
| 1 | **Pixel 7 / 7a / 8 / 8a**（Tenso G2 及以后） | ✅ API ≥34<br>✅ StrongBox（Titan M2） | Google 原生，**最贴合 ADR-005**；attestation 文档与工具链最全；bootloader 解锁官方支持 | 价格较高；国内网络下初始设置麻烦 |
| 2 | **三星 Galaxy A54 / A55 / A34**（Exynos 或骁龙） | ⚠️ 需逐台查证 | 保有量大、价格低；Knox 有额外安全域 | **StrongBox 支持情况需查证** —— A 系列部分型号只有普通 Keymaster |
| 3 | **小米 13 / 14 系列**（骁龙 8 Gen 2/3） | ⚠️ 需逐台查证 | 国内保有量大、供货快；SE Android 有独立安全域 | **StrongBox 支持情况需查证**；小米解锁需账号与等待期 |
| — | 一加 12 / OPPO Find X 系列 | ⚠️ 需逐台查证 | 供货快 | **StrongBox 支持情况需查证**； bootloader 解锁政策收紧 |

### 2.1 采购建议

**优先方案：2 台 Pixel + 2 台待查证的国产品牌。**

理由：
- Pixel 满足全部硬性要求且文档最全，作为 attestation 的**基准设备**
- 国产品牌用于覆盖**厂商实现差异** —— R-33（allowBackup 厂商迁移残余面）
  的教训正是「平台声明层面消除的敞口，厂商通道层面仍在」
- 数量 4 台正好覆盖 PROJECT-004 的全量实测需求

### 2.2 收货验收 checklist

```bash
adb devices -l
adb shell getprop ro.build.version.sdk                       # 必须 >= 34
adb shell ls /vendor/lib/hw/ | grep -i keymaster             # StrongBox 条目
adb shell ls /vendor/lib64/hw/ | grep -i keymaster
adb shell getprop | grep -i strongbox
adb shell getprop ro.hardware.keystore                        # strongbox 或 default
adb reboot bootloader && fastboot oem device-info            # 解锁状态
```

任一条不满足即退货 —— **不要先收货再想办法**。
PROJECT-001K 的教训是：一台 API 29 设备跑了整个阶段，
最后才发现它物理上测不了目标行为。

---

## 3. E3：解锁的任务卡

| 任务卡 | 现状 | 被什么阻塞 |
|---|---|---|
| **R-36 真机验证** | OPEN | API 34 分支物理不可达 + 无触发源（PROJECT-002） |
| **R-38 真机验证** | 部分（`checkSelfPermission` 已验证） | 「服务真的启动」需触发源（PROJECT-002） |
| **PROJECT-003 attestation / TEE 密钥** | SKIPPED | **需 StrongBox 设备** |
| **PROJECT-003 凭据轮换** | 部分（无触发器） | 需 TEE + 真实部署 |
| **PROJECT-004 全部实测** | SKIPPED（0 台设备） | 需 ≥4 台 StrongBox + 对称 NAT + CGNAT |
| **PROJECT-016 e2e 全链路** | 未开始 | 需 ≥2 台设备互通（10.144.144.0/24） |
| **R-33 allowBackup 厂商迁移残余面** | OPEN | 需多厂商设备对比实测 |

注意 **PROJECT-016 与 R-36/R-38 的设备需求可以重叠**：
4 台设备既满足全量实测，也能留 1–2 台做日常回归。

---

## 4. E4：与现有资产的关系

| 资产 | 型号 | API | StrongBox | 能做什么 | 不能做什么 |
|---|---|---|---|---|---|
| `d5b395cf` | OnePlus 5T（骁龙 835） | **29** | **无** | 装 APK、运行、不崩溃回归；`checkSelfPermission` 授予/撤销实测 | API 34 权限前置；TEE/StrongBox；全部 attestation |

**结论：现有 1 台设备不足以闭环 R-36/R-38，也不足以启动 PROJECT-003/004/016。**

它仍应保留（作为「装得上、跑得起来」的快速回归机），
但采购计划中必须包含 API ≥34 + StrongBox 的机型。

---

## 5. 采购之外的替代路径（供参考）

| 替代 | 可行性 | 代价 |
|---|---|---|
| 云真机平台（Firebase Test Lab / AWS Device Farm） | ⚠️ 部分 | 通常**不开放 StrongBox 的 attestation 细节**，且国内网络不可用 |
| 用模拟器替代 | ❌ **已否决** | 约束 28 明文禁止；且模拟器**没有** StrongBox |
| 用 openssl TPM 模拟器验证算法逻辑 | ⚠️ 部分 | 能验证编码正确性，**不能**验证平台 attestation 链 |

**结论：StrongBox 依赖的部分没有替代路径，必须买真机。**

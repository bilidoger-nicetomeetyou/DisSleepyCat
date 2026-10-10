package com.example.dissleepycat.frontend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * PROJECT-003B：身份降级决策的决策表测试。
 *
 * ## 为什么必须逐条锁定
 *
 * `degraded` 与 `maySignAccountLevel` 的取值一旦被「顺手改成 true」，
 * 后果不是崩溃而是**静默的权限提升**：一个拿不出硬件根的节点
 * 获得了账户级签名资格，而那正是 ADR-005 §5.1.4 明令禁止的。
 * 没有任何运行时异常会提示这件事，所以只能靠测试钉住。
 *
 * ## 与服务端的一致性
 *
 * 服务端 `core-session` 的 `DeviceIdentity.maySignAccountLevel = hasTee`。
 * 本端在 `KEYSTORE_UNVERIFIED` 上给 `false`、在 `STRONGBOX` 上给 `true`，
 * 与「`hasTee` 只在**已核验**时为真」同构。
 * 两端的**取值**由各自测试锁定；**派生算法**（`deriveNodeId`）
 * 是同一份代码（androidApp 依赖 core-session），不存在第二实现。
 */
class IdentityPolicyTest {

    // --- 决策表：三个等级逐条钉住 ---

    @Test
    fun softwareFallbackIsDegradedAndCannotSign() {
        val d = IdentityPolicy.decide(IdentityAssurance.SOFTWARE_FALLBACK)
        assertTrue(d.degraded, "软件密钥必须降级")
        assertFalse(d.maySignAccountLevel, "软件密钥不得担任账户级签名者（ADR-005 §5.1.4）")
    }

    @Test
    fun keystoreUnverifiedIsDegradedAndCannotSign() {
        val d = IdentityPolicy.decide(IdentityAssurance.KEYSTORE_UNVERIFIED)
        assertTrue(d.degraded, "无法核验安全级别 => 必须降级")
        assertFalse(
            d.maySignAccountLevel,
            "API 29 拿不到 KeyInfo.getSecurityLevel，按未核验处理即不得签署",
        )
    }

    @Test
    fun strongboxIsNotDegradedAndCanSign() {
        val d = IdentityPolicy.decide(IdentityAssurance.STRONGBOX)
        assertFalse(d.degraded, "已核验 StrongBox 不算降级")
        assertTrue(d.maySignAccountLevel, "已核验 StrongBox 可担任账户级签名者")
    }

    // --- 本命令的硬性要求：degraded = !hasStrongBox ---

    @Test
    fun degradedIsExactlyNotStrongbox() {
        for (a in IdentityAssurance.entries) {
            assertEquals(
                a != IdentityAssurance.STRONGBOX,
                IdentityPolicy.isDegraded(a),
                "$a 的 degraded 必须等价于「非 StrongBox」",
            )
        }
    }

    @Test
    fun degradedIsTrueForEveryNonStrongboxLevel() {
        // OnePlus 5T（API 29）落在这一侧：两种非 StrongBox 等级都必须 true。
        assertTrue(IdentityPolicy.isDegraded(IdentityAssurance.SOFTWARE_FALLBACK))
        assertTrue(IdentityPolicy.isDegraded(IdentityAssurance.KEYSTORE_UNVERIFIED))
    }

    @Test
    fun maySignAccountLevelImpliesNotDegraded() {
        // 不变式：可签署 => 未降级。反向不成立（未降级 == 可签署，
        // 在只有三档的情况下恰好等价，但写成单向不变式更稳：
        // 将来加入「未降级但不可签署」的等级时不会被误判为 bug）。
        for (a in IdentityAssurance.entries) {
            val d = IdentityPolicy.decide(a)
            if (d.maySignAccountLevel) {
                assertFalse(d.degraded, "$a 可签署却标记降级，自相矛盾")
            }
        }
    }

    // --- 便捷入口必须与决策表完全一致（防止有人只改其中一处）---

    @Test
    fun convenienceEntrypointsAgreeWithDecide() {
        for (a in IdentityAssurance.entries) {
            val d = IdentityPolicy.decide(a)
            assertEquals(d.degraded, IdentityPolicy.isDegraded(a), "isDegraded 与 decide 不一致：$a")
            assertEquals(
                d.degraded,
                IdentityPolicy.capabilityDegraded(a),
                "capabilityDegraded 与 decide 不一致：$a",
            )
        }
    }

    // --- rationale 必须是**非空且可审计**的依据，不是占位符 ---

    @Test
    fun rationaleIsNeverBlank() {
        for (a in IdentityAssurance.entries) {
            val r = IdentityPolicy.decide(a).rationale
            assertTrue(r.isNotBlank(), "$a 的 rationale 为空 —— 降级将无从审计")
            assertTrue(r.length > 10, "$a 的 rationale 过短，疑似占位符：'$r'")
        }
    }

    // --- 逐字面量锁定「今天 API 29 的答案」---

    @Test
    fun api29DeviceGetsDegradedAndNoAccountSigning() {
        // PROJECT-003B 真机目标：OnePlus 5T / API 29 / 无 StrongBox。
        // 这条断言是本阶段 A6 真机验证的**预期值**，
        // 跑真机时若日志与此不符，说明接线错了而不是「设备不一样」。
        val d = IdentityPolicy.decide(IdentityAssurance.KEYSTORE_UNVERIFIED)
        assertTrue(d.degraded, "API 29 设备必须标记降级")
        assertFalse(d.maySignAccountLevel, "API 29 设备不得担任账户级签名者")
    }

    /**
     * 「降级节点仍然是对等节点」这条不变式**不在本类测试**。
     *
     * 会话建立不需要账户级签名资格，只需要「有可寻址的 `node_id`」。
     * 那条不变式属于 `AndroidIdentityProvider`（它必须为**每一个**等级
     * 都产出非空 `node_id`），由 PROJECT-003B 的真机验证覆盖。
     *
     * 刻意不在这里写形如 `assertTrue(a in IdentityAssurance.entries)`
     * 的测试 —— 那恒为真，是**空守卫**：本项目已经为
     * 「守卫看起来写对了但实际什么都拦不住」付过三次代价
     * （001M AH7 两版、001N AH9、001O 的 M4/M5/M7）。
     */
}

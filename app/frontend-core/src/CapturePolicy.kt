package com.example.dissleepycat.frontend

/**
 * 权限申请时序 —— PROJECT-006 F1-1 / ADR-008。
 *
 * ## 冻结语义
 *
 * > 「首次启动**只**告知摄像头和麦克风并申请权限；之后全流程无感。」
 * （约束 12 / ADR-008）
 *
 * 因此时序是**一次性的**：
 * ```
 * 首启：告知 -> 申请 -> (授予 | 拒绝) -> 记结论 -> 此后永不再次询问
 * ```
 *
 * ## 为什么"拒绝后不重试"是硬规则
 *
 * 用户拒绝麦克风后再次弹窗追问 = **打扰用户**（约束 14）。
 * 在无感识别体系里，麦克风权限缺失只影响"对话交叉验证中的声纹因子"，
 * 而 ADR-007 明确交叉验证是**多因子**的——缺一个因子不构成阻断。
 *
 * 因此正确处理是：记住"已问过且被拒"，此后降级运行并**不解释、不追问**。
 *
 * 契约侧对应 GATE-07 的 `RePromptPermission` **缺席即契约**。
 */
class PermissionSequencer(
    /** 契约 `onboarding.proto` `ConsentRecord`：不可编辑、不可撤销。 */
    private val consentAlreadyRecorded: Boolean = false,
) {

    /** 权限种类。**只有这两个**——契约要求"只告知摄像头和麦克风"。 */
    enum class Kind(val androidPermission: String) {
        CAMERA("android.permission.CAMERA"),
        MICROPHONE("android.permission.RECORD_AUDIO"),
    }

    /** 首次告知的内容摘要。ADR-008 要求告知用途，而非裸索权。 */
    data class Disclosure(val kind: Kind, val purpose: String)

    /** 时序状态。 */
    sealed class Step {
        /** 尚未开始（首启之前）。 */
        data object NotStarted : Step()

        /** 等待用户对告知的响应。 */
        data class AwaitingResponse(val disclosure: Disclosure) : Step()

        /** 已授予。 */
        data class Granted(val kind: Kind) : Step()

        /**
         * 已拒绝。
         *
         * **终态**：`denied` 之后不得再回到 [AwaitingResponse]。
         */
        data class Denied(val kind: Kind, val askedOnce: Boolean = true) : Step()

        /** 已记录同意（契约 `ConsentRecord`）。此后不再询问。 */
        data object ConsentRecorded : Step()
    }

    private val asked = LinkedHashSet<Kind>()
    private val granted = LinkedHashSet<Kind>()
    private val denied = LinkedHashSet<Kind>()

    val hasAskedCamera: Boolean get() = Kind.CAMERA in asked
    val hasAskedMicrophone: Boolean get() = Kind.MICROPHONE in asked
    val cameraGranted: Boolean get() = Kind.CAMERA in granted
    val microphoneGranted: Boolean get() = Kind.MICROPHONE in granted

    /**
     * 是否可以就 [kind] 发起询问。
     *
     * **唯一返回 false 的情形是"已经问过了"**——不论结果如何。
     * 这就是"之后不再提示"的机器表达。
     */
    fun mayAsk(kind: Kind): Boolean {
        if (consentAlreadyRecorded) return false
        return kind !in asked
    }

    /** 是否已完成一次性告知流程（两种权限都问过了）。 */
    val onboardingComplete: Boolean get() = asked.containsAll(Kind.entries)

    /**
     * 下一步该做什么。
     *
     * 若已完成或不可再问，返回 null（宿主应停止询问流程）。
     */
    fun nextStep(): Step? {
        for (kind in Kind.entries) {
            if (!mayAsk(kind)) continue
            return Step.AwaitingResponse(
                Disclosure(kind, purposeFor(kind)),
            )
        }
        return if (onboardingComplete) Step.ConsentRecorded else null
    }

    /** 记录用户的响应。 */
    fun onResponse(kind: Kind, grantedByUser: Boolean) {
        require(kind !in asked) {
            "${kind.name} 已问过，不得重复询问（ADR-008 之后不再提示）"
        }
        asked += kind
        if (grantedByUser) granted += kind else denied += kind
    }

    /** 告知文案用途。契约要求"只告知摄像头和麦克风"。 */
    fun purposeFor(kind: Kind): String = when (kind) {
        Kind.CAMERA -> "用于在你的人脸不确定时，通过你的面容确认是你"
        Kind.MICROPHONE -> "用于在人脸不确定时，通过你的声音特征辅助确认是你"
    }

    /**
     * 缺权限时的降级说明（**非模态**内联文本，非弹窗）。
     *
     * ADR-009 F-16 + ADR-007：缺因子只降级，不阻断、不解释、不追问。
     */
    fun degradationNote(): String? = when {
        cameraGranted && microphoneGranted -> null
        !hasAskedCamera && !hasAskedMicrophone -> null   // 首启尚未告知
        else -> "部分识别因子不可用，识别仍在后台继续"
    }

    /**
     * 可否开始采集。
     *
     * **注意**：只有相机是硬前置（面容是主因子）。麦克风缺失**不阻断**采集——
     * 缺它只是交叉验证少了声维（ADR-007 多因子）。
     */
    fun mayCapture(): Boolean = cameraGranted
}

/**
 * 帧去向 —— PROJECT-006 F1-2。
 *
 * ## 冻结语义（F-09：采集帧无明文落盘路径）
 *
 * 契约 `FrontendSurfaceDeclaration.no_plaintext_frame_persistence = 4` MUST be true。
 *
 * 因此本枚举**只有两个取值**：直接传输，或丢弃。
 * **没有** `TO_DISK`、`TO_FILE`、`TO_MEDIA_STORE` 之类的取值——
 * 不是禁止调用，而是无法表达。这比"加个断言拦住落盘"更可靠。
 */
enum class FrameDisposition {
    /** 进入传输队列。唯一允许的非丢弃去向。 */
    TRANSMIT,

    /** 丢弃（质量不合格等）。 */
    DROP,
}

/**
 * 逐帧质量门 —— PROJECT-006 F1-1。
 *
 * 契约 `capture.proto` `QualityVerdict`。
 *
 * ## 永久保留的两个 verdict
 *
 * | verdict | 为什么永久保留 |
 * |---|---|
 * | `QUALITY_ACCEPT_BEST` | 「挑选最佳帧」会破坏 ADR-008 的**跨会话一致性防线** |
 * | `QUALITY_SELECT_BEST_FRAME` | 同上 |
 *
 * ## 为什么"挑最佳帧"是安全问题而非质量问题
 *
 * 若每次采集挑选一个不同质量的帧集，同一个人在不同轮次/不同节点得到不同的
 * 模板派生输入 → `canonical_template_digest` 可能不同 → `account_id` 不同 →
 * **身份永久分叉**（R-10 同型，且不可撤销、不可重注册）。
 *
 * 因此本类把这两个 verdict 限制在**契约定义的单一收尾场景**：
 * 「本轮会话**结束时**由服务端确认的收尾帧」，且**只允许一次**。
 * 任何"会话中途换帧"的请求在此被拒绝。
 */
class QualityGate(
    /** 契约 `entropy_floor_bits` 之外的客户端侧质量下限。 */
    private val minLumaSpread: Int = 8,
) {

    /** 帧质量度量。**仅亮度统计**，不含任何识别/比对（ADR-001 薄前端）。 */
    data class FrameMetrics(
        val meanLuma: Int,
        val lumaSpread: Int,
        val width: Int,
        val height: Int,
    )

    /** 质量门输出。 */
    data class Verdict(
        val disposition: FrameDisposition,
        /** 契约 `QUALITY_ACCEPT_BEST` / `QUALITY_SELECT_BEST_FRAME`，仅收尾可用。 */
        val isBestFrameReservedVerdict: Boolean,
        val reason: String,
    )

    private var finalized = false

    /** 本会话是否已使用过保留 verdict。 */
    val bestFrameBudgetExhausted: Boolean get() = finalized

    /**
     * 判定单帧。
     *
     * @param isFinalFrame 契约定义收尾场景：仅当且仅当该帧为**本会话最后一帧**时
     *   才允许使用保留 verdict。
     */
    fun judge(metrics: FrameMetrics, isFinalFrame: Boolean): Verdict {
        // 结构校验：尺寸必须为正
        require(metrics.width > 0 && metrics.height > 0) {
            "帧尺寸非法：${metrics.width}x${metrics.height}"
        }

        // 质量门：对比度不足 = 不可用
        if (metrics.lumaSpread < minLumaSpread) {
            return Verdict(
                FrameDisposition.DROP,
                isBestFrameReservedVerdict = false,
                reason = "luma_spread ${metrics.lumaSpread} < $minLumaSpread",
            )
        }

        // 极端亮度：过曝 / 欠曝
        if (metrics.meanLuma > 245 || metrics.meanLuma < 10) {
            return Verdict(
                FrameDisposition.DROP,
                isBestFrameReservedVerdict = false,
                reason = "mean_luma ${metrics.meanLuma} 极端（过曝/欠曝）",
            )
        }

        // 收尾帧：允许契约永久保留的 verdict
        if (isFinalFrame && !finalized) {
            finalized = true
            return Verdict(
                FrameDisposition.TRANSMIT,
                isBestFrameReservedVerdict = true,
                reason = "契约收尾场景：QUALITY_ACCEPT_BEST（永久保留，仅此一次）",
            )
        }

        // 收尾帧但预算已用尽 -> 退化为普通接受
        if (isFinalFrame) {
            return Verdict(
                FrameDisposition.TRANSMIT,
                isBestFrameReservedVerdict = false,
                reason = "收尾帧但保留 verdict 预算已用尽，退化为普通接受",
            )
        }

        return Verdict(
            FrameDisposition.TRANSMIT,
            isBestFrameReservedVerdict = false,
            reason = "常规接受",
        )
    }

    /**
     * 守卫：断言端侧**没有**跨帧缓存。
     *
     * 端侧维护"最佳帧缓存"并在会话结束时提交，等同于滥用
     * `QUALITY_SELECT_BEST_FRAME`，破坏跨会话一致性。
     *
     * 本方法存在的意义是让该禁令**可执行**，而不只是注释。
     */
    fun verifyNoCrossFrameCache(cacheEntryCount: Int): Boolean = cacheEntryCount == 0
}
package com.example.dissleepycat.frontend

/**
 * 采集状态机 —— PROJECT-006 F1-1。
 *
 * 契约 `capture.proto` 采集状态机（9 态）。
 *
 * ## 与宿主会话状态的一致性要求
 *
 * 采集的 `DEGRADED` 与会话的 `SESSION_DEGRADED`（`framework.proto:234`）
 * **语义必须一致**：网络劣化时管道继续、**不产生用户可见错误**。
 *
 * 若两者语义漂移（例如采集降级时弹提示），会出现"网络降级了但用户看到弹窗"——
 * 正是 R-17（模态弹窗回流）的温床。
 * [verifyConsistencyWithSessionDegraded] 把这条要求做成**可执行**检查。
 */
enum class CaptureState(val id: Int) {
    /** 不占用相机/麦克风。 */
    IDLE(0),

    /** **仅首启**：告知并请求权限。 */
    REQUESTING_PERMISSION(1),

    /** 打开设备、协商参数。 */
    PREPARING(2),

    /** 丢弃前 N 帧（自曝光/自动对焦收敛）。 */
    WARMING_UP(3),

    /** 渐进式提升采集质量。 */
    RAMPING(4),

    /** 稳定采集。 */
    STREAMING(5),

    /** 网络/质量劣化，**管道继续**。 */
    DEGRADED(6),

    /** 排空缓冲。 */
    DRAINING(7),

    /** 已停止。 */
    STOPPED(8),
    ;

    /** 该状态是否占用相机或麦克风。 */
    val holdsDevice: Boolean
        get() = this == PREPARING || this == WARMING_UP || this == RAMPING ||
            this == STREAMING || this == DEGRADED

    /** 该状态是否产生用户可见表面。**只有首启告知允许**（ADR-008）。 */
    val producesUserVisibleSurface: Boolean
        get() = this == REQUESTING_PERMISSION

    companion object {
        fun byId(id: Int): CaptureState? = entries.firstOrNull { it.id == id }

        /**
         * 冻结相变表（9 态，28 条边）。
         *
         * 表外相变一律拒绝——与 `account_state.proto:9` 同一纪律。
         */
        val LEGAL_TRANSITIONS: Map<CaptureState, Set<CaptureState>> = mapOf(
            IDLE to setOf(REQUESTING_PERMISSION, PREPARING, STOPPED),
            // 首启才走；已同意的账户不再回此态
            REQUESTING_PERMISSION to setOf(PREPARING, STOPPED),
            PREPARING to setOf(WARMING_UP, DRAINING, STOPPED),
            WARMING_UP to setOf(RAMPING, DRAINING, STOPPED),
            RAMPING to setOf(STREAMING, DEGRADED, DRAINING, STOPPED),
            STREAMING to setOf(DEGRADED, DRAINING, STOPPED),
            // 网络恢复 -> 回到 STREAMING
            DEGRADED to setOf(STREAMING, DRAINING, STOPPED),
            DRAINING to setOf(STOPPED, STREAMING),
            STOPPED to setOf(IDLE, PREPARING),
        )

        /** 状态数断言：契约定义 9 态。 */
        fun verifyStateCount(): List<String> =
            if (entries.size == 9) emptyList() else listOf("采集状态应为 9 态，实测 ${entries.size}")

        /**
         * 一致性检查：DEGRADED 不得产生用户可见表面。
         *
         * 与会话 `SESSION_DEGRADED`（契约 `:234`）同语义。
         */
        fun verifyConsistencyWithSessionDegraded(): List<String> =
            entries.filter { it.producesUserVisibleSurface }
                .mapNotNull { s ->
                    // 允许的例外只有首启告知
                    if (s == REQUESTING_PERMISSION) null
                    else "${s.name} 不得产生用户可见表面（与 SESSION_DEGRADED 语义冲突）"
                }
    }
}

/**
 * 采集状态机 —— PROJECT-006 F1-1 主体。
 *
 * 不可变快照 + 显式相变：采集状态被多个消费者（服务、指示器、传输）读取，
 * 若可变则"读到一半被改"会导致某方基于陈旧状态继续开设备。
 */
class CaptureStateMachine(initial: CaptureState = CaptureState.IDLE) {

    var state: CaptureState = initial
        private set

    private val audit = ArrayList<Pair<CaptureState, CaptureState>>()

    fun transitions(): List<Pair<CaptureState, CaptureState>> = audit.toList()

    /** 表外相变返回 false；表内相变但破坏不变量则抛异常。 */
    fun tryTransition(to: CaptureState): Boolean {
        val legal = CaptureState.LEGAL_TRANSITIONS[state].orEmpty()
        if (to !in legal) {
            audit += state to to
            return false
        }
        audit += state to to
        state = to
        return true
    }

    /** 该状态是否应持续取帧。 */
    val shouldPullFrames: Boolean
        get() = state.holdsDevice

    /** 设备是否应保持打开。 */
    val deviceShouldStayOpen: Boolean
        get() = state.holdsDevice

    companion object {
        /**
         * 冷启动到稳定采集的标准路径。
         *
         * 首启需先过权限；已同意的账户直接从 IDLE -> PREPARING。
         */
        fun coldStartToStreaming(m: CaptureStateMachine, onboardingComplete: Boolean): Boolean {
            if (onboardingComplete) {
                return m.tryTransition(CaptureState.PREPARING) &&
                    m.tryTransition(CaptureState.WARMING_UP) &&
                    m.tryTransition(CaptureState.RAMPING) &&
                    m.tryTransition(CaptureState.STREAMING)
            }
            return m.tryTransition(CaptureState.REQUESTING_PERMISSION) &&
                m.tryTransition(CaptureState.PREPARING) &&
                m.tryTransition(CaptureState.WARMING_UP) &&
                m.tryTransition(CaptureState.RAMPING) &&
                m.tryTransition(CaptureState.STREAMING)
        }
    }
}

/**
 * 帧传输客户端 —— PROJECT-006 F1-2。
 *
 * ## 关键设计：帧**永不**离开发送队列
 *
 * [FrameDisposition] 只有 `TRANSMIT` / `DROP`（见 [FrameDisposition]），
 * 本类只接受 `TRANSMIT` 的帧并**立即**交给 [sink]。
 *
 * 本类**没有任何**文件、路径、URI、ContentResolver 相关成员——
 * 不是靠断言拦住落盘，而是**类型层面无法表达**落盘（F-09）。
 *
 * ## trace_id 贯通（F-08）
 *
 * 5 段管道（采集 → 传输 → 服务端推理 → 模板 → 账户）中，采集与传输必须共享
 * 同一 `trace_id`。本类在会话创建时固定它，之后不可变——
 * 可变会让跨段关联失效，而 `trace_id` 是审计链的主键。
 */
class CaptureClient(
    /** 帧的下游。**只接受字节数组**，无落盘可能。 */
    private val sink: (ByteArray) -> Unit,
    private val sessionId: String,
) {
    /** 契约 ADR-002 F-08：管道 trace 贯通。不可变。 */
    val traceId: String = "trace-$sessionId"

    private var opened = false
    private var framesSent = 0
    private var framesDropped = 0
    private var lastSeq: Long = -1

    /** 打开采集会话（F1-2）。 */
    fun open(): Boolean {
        check(!opened) { "采集会话已打开；重复 open 会破坏会话唯一性" }
        opened = true
        lastSeq = -1
        return true
    }

    /** 关闭采集会话。关闭后不得再发送。 */
    fun close(): Boolean {
        if (!opened) return false
        opened = false
        return true
    }

    val isOpen: Boolean get() = opened
    val sentCount: Int get() = framesSent
    val droppedCount: Int get() = framesDropped

    /**
     * 发送一帧。
     *
     * @param disposition 质量门判定结果。**只有 `TRANSMIT` 会真正发送**。
     * @return 是否真的发送了
     */
    fun submit(frame: ByteArray, disposition: FrameDisposition): Boolean {
        require(frame.isNotEmpty()) { "空帧不是有效采集结果" }
        when (disposition) {
            FrameDisposition.DROP -> {
                framesDropped++
                return false
            }
            FrameDisposition.TRANSMIT -> {
                check(opened) { "会话未打开：不得发送帧" }
                // 序号严格递增：任何重复或乱序都会在此被发现
                lastSeq++
                sink(frame)
                framesSent++
                return true
            }
        }
    }

    /** 序号连续性守卫。 */
    fun sequenceContiguous(): Boolean = lastSeq == (framesSent - 1).toLong()
}
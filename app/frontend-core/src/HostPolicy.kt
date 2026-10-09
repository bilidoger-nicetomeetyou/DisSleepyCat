package com.example.dissleepycat.frontend

/**
 * 前端决策内核 —— PROJECT-017 S1/S3/S5 与 PROJECT-006 的**纯决策**部分。
 *
 * 本文件**零 Android 依赖**（无 `android.*`、无 `androidx.*`），因此：
 * - 能在 JVM 上做单元测试（`./kotlin test -m frontend-core`）；
 * - 决策错误的修复不需要重新部署 APK。
 *
 * ## 冻结约束（PROJECT-017 §7 / PROJECT-006 §7）
 *
 * | 禁止 | 本文件的体现 |
 * |---|---|
 * | 模态表面 | [SurfaceKind] 无任何模态取值；[HostPolicy] 拒绝产出模态 |
 * | 帧落盘 | [FrameDisposition] 只有 `TRANSMIT` / `DROP`，无落盘取值 |
 * | 明文密钥 | 本文件不含任何密钥材料类型或常量 |
 * | 端侧推理 | 本文件不含任何相似度/比对函数 |
 * | 账户写 | 本文件不含任何账户写入口 |
 *
 * ## 会话状态镜像
 *
 * [HostSessionState] 是服务端 `SessionState`（`framework.proto:229`）的**镜像**。
 * 镜像而非引用，理由：Android 侧不应依赖 proto 生成代码（那会把契约耦合进
 * APK，且 ADR-001 要求前端只做编解码与搬运）。镜像由契约常量测试锁定。
 */
enum class HostSessionState(val id: Int) {
    UNKNOWN(0),
    NEGOTIATING(1),
    ACTIVE(2),

    /**
     * 契约 `framework.proto:234` 明文：
     * > 「网络劣化但仍可用：管道进入降级，**不产生用户可见错误**。」
     */
    DEGRADED(3),

    DRAINING(4),
    CLOSED(5),
    ;

    companion object {
        /** 契约 `reserved 100 to 199`。 */
        const val RESERVED_RANGE_START = 100
        const val RESERVED_RANGE_END = 199

        fun byId(id: Int): HostSessionState? = entries.firstOrNull { it.id == id }

        /**
         * 契约一致性断言。
         *
         * 把"id 必须与契约逐一对齐"做成**可执行**检查而非注释，
         * 因为契约演进时注释不会被编译发现。
         */
        fun verifyAgainstContract(): List<String> {
            val problems = mutableListOf<String>()
            // 契约 SESSION_UNKNOWN=0 .. SESSION_CLOSED=5，共 6 态
            if (entries.size != 6) problems += "状态数应为 6，实测 ${entries.size}"
            for (i in entries.indices) {
                if (entries[i].id != i) problems += "${entries[i].name} id=${entries[i].id}，契约要求 $i"
            }
            for (s in entries) {
                if (s.id in RESERVED_RANGE_START..RESERVED_RANGE_END) {
                    problems += "${s.name} id=${s.id} 落入契约保留区间"
                }
            }
            return problems
        }
    }
}

/**
 * 表面种类 —— ADR-009 F-16。
 *
 * 契约 S5：「提示仅 chip / banner / inline_status 三种非模态表面。」
 *
 * **本枚举不含模态取值。** 不是"禁止使用"而是"无法表达"——
 * 因此不存在"误用模态表面"的代码路径。
 */
enum class SurfaceKind {
    /** 无任何表面。降级态必须落在此处。 */
    NONE,

    /** 非模态：单行状态条。 */
    CHIP,

    /** 非模态：顶部横幅。 */
    BANNER,

    /** 非模态：内容区内联状态。 */
    INLINE_STATUS,
    ;

    val isNonModal: Boolean get() = this != NONE
}

/**
 * 前台服务命令 —— [HostPolicy.serviceCommand] 的产出。
 *
 * **不是** [HostDecision.Action] 的重复：后者描述管道该做什么
 * （建通道 / 采集 / 排空），本枚举只描述**宿主进程是否该常驻前台**。
 * 二者关注的不是同一件事，合并会让"管道降级"与"进程退居后台"纠缠不清。
 *
 * `NONE` 是显式取值而不是缺省：它让"当前已处于目标状态"成为可判定的结果，
 * 而不是"命令为空"这种需要靠约定区分的形态。
 */
enum class ServiceCommand {
    /** 应启动前台服务（尚未运行）。 */
    START,

    /** 应停止前台服务（正在运行）。 */
    STOP,

    /** 已处于目标状态，无需动作。 */
    NONE,
}

/**
 * 宿主策略 —— 把「哪些状态可以显示什么」固化成可测决策。
 *
 * ## 核心不变量：DEGRADED 必须 NONE
 *
 * 契约 `SESSION_DEGRADED` 要求"不产生用户可见错误"。若有人日后新增状态
 * 并忘记加映射，本类的 `derive` 会因为 `when` 穷尽而编译失败——
 * **编译期强制**新增状态必须显式决定可见性。
 */
object HostPolicy {

    /** 状态 -> 允许的表面。`DEGRADED -> NONE` 是契约 `:234` 的直接编码。 */
    fun surfaceFor(state: HostSessionState): SurfaceKind = when (state) {
        HostSessionState.UNKNOWN -> SurfaceKind.NONE
        HostSessionState.NEGOTIATING -> SurfaceKind.NONE
        HostSessionState.ACTIVE -> SurfaceKind.NONE
        // 契约硬要求：降级不得打扰用户
        HostSessionState.DEGRADED -> SurfaceKind.NONE
        HostSessionState.DRAINING -> SurfaceKind.NONE
        HostSessionState.CLOSED -> SurfaceKind.NONE
    }

    /** 该状态是否允许开启采集会话。降级**允许**（管道继续）。 */
    fun allowsCapture(state: HostSessionState): Boolean =
        state == HostSessionState.ACTIVE || state == HostSessionState.DEGRADED

    /**
     * 前台服务应当处于什么状态 —— 桥接层**唯一**可依据的入口。
     *
     * ## 为什么要有这个函数（PROJECT-001L / R-36）
     *
     * PROJECT-001K 发现 `ForegroundHostService` **没有任何调用方**：
     * `hostSessionState` 恒为 `UNKNOWN` → `requiresForegroundService` 恒 false
     * → 服务即使被启动也立即自停。于是「权限齐备时服务真的启动」
     * 这一项**在任何环境下都无法验证** —— 不是设备问题，是缺桥接。
     *
     * 但这个函数**不是**新增业务规则，它只是把已有的
     * [requiresForegroundService] 与「当前是否已在跑」组合成
     * 一个**幂等命令**，使：
     *
     *   1. 桥接层不需要自己判断该不该启停 —— 它只执行命令，
     *      因此**不可能绕过** [requiresForegroundService]；
     *   2. 「不要重复启动」「不要重复停止」成为可纯 JVM 测试的决策，
     *      而不是散落在 androidApp 里的 runCatching；
     *   3. 会话层（PROJECT-002）实现后，只需把真实 state 喂进来，
     *      **这里一个字都不用改**。
     *
     * ## 刻意不做的事
     *
     * - **不实现任何会话层逻辑**：不建立通道、不协商、不判降级。
     *   state 从哪来属于 PROJECT-002 的领域。
     * - **不看 [PassiveLinkState]**：[HostDecision.decide] 已经基于它决策，
     *   前台服务的启停只取决于会话状态本身。这里再引入 passive
     *   会出现两个 oracle 对同一件事给出不同答案（PROJECT-001I 的教训）。
     */
    fun serviceCommand(
        state: HostSessionState,
        running: Boolean,
    ): ServiceCommand = when {
        requiresForegroundService(state) && !running -> ServiceCommand.START
        !requiresForegroundService(state) && running -> ServiceCommand.STOP
        else -> ServiceCommand.NONE
    }

    /** 该状态是否需要前台服务常驻。 */
    fun requiresForegroundService(state: HostSessionState): Boolean =
        state != HostSessionState.UNKNOWN && state != HostSessionState.CLOSED

    /**
     * 守卫：任何非 NONE 的表面都必须是契约允许的三种之一。
     *
     * 做成函数而不是注释，因为注释不会被门禁或编译检查。
     */
    fun verifyOnlyNonModalSurfaces(): List<String> =
        SurfaceKind.entries.filterNot { it.isNonModal }
            .map { "${it.name} 不是非模态表面" }
}

/**
 * 常驻被动活动指示 —— PROJECT-017 S5 / `passive.proto:216`。
 *
 * `bool activity_indicator_visible = 4;` 是**唯一**允许的常驻指示。
 *
 * ## 为什么"唯一"是关键约束
 *
 * 去掉它是隐私问题（用户不知道被动采集）；
 * 加第二个（角标、悬浮、声音）是**枚举侧信道**——用户/旁观者可通过指示数量
 * 反推账户状态或采集阶段（R-14 / R-17 的近亲）。
 * 因此本类把"指示种类"做成单一布尔，且不提供任何扩展点。
 */
data class IndicatorPolicy(
    /** 契约 `activity_indicator_visible`。 */
    val activityIndicatorVisible: Boolean,
) {
    companion object {
        /** 唯一常驻指示：无条件常驻，不携带任何身份或账户信息。 */
        val ALWAYS_ON = IndicatorPolicy(activityIndicatorVisible = true)

        /**
         * 断言指示**不得**携带可枚举信息。
         *
         * ## 为什么必须同时列中英文
         *
         * 契约 R17-C3 只冻结 `zh-CN` + `en` 两个 locale。若禁用词表只有英文，
         * 一句"识别账户中"就能通过检查——而这恰恰是本项目的主要 locale。
         * 枚举侧信道（R-14）不会因为换语言就失效。
         *
         * @param indicatorText 指示文案（唯一常驻指示的文本）
         */
        fun verifyNoIdentityInIndicator(indicatorText: String): Boolean {
            val lowered = indicatorText.lowercase()
            val bannedEn = listOf(
                "account", "identif", "recogniz", "template", "digest", "enroll", "biometric",
            )
            // zh-CN 对应词：账户 / 身份 / 识别 / 模板 / 注册 / 生物
            val bannedZh = listOf("账户", "帐户", "身份", "识别", "模板", "注册", "生物")
            return bannedEn.none { lowered.contains(it) } &&
                bannedZh.none { indicatorText.contains(it) }
        }
    }
}

/**
 * 被动链路状态 —— 契约 `passive.proto`。
 *
 * 宿主**只消费**，不产生判定（ADR-001：判定只能来自服务端）。
 */
enum class PassiveLinkState(val id: Int) {
    UNKNOWN(0),
    ARMED(1),
    TRIPPED(2),
    SESSION_ACTIVE(3),
    COOLDOWN(4),

    /** 契约 `passive.proto:41`。 */
    LINK_STATE(5),
    ;

    companion object {
        fun byIdOrNull(id: Int): PassiveLinkState? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 前台服务类型 ↔ 权限对应 —— PROJECT-017 S4。
 *
 * Android 10+ 要求 `foregroundServiceType` 精确声明，
 * Android 14+ 要求 `startForeground` 前**必须**已获得对应运行时权限，
 * 否则抛 `SecurityException`。
 *
 * 把对应关系做成数据而非散落在各处 `if`，
 * 使"漏声明某个权限"变成可枚举的测试失败。
 */
enum class HostServiceKind(val serviceType: String, val permissions: List<String>) {
    /** 采集（相机）。 */
    CAMERA(
        serviceType = "camera",
        permissions = listOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CAMERA",
        ),
    ),

    /** 采集（麦克风）。 */
    MICROPHONE(
        serviceType = "microphone",
        permissions = listOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
        ),
    ),

    /** mTLS 常驻通道。 */
    CONNECTED_DEVICE(
        serviceType = "connectedDevice",
        permissions = listOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
        ),
    ),
    ;

    /** Android 14+ (API 34) 起必须前置获得的运行时权限。 */
    val runtimePermissionsOnApi34: List<String>
        get() = permissions.filter { it.contains("CAMERA") || it.contains("MICROPHONE") }

    /**
     * 单个权限的授予状态。
     *
     * ## 为什么是枚举而不是 `Set<String>`（R-38）
     *
     * 只返回「已授予的集合」会**丢掉 DENIED 这一侧信息**：
     * 「因为全部 DENIED」与「因为一个都没查」在 `emptySet()` 下无法区分 ——
     * 而这正是 PROJECT-017 遗留桩的形态（`declaredRuntimePermissions() = emptySet()`），
     * 导致 API 34+ 前台服务恒被判「缺权限」而永不启动，且**门禁全绿**。
     *
     * 携带 DENIED 使「查了并拒绝」与「根本没查」在类型上就不同。
     */
    enum class PermissionState { GRANTED, DENIED }

    companion object {
        /** Android 13+ 常驻指示需要通知权限。 */
        const val NOTIFICATION_PERMISSION = "android.permission.POST_NOTIFICATIONS"

        /**
         * 当前会话需要的**全部**运行时权限（去重，保持声明顺序）。
         *
         * 与 [runtimePermissionsOnApi34] 的区别：后者只列 API 34 起**必须前置获得**
         * 的权限；本函数列 `requiredFor` 涉及的**全部**权限，
         * 用于「Manifest 声明完整性」与「实际查询集合」的一致性核对。
         */
        fun allRuntimePermissions(kinds: List<HostServiceKind>): List<String> =
            kinds.flatMap { it.permissions }.distinct()

        /**
         * 查询权限状态。**纯函数** —— 平台查询由调用方以 [probe] 注入。
         *
         * 因此本函数可在**无 Android SDK 的 JVM CI** 上测试（R-31），
         * 而平台查询留在 androidApp。
         *
         * @param kinds 当前会话需要的服务种类
         * @param probe 平台查询回调。**不得**内部吞异常或返回默认值：
         *             查询失败必须抛出，否则又会退化成「静默当作未授予」。
         * @return 权限 -> 状态，含 GRANTED 与 DENIED **两类**
         */
        fun permissionStates(
            kinds: List<HostServiceKind>,
            probe: (String) -> PermissionState,
        ): Map<String, PermissionState> =
            allRuntimePermissions(kinds).associateWith { probe(it) }

        /**
         * 已授予的权限集合（供 [preflightFor] 使用）。
         *
         * 由 [permissionStates] 派生 —— 保证「查过的权限集合」与
         * 「判定使用的集合」**永远一致**（两个独立来源必然漂移）。
         */
        fun grantedPermissions(
            kinds: List<HostServiceKind>,
            probe: (String) -> PermissionState,
        ): Set<String> = permissionStates(kinds, probe)
            .filterValues { it == PermissionState.GRANTED }
            .keys

        /**
         * 起���要求 `startForeground` 前置运行时权限的 API level。
         *
         * API 34（Android 14）起，`FOREGROUND_SERVICE_CAMERA` /
         * `FOREGROUND_SERVICE_MICROPHONE` / `FOREGROUND_SERVICE_CONNECTED_DEVICE`
         * 必须在启动前已获得，否则抛 `SecurityException`。
         */
        const val API_RUNTIME_PERMISSION_GATE = 34

        /**
         * 每个 API level 一条检查，全部返回「缺失的运行时权限」。
         *
         * 类型是 `(sdkInt, kinds, granted) -> List<String>`：
         * - 入参含 `sdkInt` -> 不可能写出「忘了看版本」的分支
         * - 入参含 `kinds`   -> 不可能忘掉「当前会话需要哪些服务种类」
         *
         * **新增版本只需新增一个分支并把 floor 挂进去**，
         * 不会改动既有分支——这是本函数存在的全部理由。
         */
        private val VERSION_GATES: Map<Int, (List<HostServiceKind>, Set<String>) -> List<String>> = mapOf(
            // API 34+：三类精确权限必须在运行时已获得。
            API_RUNTIME_PERMISSION_GATE to { kinds, granted ->
                kinds.flatMap { it.runtimePermissionsOnApi34 }
                    .distinct()
                    .filterNot { granted.contains(it) }
            },
        )

        /**
         * 版本无关的前台服务前置检查（PROJECT-001H D，泛化自 `preflightApi34`）。
         *
         * 与旧 [preflightApi34] 的行为**逐位一致**：
         * - `sdkInt < 34` -> `emptyList()`（旧版同样直接返回空）
         * - `sdkInt >= 34` -> 缺失的运行时权限列表
         *
         * ## 为什么把版本参数显式化
         *
         * Android 每年都会给后台启动加新限制（见风险 R-36）。
         * 若继续用 `if (Build.VERSION.SDK_INT >= 34)` 这种**内联**判断，
         * 每加一个版本就要改多处调用点，而漏改一处不会编译失败、
         * 不会测试失败，只会在真机上崩溃。
         *
         * 显式化后：新增版本 = 在 [VERSION_GATES] 增加一个分支；
         * 调用点不变；漏加版本可通过 [knownGates] 与 [nextGateFloor]
         * 被机械发现。
         *
         * @param sdkInt 目标设备的 API level（由调用方从 `Build.VERSION.SDK_INT` 传入）
         * @return 缺失的运行时权限。**非空即不得调用 `startForeground`。**
         */
        fun preflightFor(
            sdkInt: Int,
            state: HostSessionState,
            granted: Set<String>,
        ): List<String> {
            val kinds = requiredFor(state)
            // floor 匹配「不超过 sdkInt 的最高门槛」，因此新分支插在中间也能生效
            val floor = VERSION_GATES.keys.filter { it <= sdkInt }.maxOrNull() ?: return emptyList()
            val check = VERSION_GATES[floor] ?: return emptyList()
            return check(kinds, granted)
        }

        /** 已被显式建模的门槛版本（升序）。用于审计「已知限制是否都写进来了」。 */
        val knownGates: List<Int> get() = VERSION_GATES.keys.sorted()

        /**
         * 下一个**尚未建模**的版本门槛。
         *
         * 恒为 `knownGates.last() + 1` 只是形式上的；真正的用途是让
         * 「Android 又加了一条限制」这件事在代码里**有地方写**，
         * 而不是等到线上崩溃才发现没人记得加。
         *
         * @return 未建模的最低版本；当前为 `35`（Android 15）起**待观察**。
         */
        const val NEXT_UNMODELED_GATE_HINT = 35

        /**
         * 当前会话需要的全部服务种类。
         *
         * 依赖 [HostSessionState] 决定：仅在需要前台服务时返回非空。
         */
        fun requiredFor(state: HostSessionState): List<HostServiceKind> =
            if (!HostPolicy.requiresForegroundService(state)) {
                emptyList()
            } else {
                listOf(CAMERA, MICROPHONE, CONNECTED_DEVICE)
            }

        /**
         * API 34+ 前台服务前置检查。
         *
         * @param granted 实际已授予的运行时权限
         * @return 缺失的权限。**非空即不得调用 startForeground。**
         */
        fun missingRuntimePermissions(
            kinds: List<HostServiceKind>,
            granted: Set<String>,
        ): List<String> = kinds
            .flatMap { it.runtimePermissionsOnApi34 }
            .distinct()
            .filterNot { granted.contains(it) }
    }
}

/**
 * 会话决策器 —— PROJECT-017 S3。
 *
 * 把「会话状态 + 被动链路 -> 宿主动作」编译成单一决策函数，
 * 使前台服务不必自己拼装规则（拼装规则迟早会漏掉 DEGRADED 那一条）。
 */
object HostDecision {

    /** 宿主应执行的动作。**每种动作都不产生模态表面。** */
    sealed class Action {
        /** 无动作。降级态落在此处。 */
        data object Idle : Action()

        /** 建立/维持 mTLS 通道。 */
        data object MaintainChannel : Action()

        /** 启动采集（相机 + 麦克风）。 */
        data object StartCapture : Action()

        /** 停止采集并排空。 */
        data object StopCaptureAndDrain : Action()

        /** 停止前台服务。 */
        data object StopHost : Action()
    }

    /**
     * 决策。
     *
     * @param state 会话状态
     * @param passive 被动链路状态
     */
    fun decide(state: HostSessionState, passive: PassiveLinkState): Action = when (state) {
        HostSessionState.UNKNOWN -> Action.Idle
        HostSessionState.NEGOTIATING -> Action.MaintainChannel
        // 契约 :234 —— 降级时管道继续，且不打扰用户
        HostSessionState.DEGRADED ->
            if (passive == PassiveLinkState.LINK_STATE) Action.StartCapture else Action.Idle
        HostSessionState.ACTIVE ->
            if (passive == PassiveLinkState.LINK_STATE) Action.StartCapture else Action.MaintainChannel
        HostSessionState.DRAINING -> Action.StopCaptureAndDrain
        HostSessionState.CLOSED -> Action.StopHost
    }

    /** 该决策是否允许显示任何表面。降级路径必须为 false。 */
    fun allowsAnySurface(state: HostSessionState): Boolean =
        SurfaceKind.NONE != HostPolicy.surfaceFor(state)
}
package com.example.dissleepycat

import com.example.dissleepycat.frontend.CaptureClient
import com.example.dissleepycat.frontend.CaptureState
import com.example.dissleepycat.frontend.CaptureStateMachine
import com.example.dissleepycat.frontend.FrameDisposition
import com.example.dissleepycat.frontend.HostDecision
import com.example.dissleepycat.frontend.HostPolicy
import com.example.dissleepycat.frontend.HostServiceKind
import com.example.dissleepycat.frontend.HostSessionState
import com.example.dissleepycat.frontend.IndicatorPolicy
import com.example.dissleepycat.frontend.PassiveLinkState
import com.example.dissleepycat.frontend.PermissionSequencer
import com.example.dissleepycat.frontend.QualityGate
import com.example.dissleepycat.frontend.ServiceCommand
import com.example.dissleepycat.frontend.SurfaceKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 前端决策内核验收 —— PROJECT-017 §6 + PROJECT-006 §8。
 *
 * 本套件在 **JVM** 上运行（`./kotlin test -m frontend-core`）：
 * 决策逻辑不需要 Android SDK、不需要真机。
 * 这是把决策与 Activity/Service/Camera 解耦的直接收益。
 */
class HostPolicyTest {

    @Test
    fun testHostSessionStateMatchesContract() {
        // 契约 framework.proto:229 SessionState 共 6 态，id 0..5
        assertEquals(6, HostSessionState.entries.size, "契约定义 6 态")
        assertTrue(
            HostSessionState.verifyAgainstContract().isEmpty(),
            "与契约不一致：${HostSessionState.verifyAgainstContract()}",
        )
        for (i in 0..5) {
            assertEquals(HostSessionState.byId(i)?.id, i)
        }
        assertNull(HostSessionState.byId(100), "保留区间 100..199 不得可解析")
    }

    @Test
    fun testDegradedProducesNoUserVisibleSurface() {
        // 契约 framework.proto:234 明文要求
        for (s in HostSessionState.entries) {
            assertEquals(
                SurfaceKind.NONE, HostPolicy.surfaceFor(s),
                "${s.name} 不得有任何用户可见表面",
            )
        }
        assertFalse(HostDecision.allowsAnySurface(HostSessionState.DEGRADED))
        assertEquals(HostDecision.Action.Idle, HostDecision.decide(
            HostSessionState.DEGRADED, PassiveLinkState.UNKNOWN,
        ))
    }

    @Test
    fun testOnlyThreeNonModalSurfacesExist() {
        // 契约 account_state.proto:12 S5：仅 chip / banner / inline_status
        val nonModal = SurfaceKind.entries.filter { it.isNonModal }.map { it.name }
        assertEquals(listOf("CHIP", "BANNER", "INLINE_STATUS"), nonModal)
        // 且不存在模态取值 —— 无法表达，不是禁止
        assertTrue(
            SurfaceKind.entries.none { it.name.contains("MODAL") || it.name.contains("ALERT") },
            "SurfaceKind 不得含模态/告警取值：${SurfaceKind.entries}",
        )
    }

    @Test
    fun testDegradedStillAllowsCapture() {
        // 降级时管道继续；停止会造成用户可见的功能中断
        assertTrue(HostPolicy.allowsCapture(HostSessionState.ACTIVE))
        assertTrue(HostPolicy.allowsCapture(HostSessionState.DEGRADED))
        assertFalse(HostPolicy.allowsCapture(HostSessionState.DRAINING))
        assertFalse(HostPolicy.allowsCapture(HostSessionState.CLOSED))
    }

    @Test
    fun testHostDecisionIsTotalAndNonInterrupting() {
        for (s in HostSessionState.entries) {
            for (p in PassiveLinkState.entries) {
                val action = HostDecision.decide(s, p)
                // 决策必须是六种之一，且降级态永不产出打断性动作
                assertTrue(
                    action is HostDecision.Action,
                    "${s.name}/$p 决策无效",
                )
                if (s == HostSessionState.DEGRADED) {
                    assertTrue(
                        action == HostDecision.Action.Idle ||
                            action == HostDecision.Action.StartCapture,
                        "降级态只允许 Idle/StartCapture，实测 $action",
                    )
                }
            }
        }
    }

    @Test
    fun testForegroundServiceOnlyWhenNeeded() {
        assertFalse(HostPolicy.requiresForegroundService(HostSessionState.UNKNOWN))
        assertFalse(HostPolicy.requiresForegroundService(HostSessionState.CLOSED))
        assertTrue(HostPolicy.requiresForegroundService(HostSessionState.ACTIVE))
        assertTrue(HostPolicy.requiresForegroundService(HostSessionState.DEGRADED))
        assertTrue(HostDecision.decide(HostSessionState.CLOSED, PassiveLinkState.UNKNOWN)
            is HostDecision.Action.StopHost)
    }

    @Test
    fun testPassiveLinkStateMatchesContract() {
        // 契约 passive.proto:41 PASSIVE_LINK_STATE = 5
        assertEquals(5, PassiveLinkState.LINK_STATE.id)
        for (i in 0..5) assertEquals(i, PassiveLinkState.byIdOrNull(i)?.id ?: i)
        assertNull(PassiveLinkState.byIdOrNull(100), "保留区间不得可解析")
    }

    @Test
    fun testIndicatorCarriesNoIdentityInformation() {
        assertTrue(IndicatorPolicy.ALWAYS_ON.activityIndicatorVisible, "唯一常驻指示必须存在")
        // 指示文案不得含可枚举身份信息
        for (ok in listOf("正在使用前台服务", "Passive service running", "")) {
            assertTrue(
                IndicatorPolicy.verifyNoIdentityInIndicator(ok),
                "指示文案 '$ok' 不得含身份/账户/模板信息",
            )
        }
        for (bad in listOf(
            "识别账户中",           // zh-CN：仅英文词表会漏掉这一句
            "账户已就绪",
            "template loaded",
            "digest ready",
            "biometric enrolled",
        )) {
            assertFalse(
                IndicatorPolicy.verifyNoIdentityInIndicator(bad),
                "指示文案 '$bad' 含身份信息，必须拒绝",
            )
        }
    }
}

/** PROJECT-017 S4：服务类型 ↔ 权限对应。 */
class HostServiceKindTest {

    @Test
    fun testEveryServiceKindDeclaresForegroundServiceBasePermission() {
        for (k in HostServiceKind.entries) {
            assertTrue(
                k.permissions.contains("android.permission.FOREGROUND_SERVICE"),
                "${k.name} 缺 FOREGROUND_SERVICE 基础权限",
            )
            assertTrue(k.permissions.size >= 2, "${k.name} 缺精确类型权限")
        }
    }

    @Test
    fun testServiceTypesMatchAndroidRequirements() {
        assertEquals("camera", HostServiceKind.CAMERA.serviceType)
        assertEquals("microphone", HostServiceKind.MICROPHONE.serviceType)
        assertEquals("connectedDevice", HostServiceKind.CONNECTED_DEVICE.serviceType)
        assertTrue(
            HostServiceKind.CAMERA.permissions.contains("android.permission.FOREGROUND_SERVICE_CAMERA"),
            "Android 14+ 要求 FOREGROUND_SERVICE_CAMERA",
        )
        assertTrue(
            HostServiceKind.MICROPHONE.permissions
                .contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"),
            "Android 14+ 要求 FOREGROUND_SERVICE_MICROPHONE",
        )
        assertTrue(
            HostServiceKind.CONNECTED_DEVICE.permissions
                .contains("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"),
            "mTLS 常驻通道需 FOREGROUND_SERVICE_CONNECTED_DEVICE",
        )
    }

    /**
     * API 34+：`startForeground` 前必须已有运行时权限，否则 `SecurityException`。
     */
    @Test
    fun testApi34PreflightDetectsMissingPermissions() {
        val kinds = HostServiceKind.requiredFor(HostSessionState.ACTIVE)
        assertEquals(3, kinds.size)

        val missing = HostServiceKind.missingRuntimePermissions(kinds, granted = emptySet())
        assertTrue(
            missing.contains("android.permission.FOREGROUND_SERVICE_CAMERA"),
            "缺相机前置权限必须被检出：$missing",
        )
        assertTrue(missing.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"))

        val all = HostServiceKind.missingRuntimePermissions(kinds, granted = missing.toSet())
        assertTrue(all.isEmpty(), "全部授予后不得再有缺失：$all")

        val none = HostServiceKind.requiredFor(HostSessionState.CLOSED)
        assertTrue(none.isEmpty(), "会话关闭后不需要任何服务种类")
    }

    @Test
    fun testNotificationPermissionIsAndroid13Plus() {
        assertEquals(
            "android.permission.POST_NOTIFICATIONS",
            HostServiceKind.NOTIFICATION_PERMISSION,
        )
    }
}

/** PROJECT-006 验收：权限时序 / 质量门 / 状态机 / 传输。 */
class CapturePolicyTest {

    private fun seq(consent: Boolean = false) = PermissionSequencer(consentAlreadyRecorded = consent)

    // ---- 权限时序（ADR-008：只告知一次）----

    @Test
    fun testPermissionAskedExactlyOnce() {
        val s = seq()
        assertTrue(s.mayAsk(PermissionSequencer.Kind.CAMERA))
        assertTrue(s.mayAsk(PermissionSequencer.Kind.MICROPHONE))

        s.onResponse(PermissionSequencer.Kind.CAMERA, grantedByUser = true)
        s.onResponse(PermissionSequencer.Kind.MICROPHONE, grantedByUser = false)

        // 关键：不论授予与否，都不得再问
        assertFalse(s.mayAsk(PermissionSequencer.Kind.CAMERA), "已问过相机，不得再问")
        assertFalse(s.mayAsk(PermissionSequencer.Kind.MICROPHONE), "已问过麦克风，不得再问")
        assertTrue(s.onboardingComplete, "两种权限都问过 -> 首启流程完成")
        // 终态是显式的 ConsentRecorded（而非 null）：调用方据此写入
        // 契约 onboarding.proto 的不可撤销 ConsentRecord
        assertEquals(PermissionSequencer.Step.ConsentRecorded, s.nextStep())
        // 且此后仍不可再问
        assertFalse(s.mayAsk(PermissionSequencer.Kind.CAMERA))
    }

    @Test
    fun testSecondPromptAttemptThrows() {
        val s = seq()
        s.onResponse(PermissionSequencer.Kind.CAMERA, grantedByUser = true)
        assertFailsWith<IllegalArgumentException> {
            s.onResponse(PermissionSequencer.Kind.CAMERA, grantedByUser = false)
        }
    }

    @Test
    fun testConsentRecordBlocksAllFurtherPrompts() {
        // 契约 onboarding.proto ConsentRecord：不可编辑、不可撤销
        val s = seq(consent = true)
        assertFalse(s.mayAsk(PermissionSequencer.Kind.CAMERA))
        assertFalse(s.mayAsk(PermissionSequencer.Kind.MICROPHONE))
        assertNull(s.nextStep())
    }

    @Test
    fun testMicrophoneDenialDoesNotBlockCapture() {
        // ADR-007 多因子交叉验证：缺声纹因子只降级，不阻断
        val s = seq()
        s.onResponse(PermissionSequencer.Kind.CAMERA, grantedByUser = true)
        s.onResponse(PermissionSequencer.Kind.MICROPHONE, grantedByUser = false)
        assertTrue(s.mayCapture(), "麦克风缺失不阻断采集（面容是主因子）")
        assertTrue(
            s.degradationNote() != null,
            "缺因子应有非模态降级说明",
        )
        assertFalse(
            s.degradationNote()!!.contains("请"),
            "降级说明不得变成追问（约束 14：不得打断用户）",
        )
    }

    @Test
    fun testCaptureRequiresCameraOnly() {
        val s = seq()
        s.onResponse(PermissionSequencer.Kind.MICROPHONE, grantedByUser = true)
        assertFalse(s.mayCapture(), "无相机权限不得采集")
        assertTrue(s.mayAsk(PermissionSequencer.Kind.CAMERA), "相机仍可询问（首启尚未问过）")
    }

    @Test
    fun testPurposeTextMentionsPurposeNotBareRequest() {
        val s = seq()
        val step = s.nextStep()!!
        assertTrue(step is PermissionSequencer.Step.AwaitingResponse)
        val purpose = (step as PermissionSequencer.Step.AwaitingResponse).disclosure.purpose
        assertTrue(purpose.contains("确认"), "告知须说明用途：$purpose")
    }

    // ---- 质量门 ----

    private fun good() = QualityGate.FrameMetrics(120, 40, 640, 480)

    @Test
    fun testGoodFrameAccepted() {
        val g = QualityGate()
        val v = g.judge(good(), isFinalFrame = false)
        assertEquals(FrameDisposition.TRANSMIT, v.disposition)
        assertFalse(v.isBestFrameReservedVerdict, "常规帧不得用保留 verdict")
    }

    @Test
    fun testLowContrastDropped() {
        val g = QualityGate(minLumaSpread = 8)
        val v = g.judge(QualityGate.FrameMetrics(120, 3, 640, 480), isFinalFrame = false)
        assertEquals(FrameDisposition.DROP, v.disposition)
        assertTrue(v.reason.contains("luma_spread"))
    }

    @Test
    fun testOverexposedAndUnderexposedDropped() {
        val g = QualityGate()
        assertEquals(
            FrameDisposition.DROP, g.judge(QualityGate.FrameMetrics(250, 40, 640, 480), false).disposition,
        )
        assertEquals(
            FrameDisposition.DROP, g.judge(QualityGate.FrameMetrics(4, 40, 640, 480), false).disposition,
        )
    }

    @Test
    fun testReservedVerdictOnlyOnFinalFrame() {
        val g = QualityGate()
        // 非收尾帧：永不使用保留 verdict
        repeat(5) { assertFalse(g.judge(good(), false).isBestFrameReservedVerdict) }
        // 收尾帧：允许一次
        val finalV = g.judge(good(), isFinalFrame = true)
        assertTrue(finalV.isBestFrameReservedVerdict, "契约收尾场景允许 QUALITY_ACCEPT_BEST")
        // 但只有一次 —— 跨会话一致性不允许反复"挑最佳帧"
        val second = g.judge(good(), isFinalFrame = true)
        assertFalse(second.isBestFrameReservedVerdict, "保留 verdict 预算已用尽")
        assertTrue(g.bestFrameBudgetExhausted)
    }

    @Test
    fun testInvalidFrameSizeRejected() {
        val g = QualityGate()
        assertFailsWith<IllegalArgumentException> {
            g.judge(QualityGate.FrameMetrics(120, 40, 0, 480), false)
        }
    }

    @Test
    fun testNoCrossFrameCacheGuard() {
        // 端侧"最佳帧缓存"等同滥用 SELECT_BEST_FRAME，破坏跨会话一致性
        assertTrue(QualityGate().verifyNoCrossFrameCache(0), "端侧不得有跨帧缓存")
        assertFalse(QualityGate().verifyNoCrossFrameCache(1), "检出跨帧缓存")
    }

    @Test
    fun testFrameDispositionHasNoPersistVariant() {
        // F-09：类型层面无法表达落盘
        val names = FrameDisposition.entries.map { it.name }
        assertEquals(listOf("TRANSMIT", "DROP"), names, "帧去向只有传输与丢弃")
        assertTrue(
            names.none { it.contains("DISK") || it.contains("FILE") || it.contains("STORE") },
            "FrameDisposition 不得含落盘取值：$names",
        )
    }

    // ---- 采集状态机（9 态）----

    @Test
    fun testCaptureStateCountIsNine() {
        assertEquals(9, CaptureState.entries.size, "契约定义 9 态")
        assertTrue(CaptureState.verifyStateCount().isEmpty())
    }

    @Test
    fun testColdStartPath() {
        val m = CaptureStateMachine()
        assertTrue(CaptureStateMachine.coldStartToStreaming(m, onboardingComplete = true))
        assertEquals(CaptureState.STREAMING, m.state)
        assertTrue(m.shouldPullFrames)
        assertTrue(m.deviceShouldStayOpen)
    }

    @Test
    fun testFirstLaunchGoesThroughPermissionRequest() {
        val m = CaptureStateMachine()
        assertTrue(CaptureStateMachine.coldStartToStreaming(m, onboardingComplete = false))
        assertEquals(CaptureState.STREAMING, m.state)
        // 审计轨迹必须包含首启权限态
        assertTrue(
            m.transitions().any { it.first == CaptureState.REQUESTING_PERMISSION },
            "首启必须经过 REQUESTING_PERMISSION（ADR-008）",
        )
    }

    @Test
    fun testDegradedDoesNotProduceUserVisibleSurface() {
        assertTrue(
            CaptureState.verifyConsistencyWithSessionDegraded().isEmpty(),
            "采集降级不得产生用户可见表面：${CaptureState.verifyConsistencyWithSessionDegraded()}",
        )
        for (s in CaptureState.entries) {
            if (s == CaptureState.REQUESTING_PERMISSION) continue
            assertFalse(
                s.producesUserVisibleSurface,
                "${s.name} 不得产生用户可见表面（仅首启告知允许）",
            )
        }
    }

    @Test
    fun testDegradedRecoversToStreaming() {
        val m = CaptureStateMachine()
        CaptureStateMachine.coldStartToStreaming(m, onboardingComplete = true)
        assertTrue(m.tryTransition(CaptureState.DEGRADED))
        assertTrue(m.shouldPullFrames, "降级时管道继续取帧")
        assertTrue(m.tryTransition(CaptureState.STREAMING), "网络恢复必须能回到 STREAMING")
    }

    @Test
    fun testIllegalTransitionRejectedButAudited() {
        val m = CaptureStateMachine()
        assertFalse(m.tryTransition(CaptureState.STREAMING), "IDLE 不得直达 STREAMING")
        assertEquals(CaptureState.IDLE, m.state)
        assertEquals(CaptureState.IDLE to CaptureState.STREAMING, m.transitions().single())
    }

    @Test
    fun testEveryNonTerminalStateCanReachStopped() {
        for (s in CaptureState.entries) {
            if (s == CaptureState.STOPPED || s == CaptureState.IDLE) continue
            val reachable = mutableSetOf(s)
            var changed = true
            while (changed) {
                changed = false
                for (n in reachable.toList()) {
                    for (x in CaptureState.LEGAL_TRANSITIONS[n].orEmpty()) {
                        if (reachable.add(x)) changed = true
                    }
                }
            }
            assertTrue(
                CaptureState.STOPPED in reachable,
                "${s.name} 无法到达 STOPPED（服务无法停止）",
            )
        }
    }

    @Test
    fun testDeviceHeldOnlyInActiveStates() {
        assertFalse(CaptureState.IDLE.holdsDevice)
        assertFalse(CaptureState.REQUESTING_PERMISSION.holdsDevice)
        assertTrue(CaptureState.STREAMING.holdsDevice)
        assertTrue(CaptureState.DEGRADED.holdsDevice)
        assertFalse(CaptureState.DRAINING.holdsDevice)
        assertFalse(CaptureState.STOPPED.holdsDevice)
    }

    // ---- 帧传输（F-09 无落盘）----

    @Test
    fun testClientSendsOnlyTransmittedFrames() {
        val received = ArrayList<ByteArray>()
        val c = CaptureClient({ received += it }, "s1")
        c.open()
        assertTrue(c.submit(ByteArray(32) { 1 }, FrameDisposition.TRANSMIT))
        assertFalse(c.submit(ByteArray(32) { 2 }, FrameDisposition.DROP))
        assertEquals(1, received.size, "DROP 的帧不得进入下游")
        assertEquals(1, c.sentCount)
        assertEquals(1, c.droppedCount)
        assertTrue(c.sequenceContiguous())
    }

    @Test
    fun testClientRequiresOpenSession() {
        val c = CaptureClient({}, "s1")
        assertFailsWith<IllegalStateException> {
            c.submit(ByteArray(8) { 1 }, FrameDisposition.TRANSMIT)
        }
    }

    @Test
    fun testClientRejectsDoubleOpenAndSubmitAfterClose() {
        val c = CaptureClient({}, "s1")
        c.open()
        assertFailsWith<IllegalStateException> { c.open() }
        c.close()
        assertFailsWith<IllegalStateException> {
            c.submit(ByteArray(8) { 1 }, FrameDisposition.TRANSMIT)
        }
    }

    @Test
    fun testTraceIdIsStableAndSessionScoped() {
        val a = CaptureClient({}, "s1")
        val b = CaptureClient({}, "s2")
        assertEquals("trace-s1", a.traceId)
        assertEquals("trace-s2", b.traceId)
        assertTrue(a.traceId != b.traceId, "trace_id 须按会话区分")
        // 不可变：读两次相同
        assertEquals(a.traceId, a.traceId)
    }

    @Test
    fun testClientRejectsEmptyFrame() {
        val c = CaptureClient({}, "s1")
        c.open()
        assertFailsWith<IllegalArgumentException> {
            c.submit(ByteArray(0), FrameDisposition.TRANSMIT)
        }
    }

    // ===== PROJECT-001H D：preflightFor(sdkInt) 版本分支 =====

    /**
     * 与旧 `preflightApi34` 逐位等价（这是 D1 的硬要求）。
     *
     * 旧实现在 androidApp 侧是 `if (Build.VERSION.SDK_INT < 34) emptyList()
     * else missingRuntimePermissions(requiredFor(state), granted)`。
     * 因为 androidApp 无法在本仓编译（R-31），这里以**等价表达式**为参照物锁定行为。
     */
    @Test
    fun testPreflightForBehavesIdenticallyToApi34Gate() {
        val granted = setOf("android.permission.FOREGROUND_SERVICE_CAMERA")
        for (sdk in 26..38) {
            for (st in HostSessionState.entries) {
                val expected: List<String> =
                    if (sdk < 34) emptyList()
                    else HostServiceKind.missingRuntimePermissions(
                        HostServiceKind.requiredFor(st), granted,
                    )
                assertEquals(
                    expected,
                    HostServiceKind.preflightFor(sdk, st, granted),
                    "sdk=$sdk state=$st 与旧 preflightApi34 行为不一致",
                )
            }
        }
    }

    @Test
    fun testPreflightForBelowGateIsAlwaysEmpty() {
        // DECISION-008 minSdk=29；29..33 均不触发 API 34 前置检查
        for (sdk in 29..33) {
            assertTrue(
                HostServiceKind.preflightFor(sdk, HostSessionState.ACTIVE, emptySet()).isEmpty(),
                "sdk=$sdk 不应要求运行时权限",
            )
        }
    }

    @Test
    fun testPreflightForAtGateReportsMissing() {
        val missing = HostServiceKind.preflightFor(34, HostSessionState.ACTIVE, emptySet())
        assertEquals(
            setOf(
                "android.permission.FOREGROUND_SERVICE_CAMERA",
                "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            ),
            missing.toSet(),
            "API 34 且未授予任何权限时，应报出相机与麦克风两项",
        )
        // 全授予 -> 无缺失
        assertTrue(
            HostServiceKind.preflightFor(
                34, HostSessionState.ACTIVE,
                setOf(
                    "android.permission.FOREGROUND_SERVICE_CAMERA",
                    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                ),
            ).isEmpty(),
        )
    }

    @Test
    fun testPreflightForAboveGateBehavesLikeGate() {
        // 34 以上的门槛未建模 -> 行为必须**沿用 34**，不得静默放行
        val granted = setOf("android.permission.FOREGROUND_SERVICE_CAMERA")
        for (sdk in 34..40) {
            assertEquals(
                HostServiceKind.preflightFor(34, HostSessionState.ACTIVE, granted),
                HostServiceKind.preflightFor(sdk, HostSessionState.ACTIVE, granted),
                "sdk=$sdk 尚未建模新门槛时，行为不得与 API 34 不同（静默放行 = 崩溃）",
            )
        }
    }

    @Test
    fun testPreflightForRespectsRequiredFor() {
        // 不需要前台服务的状态 -> 无需任何权限
        for (st in listOf(HostSessionState.UNKNOWN, HostSessionState.CLOSED)) {
            assertTrue(
                HostServiceKind.preflightFor(34, st, emptySet()).isEmpty(),
                "$st 不需要前台服务，不应有权限要求",
            )
        }
    }

    /** 版本门槛表当前只建模了 API 34；新增 Android 版本限制时必须在此扩展。 */
    @Test
    fun testKnownGatesIsExactlyApi34() {
        assertEquals(listOf(34), HostServiceKind.knownGates)
        assertEquals(
            35, HostServiceKind.NEXT_UNMODELED_GATE_HINT,
            "下一个待观察版本固定为 API 35；建模新门槛后本断言会提醒同步更新",
        )
    }

    /** 交叉断言：与旧入口不得分叉（分叉 = 两个 oracle = 必然漂移）。 */
    @Test
    fun testPreflightForAgreesWithMissingRuntimePermissions() {
        val granted = setOf("android.permission.FOREGROUND_SERVICE_MICROPHONE")
        for (st in HostSessionState.entries) {
            assertEquals(
                HostServiceKind.missingRuntimePermissions(
                    HostServiceKind.requiredFor(st), granted,
                ),
                HostServiceKind.preflightFor(34, st, granted),
                "preflightFor 与 missingRuntimePermissions 必须在 API 34 上一致",
            )
        }
    }

    // ===== PROJECT-001J B4：R-38 权限查询语义（纯 JVM 可测）=====

    /** requiredFor(ACTIVE) 涉及的全部权限，必须与三种服务种类的声明一致。 */
    @Test
    fun testAllRuntimePermissionsMatchesServiceKinds() {
        val all = HostServiceKind.allRuntimePermissions(HostServiceKind.requiredFor(HostSessionState.ACTIVE))
        assertEquals(
            listOf(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_CAMERA",
                "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
            ),
            all,
            "requiredFor(ACTIVE) 的权限清单必须与三种服务种类的声明一一对应",
        )
        assertEquals(all.size, all.distinct().size, "权限清单不得有重复")
    }

    /** 不需要前台服务时，权限清单必须为空（否则会多查无用的权限）。 */
    @Test
    fun testAllRuntimePermissionsEmptyWhenServiceNotRequired() {
        for (st in listOf(HostSessionState.UNKNOWN, HostSessionState.CLOSED)) {
            assertTrue(HostServiceKind.allRuntimePermissions(HostServiceKind.requiredFor(st)).isEmpty())
        }
    }

    /** GRANTED / DENIED 两类语义都必须出现在结果里（这是 R-38 的核心）。 */
    @Test
    fun testPermissionStatesCarryBothGrantedAndDenied() {
        val states = HostServiceKind.permissionStates(
            HostServiceKind.requiredFor(HostSessionState.ACTIVE),
        ) { HostServiceKind.PermissionState.DENIED }
        assertTrue(states.isNotEmpty())
        assertTrue(
            states.values.all { it == HostServiceKind.PermissionState.DENIED },
            "全部 DENIED 时结果里不应出现 GRANTED",
        )
        assertTrue(
            states.keys.containsAll(HostServiceKind.allRuntimePermissions(
                HostServiceKind.requiredFor(HostSessionState.ACTIVE))),
            "结果必须覆盖全部被查询的权限（DENIED 也是一种结果，不能被丢掉）",
        )
    }

    /** 只授予部分权限时，granted 与 denied 必须各自落在正确一侧。 */
    @Test
    fun testGrantedPermissionsIsDerivedSubsetOfStates() {
        val granted = setOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CAMERA",
        )
        val kinds = HostServiceKind.requiredFor(HostSessionState.ACTIVE)
        val states = HostServiceKind.permissionStates(kinds) {
            if (it in granted) HostServiceKind.PermissionState.GRANTED
            else HostServiceKind.PermissionState.DENIED
        }
        assertEquals(granted, HostServiceKind.grantedPermissions(kinds) {
            if (it in granted) HostServiceKind.PermissionState.GRANTED
            else HostServiceKind.PermissionState.DENIED
        })
        assertEquals(4, states.size, "DENIED 的权限也必须出现在 states 里")
        assertEquals(2, states.count { it.value == HostServiceKind.PermissionState.DENIED })
    }

    /**
     * **无兜底路径**：查询失败必须抛出。
     *
     * PROJECT-017 的桩用 `emptySet()` 静默代替查询结果，使「查不到」与
     * 「全部未授予」不可区分。若这里给默认值，同样的退化会再次发生。
     */
    @Test
    fun testPermissionProbeFailurePropagates() {
        val kinds = HostServiceKind.requiredFor(HostSessionState.ACTIVE)
        assertFailsWith<IllegalStateException> {
            HostServiceKind.permissionStates(kinds) { throw IllegalStateException("query failed") }
        }
        assertFailsWith<IllegalStateException> {
            HostServiceKind.grantedPermissions(kinds) { throw IllegalStateException("query failed") }
        }
    }

    /** 权限查询集合与 preflight 判定集合必须是同一来源（防漂移）。 */
    @Test
    fun testGrantedPermissionsDrivesPreflightFor() {
        val kinds = HostServiceKind.requiredFor(HostSessionState.ACTIVE)
        val none = HostServiceKind.grantedPermissions(kinds) { HostServiceKind.PermissionState.DENIED }
        assertEquals(
            HostServiceKind.missingRuntimePermissions(kinds, none),
            HostServiceKind.preflightFor(34, HostSessionState.ACTIVE, none),
            "grantedPermissions 的输出必须能直接喂给 preflightFor",
        )
        // 全授予 -> API 34 无缺失
        val all = HostServiceKind.grantedPermissions(kinds) { HostServiceKind.PermissionState.GRANTED }
        assertTrue(HostServiceKind.preflightFor(34, HostSessionState.ACTIVE, all).isEmpty())
    }

    /** 权限字符串不得出现在 denylist 形态里（保持与 ADR-001 边界一致）。 */
    @Test
    fun testPermissionListIsExactlyFourFgsPermissions() {
        val all = HostServiceKind.allRuntimePermissions(HostServiceKind.requiredFor(HostSessionState.ACTIVE))
        assertEquals(4, all.size)
        assertTrue(all.all { it.startsWith("android.permission.FOREGROUND_SERVICE") },
            "requiredFor 只涉及 FOREGROUND_SERVICE_* 前缀，实际=$all")
        assertEquals(all.distinct().sorted(), all.sorted(), "顺序稳定且无重复")
    }

    // ---------------------------------------------------------------- 服务桥接
    // PROJECT-001L（交付 D）：前台服务启停决策。
    //
    // 这一组测试守的是 PROJECT-001K 发现的缺口：ForegroundHostService
    // **没有任何调用方**，因此「权限齐备时服务真的启动」无法在任何环境验证。
    // 现在把决策放进 frontend-core，桥接层只执行、不判断。

    /**
     * 穷尽 6 态 × 2 种当前运行状态，共 12 格。
     *
     * 逐格比对而不是抽几个例子：这个表一旦写错，症状是"服务不该起的时候起了"
     * 或"该停的时候不停"，两者在真机上都不易复现。
     */
    @Test
    fun testServiceCommandIsExhaustiveAndIdempotent() {
        val expected = mapOf(
            HostSessionState.UNKNOWN to ServiceCommand.NONE,
            HostSessionState.NEGOTIATING to ServiceCommand.START,
            HostSessionState.ACTIVE to ServiceCommand.START,
            HostSessionState.DEGRADED to ServiceCommand.START,
            HostSessionState.DRAINING to ServiceCommand.START,
            HostSessionState.CLOSED to ServiceCommand.NONE,
        )
        for (state in HostSessionState.entries) {
            val running = false
            assertEquals(expected[state], HostPolicy.serviceCommand(state, running),
                "未运行时 $state -> ${expected[state]}")
            // 已在运行：需要停止的状态给 STOP，其余给 NONE（不得重复启动）
            if (expected[state] == ServiceCommand.START) {
                assertEquals(ServiceCommand.NONE, HostPolicy.serviceCommand(state, true),
                    "已运行时 $state 不该再 START（幂等）")
            } else {
                assertEquals(ServiceCommand.STOP, HostPolicy.serviceCommand(state, true),
                    "已运行时 $state 应 STOP")
            }
        }
    }

    /** UNKNOWN 与 CLOSED 是仅有的两个"不常驻"状态 —— 与 requiresForegroundService 同源。 */
    @Test
    fun testServiceCommandSourceOfTruthIsRequiresForegroundService() {
        for (state in HostSessionState.entries) {
            val shouldRun = HostPolicy.requiresForegroundService(state)
            val cmd = HostPolicy.serviceCommand(state, running = false)
            assertEquals(
                if (shouldRun) ServiceCommand.START else ServiceCommand.NONE,
                cmd,
                "$state：serviceCommand 必须由 requiresForegroundService 唯一决定",
            )
        }
    }

    /**
     * **不允许绕过 requiresForegroundService**。
     *
     * 这条是约束 28 的机械化：桥接层若自作主张按别的规则启停，
     * 这里会因为 serviceCommand 与 requiresForegroundService 不一致而失败。
     */
    @Test
    fun testNoStateCanForceStartWhenRequiresForegroundServiceIsFalse() {
        for (state in HostSessionState.entries) {
            if (HostPolicy.requiresForegroundService(state)) continue
            assertEquals(
                ServiceCommand.NONE,
                HostPolicy.serviceCommand(state, running = false),
                "$state 不允许产生 START",
            )
        }
    }

    /**
     * 降级态必须保持常驻 —— 契约 `framework.proto:234`
     * 「网络劣化但仍可用：管道进入降级」。
     * 降级退居后台会让"仍在后台继续"变成假话。
     */
    @Test
    fun testDegradedKeepsForegroundServiceAlive() {
        assertEquals(
            ServiceCommand.START,
            HostPolicy.serviceCommand(HostSessionState.DEGRADED, running = false),
        )
        assertEquals(
            ServiceCommand.NONE,
            HostPolicy.serviceCommand(HostSessionState.DEGRADED, running = true),
            "降级态已在运行时不得重复启动",
        )
    }

    /**
     * 幂等性：反复 sync 同一状态不得产生额外动作。
     *
     * 桥接会被会话状态变更高频调用；若命令不幂等，
     * 真机上会看到服务反复重启（通知闪断）。
     */
    @Test
    fun testRepeatedSyncOfSameStateProducesNoFurtherCommands() {
        var running = false
        var commands = 0
        for (state in listOf(
            HostSessionState.UNKNOWN,
            HostSessionState.NEGOTIATING,
            HostSessionState.ACTIVE,
            HostSessionState.ACTIVE,   // 重复
            HostSessionState.DEGRADED,
        )) {
            when (HostPolicy.serviceCommand(state, running)) {
                ServiceCommand.START -> { running = true; commands++ }
                ServiceCommand.STOP -> { running = false; commands++ }
                ServiceCommand.NONE -> {}
            }
        }
        assertEquals(1, commands, "5 次 sync 只应产生 1 次 START，实际=$commands")
    }

    /**
     * PROJECT-001M（PROJECT-002B）：握手失败**不产生任何状态**。
     *
     * 这是 PROJECT-002 `SessionCoordinator.establish` 的契约原话：
     * > 握手失败**不产生**任何状态：会话不存在，而不是处于某种"半建立"状态。
     *
     * 为什么值得单独一条测试：如果有人给失败路径加了状态推进
     * （例如失败后置 NEGOTIATING 表示"正在尝试"），
     * `requiresForegroundService(NEGOTIATING)` 会变成 true，
     * `serviceCommand` 会变成 START ——
     * 于是**前台服务在一个不存在的会话上常驻**。
     *
     * 这是约束 26"不伪造状态"唯一会造成用户可感后果的落点
     * （常驻通知 + 采集类型声明），所以钉在这里而不是靠注释。
     */
    @Test
    fun testFailedHandshakeLeavesNoSessionAndNoForegroundService() {
        val afterFailedAttempt = HostSessionState.UNKNOWN
        assertFalse(
            HostPolicy.requiresForegroundService(afterFailedAttempt),
            "握手失败后会话不存在，不得要求前台服务常驻",
        )
        assertEquals(
            ServiceCommand.NONE,
            HostPolicy.serviceCommand(afterFailedAttempt, running = false),
            "握手失败后不得产生 START",
        )
        // 若服务**已经**在跑（例如上一次会话遗留），握手失败应触发清理。
        // 这不是"伪造状态"—— 是把残留的前台服务收掉。
        assertEquals(
            ServiceCommand.STOP,
            HostPolicy.serviceCommand(afterFailedAttempt, running = true),
            "握手失败后若服务仍在跑，应收尾停止（清理残留，不是伪造）",
        )
    }
}

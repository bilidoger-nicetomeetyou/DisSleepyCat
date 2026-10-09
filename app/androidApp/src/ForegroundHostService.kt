package com.example.dissleepycat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.example.dissleepycat.frontend.HostDecision
import com.example.dissleepycat.frontend.HostPolicy
import com.example.dissleepycat.frontend.HostServiceKind
import com.example.dissleepycat.frontend.HostSessionState
import com.example.dissleepycat.frontend.IndicatorPolicy

/**
 * 前台服务宿主容器 —— PROJECT-017 **S3 / S4 / S5**。
 *
 * 范围：服务生命周期 + `SessionState` 映射 + `PASSIVE_LINK_STATE` 消费。
 *
 * ## 契约硬要求：`SESSION_DEGRADED` 不得产生用户可见错误
 *
 * `framework.proto:234`：
 * > 「网络劣化但仍可用：管道进入降级，**不产生用户可见错误**。」
 *
 * 实现方式：[HostDecision.decide] 在 `DEGRADED` 态只返回
 * `Idle` 或 `StartCapture`，二者都不更新通知内容。
 * **降级路径里没有任何"通知用户"的分支**——不是靠判断，是没有这条路径。
 *
 * ## S4：API 34+ 前置权限
 *
 * Android 14+ 要求 `startForeground()` 之前**必须**已获得
 * `FOREGROUND_SERVICE_CAMERA` / `FOREGROUND_SERVICE_MICROPHONE` 等运行时权限，
 * 否则抛 `SecurityException`。
 * [preflightApi34] 在启动前检查，缺权限则**不启动**并降级，
 * 而不是让系统抛异常崩掉。
 */
class ForegroundHostService : Service() {

    private var currentNotification: Notification? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? DisSleepyCatApplication
        val state = app?.hostSessionState ?: HostSessionState.UNKNOWN
        val passive = app?.passiveLinkState
            ?: com.example.dissleepycat.frontend.PassiveLinkState.UNKNOWN

        val action = HostDecision.decide(state, passive)
        return when (action) {
            // 降级与未协商状态下都不打扰用户：不更新通知
            HostDecision.Action.Idle -> ensureStartedIfNeeded(state)

            HostDecision.Action.MaintainChannel -> ensureStartedIfNeeded(state)

            // 采集由 PROJECT-006 的采集服务承担，本容器只提供宿主
            HostDecision.Action.StartCapture -> ensureStartedIfNeeded(state)

            HostDecision.Action.StopCaptureAndDrain -> ensureStartedIfNeeded(state)

            HostDecision.Action.StopHost -> {
                stopForegroundAndSelf()
                START_NOT_STICKY
            }
        }
    }

    /**
     * API 34+ 前置检查。
     *
     * @return 缺失的运行时权限。**非空时不得调用 `startForeground`。**
     */
    fun preflightApi34(state: HostSessionState): List<String> =
        HostServiceKind.preflightFor(
            Build.VERSION.SDK_INT, state, declaredRuntimePermissions(),
        )

    /**
     * 已授予的前台服务运行时权限。
     *
     * ## R-38：桩 -> 真实平台查询
     *
     * PROJECT-017 S4 遗留的恒空实现使 API 34+ 上 [preflightApi34]
     * 恒返回「全部缺失」-> 前台服务**永不启动**；方向是 fail-closed（不崩），
     * 因此门禁全绿掩盖了该缺陷。
     *
     * 本方法改为调用平台 [Context.checkSelfPermission] 逐项查询。
     *
     * | # | 约束 | 理由 |
     * |---|---|---|
     * | 1 | 用平台 `checkSelfPermission` | 不引入新依赖：R-31 下 androidApp **无法编译验证**，任何新依赖都可能编译不过而无人发现 |
     * | 2 | 查询**全集**而非当前状态所需集 | 本方法无参调用；返回值是超集，[preflightFor] 内部按状态取差集，多查无害。同时保持 [preflightApi34] 的委托形态不变（PROJECT-001I A 已定） |
     * | 3 | **无兜底路径** | 查询异常必须向上抛出。给默认值会再次退化成「静默当作未授予」，与原桩同一类失效 |
     *
     * 判定逻辑（GRANTED/DENIED 两类语义、集合派生）在 `frontend-core` 的
     * [HostServiceKind.permissionStates]，**已在 JVM CI 上测试**（7 项），
     * 平台查询只留在本文件。
     */
    private fun declaredRuntimePermissions(): Set<String> {
        val states = HostServiceKind.permissionStates(HostServiceKind.entries.toList()) { perm ->
            if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) {
                HostServiceKind.PermissionState.GRANTED
            } else {
                HostServiceKind.PermissionState.DENIED
            }
        }
        return states.filterValues { it == HostServiceKind.PermissionState.GRANTED }.keys
    }

    private fun ensureStartedIfNeeded(state: HostSessionState): Int {
        if (!HostPolicy.requiresForegroundService(state)) {
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        // API 34+：缺运行时权限时**不启动**，降级而不是崩溃
        val missing = preflightApi34(state)
        if (missing.isNotEmpty()) {
            android.util.Log.w(TAG, "前台服务前置权限缺失，降级运行: $missing")
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        // serviceType 是**名字**（"camera" / "microphone" / "connectedDevice"），
        // 而 startForeground 需要**位掩码** Int。
        //
        // 这个「名字 -> 掩码」的映射此前**不存在**：代码直接对 String 调
        // .toIntArray()，因而无法编译。这类缺陷只有真的编译一次才会暴露 ——
        // 正是 R-31 存在的理由。
        //
        // 刻意**不做** else -> 0：未知取值说明 HostServiceKind 与本映射已不一致，
        // 属于程序缺陷。静默给 0 会让前台服务类型不生效却"看起来正常"，
        // 与 R-38 恒空集合是同一类失效。
        val types = HostServiceKind.requiredFor(state)
            .map { it.serviceType }
            .map { name ->
                when (name) {
                    "camera" -> FgType.CAMERA
                    "microphone" -> FgType.MICROPHONE
                    "connectedDevice" -> FgType.CONNECTED_DEVICE
                    else -> error(
                        "未知前台服务类型 '$name'：HostServiceKind 与 FgType 不一致",
                    )
                }
            }
            .fold(0) { acc, t -> acc or t }

        val notification = PassiveIndicator.build(this, state)

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        running = true
        currentNotification = notification
        return START_STICKY
    }

    /**
     * 通知渠道。
     *
     * `IMPORTANCE_LOW` —— 常驻指示**不得**产生声音或震动。
     * 高重要性通知等于强提醒，违反 ADR-009 F-16。
     */
    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.passive_indicator_channel_name),
            NotificationManager.IMPORTANCE_LOW, // 禁止声音/震动
        )
        channel.setShowBadge(false)   // 禁止角标：防止出现第二个常驻指示
        mgr.createNotificationChannel(channel)
    }

    private fun stopForegroundAndSelf() {
        if (running) {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            running = false
            currentNotification = null
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopForegroundAndSelf()
        super.onDestroy()
    }

    companion object {
        const val TAG = "HostService"
        const val CHANNEL_ID = "dsf_passive_indicator"
        const val NOTIFICATION_ID = 0x0D5F

        /** 前台服务类型位掩码（Android `ServiceInfo.FOREGROUND_SERVICE_TYPE_*`）。 */
        object FgType {
            const val CAMERA = 0x00000040            // ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            const val MICROPHONE = 0x00000080        // ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            const val CONNECTED_DEVICE = 0x00000010 // ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
    }
}

/**
 * 唯一常驻被动活动指示 —— PROJECT-017 **S5**。
 *
 * 契约 `passive.proto:216`：`bool activity_indicator_visible = 4;`
 *
 * ## 为什么"唯一"是被强制的
 *
 * - 去掉它 -> 用户不知道被动采集在进行（隐私问题）
 * - 加第二个（角标、悬浮、声音）-> **枚举侧信道**：
 *   旁观者可由指示数量反推账户状态或采集阶段（R-14 / R-17 近亲）
 *
 * 因此本对象只产出一个通知，且：
 * - 渠道 `IMPORTANCE_LOW`（无声音、无震动）
 * - `setShowBadge(false)`（无角标）
 * - 文案经 [IndicatorPolicy.verifyNoIdentityInIndicator] 校验不含身份信息
 */
object PassiveIndicator {

    /**
     * 构造常驻指示。
     *
     * @param state 会话状态。**降级态与其它态使用相同文案**——
     *   这是刻意的：若降级时换文案，用户/旁观者即可由文案差异
     *   反推网络状态，进而反推采集阶段（枚举侧信道）。
     */
    fun build(context: Context, state: HostSessionState): Notification {
        val policy = IndicatorPolicy.ALWAYS_ON
        check(policy.activityIndicatorVisible) {
            "契约 passive.proto:216 要求 activity_indicator_visible 为 true"
        }
        // 文案必须不含身份/账户/模板信息（中英文都已校验）
        val text = context.getString(R.string.passive_indicator_text)
        check(IndicatorPolicy.verifyNoIdentityInIndicator(text)) {
            "常驻指示文案不得含身份/账户/模板信息（枚举侧信道）"
        }

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, ForegroundHostService.CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        return builder
            .setContentTitle(context.getString(R.string.passive_indicator_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)          // 常驻，不可滑动清除
            .setShowWhen(false)        // 不显示时间戳（时间戳也是侧信道）
            .build()
    }
}
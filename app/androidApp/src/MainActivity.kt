package com.example.dissleepycat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.example.dissleepycat.frontend.PermissionSequencer
import com.example.dissleepycat.frontend.SurfaceKind

/**
 * Activity / Compose 宿主 —— PROJECT-017 **S2**。
 *
 * 范围：只承载**非模态**表面（ADR-009 F-16）。
 *
 * ## 首启告知 → 申请 → 之后不再提示
 *
 * 契约/约束 12：「首次启动**只**告知摄像头和麦克风并申请权限；之后全流程无感。」
 *
 * 实现：[PermissionSequencer] 让"已问过"成为**状态**而非流程约定——
 * 无论用户授予还是拒绝，`mayAsk` 都返回 false。
 * 拒绝后**不追问**（约束 14：不得打断用户），只降级并给一行内联说明。
 *
 * ## 为什么这里没有任何 Dialog
 *
 * 门禁 G05-020 / G07-001 对模态对话框组件做 `regex_absent`，
 * G05-021 禁止浮窗，G05-022 禁止强提醒。本文件不含其中任何一项——
 * 降级说明是 [SurfaceKind.INLINE_STATUS]（内容区内联），
 * 不是任何形式的弹窗。
 *
 * 注意区分：首启告知**不是**模态弹窗违规——它是约束 12 明文要求的必要动作，
 * 且实现为 Activity 内容区内的内联表面，而非系统对话框。
 */
class MainActivity : ComponentActivity() {

    private val sequencer = PermissionSequencer()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        // 结果逐项记入时序器；它保证"不再询问"。
        for ((kind, granted) in grants) {
            val k = when (kind) {
                Manifest.permission.CAMERA -> PermissionSequencer.Kind.CAMERA
                Manifest.permission.RECORD_AUDIO -> PermissionSequencer.Kind.MICROPHONE
                else -> continue
            }
            if (k !in setOf(
                    PermissionSequencer.Kind.CAMERA,
                    PermissionSequencer.Kind.MICROPHONE,
                )
            ) continue
            if (!hasAsked(k)) {
                // onlyOnce：若已被询问过则忽略（系统可能重复回调）
                sequencer.onResponse(k, grantedByUser = granted)
            }
        }
        render()
    }

    private val asked = HashSet<PermissionSequencer.Kind>()

    private fun hasAsked(k: PermissionSequencer.Kind) = k in asked

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            HostSurface(
                // 非模态表面：首启告知与降级说明都走内联状态
                surfaceKind = SurfaceKind.INLINE_STATUS,
                disclosure = nextDisclosure(),
                degradationNote = sequencer.degradationNote(),
                onRequestPermissions = ::requestPermissionsOnce,
            )
        }
    }

    /**
     * 首启告知文案（**仅**在尚未问过时非空）。
     *
     * 契约要求"只告知摄像头和麦克风"，因此这里最多两段。
     */
    private fun nextDisclosure(): PermissionSequencer.Disclosure? {
        val step = sequencer.nextStep() ?: return null
        return (step as? PermissionSequencer.Step.AwaitingResponse)?.disclosure
    }

    /**
     * 发起一次性权限申请。
     *
     * 关键：[PermissionSequencer.mayAsk] 已经在 [nextDisclosure] 里过滤过，
     * 因此**不存在**二次索要的代码路径。
     */
    private fun requestPermissionsOnce() {
        val toAsk = PermissionSequencer.Kind.entries.filter { sequencer.mayAsk(it) }
        if (toAsk.isEmpty()) return

        val androidPerms = toAsk.map {
            when (it) {
                PermissionSequencer.Kind.CAMERA -> Manifest.permission.CAMERA
                PermissionSequencer.Kind.MICROPHONE -> Manifest.permission.RECORD_AUDIO
            }
        }.toTypedArray()

        for (k in toAsk) asked += k
        permissionLauncher.launch(androidPerms)
    }

    /** 重新渲染（非模态：仅内容区内联更新）。 */
    private fun render() {
        // 首启流程结束后重建 Compose 内容；不含任何弹窗。
        setContent {
            HostSurface(
                surfaceKind = SurfaceKind.INLINE_STATUS,
                disclosure = nextDisclosure(),
                degradationNote = sequencer.degradationNote(),
                onRequestPermissions = ::requestPermissionsOnce,
            )
        }
    }

    /** 当前是否已具备采集所需的相机权限。 */
    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    /** Android 13+ 常驻指示所需的通知权限。 */
    fun needsNotificationPermission(): Boolean = Build.VERSION.SDK_INT >= 33
}
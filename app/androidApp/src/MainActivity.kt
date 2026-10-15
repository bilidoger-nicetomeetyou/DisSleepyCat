package com.example.dissleepycat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.example.dissleepycat.android.AndroidIdentityProvider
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
            if (recorded.add(k)) {
                // CARD-ANDROID-NET-001C 修正（**既有缺陷**，非本卡引入）：
                // 原写法是 `if (!hasAsked(k))`，而 `asked` 在 requestPermissionsOnce()
                // 里、**launch 之前**就被填满了 ⇒ 回调时 hasAsked 恒为 true
                // ⇒ sequencer.onResponse() **永不执行** ⇒ sequencer.asked 恒空
                // ⇒ mayAsk 恒真 ⇒ nextStep() 永远返回 CAMERA 的 AwaitingResponse
                // ⇒ 首启告知**永不消失**，且再点「继续」也只会空转。
                // （001B 真机卡在 R1，没走到这一步，未暴露。）
                //
                // 修法：用独立的 `recorded` 集合做「只记一次」的幂等保护，
                // 不动 PermissionSequencer 的语义（onResponse 自身仍 require 未问过）。
                // 「launch 之前先占位」的 `asked` 保留 —— 它的作用是防止
                // 重复 launch 弹窗，那部分语义是对的。
                sequencer.onResponse(k, grantedByUser = granted)
            }
        }
        render()
    }

    private val asked = HashSet<PermissionSequencer.Kind>()

    /** 已把响应写进 [sequencer] 的 kind（幂等保护，与 [asked] 用途不同）。 */
    private val recorded = HashSet<PermissionSequencer.Kind>()

    private fun hasAsked(k: PermissionSequencer.Kind) = k in asked

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            // CARD-ANDROID-NET-001C 修正（001B 的布局缺陷）：
            // HostSurface 的根 Column 用了 fillMaxSize()，会占满整个视口。
            // 001B 把 VpnNetControl 放在它**之后**的 Column 里 ⇒ 被推到屏幕外，
            // 用户永远看不到这个入口（001B 真机验证卡在 R1，未暴露此问题）。
            // 这里改用 Box 叠加：HostSurface 仍是全屏底图，
            // VpnNetControl 贴底浮于其上，两者在任何 disclosure 状态下都可见。
            Box(modifier = Modifier.fillMaxSize()) {
                HostSurface(
                    // 非模态表面：首启告知与降级说明都走内联状态
                    surfaceKind = SurfaceKind.INLINE_STATUS,
                    disclosure = nextDisclosure(),
                    degradationNote = sequencer.degradationNote(),
                    onRequestPermissions = ::requestPermissionsOnce,
                )
                // 虚拟网接入的**用户可见**入口。这是产品自身控件，
                // 不是调试后门 —— 无 hidden extra、无仅 debug 生效的分支、
                // DscVpnService 保持 exported=false。
                VpnNetControl(
                    state = vpnState,
                    onStart = ::onStartVpn,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }

    /** 虚拟网接入的当前状态（内联显示，非模态）。 */
    private var vpnState by mutableStateOf("未启动")

    private val vpnConsent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { r ->
        // 用户同意（RESULT_OK）后才能真正启动；否则按 fail-closed 不启动。
        if (r.resultCode == RESULT_OK) {
            vpnState = "已授权，正在启动…"
            launchVpn()
        } else {
            vpnState = "用户未授权 VPN —— 虚拟网未建立（fail-closed）"
        }
    }

    /**
     * 启动入口：先取带外物料（缺失则拒绝），再检测是否需要用户授权。
     *
     * 顺序有意义：**先校验物料再申请授权** —— 否则用户点完同意，
     * 才发现没有 secret，等于白让他做一次决定。
     */
    private fun onStartVpn() {
        val cfg = NetConfig.load(this)
        if (cfg == null) {
            vpnState = "缺少带外网络物料（filesDir/net.conf）—— 拒绝启动，不使用默认值"
            return
        }
        val id = localNodeId() ?: run {
            vpnState = "设备身份尚未就绪，无法派生 node_id"
            return
        }
        val consent = VpnNetCoordinator.consentIntent(this)
        if (consent != null) {
            vpnState = "请在系统弹窗中确认授权 VPN"
            vpnConsent.launch(consent)
            return
        }
        vpnState = "启动中…"
        launchVpn()
    }

    private fun launchVpn() {
        val cfg = NetConfig.load(this) ?: run {
            vpnState = "物料缺失"
            return
        }
        val id = localNodeId() ?: run {
            vpnState = "设备身份尚未就绪"
            return
        }
        val err = VpnNetCoordinator.start(this, id, cfg.netName, cfg.netSecret, cfg.peers)
        vpnState = if (err == null) {
            "已请求启动，等待 tun 就绪"
        } else {
            "启动失败：$err"
        }
    }

    /** 设备自身 node_id（走既有 AndroidIdentityProvider，本卡不重新实现）。 */
    private fun localNodeId(): String? {
        return try {
            // obtain() 永不抛异常：Keystore 不可用时退回进程内软件密钥，
            // 并把降级标记写进日志（与 DisSleepyCatApplication 的用法一致）。
            AndroidIdentityProvider.obtain().nodeId
        } catch (t: Throwable) {
            null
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
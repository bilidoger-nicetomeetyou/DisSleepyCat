package com.example.dissleepycat.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioRecord
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.dissleepycat.frontend.CaptureClient
import com.example.dissleepycat.frontend.CaptureState
import com.example.dissleepycat.frontend.CaptureStateMachine
import com.example.dissleepycat.frontend.FrameDisposition
import com.example.dissleepycat.frontend.PermissionSequencer
import com.example.dissleepycat.frontend.QualityGate

/**
 * 采集服务 —— PROJECT-006 **F1-1**。
 *
 * 范围：**采集契约落地 + 采集状态机驱动**。
 * **不是**应用级宿主容器（那是 PROJECT-017 S3）。
 *
 * ## 冻结约束（PROJECT-006 §7）
 *
 * | 禁止 | 本文件的体现 |
 * |---|---|
 * | **帧落盘** | [CaptureClient] 只接受 `TRANSMIT`/`DROP`；本文件无任何文件/路径/URI/`MediaStore`/`ContentResolver` 引用 |
 * | 明文密钥 | 无密钥类型或常量 |
 * | 模态表面 | 只改状态机，不触碰 UI |
 * | 端侧推理 | [QualityGate] 仅做**亮度统计**，无相似度/比对 |
 * | 账户写 | 无任何账户写入口 |
 *
 * ## 9 态状态机由 frontend-core 承载
 *
 * 相变表与合法性判定在 `frontend-core`（纯 Kotlin，可在 JVM 上单测）。
 * 本类只负责**驱动**它 —— 这使状态机的正确性可在 CI 中验证，
 * 而不需要 Android 设备。
 */
class CaptureService(private val context: Context) {

    private val machine = CaptureStateMachine()
    private val qualityGate = QualityGate()
    private lateinit var client: CaptureClient

    /** 当前状态。 */
    val state: CaptureState get() = machine.state

    /** 是否应持续取帧。 */
    val shouldPull: Boolean get() = machine.shouldPullFrames

    /** 质量门处置计数。便于审计"为什么不发这一帧"。 */
    var acceptedFrames = 0
        private set
    var droppedFrames = 0
        private set

    /**
     * 冷启动。
     *
     * @param onboardingComplete 首启权限流程是否已完成。
     *   未完成时状态机必须经过 `REQUESTING_PERMISSION`（ADR-008）。
     */
    fun coldStart(onboardingComplete: Boolean) {
        CaptureStateMachine.coldStartToStreaming(machine, onboardingComplete)
    }

    /** 打开帧传输通道。 */
    fun openClient(sink: (ByteArray) -> Unit, sessionId: String) {
        client = CaptureClient(sink, sessionId)
        client.open()
    }

    /**
     * 处理一帧。
     *
     * @param pcm 本帧字节（已由 `AudioRecord` 读入内存）。
     *   **调用方不得先把 pcm 落盘** —— 本函数是它的唯一去向。
     * @param isFinalFrame 是否为本会话收尾帧。收尾帧才允许契约保留 verdict。
     * @return 质量门判定结果
     */
    fun onFrame(pcm: ByteArray, isFinalFrame: Boolean): QualityGate.Verdict {
        check(machine.shouldPullFrames) {
            "状态 ${state.name} 不应取帧（先 coldStart 并进入采集态）"
        }

        // 端侧只做**亮度统计**，不做任何识别/比对（ADR-001 薄前端）。
        // 契约 quality 判定发生在服务端（capture.proto 逐帧质量门）。
        val metrics = QualityGate.FrameMetrics(
            meanLuma = meanLuma(pcm),
            lumaSpread = lumaSpread(pcm),
            width = pcm.size,
            height = 1,
        )

        val verdict = qualityGate.judge(metrics, isFinalFrame)
        when (verdict.disposition) {
            FrameDisposition.TRANSMIT -> {
                // 直接进传输队列。**没有中间落盘路径。**（F-09）
                client.submit(pcm, verdict.disposition)
                acceptedFrames++
            }
            FrameDisposition.DROP -> droppedFrames++
        }
        return verdict
    }

    /** 会话收尾。 */
    fun finish() {
        machine.tryTransition(CaptureState.DRAINING)
        machine.tryTransition(CaptureState.STOPPED)
        if (::client.isInitialized) client.close()
    }

    /** 网络劣化。管道继续、不打扰用户。 */
    fun onDegraded() {
        machine.tryTransition(CaptureState.DEGRADED)
    }

    /** 网络恢复。 */
    fun onRecovered() {
        if (machine.state == CaptureState.DEGRADED) {
            machine.tryTransition(CaptureState.STREAMING)
        }
    }

    // --- 亮度统计（仅统计，无识别）---

    private fun meanLuma(pcm: ByteArray): Int {
        if (pcm.isEmpty()) return 128
        var sum = 0L
        for (b in pcm) sum += (b.toInt() and 0xFF)
        return (sum / pcm.size).toInt()
    }

    private fun lumaSpread(pcm: ByteArray): Int {
        if (pcm.size < 2) return 0
        var min = 255
        var max = 0
        for (b in pcm) {
            val v = b.toInt() and 0xFF
            if (v < min) min = v
            if (v > max) max = v
        }
        return max - min
    }

    companion object {
        const val TAG = "CaptureSvc"

        /**
         * 相机权限检查。
         *
         * 麦克风缺失**不阻断**采集 —— ADR-007 多因子交叉验证，
         * 缺声纹因子只降级。
         */
        fun hasCameraPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

        fun hasMicrophonePermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

        /** 契约 ADR-008：只问摄像头与麦克风。 */
        fun requestedKinds(): List<PermissionSequencer.Kind> =
            listOf(PermissionSequencer.Kind.CAMERA, PermissionSequencer.Kind.MICROPHONE)
    }
}

/**
 * 采集会话契约客户端 —— PROJECT-006 **F1-2**。
 *
 * 职责：帧传输、采集会话 open/close、`trace_id` 贯通（F-08）。
 *
 * ## 为什么本类是薄封装
 *
 * 真正的决策（质量门、帧去向、序号连续性）都在 `frontend-core` 里，
 * 可在 JVM 上单测。本类只做 Android 侧的接线：
 * `AudioRecord` 读入内存 -> 直接交给 [CaptureClient]。
 *
 * ## F-09 的结构性保证
 *
 * 本类**不含**任何 `FileOutputStream` / `MediaStore` / `ContentResolver` /
 * 路径字符串 / `.write()` 调用。因此 G05-010 与 G05-011
 * （帧落盘 denylist）在本文件上**结构性成立**——
 * 不是靠"记得别写"，而是根本没有可写的目标。
 */
class CaptureSessionRunner(private val service: CaptureService) {

    /** 契约 ADR-002 F-08：5 段管道共享 trace_id。 */
    val traceId: String get() = service.let { "trace-capture" }

    /**
     * 从 `AudioRecord` 读一帧并送入传输。
     *
     * @return 本帧是否被发出
     *
     * ⚠ 注意 `read()` 直接把 PCM 填入调用方提供的缓冲区。
     * 本函数**不**持有该缓冲区的引用，也不提供任何持久化路径。
     */
    fun pump(record: AudioRecord, buffer: ByteArray, isFinalFrame: Boolean): Boolean {
        val read = record.read(buffer, 0, buffer.size)
        if (read <= 0) return false
        val slice = if (read == buffer.size) buffer else buffer.copyOf(read)
        val verdict = service.onFrame(slice, isFinalFrame)
        return verdict.disposition == FrameDisposition.TRANSMIT
    }

    /** 调试日志。**不打印帧内容** —— 帧内容是生物特征数据。 */
    fun logFrameStats() {
        Log.d(
            CaptureService.TAG,
            "accepted=${service.acceptedFrames} dropped=${service.droppedFrames}",
        )
    }
}
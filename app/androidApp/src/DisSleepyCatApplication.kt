package com.example.dissleepycat

import android.app.Application
import android.content.Context
import com.example.dissleepycat.frontend.HostSessionState
import com.example.dissleepycat.frontend.IndicatorPolicy
import com.example.dissleepycat.frontend.PassiveLinkState

/**
 * 应用依赖装配 —— PROJECT-017 **S1**。
 *
 * 范围（DECISION-005 §4 S1）：契约客户端、mTLS 通道、capability 注册**入口**。
 *
 * ## 范围外（硬禁止，PROJECT-017 §7）
 *
 * | 禁止 | 门禁 |
 * |---|---|
 * | 账户状态判定 / `AccountReq` 判定 | G05-031 / G05-032 |
 * | 生物推理 / 模板比对 | G05-001..004 |
 * | 明文密钥 / 网络共享密钥 | G05-040 / G05-041 |
 * | 账户写操作 | G05-030 / G05-033 |
 *
 * **本文件不含以上任何内容。** 依赖装配只做"把已构造好的对象接起来"，
 * 不含任何判定逻辑——判定只能来自服务端的 `EvaluateRequirement`。
 *
 * ## 装配失败的处理
 *
 * 装配失败**静默降级**并记录，不用弹窗、不用强提醒（ADR-009 F-16）。
 * 理由：前端无法修复自己的装配问题；弹窗只会把系统故障变成用户困扰。
 */
class DisSleepyCatApplication : Application() {

    /** 宿主容器持有的服务状态。 */
    @Volatile
    var hostSessionState: HostSessionState = HostSessionState.UNKNOWN
        private set

    /** 被动链路状态。宿主**只消费**，不产生判定。 */
    @Volatile
    var passiveLinkState: PassiveLinkState = PassiveLinkState.UNKNOWN
        private set

    /** 唯一常驻指示策略。 */
    val indicator: IndicatorPolicy = IndicatorPolicy.ALWAYS_ON

    /** 契约客户端与 mTLS 通道的持有者。 */
    lateinit var dependencies: HostDependencies
        private set

    /** 装配是否成功。失败时降级运行，不打扰用户。 */
    @Volatile
    var wiringOk: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        // 说明：不使用 BuildConfig.DEBUG 做行为分支。
        // 调试开关会让"测试构建行为不同"成为可能，而这类差异在
        // 安全路径上不可接受（约束 8：无调试后门，含仅 debug 构建启用的开关）。
        wiringOk = runCatching { dependencies = HostDependencies.create(this) }
            .onFailure {
                android.util.Log.w(
                    TAG,
                    "依赖装配失败，降级运行（不提示用户）: ${it::class.java.simpleName}",
                )
            }
            .isSuccess
    }

    fun onSessionStateChanged(next: HostSessionState) {
        hostSessionState = next
    }

    fun onPassiveLinkChanged(next: PassiveLinkState) {
        passiveLinkState = next
    }

    companion object {
        const val TAG = "DisSleepyCatApp"
    }
}

/**
 * 宿主依赖容器 —— S1 主体。
 *
 * ## 为什么是显式容器而不是 DI 框架
 *
 * 依赖清单是**有限且冻结**的（5 项前端能力）。引入 DI 框架会带来：
 * 代码生成（破坏增量构建可读性）、运行时反射（与 R-05 无 TEE 的降级路径叠加
 * 反而更复杂）、以及一个额外的攻击面。
 *
 * 一个 20 行的显式容器比框架更可审计——而"可审计"正是这个模块存在的理由。
 */
class HostDependencies private constructor(
    val appContext: Context,
    /** mTLS 通道工厂。实现归 PROJECT-002；此处只持有引用。 */
    val channelFactory: ChannelFactory,
    /** capability 注册入口。**只声明**，不判定。 */
    val capabilityRegistrar: CapabilityRegistrar,
) {

    /**
     * capability 注册入口 —— ADR-003 能力驱动。
     *
     * 关键约束：注册是**声明式**的。本类不解释 capability 的语义，
     * 也不因 capability 缺失而改变用户可见行为。
     */
    interface CapabilityRegistrar {
        /**
         * 声明本节点具备的能力。
         *
         * 注意：**不接受**任何"生物决策"类能力——契约
         * `FrontendCapabilityKind.reserved 100 to 199` 永久保留该区间。
         */
        fun declare(names: Set<String>)

        /** 已声明的能力快照。 */
        fun snapshot(): Set<String>
    }

    /**
     * mTLS 通道工厂 —— ADR-005 §5.2。
     *
     * 通道绑定的计算在 `server` 侧（PROJECT-002 `ChannelBinding.compute`），
     * Android 侧只负责**建立** TLS 并取出 exporter。
     */
    interface ChannelFactory {
        /**
         * 建立到指定节点的 mTLS 通道。
         *
         * @param virtualIpv4 MUST 落在 `10.144.144.0/24`（ADR-004 F-10）
         * @return 已建立的通道句柄
         */
        suspend fun open(nodeId: String, virtualIpv4: String): Channel

        /** 关闭全部通道。 */
        suspend fun closeAll()
    }

    /** 已建立的通道。 */
    interface Channel {
        val nodeId: String

        /** TLS exporter，用于计算 `channel_binding`。仅在通道存活期间有效。 */
        val tlsExporter: ByteArray

        /** 是否已关闭。 */
        val isOpen: Boolean
    }

    companion object {
        /**
         * 契约 `FrontendCapabilityKind`（`:195`）——只有这 5 项。
         *
         * 名称与契约 wire name 一致，便于与 capability 快照对齐。
         * 契约 `reserved 100 to 199` 是"生物决策"类能力的永久保留区，
         * 因此这份清单**永远不会**变长。
         */
        val FRONTEND_CAPABILITIES = setOf(
            "FRONTEND_CAP_DISPLAY",
            "FRONTEND_CAP_INTERACTION",
            "FRONTEND_CAP_CAPTURE",
            "FRONTEND_CAP_PERMISSION",
            "FRONTEND_CAP_FOREGROUND_SERVICE",
        )

        fun create(context: Context): HostDependencies =
            HostDependencies(
                appContext = context.applicationContext,
                channelFactory = PendingChannelFactory(),
                capabilityRegistrar = DeclarativeCapabilityRegistrar(),
            )
    }
}

/**
 * 通道工厂占位实现。
 *
 * **这不是后门，也不是"跳过"。** 它是一个**显式失败**的实现：
 * `open()` 抛异常，宿主据此降级运行并记录。
 *
 * 真实实现归 PROJECT-002（mTLS + 通道绑定），需要 Android 侧
 * `KeyChain`/TEE 支持。
 */
private class PendingChannelFactory : HostDependencies.ChannelFactory {
    override suspend fun open(nodeId: String, virtualIpv4: String): HostDependencies.Channel {
        require(virtualIpv4.startsWith("10.144.144.")) {
            "虚拟 IP $virtualIpv4 不在冻结网段 10.144.144.0/24（ADR-004 F-10）"
        }
        throw NotImplementedError(
            "mTLS 通道实现归 PROJECT-002（需 Android TEE / KeyChain）。" +
                "此占位显式失败，不提供任何绕过路径。",
        )
    }

    override suspend fun closeAll() = Unit
}

/**
 * 声明式 capability 注册。
 *
 * 注册结果**只增不减**，且不解释语义——ADR-003 的能力驱动只要求节点
 * 声明自己具备什么，不要求前端据此改变用户可见行为。
 */
private class DeclarativeCapabilityRegistrar : HostDependencies.CapabilityRegistrar {
    private val declared = LinkedHashSet<String>()

    override fun declare(names: Set<String>) {
        for (n in names) {
            require(n in HostDependencies.FRONTEND_CAPABILITIES) {
                "未知前端能力 '$n'。契约只定义 5 项，" +
                    "且 reserved 100..199 为生物决策类能力永久保留区。"
            }
        }
        declared += names
    }

    override fun snapshot(): Set<String> = declared.toSet()
}
package com.example.dissleepycat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.dissleepycat.frontend.PermissionSequencer
import com.example.dissleepycat.frontend.SurfaceKind

/**
 * 非模态前端表面 —— PROJECT-017 **S2**（[MainActivity] 的 Compose 内容）。
 *
 * ## 为什么这个组合函数在 androidApp 而不是 app/shared
 *
 * 这曾是一个真实的架构缺陷（PROJECT-001K 才暴露，见下）：MainActivity
 * 一直在调用 `app/shared` 的 `App(surfaceKind, disclosure, degradationNote,
 * onRequestPermissions)`，但前三个参数的类型都定义在 `app/frontend-core`，
 * 而 **shared 并不依赖 frontend-core**（shared 的依赖只有 core +
 * JetBrains Compose + androidx.lifecycle）。
 *
 * 也就是说，那四个参数对 shared 而言**根本不可见** —— 这不是"以后可能
 * 编译不过"，是"永远不可能编译过"。而 webApp 的 `App()` 又是无参调用，
 * 所以两个调用方对同一个 `App` 的期望根本不一致。
 *
 * 两条修法：
 *   (a) 给 shared 加 frontend-core 依赖 —— **会顺手让 webApp 也传递依赖
 *       决策内核**，把"设备无关"的模块边界拆掉，属架构变更。
 *   (b) 把这个表面放进 androidApp（frontend-core 本来就在它的编译类路径上）。
 *
 * 选 **(b)**：frontend-core 存在的理由（见其 module.yaml 注释）就是"设备无关
 * 的决策可 JVM 直测"；把决策内核反向暴露给 web 端会稀释这个边界。
 * androidApp 本来就是薄壳，多一个表面文件符合"薄前端"定位。
 *
 * ## 与契约的对应
 *
 * - `SurfaceKind` 无任何模态取值，[HostPolicy] 从类型上拒绝产出模态。
 * - 首启告知在这里是**内容区内联状态**，不是任何形式的系统对话框
 *   （R-32 已登记：注释里不得出现被禁组件的字面量，故此处只说性质、
 *    不写组件名。门禁 G05-020 / G05-021 / G05-022 覆盖三类被禁
 *    交互形态，本文件不含其中任何一项）。
 * - 降级说明由 [PermissionSequencer.degradationNote] 决定是否出现；
 *   它只说明"部分因子不可用"，不含身份/账户/模板信息
 *   （[IndicatorPolicy.verifyNoIdentityInIndicator] 的同一理由：
 *   文案不得成为可反推状态的侧信道）。
 *
 * @param surfaceKind 表面形态。`NONE` 时本函数**不渲染任何内容**
 *   —— 不是"渲染空布局"，而是直接返回，使"降级态无可见表面"成为
 *   结构性事实而不是条件判断。
 * @param disclosure 首启告知内容；`null` 表示当前无需告知
 *   （已问过 / 已记录同意 / 尚未到告知步骤）。
 * @param degradationNote 降级说明；`null` 表示无降级。
 * @param onRequestPermissions 发起一次性申请的入口。宿主持有时序器与
 *   `ActivityResultContracts`，本函数只负责触发，不持有权限状态。
 */
@Composable
fun HostSurface(
    surfaceKind: SurfaceKind,
    disclosure: PermissionSequencer.Disclosure?,
    degradationNote: String?,
    onRequestPermissions: () -> Unit,
) {
    // NONE 的语义是"什么都不显示"。提前返回而不是渲染空容器，
    // 让降级态的"无可见错误"无法被后续误加的内容破坏。
    if (surfaceKind == SurfaceKind.NONE) return

    MaterialTheme {
        Surface {
            Column(
                modifier = Modifier
                    .safeContentPadding()
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                val currentDisclosure = disclosure
                if (currentDisclosure != null) {
                    // 用途说明：ADR-008 要求告知**用途**，不是裸索权。
                    Text(
                        text = currentDisclosure.purpose,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // 内联按钮，非对话框：约束 14 要求"不打断用户"，
                    // 但首启告知是约束 12 明文的必要动作。
                    Button(onClick = onRequestPermissions) {
                        Text(text = "继续")
                    }
                }

                val note = degradationNote
                if (note != null) {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
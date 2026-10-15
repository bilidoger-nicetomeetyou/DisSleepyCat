package com.example.dissleepycat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 虚拟网接入控件 —— CARD-ANDROID-NET-001B。
 *
 * ## 这是产品自身控件，不是调试后门
 *
 * - 无 hidden intent extra
 * - 无仅 debug 构建生效的分支
 * - [DscVpnService] 保持 `exported=false`，外部进程无法直接拉起隧道
 * - 网络参数只从应用私有目录的物料文件读取，**APK 内不含任何凭据**
 *   （冻结参数：不配置默认凭据）
 *
 * ## 为什么用内联状态而不是弹窗
 *
 * 与既有前端一致：状态是**内容区内联更新**，不是任何形式的系统对话框。
 */
@Composable
fun VpnNetControl(
    state: String,
    onStart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(16.dp),
    ) {
        Button(onClick = onStart) {
            Text("启动虚拟网接入")
        }
        Text(
            text = state,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
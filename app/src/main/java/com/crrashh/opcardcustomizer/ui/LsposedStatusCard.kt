package com.crrashh.opcardcustomizer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.crrashh.opcardcustomizer.R

/**
 * 首页顶部的状态卡片。
 *
 * 左侧是状态图标（已激活 ✓ / 未激活 ✗）：未检测到 LSPosed 时为红色，提示用户去激活；
 * 已激活时用应用的 Material 主题色，显示 LSPosed 信息、模块注入状态和钱包版本。
 */
@Composable
fun LsposedStatusCard(status: LsposedStatus, modifier: Modifier = Modifier) {
    val activated = status.activated
    val container = if (activated) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.error
    }
    val content = if (activated) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onError
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (activated) Icons.Filled.Check else Icons.Filled.Close,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(12.dp))

            Column {
                Text(
                    text = stringResource(
                        if (activated) R.string.status_activated_title
                        else R.string.status_inactive_title
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(6.dp))

                if (activated) {
                    Text(
                        text = status.framework?.let { stringResource(R.string.status_framework, it) }
                            ?: stringResource(R.string.status_framework_fallback),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = stringResource(
                            if (status.moduleRunning) R.string.status_module_running
                            else R.string.status_module_stopped
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = status.walletVersion
                            ?.let { stringResource(R.string.status_wallet_version, it) }
                            ?: stringResource(R.string.status_wallet_missing),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.status_inactive_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

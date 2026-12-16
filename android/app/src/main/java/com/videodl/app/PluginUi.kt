package com.videodl.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「设置 → 插件」管理页：安装 .zip 插件包、启停、查看加载状态/错误、卸载与重启生效。
 * 纯通用宿主界面，不包含任何具体站点名称或逻辑。
 */
@Composable
fun PluginSettingsSection(vm: MainViewModel) {
    val ctx = LocalContext.current
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.installPluginZip(it) }
    }
    var uninstallTarget by remember { mutableStateOf<PluginInfoItem?>(null) }
    var removeData by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.refreshPlugins()
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (vm.pluginsRestartRequired) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = P.tintAccent,
                border = BorderStroke(1.dp, P.accent.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("插件变更需重启生效", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                        Text("启用、停用、更新或卸载插件后，重启应用即可加载最新状态。", fontSize = 12.sp, color = P.text3)
                    }
                    Spacer(Modifier.width(8.dp))
                    PrimaryButton("立即重启", onClick = { vm.restartApp(ctx) })
                }
            }
        }

        CardBox {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("安装第三方插件", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "选择包含 plugin.json 的 .zip 插件包。新安装的插件默认关闭，开启后重启生效。",
                        fontSize = 12.sp,
                        color = P.text3,
                        lineHeight = 17.sp,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(
                    text = if (vm.pluginBusy) "正在安装…" else "安装插件 (.zip)",
                    icon = LineIcons.Plus,
                    enabled = !vm.pluginBusy,
                    onClick = {
                        pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                    },
                )
                OutlineButton("刷新列表", icon = LineIcons.Refresh) { vm.refreshPlugins() }
            }
        }

        if (vm.plugins.isEmpty()) {
            CardBox {
                Text("还没有安装任何插件", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text2)
                Spacer(Modifier.height(4.dp))
                Text(
                    "插件由独立仓库维护，不随宿主发行。安装并启用带媒体源的插件后，侧边栏会出现对应入口。",
                    fontSize = 12.sp,
                    color = P.text3,
                    lineHeight = 18.sp,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已安装插件（${vm.plugins.size}）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = P.text3,
                    modifier = Modifier.padding(start = 4.dp))
                vm.plugins.forEach { p ->
                    PluginCardItem(
                        p = p,
                        onToggle = { on -> vm.setPluginEnabled(p.id, on) },
                        onOpenHome = if (p.homepage.startsWith("http")) {
                            {
                                runCatching {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.homepage)))
                                }
                            }
                        } else null,
                        onUninstall = {
                            removeData = false
                            uninstallTarget = p
                        },
                    )
                }
            }
        }

        Text(
            "安全提示：插件以本机 Python 代码运行在宿主进程内，与应用共享本地权限，请仅安装你信任来源的插件包。",
            fontSize = 12.sp,
            color = P.text3,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    uninstallTarget?.let { target ->
        PluginAlertDialog(
            title = "卸载 ${target.name}？",
            body = "卸载后重启应用生效。是否同时删除该插件的本地设置、收藏夹与验证会话？",
            confirm = "卸载",
            dismiss = "取消",
            danger = true,
            extra = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Checkbox(checked = removeData, onCheckedChange = { removeData = it })
                    Text("同时清除插件数据与会话", fontSize = 13.sp, color = P.text2)
                }
            },
            onConfirm = {
                val id = target.id
                val wipe = removeData
                uninstallTarget = null
                vm.uninstallPlugin(id, wipe)
            },
            onDismiss = { uninstallTarget = null },
        )
    }
}

@Composable
internal fun PluginAlertDialog(
    title: String,
    body: String,
    confirm: String,
    dismiss: String = "取消",
    danger: Boolean = false,
    extra: (@Composable () -> Unit)? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = P.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(title, color = P.text, fontSize = 18.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (body.isNotEmpty()) {
                    Text(body, color = P.text2, fontSize = 14.sp, lineHeight = 20.sp)
                }
                extra?.invoke()
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirm, color = if (danger) P.err else P.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(dismiss, color = P.text2)
            }
        },
    )
}

@Composable
private fun PluginCardItem(
    p: PluginInfoItem,
    onToggle: (Boolean) -> Unit,
    onOpenHome: (() -> Unit)?,
    onUninstall: () -> Unit,
) {
    CardBox {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        p.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (p.version.isNotEmpty()) {
                        Text("v${p.version}", fontSize = 12.sp, color = P.text3)
                    }
                    if (p.adult) {
                        Text(
                            "18+",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = P.err,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(P.tintErr)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                val statusText = when {
                    p.error.isNotEmpty() -> "加载异常"
                    p.loaded -> "已加载" + if (p.hasMediaSource) " · 支持移动端页面" else " · 仅解析器"
                    p.enabled -> "已启用（重启后加载）"
                    else -> "未启用"
                }
                val statusColor = when {
                    p.error.isNotEmpty() -> P.err
                    p.loaded -> P.ok
                    else -> P.text3
                }
                Text(statusText, fontSize = 12.sp, color = statusColor, fontWeight = FontWeight.Medium)
            }
            Switch(checked = p.enabled, onCheckedChange = onToggle)
        }

        if (p.description.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(p.description, fontSize = 13.sp, color = P.text2, lineHeight = 18.sp)
        }
        val meta = listOfNotNull(
            p.author.takeIf { it.isNotEmpty() }?.let { "作者：$it" },
            p.license.takeIf { it.isNotEmpty() }?.let { "许可：$it" },
            "ID：${p.id}",
        ).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(meta, fontSize = 11.sp, color = P.text4)
        }
        if (p.error.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                p.error,
                fontSize = 12.sp,
                color = P.err,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(P.tintErr)
                    .padding(10.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (onOpenHome != null) {
                TextButton(onClick = onOpenHome) { Text("项目主页", color = P.accent, fontSize = 13.sp) }
            }
            TextButton(onClick = onUninstall) { Text("卸载", color = P.err, fontSize = 13.sp) }
        }
    }
}

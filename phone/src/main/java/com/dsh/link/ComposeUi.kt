@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.dsh.link

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.BtEngine
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask

@Composable
fun SummerLinkTheme(content: @Composable () -> Unit) {
    // 跟随系统深浅色：户外强光下自动切到高对比浅色方案。
    MaterialExpressiveTheme(
        colorScheme = if (isSystemInDarkTheme()) SummerDark else SummerLight,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SummerLinkApp(activity: MainActivity) {
    var tab by remember { mutableIntStateOf(0) }
    val state = activity.uiState
    val offer = activity.offerState

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Summer Link",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "手表传书 · 阅读备份",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = { StatusPill(state) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (tab != 3) {
                Surface(color = MaterialTheme.colorScheme.background, shadowElevation = 8.dp) {
                    Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                        Button(
                            onClick = activity::showImportDialog,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = CircleShape,
                        ) {
                            Text("导入并发送书籍", style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "TXT / EPUB · 文件 / 文件夹 / 下载目录 / 剪贴板 · 断点续传",
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(Modifier.padding(innerPadding).fillMaxSize()) {
            Tabs(tab) { tab = it }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> DevicesPage(activity)
                    1 -> TransfersPage(activity)
                    2 -> ReadingPage(activity, activity.readingRefreshTick)
                    else -> SettingsPage(activity)
                }
            }
        }
    }

    if (offer != null) {
        AlertDialog(
            onDismissRequest = activity::dismissOffer,
            title = { Text(if (BtUtil.isBackupArchive(offer.fileName)) "接收阅读备份" else "接收文件") },
            text = {
                Column {
                    Text(offer.fileName, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${BtUtil.formatBytes(offer.size)} · 来自 ${offer.peerName.ifBlank { "手表" }}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { activity.acceptOffer(offer.id) }) { Text("接收") }
            },
            dismissButton = {
                TextButton(onClick = { activity.rejectOffer(offer.id) }) { Text("拒绝") }
            },
        )
    }

    if (activity.importDialogVisible) ImportDialog(activity)
}

@Composable
private fun ImportDialog(activity: MainActivity) {
    AlertDialog(
        onDismissRequest = activity::dismissImportDialog,
        title = { Text("导入书籍") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                ImportRow(
                    title = "选择文件（可多选）",
                    detail = "系统文件选择器，支持 TXT / EPUB",
                ) { activity.pickFiles() }
                ImportRow(
                    title = "从文件夹导入",
                    detail = "选中整个文件夹，自动递归找出 TXT / EPUB",
                ) { activity.pickFolder(downloads = false) }
                ImportRow(
                    title = "从下载目录导入",
                    detail = "文件夹选择器直接打开 Download",
                ) { activity.pickFolder(downloads = true) }
                ImportRow(
                    title = "其他文件管理器",
                    detail = "兼容把 EPUB 标成 zip / octet-stream 的机型",
                ) { activity.pickOtherFiles() }
                ImportRow(
                    title = "从剪贴板导入",
                    detail = "文件 URI 直接入队；纯文字存成 TXT 发送",
                ) { activity.importClipboard() }
            }
        },
        confirmButton = {
            TextButton(onClick = activity::dismissImportDialog) { Text("取消") }
        },
    )
}

@Composable
private fun ImportRow(title: String, detail: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(2.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Tabs(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("设备", "传输", "记录", "设置")
    SingleChoiceSegmentedButtonRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(
                selected = selected == index,
                onClick = { onSelect(index) },
                shape = SegmentedButtonDefaults.itemShape(index, labels.size),
            ) {
                Text(label)
            }
        }
    }
}

@Composable
private fun StatusPill(state: BtEngine.EngineState) {
    val (label, background, foreground) = when {
        !state.adapterAvailable -> Triple("无蓝牙", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        !state.adapterEnabled -> Triple("蓝牙未开启", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        state.phase == ConnectionPhase.CONNECTED ->
            Triple(state.peer?.name ?: "已连接", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        state.phase == ConnectionPhase.CONNECTING || state.phase == ConnectionPhase.HANDSHAKING ->
            Triple("连接中…", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        state.listening ->
            Triple("等待连接", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        else -> Triple("未连接", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Box(
        Modifier.padding(end = 12.dp)
            .background(background, CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = foreground, maxLines = 1)
    }
}

@Composable
private fun DevicesPage(activity: MainActivity) {
    val state = activity.uiState
    val devices = activity.devicesState
    val permissionsTick = activity.permissionsTick
    val missing = remember(permissionsTick, state.adapterEnabled) {
        BtPermissions.missingForScan(activity)
    }
    val missingNotifications = remember(permissionsTick) {
        BtPermissions.missingForNotifications(activity)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth(), shape = CardShape) {
                Column(Modifier.padding(16.dp)) {
                    Text(statusLine(state), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        detailLine(state),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            Text(
                "首次连接：先在系统蓝牙中配对 → 手表打开「蓝牙传书」并点「允许连接」→ 回到手机连接。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = activity::toggleScan,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        when {
                            !state.adapterEnabled -> "开启蓝牙"
                            state.scanning -> "停止搜索"
                            else -> "搜索附近设备"
                        },
                    )
                }
                FilledTonalButton(
                    onClick = activity::toggleListening,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (state.listening) "停止接收" else "允许手表连接")
                }
            }
        }
        if (missing.isNotEmpty() || missingNotifications.isNotEmpty()) {
            item {
                Card(
                    shape = CardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (missing.isNotEmpty()) BtPermissions.humanMessage(missing)
                            else "通知权限未授予，后台提醒可能不可见",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        TextButton(onClick = activity::requestBtPermissions) { Text("授权") }
                    }
                }
            }
        }
        item {
            Text(
                "设备",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (devices.isEmpty()) {
            item {
                Text(
                    "没有设备。请先在系统蓝牙中配对，或点上方搜索。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
        } else {
            items(devices, key = { it.address }) { device ->
                DeviceCard(activity, state, device)
            }
        }
    }
}

@Composable
private fun DeviceCard(activity: MainActivity, state: BtEngine.EngineState, device: BtDeviceInfo) {
    val connected = state.phase == ConnectionPhase.CONNECTED && state.peer?.address == device.address
    Card(
        Modifier.fillMaxWidth().clickable { activity.connectDevice(device) },
        shape = CardShape,
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    device.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${device.address} · ${if (device.bonded) "已配对" else "未配对"}" +
                        device.channelHint.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                FilledTonalButton(
                    onClick = { activity.connectDevice(device) },
                    enabled = !connected,
                ) {
                    Text(if (connected) "已连接" else if (device.bonded) "连接" else "配对")
                }
                TextButton(onClick = { activity.diagnose(device) }) {
                    Text("诊断", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private enum class TransferFilter(val label: String) {
    ALL("全部"),
    ACTIVE("进行中"),
    COMPLETED("已完成"),
    FAILED("失败"),
}

@Composable
private fun TransfersPage(activity: MainActivity) {
    val tasks = activity.tasksState
    var filter by remember { mutableStateOf(TransferFilter.ALL) }
    var showCompleted by remember { mutableStateOf(true) }
    val active = tasks.count { !it.state.terminal }
    val done = tasks.count { it.state == TaskState.COMPLETED }
    val failed = tasks.filter { it.state == TaskState.FAILED }
    val visible = tasks.filter { task ->
        when (filter) {
            TransferFilter.ALL -> showCompleted || task.state != TaskState.COMPLETED
            TransferFilter.ACTIVE -> !task.state.terminal
            TransferFilter.COMPLETED -> task.state == TaskState.COMPLETED
            TransferFilter.FAILED -> task.state == TaskState.FAILED
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                if (tasks.isEmpty()) "还没有传输任务"
                else "进行中 $active · 已完成 $done · 失败 ${failed.size} · 共 ${tasks.size}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (tasks.isNotEmpty()) {
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    TransferFilter.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = filter == option,
                            onClick = { filter = option },
                            shape = SegmentedButtonDefaults.itemShape(index, TransferFilter.entries.size),
                        ) {
                            Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (filter == TransferFilter.ALL) {
                        TextButton(onClick = { showCompleted = !showCompleted }) {
                            Text(if (showCompleted) "收起已完成" else "展开已完成")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (failed.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { failed.forEach { activity.retryTask(it.id) } },
                            contentPadding = PaddingValues(horizontal = 12.dp),
                        ) { Text("重试全部失败 (${failed.size})") }
                    }
                }
            }
        }
        if (visible.isEmpty()) {
            item {
                Column(Modifier.padding(vertical = 20.dp)) {
                    Text(
                        if (tasks.isEmpty()) {
                            "还没有任务。可以从文件、文件夹、下载目录、剪贴板导入，或在其他应用里分享给 Summer Link。"
                        } else {
                            "当前筛选没有任务。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (tasks.isEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = activity::showImportDialog,
                            modifier = Modifier.fillMaxWidth(),
                            shape = CircleShape,
                        ) { Text("导入书籍") }
                    }
                }
            }
        } else {
            items(visible, key = { it.id }) { task ->
                TaskCard(activity, task)
            }
        }
    }
}

@Composable
private fun TaskCard(activity: MainActivity, task: TransferTask) {
    var confirmDelete by remember(task.id) { mutableStateOf(false) }
    val canDelete = task.state == TaskState.COMPLETED ||
        task.state == TaskState.FAILED ||
        task.state == TaskState.CANCELLED
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    task.displayName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.background(
                        MaterialTheme.colorScheme.primaryContainer,
                        CircleShape,
                    ).padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        if (task.direction == TaskDirection.SEND) "发送" else "接收",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                statusText(task),
                style = MaterialTheme.typography.bodySmall,
                color = if (task.state == TaskState.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (task.state != TaskState.CANCELLED) {
                Spacer(Modifier.height(10.dp))
                if (task.state == TaskState.PREPARING || task.state == TaskState.QUEUED) {
                    LinearWavyProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                } else {
                    LinearWavyProgressIndicator(
                        progress = {
                            if (task.state == TaskState.COMPLETED) 1f else task.progress
                        },
                        modifier = Modifier.fillMaxWidth(),
                        color = when (task.state) {
                            TaskState.COMPLETED -> MaterialTheme.colorScheme.primary
                            TaskState.FAILED -> MaterialTheme.colorScheme.error
                            TaskState.PAUSED, TaskState.INTERRUPTED -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    sizeText(task),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (task.state == TaskState.WAITING_ACCEPT && task.direction == TaskDirection.RECEIVE) {
                    FilledTonalButton(
                        onClick = { activity.acceptOffer(task.id) },
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) { Text("接收") }
                } else if (task.state == TaskState.TRANSFERRING || task.state == TaskState.WAITING_ACCEPT) {
                    TextButton(onClick = { activity.pauseTask(task.id) }) { Text("暂停") }
                } else if (!task.state.terminal) {
                    TextButton(onClick = { activity.retryTask(task.id) }) { Text("继续") }
                }
                if (!task.state.terminal) {
                    TextButton(onClick = { activity.cancelTask(task.id) }) {
                        Text("取消", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (canDelete) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (task.state == TaskState.COMPLETED && task.direction == TaskDirection.RECEIVE) {
                Text(
                    if (BtUtil.isBackupArchive(task.fileName)) "已保存到 Summer Link · 备份"
                    else "已保存到 下载/SummerRead",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这条传输记录？") },
            text = {
                Text(
                    if (task.direction == TaskDirection.RECEIVE && task.state == TaskState.COMPLETED) {
                        "只从列表删除记录，已保存到下载目录的文件不会被删除。"
                    } else {
                        "只删除列表记录，不会删除书库中的源书籍。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        activity.deleteTask(task.id)
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}


@Composable
private fun SettingsPage(activity: MainActivity) {
    val state = activity.uiState
    val permissionsTick = activity.permissionsTick
    var name by remember(state.localName) { mutableStateOf(state.localName) }
    var testMessage by remember { mutableStateOf("") }
    val missing = remember(permissionsTick) {
        BtPermissions.missingForScan(activity) + BtPermissions.missingForNotifications(activity)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SettingsCard("本机名称") {
                Text(
                    "对方在搜索和任务里看到的名字",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = { activity.setLocalName(name) }) { Text("保存名称") }
            }
        }
        item {
            SettingsCard("接收") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("自动接收文件", modifier = Modifier.weight(1f))
                    Switch(
                        checked = activity.autoAcceptState,
                        onCheckedChange = activity::setAutoAccept,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "关闭时每次需要确认；已中断任务的恢复不会重复确认。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "接收位置：书籍 下载/SummerRead · 备份 Summer Link",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        item {
            val liveSupported = remember(permissionsTick) { LinkLiveUpdates.isSupported() }
            val liveAllowed = remember(permissionsTick) { LinkLiveUpdates.canPromote(activity) }
            SettingsCard("流体云 / 实时传输状态") {
                Text(
                    when {
                        !liveSupported -> "当前系统不支持实时活动通知，只能使用普通常驻通知。"
                        liveAllowed -> "已允许在流体云 / 锁屏实时显示传输进度。"
                        else -> "尚未允许在流体云 / 锁屏显示传输进度。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (liveSupported && liveAllowed) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (liveSupported) {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(onClick = { LinkLiveUpdates.openPromotionSettings(activity) }) {
                        Text(if (liveAllowed) "管理流体云权限" else "去开启流体云")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "开启后，正在发送或接收的文件进度会显示在顶部胶囊和锁屏实时卡片中；直接关闭实时通知不会影响传输。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SettingsCard("维护") {
                OutlinedButton(onClick = activity::clearHistory) { Text("清理已完成记录") }
                Spacer(Modifier.height(8.dp))
                Text(
                    "协议 v1 · 16 KiB 分块 · SHA-256 校验 · 断点续传",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SettingsCard("权限") {
                Text(
                    if (missing.isEmpty()) "蓝牙与通知权限已授予" else "缺少权限：${missing.size} 项",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (missing.isEmpty()) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = activity::requestBtPermissions) {
                    Text("授予蓝牙 / 通知权限")
                }
            }
        }
        item {
            SettingsCard("状态") {
                val version = remember {
                    try {
                        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "?"
                    } catch (_: Exception) {
                        "?"
                    }
                }
                Text(
                    "Summer Link $version · ${statusLine(state)} · ${state.localName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "连接会自动依次尝试 L2CAP / GATT / 经典 RFCOMM；失败时点设备右侧「诊断」查看手表广播的通道。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SettingsCard("诊断与维护") {
                Text(
                    "连接手表后可发送一条测试消息，确认通知与文本通道正常。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = testMessage,
                        onValueChange = { testMessage = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("给手表发一条测试消息") },
                        shape = RoundedCornerShape(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val text = testMessage.trim()
                            if (text.isNotEmpty() && activity.sendMessage(text)) testMessage = ""
                        },
                        enabled = state.phase == ConnectionPhase.CONNECTED,
                    ) { Text("发送") }
                }
            }
        }

    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

private fun statusLine(state: BtEngine.EngineState): String = when {
    !state.adapterAvailable -> "此手机没有蓝牙"
    !state.adapterEnabled -> "蓝牙未开启"
    state.phase == ConnectionPhase.CONNECTED -> "已连接 ${state.peer?.name ?: "手表"}"
    state.phase == ConnectionPhase.CONNECTING -> "正在连接…"
    state.phase == ConnectionPhase.HANDSHAKING -> "正在建立连接…"
    state.listening -> "等待手表连接"
    else -> "未连接"
}

private fun detailLine(state: BtEngine.EngineState): String {
    val peer = state.peer
    if (peer != null && state.phase == ConnectionPhase.CONNECTED) {
        val channel = state.channel
        val security = state.security?.let { " · $it" }.orEmpty()
        return if (channel.isNullOrBlank()) "${peer.model} · ${peer.app}$security"
        else "$channel · ${peer.model} · ${peer.app}$security"
    }
    state.lastError?.let { return it }
    return if (state.listening) {
        val channels = state.channels.ifBlank { "多通道" }
        "$channels 已启动，手表可以搜索并连接这台手机"
    } else {
        "打开蓝牙后搜索手表，或在手表端连接"
    }
}

private fun statusText(task: TransferTask): String {
    val state = when (task.state) {
        TaskState.PREPARING -> "准备中"
        TaskState.QUEUED -> "排队中"
        TaskState.WAITING_ACCEPT -> "等待对方确认"
        TaskState.TRANSFERRING -> if (task.direction == TaskDirection.SEND) "发送中" else "接收中"
        TaskState.PAUSED -> "已暂停"
        TaskState.INTERRUPTED -> "已中断，可继续"
        TaskState.COMPLETED -> "已完成"
        TaskState.FAILED -> task.error ?: "失败"
        TaskState.CANCELLED -> "已取消"
    }
    return "$state · ${task.peerName.ifBlank { "未连接" }}"
}

private fun sizeText(task: TransferTask): String {
    var text = "${BtUtil.formatBytes(task.confirmedOffset)} / ${BtUtil.formatBytes(task.size)} · ${(task.progress * 100).toInt()}%"
    if (task.state == TaskState.TRANSFERRING && task.startedAt > 0L) {
        val elapsed = (System.currentTimeMillis() - task.startedAt).coerceAtLeast(1000L)
        val speed = task.confirmedOffset * 1000L / elapsed
        if (speed > 0) text += " · ${BtUtil.formatBytes(speed)}/s"
    }
    return text
}

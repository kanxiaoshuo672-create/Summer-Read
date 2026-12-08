package com.dsh.watchreader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
fun ImportScreen(
    state: AppState,
    onBack: () -> Unit,
    onTransfer: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }

    fun runImport(docs: List<SafImport.Doc>) {
        if (docs.isEmpty()) {
            message = "没有可导入的 TXT 或 EPUB"
            return
        }
        busy = true
        done = 0
        total = docs.size
        message = null
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                SafImport.copyAll(context.contentResolver, Books.dir(context), docs) { count ->
                    done = count
                }
            }
            busy = false
            message = "已导入 $saved 本"
            if (saved > 0) state.touchLibrary()
        }
    }

    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val docs = withContext(Dispatchers.IO) { SafImport.fromUris(context.contentResolver, uris) }
            runImport(docs)
        }
    }

    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val docs = withContext(Dispatchers.IO) { SafImport.fromTree(context.contentResolver, uri) }
            runImport(docs)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 20.u, vertical = 20.u),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Text(
                text = "返回",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClick = onBack)
                    .padding(horizontal = 8.u, vertical = 2.u),
            )
        }
        Text(
            text = "导入书籍",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(2.u))
        Text(
            text = "手机传书，或从手表文件夹选择",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.u))

        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(22.u), strokeWidth = 2.u)
            Spacer(Modifier.height(6.u))
            Text(
                text = "正在导入 $done/$total",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else done.toFloat() / total },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.u, vertical = 6.u),
            )
        } else {
            ActionRow("手机传书", primary = true, onClick = onTransfer)
            ActionRow("选择文件") {
                files.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream", "application/zip", "*/*"))
            }
            ActionRow("选择文件夹") { folder.launch(null) }

            message?.let {
                Spacer(Modifier.height(6.u))
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ActionRow(text: String, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.u)
            .clip(CircleShape)
            .background(
                if (primary) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.u, vertical = 6.u),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (primary) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun TransferScreen(state: AppState, onBack: () -> Unit) {
    val context = LocalContext.current
    val session = remember { TransferSession(context) }
    var server by remember { mutableStateOf<TransferServer?>(null) }
    var attempts by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose { session.stop() }
    }

    LaunchedEffect(attempts) {
        server = withContext(Dispatchers.IO) { session.start() }
    }

    val status by session.status.collectAsState()
    val url = remember(server) { server?.takeIf { it.isRunning() }?.url() }
    val host = remember(server) { server?.host() }

    val qr by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, url) {
        value = if (url == null) null else withContext(Dispatchers.IO) {
            TransferSession.qrBitmap(url, 512)?.asImageBitmap()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 18.u, vertical = 18.u),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Text(
                text = "返回",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClick = onBack)
                    .padding(horizontal = 8.u, vertical = 2.u),
            )
        }
        Text(
            text = "手机传书",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )

        Spacer(Modifier.height(4.u))

        val image = qr
        if (image != null) {
            Box(
                modifier = Modifier
                    .size(116.u)
                    .background(androidx.compose.ui.graphics.Color.White, MaterialTheme.shapes.medium)
                    .padding(5.u),
            ) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .aspectRatio(1f),
                )
            }
            Spacer(Modifier.height(3.u))
            Text(
                text = host ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "同一 Wi-Fi 下扫码上传",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = if (server == null) "无法启动传书服务，端口可能被占用" else "未连接 Wi-Fi",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.u))
            FilledTonalButton(onClick = { attempts++ }) { Text("重试") }
        }

        val uploading = status
        if (uploading != null) {
            Spacer(Modifier.height(6.u))
            Text(
                text = uploading.name,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (uploading.saved) {
                Text(
                    text = "已保存",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                LaunchedEffect(uploading) { state.touchLibrary() }
            } else {
                LinearProgressIndicator(
                    progress = { uploading.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.u, vertical = 3.u),
                )
                Text(
                    text = "${(uploading.progress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

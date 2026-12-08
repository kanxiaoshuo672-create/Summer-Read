package com.dsh.watchreader

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class ShelfItem(
    val file: File,
    val progress: Int,
    val subtitle: String,
    val pinned: Boolean,
    val lastRead: Long,
    val started: Boolean,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    state: AppState,
    onOpen: (File, Int, Int) -> Unit,
    onSettings: () -> Unit,
    onImport: () -> Unit,
    onStats: () -> Unit,
    onBookmarks: () -> Unit,
) {
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<ShelfItem>?>(null) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(state.libraryVersion) {
        items = withContext(Dispatchers.IO) { loadShelf(context) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val shelf = items
        if (shelf == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("正在整理书架…", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.u, end = 14.u, top = 42.u, bottom = 66.u),
                verticalArrangement = Arrangement.spacedBy(6.u),
            ) {
                item("header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = "书架",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "${shelf.size} 本",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (shelf.isEmpty()) {
                    item("empty") {
                        Text(
                            text = "书架是空的。点下方「导入」从文件管理器添加 TXT 或 EPUB。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 16.u),
                        )
                    }
                }
                items(shelf, key = { it.file.name }) { item ->
                    BookRow(
                        item = item,
                        onOpen = {
                            onOpen(item.file, -1, 0)
                        },
                        onTogglePin = {
                            Prefs.setPinned(context, item.file.name, !item.pinned)
                            state.touchLibrary()
                        },
                        onDelete = { pendingDelete = item.file },
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 14.u, end = 14.u, bottom = 9.u),
            horizontalArrangement = Arrangement.spacedBy(5.u),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniAction("导入", Modifier.weight(1f)) {
                state.tap()
                onImport()
            }
            MiniAction("统计", Modifier.weight(1f), onStats)
            MiniAction("书签", Modifier.weight(1f), onBookmarks)
            MiniAction("设置", Modifier.weight(1f), onSettings)
        }
    }

    pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这本书？") },
            text = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    file.delete()
                    pendingDelete = null
                    state.touchLibrary()
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(
    item: ShelfItem,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = { menu = true },
                )
                .padding(horizontal = 12.u, vertical = 9.u),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.pinned) {
                    Text(
                        text = "置顶 · ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = Books.title(item.file),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(3.u))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (item.started) "${item.progress}%" else "未读",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(6.u))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.u)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((item.progress / 100f).coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(if (item.pinned) "取消置顶" else "置顶") },
                onClick = {
                    menu = false
                    onTogglePin()
                },
            )
            DropdownMenuItem(
                text = { Text("删除") },
                onClick = {
                    menu = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun MiniAction(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(vertical = 7.u),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

private fun loadShelf(context: Context): List<ShelfItem> =
    Books.list(context).map { file ->
        val key = file.name
        val progress = Prefs.percent(context, key)
        val chapter = Prefs.lastChapterTitle(context, key)
        ShelfItem(
            file = file,
            progress = progress,
            subtitle = if (chapter.isNullOrBlank()) "尚未开始" else chapter,
            pinned = Prefs.pinned(context, key),
            lastRead = Prefs.lastRead(context, key),
            started = !chapter.isNullOrBlank() || progress > 0,
        )
    }.sortedWith(
        compareByDescending<ShelfItem> { it.pinned }
            .thenByDescending { it.lastRead }
            .thenBy { it.file.name },
    )

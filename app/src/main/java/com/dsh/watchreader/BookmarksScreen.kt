package com.dsh.watchreader

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class BookmarkEntry(
    val book: String,
    val title: String,
    val bookmark: Bookmark,
)

@Composable
fun BookmarksScreen(onOpen: (String, Int, Int) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var entries by remember { mutableStateOf<List<BookmarkEntry>?>(null) }
    var version by remember { mutableStateOf(0) }

    LaunchedEffect(version) {
        entries = withContext(Dispatchers.IO) { loadBookmarks(context) }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 14.u, end = 14.u, top = 30.u, bottom = 22.u),
        verticalArrangement = Arrangement.spacedBy(4.u),
    ) {
        item("top") {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "书签",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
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
        }

        val list = entries
        if (list == null) {
            item("loading") {
                Text("正在读取…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (list.isEmpty()) {
            item("empty") {
                Text(
                    "还没有书签。阅读时长按菜单可以添加。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(list, key = { "${it.book}#${it.bookmark.chapter}:${it.bookmark.offset}" }) { entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { onOpen(entry.book, entry.bookmark.chapter, entry.bookmark.offset) }
                        .padding(horizontal = 10.u, vertical = 7.u),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${entry.bookmark.percent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = entry.bookmark.snippet.ifBlank { entry.bookmark.title },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun loadBookmarks(context: Context): List<BookmarkEntry> =
    Books.list(context).flatMap { file ->
        Bookmarks.list(context, file.name).map { bookmark ->
            BookmarkEntry(
                book = file.name,
                title = if (bookmark.title.isBlank()) Books.title(file) else bookmark.title,
                bookmark = bookmark,
            )
        }
    }.sortedByDescending { it.bookmark.createdAt }

package com.dsh.watchreader

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import java.io.File
import kotlin.math.max

private data class BookStat(val file: File, val seconds: Int, val percent: Int)

@Composable
fun StatsScreen(onOpen: (String, Int, Int) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var stats by remember { mutableStateOf<StatsSnapshot?>(null) }

    LaunchedEffect(Unit) {
        stats = withContext(Dispatchers.IO) { loadStats(context) }
    }

    val snapshot = stats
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
                    text = "统计",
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

        if (snapshot == null) {
            item("loading") {
                Text(
                    "正在统计…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@LazyColumn
        }

        item("overview") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(vertical = 9.u),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Metric("今日", Prefs.durationShort(snapshot.today))
                Metric("本周", Prefs.durationShort(snapshot.week))
                Metric("累计", Prefs.durationShort(snapshot.total))
            }
        }

        item("week") {
            WeekBars(snapshot.weekSeconds)
        }

        item("section") {
            Text(
                text = "按书统计",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.u, bottom = 2.u),
            )
        }

        if (snapshot.books.isEmpty()) {
            item("empty") {
                Text(
                    "还没有阅读记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        items(snapshot.books, key = { it.file.name }) { book ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable { onOpen(book.file.name, Prefs.chapter(context, book.file.name), Prefs.offset(context, book.file.name)) }
                    .padding(horizontal = 10.u, vertical = 7.u),
            ) {
                Text(
                    text = Books.title(book.file),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = Prefs.durationShort(book.seconds),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${book.percent}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

private data class StatsSnapshot(
    val today: Int,
    val week: Int,
    val total: Int,
    val weekSeconds: IntArray,
    val books: List<BookStat>,
)

private fun loadStats(context: Context): StatsSnapshot {
    val days = Prefs.weekSecondsByDay(context)
    val books = Books.list(context).map { file ->
        BookStat(file, Prefs.bookSeconds(context, file.name), Prefs.percent(context, file.name))
    }.sortedByDescending { it.seconds }
    return StatsSnapshot(
        today = Prefs.todaySeconds(context),
        week = days.sum(),
        total = Prefs.totalSeconds(context),
        weekSeconds = days,
        books = books,
    )
}

@Composable
private fun Metric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val DAY_LABELS = arrayOf("一", "二", "三", "四", "五", "六", "日")

@Composable
private fun WeekBars(seconds: IntArray) {
    val peak = max(1, seconds.maxOrNull() ?: 1)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.u)
            .padding(top = 4.u),
        horizontalArrangement = Arrangement.spacedBy(4.u),
        verticalAlignment = Alignment.Bottom,
    ) {
        seconds.forEachIndexed { index, value ->
            val ratio = (value.toFloat() / peak).coerceIn(0f, 1f)
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.u * ratio.coerceAtLeast(0.06f))
                        .clip(CircleShape)
                        .background(
                            if (value > 0) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHighest,
                        ),
                )
                Text(
                    text = DAY_LABELS[index],
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

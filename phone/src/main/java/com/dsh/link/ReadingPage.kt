@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.dsh.link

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.dsh.srbt.model.BtUtil
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")

/**
 * 阅读时长页：读取 Summer Link 收到的最近一份 Summer Read 备份，展示今日 / 本周 /
 * 累计、七日柱状、每日明细和按书籍汇总。数据只读，空状态直接告诉用户如何从手表备份。
 */
@Composable
internal fun ReadingPage(activity: MainActivity, refreshKey: Int) {
    val context = activity
    var snapshot by remember { mutableStateOf<LinkReadingSnapshot?>(null) }
    var backupCount by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refreshKey) {
        loading = true
        error = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching { LinkBackups.latest(context) to LinkBackups.backupCount(context) }
        }
        snapshot = loaded.getOrNull()?.first
        backupCount = loaded.getOrNull()?.second ?: 0
        error = loaded.exceptionOrNull()?.message
        loading = false
    }

    val data = snapshot
    val details = remember(data) { data?.dayBooks?.groupBy { it.date }.orEmpty() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (loading) {
            item { LoadingCard() }
        } else if (data == null) {
            item { EmptyReadingCard(backupCount, error) }
        } else {
            item { SourceCard(data, backupCount) }
            item { SummaryCard(data) }
            item { SectionLabel("每日记录", "点日期查看当天的每本书") }
            val days = data.days.filter { it.seconds > 0 }.sortedByDescending { it.date }
            if (days.isEmpty()) {
                item { HintCard("这份备份只有按书籍汇总，没有单日阅读记录。") }
            } else {
                items(days) { day ->
                    DayCard(day, details[day.date].orEmpty(), data.zone)
                }
            }
            item { SectionLabel("按书籍", "共 ${data.books.count { it.seconds > 0 }} 本") }
            val books = data.books.filter { it.seconds > 0 }
                .sortedWith(compareByDescending<LinkBookReading> { it.seconds }.thenBy { it.name })
            if (books.isEmpty()) {
                item { HintCard("这份备份没有单本书的时长记录。") }
            } else {
                items(books) { BookCard(it) }
            }
        }
    }
}

@Composable
private fun LoadingCard() {
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(16.dp)) {
            Text("正在读取阅读记录…", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun EmptyReadingCard(backupCount: Int, error: String?) {
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(16.dp)) {
            Text("还没有阅读记录", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "在 Summer Read 打开「数据备份」，点「备份到 Summer Link」。备份会保存在手机里，" +
                    "并在这里显示今日、本周、累计时长和每日明细。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (backupCount > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "已保存 $backupCount 份备份，但还没有可展示的阅读时长。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "读取失败：$error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SourceCard(data: LinkReadingSnapshot, backupCount: Int) {
    val zone = data.zone
    Card(
        Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("阅读记录", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(
                data.backupName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            val full = data.categories.containsAll(FULL_CATEGORIES)
            Text(
                "${formatDateTime(data.backupCreatedAt, zone)} · ${if (full) "全量备份" else "部分备份"} · " +
                    BtUtil.formatBytes(data.archiveSize),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (backupCount > 1) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "本机共保存 $backupCount 份备份",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SummaryCard(data: LinkReadingSnapshot) {
    val zone = data.zone
    val today = LocalDate.now(zone)
    val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
    val weekKeys = (0..6).map { monday.plusDays(it.toLong()).toString() }
    val dayMap = remember(data) { data.days.associate { it.date to it.seconds } }
    val week = weekKeys.map { dayMap[it] ?: 0 }
    val todayIndex = today.dayOfWeek.value - 1
    val todaySeconds = dayMap[today.toString()] ?: 0

    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("今日", formatDuration(todaySeconds), Modifier.weight(1f), true)
                Metric("本周", formatDuration(week.sum()), Modifier.weight(1f), false)
                Metric("累计", formatDuration(data.totalSeconds), Modifier.weight(1f), false)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "本周每日",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            WeekBars(week, todayIndex)
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier, highlight: Boolean) {
    Column(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WeekBars(week: List<Int>, todayIndex: Int) {
    val max = (week.maxOrNull() ?: 0).coerceAtLeast(1)
    Row(
        Modifier.fillMaxWidth().height(96.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        week.forEachIndexed { index, seconds ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.fillMaxWidth().height(66.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val fraction = seconds.toFloat() / max
                    val height = if (seconds <= 0) 2.dp else (60f * fraction).coerceAtLeast(4f).dp
                    val color = when {
                        seconds <= 0 -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        index == todayIndex -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                    }
                    Box(
                        Modifier.fillMaxWidth(0.55f)
                            .height(height)
                            .background(color, RoundedCornerShape(5.dp)),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    WEEKDAY_LABELS[index],
                    style = MaterialTheme.typography.labelSmall,
                    color = if (index == todayIndex) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

@Composable
private fun DayCard(day: LinkDayReading, details: List<LinkDayBookReading>, zone: ZoneId) {
    var expanded by remember(day.date) { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().clickable { expanded = !expanded },
        shape = CardShape,
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(dateLabel(day.date, zone), style = MaterialTheme.typography.titleSmall)
                    val count = details.count { it.seconds > 0 }
                    if (count > 0) {
                        Text(
                            "$count 本书有当天明细",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(formatDuration(day.seconds), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                if (details.isEmpty()) {
                    Text(
                        "这份备份没有当天的单书明细。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    details.sortedWith(compareByDescending<LinkDayBookReading> { it.seconds }.thenBy { it.name })
                        .forEach { entry ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    entry.name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    formatDuration(entry.seconds),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                }
            }
        }
    }
}

@Composable
private fun BookCard(book: LinkBookReading) {
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                book.name,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                formatDuration(book.seconds),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun SectionLabel(title: String, hint: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            hint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HintCard(text: String) {
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Text(
            text,
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "0分"
    if (seconds < 60) return "不足1分"
    val minutes = seconds / 60
    if (minutes < 60) return "${minutes}分"
    val hours = minutes / 60
    val rest = minutes % 60
    return if (rest == 0) "${hours}小时" else "${hours}小时${rest}分"
}

private fun dateLabel(date: String, zone: ZoneId): String {
    val parsed = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    val week = WEEKDAY_LABELS[parsed.dayOfWeek.value - 1]
    val year = LocalDate.now(zone).year
    return if (parsed.year == year) {
        "${parsed.monthValue}月${parsed.dayOfMonth}日 · 周$week"
    } else {
        "${parsed.year}年${parsed.monthValue}月${parsed.dayOfMonth}日 · 周$week"
    }
}

private fun formatDateTime(epochMs: Long, zone: ZoneId): String {
    if (epochMs <= 0L) return "时间未知"
    return runCatching {
        Instant.ofEpochMilli(epochMs)
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault()))
    }.getOrDefault("时间未知")
}

private val FULL_CATEGORIES = setOf(
    "BOOKS",
    "READING_STATS",
    "BOOKMARKS",
    "READING_PROGRESS",
    "SETTINGS",
)

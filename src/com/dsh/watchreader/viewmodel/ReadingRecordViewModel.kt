package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.SeriesTitle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToLong
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingStatisticsSource
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 一本书或一个合集的全部阅读记录（永久保留，不再裁剪 14/30 天）。
 *
 * 字数来自「当天新增百分点 × 已缓存全书字数」：只有进度向前时累计，
 * 回看/跳章不会重复算字数；全书字数未统计时先显示“—”，后台补齐后再刷新。
 */
/** 详情页只聚合当前书籍身份；旧数据没有身份时才回退按文件名匹配。 */
internal fun filterReadingDays(
    days: List<DayBookReading>,
    targetNames: Set<String>,
    targetIds: Set<String>,
): List<DayBookReading> = days.filter { record ->
    if (record.bookId.isNotBlank()) record.bookId in targetIds else record.book in targetNames
}

internal class ReadingRecordViewModel(
    private val catalog: BookCatalog,
    private val stats: ReadingStatisticsSource,
    private val requestedTitle: String,
    private val names: List<String>,
) : ViewModel() {
    data class DayReading(
        val date: String,
        val shortDate: String,
        val weekday: String,
        val seconds: Int,
        val chars: Long,
    ) {
        val speed: Int?
            get() = if (chars > 0 && seconds > 0) ((chars * 60) / seconds).toInt() else null
    }

    data class Volume(
        val name: String,
        val title: String,
        val percent: Int,
        val seconds: Int,
        val chars: Long,
        val speed: Int?,
    )

    data class State(
        val title: String = "",
        val group: Boolean = false,
        val bookCount: Int = 1,
        val totalSeconds: Int = 0,
        val todaySeconds: Int = 0,
        val weekSeconds: Int = 0,
        val percent: Int = 0,
        val readCount: Int = 0,
        val totalChars: Long = 0,
        val speed: Int? = null,
        val chart: List<DayReading> = emptyList(),
        val rows: List<DayReading> = emptyList(),
        val volumes: List<Volume> = emptyList(),
        val lastRead: Long = 0,
        val missingWords: Boolean = false,
    )

    private val mutableState = MutableStateFlow(
        State(title = requestedTitle, group = names.size > 1, bookCount = names.size),
    )
    val state = mutableState.asStateFlow()
    private val targets = names.toHashSet()
    private var refreshJob: Job? = null
    private var wordJob: Job? = null

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val next = withContext(Dispatchers.IO) { build() }
            mutableState.value = next
            if (next.missingWords) loadMissingWordCounts()
        }
    }

    private fun build(): State {
        val all = catalog.books().filter { it.name in targets }.associateBy { it.name }
        val books = names.mapNotNull { all[it] }
        val words = books.associate { it.name to catalog.cachedWordCount(it.name) }
        val targetIds = names.mapNotNull { stats.bookIdFor(it) }.toHashSet()
        val days = filterReadingDays(stats.dayBookStats(), targets, targetIds)
        val today = LocalDate.now()

        val secondsByDay = HashMap<String, Int>()
        val charsByDay = HashMap<String, Long>()
        for (entry in days) {
            val count = words[entry.book] ?: 0L
            secondsByDay[entry.date] = (secondsByDay[entry.date] ?: 0) + entry.seconds
            if (count > 0 && entry.progress > 0) {
                val chars = (entry.progress * count / 100.0).roundToLong()
                charsByDay[entry.date] = (charsByDay[entry.date] ?: 0L) + chars
            }
        }

        fun day(key: String) = DayReading(
            date = key,
            shortDate = key.substring(5),
            weekday = weekday(key),
            seconds = secondsByDay[key] ?: 0,
            chars = charsByDay[key] ?: 0L,
        )

        // 图表仍看最近 7 天；下面的明细列出全部历史（永久记录）。
        val chart = (6 downTo 0).map { today.minusDays(it.toLong()).toString() }.map(::day)
        val rows = (secondsByDay.keys + charsByDay.keys)
            .distinct()
            .sortedDescending()
            .map(::day)
            .filter { it.seconds > 0 || it.chars > 0 }

        val totalSeconds = books.sumOf { it.seconds }
        val totalChars = books.sumOf { book ->
            val count = words[book.name] ?: 0L
            if (count <= 0L) 0L else (book.progress.percent.coerceIn(0, 100) * count / 100.0).roundToLong()
        }
        val percent = if (books.isEmpty()) 0 else if (books.size == 1) {
            books.first().progress.percent.coerceIn(0, 100)
        } else {
            (books.sumOf { it.progress.percent.coerceIn(0, 100) } / books.size).coerceIn(0, 100)
        }
        val speed = if (totalSeconds >= 30 && totalChars > 0) {
            ((totalChars * 60) / totalSeconds).toInt()
        } else {
            null
        }
        val volumes = books.map { book ->
            val count = words[book.name] ?: 0L
            val chars = if (count > 0) (book.progress.percent.coerceIn(0, 100) * count / 100.0).roundToLong() else 0L
            Volume(
                name = book.name,
                title = com.dsh.watchreader.data.SeriesTitle.baseTitle(book.name),
                percent = book.progress.percent.coerceIn(0, 100),
                seconds = book.seconds,
                chars = chars,
                speed = if (book.seconds >= 30 && chars > 0) ((chars * 60) / book.seconds).toInt() else null,
            )
        }
        val weekKeys = ReadingDays.weekKeys().toHashSet()
        return State(
            title = requestedTitle,
            group = books.size > 1,
            bookCount = books.size,
            totalSeconds = totalSeconds,
            todaySeconds = secondsByDay[today.toString()] ?: 0,
            weekSeconds = days.filter { it.date in weekKeys }.sumOf { it.seconds },
            percent = percent,
            readCount = books.count { it.progress.percent >= 100 },
            totalChars = totalChars,
            speed = speed,
            chart = chart,
            rows = rows,
            volumes = volumes,
            lastRead = books.maxOfOrNull { it.progress.lastRead } ?: 0L,
            missingWords = books.any { words[it.name] == null },
        )
    }

    /** 详情页只统计这几本，后台补字数即可；大 EPUB 单本限时，失败就保持“—”。 */
    private fun loadMissingWordCounts() {
        if (wordJob?.isActive == true) return
        wordJob = viewModelScope.launch(Dispatchers.IO) {
            for (name in names) {
                if (catalog.cachedWordCount(name) != null) continue
                try {
                    withTimeoutOrNull(WORD_TIMEOUT_MS) {
                        runInterruptible(Dispatchers.IO) { catalog.countWords(name) }
                    }
                } catch (_: Exception) {
                    // 计数失败不阻塞页面；下次进入详情再试。
                }
            }
            mutableState.value = build()
        }
    }

    private fun weekday(key: String): String {
        return try {
            WEEKDAYS[LocalDate.parse(key).dayOfWeek.value - 1]
        } catch (_: Exception) {
            ""
        }
    }

    private companion object {
        const val WORD_TIMEOUT_MS = 15_000L
        val WEEKDAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    }
}

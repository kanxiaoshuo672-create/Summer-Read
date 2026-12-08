package com.dsh.watchreader

import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun ReaderScreen(
    state: AppState,
    dest: Dest.Reader,
    onExit: () -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    var book by remember { mutableStateOf<Book?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(dest.file) {
        withContext(Dispatchers.IO) {
            runCatching { Books.open(File(Books.dir(context), dest.file)) }
        }.onSuccess { book = it }.onFailure { error = it.message ?: "无法打开这本书" }
    }

    val opened = book
    if (opened == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            if (error == null) {
                CircularProgressIndicator(modifier = Modifier.size(26.u), strokeWidth = 2.u)
            } else {
                Text(
                    text = error.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 20.u),
                )
            }
        }
        return
    }

    ReaderContent(state, opened, dest, onExit, onSettings)
}

@Composable
private fun ReaderContent(
    state: AppState,
    book: Book,
    dest: Dest.Reader,
    onExit: () -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val name = book.file().name

    val initialChapter = remember {
        if (dest.chapter >= 0) dest.chapter else Prefs.chapter(context, name)
    }
    val initialOffset = remember {
        if (dest.chapter >= 0) dest.offset else Prefs.offset(context, name)
    }

    var chapterIndex by remember { mutableIntStateOf(initialChapter.coerceIn(0, (book.chapterCount() - 1).coerceAtLeast(0))) }
    var chapter by remember { mutableStateOf<Chapter?>(null) }
    var loadedIndex by remember { mutableIntStateOf(-1) }
    var pendingScroll by remember { mutableIntStateOf(initialOffset) }
    var menu by remember { mutableStateOf(false) }
    var toc by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var searchChapter by remember { mutableIntStateOf(-1) }
    var searchOffset by remember { mutableIntStateOf(0) }
    var searchLength by remember { mutableIntStateOf(0) }
    var auto by remember { mutableStateOf(false) }
    var viewport by remember { mutableIntStateOf(0) }

    val listState = rememberLazyListState()

    BackHandler(enabled = menu || toc) {
        menu = false
        toc = false
    }

    LaunchedEffect(chapterIndex) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { book.chapter(chapterIndex) }.getOrElse { Chapter() }
        }
        chapter = loaded
        loadedIndex = chapterIndex
    }

    val blocks = chapter?.blocks ?: emptyList()
    val offsets = remember(blocks) {
        val out = IntArray(blocks.size)
        var count = 0
        for (i in blocks.indices) {
            out[i] = count
            val b = blocks[i]
            if (b.type == Block.TEXT || b.type == Block.HEADING) count += b.text?.length ?: 0
        }
        out
    }

    LaunchedEffect(loadedIndex) {
        if (loadedIndex < 0) return@LaunchedEffect
        var target = 0
        for (i in blocks.indices) {
            if (offsets[i] <= pendingScroll) target = i else break
        }
        listState.scrollToItem(target)
        pendingScroll = 0
    }

    fun savePosition() {
        val current = chapter ?: return
        val index = listState.firstVisibleItemIndex
        val offset = offsets.getOrElse(index) { 0 }
        val percent = book.percent(chapterIndex, offset, current.chars)
        Prefs.setPos(context, name, chapterIndex, offset, percent)
        Prefs.setLastChapterTitle(context, name, book.chapterTitle(chapterIndex))
        Prefs.setLastRead(context, name, System.currentTimeMillis())
    }

    fun openChapter(index: Int) {
        if (index !in 0 until book.chapterCount()) return
        chapterIndex = index
        pendingScroll = 0
        searchChapter = -1
    }

    fun currentOffset(): Int = offsets.getOrElse(listState.firstVisibleItemIndex) { 0 }

    fun addBookmark() {
        val current = chapter ?: return
        val index = listState.firstVisibleItemIndex
        if (Bookmarks.hasNear(context, name, chapterIndex, currentOffset())) return
        val block = blocks.getOrNull(index)
        val local = (currentOffset() - offsets.getOrElse(index) { 0 }).coerceAtLeast(0)
        val snippet = block?.text?.toString().orEmpty()
            .let { if (local < it.length) it.substring(local) else "" }
            .replace(Regex("[\\s\\u3000]+"), " ")
            .trim()
            .take(32)
            .ifBlank { book.chapterTitle(chapterIndex) }
        Bookmarks.add(
            context,
            name,
            Bookmark(
                chapterIndex,
                currentOffset(),
                book.percent(chapterIndex, currentOffset(), current.chars),
                book.chapterTitle(chapterIndex),
                snippet,
                System.currentTimeMillis(),
            ),
        )
        state.tap()
    }

    DisposableEffect(book) {
        Prefs.setLastBook(context, name)
        Prefs.setReadingActive(context, true)
        val startedAt = System.currentTimeMillis()
        onDispose {
            savePosition()
            val seconds = ((System.currentTimeMillis() - startedAt) / 1000).toInt()
            if (seconds > 0) Prefs.addReading(context, name, seconds, startedAt)
            Prefs.setReadingActive(context, false)
            book.close()
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { savePosition() }
    }

    LaunchedEffect(auto, chapterIndex) {
        if (!auto) return@LaunchedEffect
        var last = 0L
        while (isActive) {
            val dt = withFrameNanos { now ->
                val delta = if (last == 0L) 0f else (now - last) / 1_000_000_000f
                last = now
                delta
            }
            if (dt > 0f) {
                listState.scrollBy(state.autoSpeed * dt.coerceAtMost(0.12f))
            }
            if (!listState.canScrollForward) {
                if (chapterIndex + 1 < book.chapterCount()) {
                    pendingScroll = 0
                    chapterIndex += 1
                } else {
                    auto = false
                    break
                }
            }
        }
    }

    val scale = LocalDimens.current.scale
    val widthDp = LocalConfiguration.current.screenWidthDp.toFloat()
    val padX = 30f * scale
    val padTop = 40f * scale
    val padBottom = 50f * scale
    val family = when (state.fontFace) {
        0 -> FontFamily.Default
        2 -> FontFamily.Serif
        else -> FontFamily.SansSerif
    }
    val bodyStyle = MaterialTheme.typography.bodyLarge.copy(
        fontFamily = family,
        fontSize = (state.fontSize * scale).sp,
        lineHeight = (state.fontSize * scale * state.lineSpacing / 100f).sp,
        color = MaterialTheme.colorScheme.onSurface,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { event ->
                    val delta = Prefs.crownScrollDp(context, event.verticalScrollPixels) * density.density
                    scope.launch { listState.scrollBy(delta) }
                    true
                }
                .pointerInput(state.tapToPage) {
                    detectTapGestures(
                        onTap = { position ->
                            if (!state.tapToPage) return@detectTapGestures
                            val half = size.height / 2f
                            val amount = if (position.y < half) -size.height * 0.85f else size.height * 0.85f
                            scope.launch { listState.scrollBy(amount) }
                        },
                        onLongPress = {
                            state.tap()
                            menu = true
                        },
                    )
                }
                .onSizeChanged { viewport = it.height },
            contentPadding = PaddingValues(top = padTop.dp, bottom = padBottom.dp),
            verticalArrangement = Arrangement.spacedBy(7f.u),
        ) {
            if (chapterIndex > 0) {
                item("prev") {
                    NavRow(
                        text = "‹ 上一章 · ${book.chapterTitle(chapterIndex - 1)}",
                        primary = false,
                        modifier = Modifier.padding(start = padX.dp, end = padX.dp, top = 4f.u),
                    ) { openChapter(chapterIndex - 1) }
                }
            }

            itemsIndexed(blocks) { index, block ->
                val b = block
                when (b.type) {
                    Block.TEXT, Block.HEADING -> {
                        val factor = if (b.type == Block.HEADING) {
                            when (b.level) {
                                1, 2 -> 1.35f
                                3, 4 -> 1.18f
                                else -> 1.08f
                            }
                        } else 1f
                        val style = bodyStyle.copy(
                            fontWeight = if (b.type == Block.HEADING) FontWeight.Bold else null,
                            fontSize = (state.fontSize * scale * factor).sp,
                            lineHeight = (state.fontSize * scale * factor * state.lineSpacing / 100f).sp,
                            textAlign = when {
                                b.center || b.alignment == "center" -> TextAlign.Center
                                b.alignment == "right" || b.alignment == "end" -> TextAlign.End
                                b.type == Block.TEXT && (b.alignment == null || b.alignment == "justify") -> TextAlign.Justify
                                else -> TextAlign.Start
                            },
                        )
                        val em = state.fontSize * scale
                        val indent = cssLength(
                            value = b.textIndent,
                            em = em,
                            width = widthDp,
                            fallback = if (b.type == Block.TEXT && state.cleanText
                                && (b.text?.firstOrNull() != ' ' && b.text?.firstOrNull() != '\u3000')
                            ) em * 2f else 0f,
                        )
                        val annotated = remember(b.text, state.cleanText) {
                            b.text?.let { Typo.of(it, state.cleanText) }
                        }
                        val highlight = MaterialTheme.colorScheme.primaryContainer
                        val shown = remember(annotated, chapterIndex, searchChapter, searchOffset, searchLength, index) {
                            val base = annotated
                            if (base == null || chapterIndex != searchChapter || searchLength <= 0) {
                                base
                            } else {
                                val start = (searchOffset - offsets[index]).coerceIn(0, base.length)
                                val end = (searchOffset + searchLength - offsets[index]).coerceIn(0, base.length)
                                if (start >= end) base else androidx.compose.ui.text.buildAnnotatedString {
                                    append(base)
                                    addStyle(SpanStyle(background = highlight), start, end)
                                }
                            }
                        }
                        Text(
                            text = shown ?: return@itemsIndexed,
                            style = style.copy(textIndent = TextIndent(firstLine = indent.sp)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = (padX + cssLength(b.marginLeft, em, widthDp, 0f)).dp,
                                    end = (padX + cssLength(b.marginRight, em, widthDp, 0f)).dp,
                                    top = cssLength(b.marginTop, em, widthDp, 0f).dp,
                                    bottom = cssLength(b.marginBottom, em, widthDp, 0f).dp,
                                ),
                        )
                    }

                    Block.IMAGE -> {
                        ImageBlock(
                            book = book,
                            path = b.image,
                            widthPx = (widthDp - padX * 2) * density.density,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = padX.dp, vertical = 4.u),
                        )
                    }

                    Block.HR -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = padX.dp, vertical = 8.u),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }

                    Block.NAV_PREV, Block.NAV_NEXT -> {
                        NavRow(
                            text = b.text?.toString().orEmpty(),
                            primary = b.type == Block.NAV_NEXT,
                            modifier = Modifier.padding(start = padX.dp, end = padX.dp, top = 4f.u),
                        ) {
                            openChapter(if (b.type == Block.NAV_NEXT) chapterIndex + 1 else chapterIndex - 1)
                        }
                    }

                    Block.END -> {
                        Text(
                            text = b.text?.toString() ?: "— 全书完 —",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = padX.dp, vertical = 12.u),
                        )
                    }
                }
            }

            if (chapterIndex + 1 < book.chapterCount()) {
                item("next") {
                    NavRow(
                        text = "下一章 · ${book.chapterTitle(chapterIndex + 1)} ›",
                        primary = true,
                        modifier = Modifier.padding(start = padX.dp, end = padX.dp, top = 4f.u, bottom = 6f.u),
                    ) { openChapter(chapterIndex + 1) }
                }
            } else {
                item("end") {
                    Text(
                        text = "— 全书完 —",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = padX.dp, vertical = 12.u),
                    )
                }
            }
        }

        ReaderChrome(
            title = book.chapterTitle(chapterIndex),
            percent = book.percent(chapterIndex, offsets.getOrElse(listState.firstVisibleItemIndex) { 0 }, chapter?.chars ?: 0),
            auto = auto,
            speed = state.autoSpeed,
            onToggleAuto = {
                auto = !auto
                state.tap()
            },
        )

        if (menu) {
            val bookmarked = Bookmarks.hasNear(context, name, chapterIndex, currentOffset())
            ReaderMenu(
                book = book,
                chapterIndex = chapterIndex,
                auto = auto,
                bookmarked = bookmarked,
                onAutoChange = { auto = it },
                onBookmark = { addBookmark() },
                onToc = {
                    menu = false
                    toc = true
                },
                onSearch = {
                    menu = false
                    search = true
                },
                onPrev = {
                    menu = false
                    if (chapterIndex > 0) openChapter(chapterIndex - 1)
                },
                onNext = {
                    menu = false
                    if (chapterIndex + 1 < book.chapterCount()) openChapter(chapterIndex + 1)
                },
                onSettings = {
                    menu = false
                    savePosition()
                    onSettings()
                },
                onExit = {
                    menu = false
                    onExit()
                },
            )
        }

        if (toc) {
            Toc(
                book = book,
                current = chapterIndex,
                onPick = {
                    toc = false
                    openChapter(it)
                },
                onDismiss = { toc = false },
            )
        }

        if (search) {
            SearchOverlay(
                book = book,
                onPick = { ch, off, len ->
                    search = false
                    searchChapter = ch
                    searchOffset = off
                    searchLength = len
                    if (ch == chapterIndex) {
                        var target = 0
                        for (i in blocks.indices) {
                            if (offsets[i] <= off) target = i else break
                        }
                        scope.launch { listState.scrollToItem(target) }
                    } else {
                        pendingScroll = off
                        chapterIndex = ch
                    }
                },
                onClose = { search = false },
            )
        }
    }
}

private fun cssLength(value: String?, em: Float, width: Float, fallback: Float): Float {
    if (value == null) return fallback
    val raw = value.trim().lowercase(Locale.US)
    if (raw.isEmpty()) return fallback
    return try {
        var multiplier = 1f
        var number = raw
        when {
            raw.endsWith("rem") -> {
                multiplier = em
                number = raw.dropLast(3)
            }
            raw.endsWith("em") -> {
                multiplier = em
                number = raw.dropLast(2)
            }
            raw.endsWith("pt") -> {
                multiplier *= 4f / 3f
                number = raw.dropLast(2)
            }
            raw.endsWith("px") -> number = raw.dropLast(2)
            raw.endsWith("%") -> {
                multiplier = width / 100f
                number = raw.dropLast(1)
            }
        }
        val result = number.toFloat() * multiplier
        if (result.isFinite()) result.coerceIn(-width * 0.25f, width * 0.35f) else fallback
    } catch (e: Exception) {
        fallback
    }
}

@Composable
private fun NavRow(text: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (primary) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (primary) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 10.u, vertical = 10.u),
        )
    }
}

@Composable
private fun ImageBlock(book: Book, path: String?, widthPx: Float, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path) {
        if (path == null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { book.image(path, widthPx.toInt().coerceAtLeast(1)) }.getOrNull()?.asImageBitmap()
        }
    }
    val image = bitmap
    if (image == null) {
        Box(
            modifier = modifier
                .height(70.u)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.u), strokeWidth = 2.u)
        }
    } else {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1)),
        )
    }
}

@Composable
private fun BoxScope.ReaderChrome(
    title: String,
    percent: Int,
    auto: Boolean,
    speed: Int,
    onToggleAuto: () -> Unit,
) {
    val scale = LocalDimens.current.scale
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
        }
    }
    val clock by produceState(initialValue = clockText()) {
        while (true) {
            delay(20_000)
            value = clockText()
        }
    }
    val onSurface = MaterialTheme.colorScheme.onSurfaceVariant
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val pillColor = if (auto) primary else MaterialTheme.colorScheme.surfaceContainerHigh
    val pillText = if (auto) onPrimary else MaterialTheme.colorScheme.onSurfaceVariant

    Canvas(modifier = Modifier.fillMaxSize()) {
        val radius = min(size.width, size.height) / 2f - 2f * scale * density
        val arcRect = Rect(
            left = size.width / 2f - radius,
            top = size.height / 2f - radius,
            right = size.width / 2f + radius,
            bottom = size.height / 2f + radius,
        )
        val path = Path().apply { addArc(arcRect, 195f, 150f) }
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            paint.textSize = 12f * scale * density
            paint.color = onSurface.copy(alpha = 0.82f).toArgb()
            val shown = if (title.length > 20) title.take(19) + "…" else title
            val width = paint.measureText(shown)
            val arcLength = (Math.PI * radius * 150f / 180f).toFloat()
            native.drawTextOnPath(shown, path.asAndroidPath(), ((arcLength - width) / 2f).coerceAtLeast(0f), 16f * scale * density, paint)
        }

        val cx = size.width / 2f
        val cy = size.height / 2f
        val ring = min(size.width, size.height) / 2f - 7f * scale * density
        val step = (10.5f * scale * density) / ring
        paint.textSize = 9.5f * scale * density
        paint.textAlign = Paint.Align.CENTER
        val metrics = paint.fontMetrics
        val baseline = (metrics.descent - metrics.ascent) / 2f - metrics.descent

        val pct = "$percent%"
        paint.color = onSurface.copy(alpha = 0.8f).toArgb()
        for (i in pct.indices) {
            val angle = Math.PI - (i - (pct.length - 1) / 2.0) * step
            val x = (cx + ring * cos(angle)).toFloat()
            val y = (cy + ring * sin(angle)).toFloat()
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.save()
                native.translate(x, y)
                native.rotate((Math.toDegrees(angle) - 90.0).toFloat())
                native.drawText(pct, i, i + 1, 0f, baseline, paint)
                native.restore()
            }
        }

        paint.color = onSurface.copy(alpha = 0.76f).toArgb()
        for (i in clock.indices) {
            val angle = (i - (clock.length - 1) / 2.0) * step
            val x = (cx + ring * cos(angle)).toFloat()
            val y = (cy + ring * sin(angle)).toFloat()
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.save()
                native.translate(x, y)
                native.rotate((Math.toDegrees(angle) + 90.0).toFloat())
                native.drawText(clock, i, i + 1, 0f, baseline, paint)
                native.restore()
            }
        }
        paint.textAlign = Paint.Align.LEFT
    }

    Surface(
        onClick = onToggleAuto,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 4f.u),
        shape = CircleShape,
        color = pillColor,
    ) {
        Text(
            text = if (auto) "❚❚ $speed px/s" else "▶ 自动滚屏",
            style = MaterialTheme.typography.labelSmall,
            color = pillText,
            modifier = Modifier.padding(horizontal = 10.u, vertical = 4.u),
        )
    }
}

@Composable
private fun ReaderMenu(
    book: Book,
    chapterIndex: Int,
    auto: Boolean,
    bookmarked: Boolean,
    onAutoChange: (Boolean) -> Unit,
    onBookmark: () -> Unit,
    onToc: () -> Unit,
    onSearch: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSettings: () -> Unit,
    onExit: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.u, vertical = 12.u)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(1.u),
        ) {
            Text(
                text = Books.title(book.file()),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 8.u, vertical = 2.u),
            )
            MenuRow("目录 · ${chapterIndex + 1}/${book.chapterCount()}", onToc)
            MenuRow("书内搜索", onSearch)
            MenuRow(if (bookmarked) "已添加书签" else "添加书签", onBookmark, enabled = !bookmarked)
            MenuRow("上一章", onPrev, enabled = chapterIndex > 0)
            MenuRow("下一章", onNext, enabled = chapterIndex + 1 < book.chapterCount())
            MenuRow(if (auto) "暂停自动滚屏" else "开始自动滚屏", onClick = { onAutoChange(!auto) })
            MenuRow("设置", onSettings)
            MenuRow("返回书架", onExit)
        }
    }
}

@Composable
private fun MenuRow(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.u, vertical = 3.u),
    )
}

@Composable
private fun Toc(book: Book, current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.u, end = 8.u, top = 38.u, bottom = 4.u),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("目录", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 12.u, vertical = 4.u),
                verticalArrangement = Arrangement.spacedBy(2.u),
            ) {
                itemsIndexed((0 until book.chapterCount()).toList()) { _, index ->
                    val active = index == current
                    Text(
                        text = book.chapterTitle(index),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(
                                if (active) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainer,
                            )
                            .clickable { onPick(index) }
                            .padding(horizontal = 8.u, vertical = 7.u),
                    )
                }
            }
        }
    }
}

private fun clockText(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())

@Composable
private fun SearchOverlay(book: Book, onPick: (Int, Int, Int) -> Unit, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<BookSearch.Result>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(query) {
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            results = emptyList()
            searching = false
            return@LaunchedEffect
        }
        delay(250)
        searching = true
        results = withContext(Dispatchers.IO) {
            runCatching { BookSearch.search(book, keyword, BookSearch.Cancelled { false }) }
                .getOrDefault(emptyList())
        }
        searching = false
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.u, vertical = 16.u),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "书内搜索",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "关闭",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClick = onClose)
                        .padding(horizontal = 8.u, vertical = 2.u),
                )
            }
            Spacer(Modifier.height(4.u))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .padding(horizontal = 10.u, vertical = 6.u),
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = "输入关键词",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.height(6.u))

            when {
                searching -> Text(
                    text = "搜索中…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                query.isBlank() -> Text(
                    text = "搜索章节与正文，点结果跳转",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                results.isEmpty() -> Text(
                    text = "没有找到",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                else -> LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.u),
                ) {
                    items(results) { result ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .clickable { onPick(result.chapter, result.offset, result.length) }
                                .padding(horizontal = 9.u, vertical = 6.u),
                        ) {
                            Text(
                                text = result.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = result.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

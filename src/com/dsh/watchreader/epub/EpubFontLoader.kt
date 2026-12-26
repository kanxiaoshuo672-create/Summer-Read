package com.dsh.watchreader.epub

import android.graphics.Typeface
import com.dsh.watchreader.diagnostics.AppLog
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.Inflater

/** One CSS @font-face source, resolved to EPUB container paths. */
internal data class EpubFontFace(
    val family: String,
    val sources: List<String>,
    val weight: String = "400",
    val style: String = "normal",
)

/**
 * EPUB 内部字体加载、解混淆、缓存与释放。
 *
 * TTF/OTF/TTC 直接交给系统 Typeface；WOFF1 转成 SFNT 后交给系统；WOFF2 在没有
 * 可靠解码器时明确失败并回退系统字体，不把异常字体当作正文解析错误。
 */
internal class EpubFontLoader(
    private val archive: EpubArchive,
    private val encryption: EpubEncryptionInfo,
    private val uniqueIdentifier: String?,
    cacheDirectory: File?,
) : Closeable {
    private data class LoadedFont(val typeface: Typeface, val bytes: Int)

    private val faces = LinkedHashMap<String, MutableList<EpubFontFace>>()
    private val cache = object : LinkedHashMap<String, LoadedFont>(16, 0.75f, true) {}
    private val failedFamilies = LinkedHashMap<String, Boolean>()
    private val tempFiles = ArrayList<File>(4)
    private var ownedDirectory = false
    private val directory: File? = chooseDirectory(cacheDirectory)
    private var cacheBytes = 0
    private var closed = false

    @Synchronized
    fun register(face: EpubFontFace) {
        if (closed) return
        val family = normalizeFamily(face.family)
        if (family.isEmpty() || family in GENERIC_FAMILIES) return
        val sources = face.sources.filter { it.isNotEmpty() }.distinct().take(MAX_SOURCES_PER_FACE)
        if (sources.isEmpty() || faces.size >= MAX_FAMILIES) return
        val list = faces.getOrPut(family) { ArrayList(2) }
        if (list.size >= MAX_FACES_PER_FAMILY) return
        if (list.any { it.sources == sources && it.weight == face.weight && it.style == face.style }) return
        list.add(face.copy(family = family, sources = sources))
        // A later CSS declaration may supply a usable face for a family that failed
        // before (for example, a preload raced with the chapter's style collection).
        failedFamilies.remove(family)
    }

    /** OPF font declarations are a fallback when CSS omits @font-face. */
    @Synchronized
    fun registerManifestFont(path: String, mediaType: String) {
        if (!EpubFontFormat.isFontResource(path, mediaType)) return
        val name = path.substringAfterLast('/').substringBeforeLast('.', path.substringAfterLast('/'))
        val family = normalizeFamily(name)
        if (family.isNotEmpty()) register(EpubFontFace(family, listOf(path)))
    }

    /**
     * Returns a system-compatible Typeface for the first available CSS family.
     * A failed family is remembered (bounded) so one broken asset is not reloaded
     * for every paragraph. Null means callers keep the reader's configured font.
     */
    @Synchronized
    fun typeface(familyList: String?): Typeface? {
        if (closed || familyList.isNullOrBlank()) return null
        for (candidate in familyCandidates(familyList)) {
            if (candidate in failedFamilies) continue
            cache[candidate]?.let {
                if (cache[candidate] !== it) cache[candidate] = it // access-order touch
                return it.typeface
            }
            val list = faces[candidate] ?: continue
            val sorted = list.sortedWith(
                compareBy<EpubFontFace>({ it.style != "normal" }, { weightDistance(it.weight) }),
            )
            for (face in sorted) {
                val loaded = load(face)
                if (loaded != null) {
                    cache[candidate] = loaded
                    cacheBytes += loaded.bytes
                    trimCache()
                    return loaded.typeface
                }
            }
            failed(candidate)
        }
        return null
    }

    private fun load(face: EpubFontFace): LoadedFont? {
        for (path in face.sources) {
            checkInterrupted()
            val raw = try {
                val size = archive.size(path)
                if (size <= 0L || size > MAX_FONT_BYTES) {
                    AppLog.d(TAG, "font size skipped ${AppLog.errorClass(IllegalStateException(path))}")
                    continue
                }
                archive.read(path, MAX_FONT_BYTES) ?: continue
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.d(TAG, "font read failed ${AppLog.errorClass(error)}")
                continue
            }
            val resource = encryption.find(path)
            if (resource?.kind == EpubEncryptionKind.DRM) continue
            val clear = EpubEncryptionParser.unObfuscate(raw, resource, uniqueIdentifier) ?: continue
            val font = EpubFontFormat.normalize(clear) ?: continue
            val typeface = loadTypeface(font) ?: continue
            return LoadedFont(typeface, font.size)
        }
        return null
    }

    private fun loadTypeface(bytes: ByteArray): Typeface? {
        val dir = directory ?: return null
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = try {
            File.createTempFile("srfont-", ".font", dir).also { tempFiles.add(it) }
        } catch (error: Exception) {
            AppLog.d(TAG, "font cache dir unavailable ${AppLog.errorClass(error)}")
            return null
        }
        return try {
            file.outputStream().use { it.write(bytes) }
            checkInterrupted()
            Typeface.createFromFile(file)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            AppLog.w(TAG, "font load out of memory; using system font")
            null
        } catch (error: Exception) {
            AppLog.d(TAG, "font load failed ${AppLog.errorClass(error)}")
            null
        } finally {
            // Typeface has already copied the native face on success; a failure has
            // no further use for this file. Keeping temp files until close is safer
            // on implementations that lazily read the font, so only remove on failure.
            if (file.length() == 0L) file.delete()
        }
    }

    private fun failed(family: String) {
        if (failedFamilies.size >= MAX_FAILED_FAMILIES) {
            val first = failedFamilies.keys.firstOrNull() ?: return
            failedFamilies.remove(first)
        }
        failedFamilies[family] = true
    }

    private fun trimCache() {
        val iterator = cache.entries.iterator()
        while (iterator.hasNext() && (cache.size > MAX_CACHE_ENTRIES || cacheBytes > MAX_CACHE_BYTES)) {
            val entry = iterator.next()
            cacheBytes -= entry.value.bytes
            iterator.remove()
        }
    }

    private fun familyCandidates(value: String): List<String> {
        val result = ArrayList<String>(2)
        for (part in value.split(',', limit = MAX_FAMILY_CANDIDATES + 1)) {
            val family = normalizeFamily(part)
            if (family.isEmpty() || family in GENERIC_FAMILIES) continue
            if (family !in result) result.add(family)
            if (result.size >= MAX_FAMILY_CANDIDATES) break
        }
        return result
    }

    private fun normalizeFamily(value: String): String {
        var text = value.trim { it <= ' ' }
        if (text.length >= 2 &&
            ((text.first() == '\'' && text.last() == '\'') || (text.first() == '"' && text.last() == '"'))
        ) {
            text = text.substring(1, text.length - 1).trim { it <= ' ' }
        }
        return text.lowercase(Locale.US)
    }

    private fun chooseDirectory(preferred: File?): File? {
        val candidates = ArrayList<File>(2)
        if (preferred != null) candidates.add(preferred)
        val temp = System.getProperty("java.io.tmpdir")
        if (!temp.isNullOrEmpty()) candidates.add(File(temp, "summer-read-fonts"))
        for (candidate in candidates) {
            if (candidate.isDirectory || candidate.mkdirs()) {
                if (candidate.canWrite()) {
                    ownedDirectory = true
                    return candidate
                }
            }
        }
        return null
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cache.clear()
        cacheBytes = 0
        failedFamilies.clear()
        faces.clear()
        for (file in tempFiles) {
            try {
                file.delete()
            } catch (_: Exception) {
            }
        }
        tempFiles.clear()
        if (ownedDirectory) {
            val dir = directory
            if (dir != null && dir.list()?.isEmpty() == true) dir.delete()
        }
        ownedDirectory = false
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) {
            throw CancellationException("EPUB font load cancelled")
        }
    }

    private companion object {
        const val TAG = "EpubFont"
        const val MAX_FONT_BYTES = 4L * 1024L * 1024L
        const val MAX_FAMILIES = 32
        const val MAX_FACES_PER_FAMILY = 4
        const val MAX_SOURCES_PER_FACE = 4
        const val MAX_FAMILY_CANDIDATES = 4
        const val MAX_CACHE_ENTRIES = 6
        const val MAX_CACHE_BYTES = 4 * 1024 * 1024
        const val MAX_FAILED_FAMILIES = 32
        val GENERIC_FAMILIES = setOf(
            "serif", "sans-serif", "monospace", "cursive", "fantasy", "system-ui",
            "-apple-system", "sans", "default", "initial", "inherit", "unset",
        )

        fun weightDistance(value: String): Int {
            val weight = when (value) {
                "normal" -> 400
                "bold" -> 700
                else -> value.toIntOrNull() ?: 400
            }
            return kotlin.math.abs(weight - 400)
        }
    }
}

/**
 * Pure font-container handling so host tests can verify detection and WOFF1
 * reconstruction without android.graphics.Typeface.
 */
internal object EpubFontFormat {
    private const val MAX_SFNT_BYTES = 8 * 1024 * 1024

    fun isFontResource(path: String, mediaType: String): Boolean {
        val type = mediaType.lowercase(Locale.US)
        if (type.startsWith("font/") ||
            type == "application/font-sfnt" ||
            type == "application/vnd.ms-opentype" ||
            type == "application/vnd.ms-fontobject"
        ) return true
        val lower = path.lowercase(Locale.US)
        return lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".woff") ||
            lower.endsWith(".woff2") || lower.endsWith(".ttc")
    }

    /** Returns an SFNT payload, or null when no safe system-compatible decoder exists. */
    fun normalize(bytes: ByteArray): ByteArray? {
        if (bytes.size < 12) return null
        val signature = readInt(bytes, 0)
        return when {
            signature == 0x00010000 || signature == 0x74727565 || signature == 0x74797031 -> bytes
            signature == 0x4F54544F -> bytes // 'OTTO' (CFF outlines)
            signature == 0x74746366 -> bytes // 'ttcf' collection
            signature == 0x774F4646 -> decodeWoff1(bytes) // 'wOFF'
            signature == 0x774F4632 -> null // 'wOF2': no Brotli decoder is bundled
            else -> null
        }
    }

    private fun decodeWoff1(bytes: ByteArray): ByteArray? {
        if (bytes.size < 44) return null
        val flavor = readInt(bytes, 4)
        if (flavor != 0x00010000 && flavor != 0x4F54544F && flavor != 0x74727565 && flavor != 0x74746366) {
            return null
        }
        val numTables = readUShort(bytes, 12)
        if (numTables !in 1..512) return null
        val directoryEnd = 44L + 20L * numTables
        if (directoryEnd > bytes.size) return null
        val tables = ArrayList<WoffTable>(numTables)
        for (index in 0 until numTables) {
            val base = 44 + index * 20
            val entry = WoffTable(
                tag = readInt(bytes, base),
                offset = readUInt(bytes, base + 4),
                compLength = readUInt(bytes, base + 8),
                origLength = readUInt(bytes, base + 12),
                checksum = readInt(bytes, base + 16),
            )
            if (entry.offset < 0 || entry.compLength < 0 || entry.origLength < 0) return null
            if (entry.compLength > entry.origLength) return null
            if (entry.offset + entry.compLength > bytes.size.toLong()) return null
            if (entry.origLength > MAX_SFNT_BYTES) return null
            tables.add(entry)
        }
        var outputSize = 12L + 16L * numTables
        for (table in tables) outputSize += align4(table.origLength)
        if (outputSize > MAX_SFNT_BYTES) return null
        val output = ByteBuffer.allocate(outputSize.toInt()).order(ByteOrder.BIG_ENDIAN)
        output.putInt(0, flavor)
        output.putShort(4, numTables.toShort())
        val searchRange = Integer.highestOneBit(numTables) * 16
        val entrySelector = Integer.numberOfTrailingZeros(Integer.highestOneBit(numTables))
        val rangeShift = numTables * 16 - searchRange
        output.putShort(6, searchRange.toShort())
        output.putShort(8, entrySelector.toShort())
        output.putShort(10, rangeShift.toShort())
        val sorted = tables.sortedBy { it.tag.toUInt() }
        var dataOffset = 12 + 16 * numTables
        var headOffset = -1
        for ((index, table) in sorted.withIndex()) {
            val directory = 12 + index * 16
            output.putInt(directory, table.tag)
            output.putInt(directory + 4, table.checksum)
            output.putInt(directory + 8, dataOffset)
            output.putInt(directory + 12, table.origLength.toInt())
            val data = if (table.compLength == table.origLength) {
                bytes.copyOfRange(table.offset.toInt(), (table.offset + table.compLength).toInt())
            } else {
                inflate(bytes, table.offset.toInt(), table.compLength.toInt(), table.origLength.toInt())
                    ?: return null
            }
            if (data.size.toLong() != table.origLength) return null
            if (table.tag == HEAD_TAG) headOffset = dataOffset
            output.position(dataOffset)
            output.put(data)
            while (output.position() % 4 != 0) output.put(0)
            dataOffset += align4(table.origLength).toInt()
        }
        if (headOffset >= 0) {
            // sfnt's global checksum excludes the checkSumAdjustment itself.
            output.putInt(headOffset + 8, 0)
            var sum = 0L
            val full = output.array()
            for (offset in 0 until full.size step 4) {
                sum += readUInt(full, offset)
            }
            val adjustment = (0xB1B0AFBAL - (sum and 0xFFFFFFFFL)).toInt()
            output.putInt(headOffset + 8, adjustment)
        }
        return output.array()
    }

    private fun inflate(source: ByteArray, offset: Int, compressed: Int, expected: Int): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(source, offset, compressed)
            val output = ByteArrayOutputStream(expected.coerceAtLeast(1))
            val buffer = ByteArray(8192)
            var remaining = expected
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) return null
                    continue
                }
                if (count > remaining) return null
                output.write(buffer, 0, count)
                remaining -= count
            }
            if (output.size() != expected) return null
            return output.toByteArray()
        } catch (_: Exception) {
            return null
        } finally {
            inflater.end()
        }
    }

    private fun align4(value: Long): Long = (value + 3L) and -4L

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.BIG_ENDIAN).getInt()

    private fun readUInt(bytes: ByteArray, offset: Int): Long = readInt(bytes, offset).toLong() and 0xFFFFFFFFL

    private fun readUShort(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 2).order(ByteOrder.BIG_ENDIAN).getShort().toInt() and 0xFFFF

    private data class WoffTable(
        val tag: Int,
        val offset: Long,
        val compLength: Long,
        val origLength: Long,
        val checksum: Int,
    )

    private const val HEAD_TAG = 0x68656164 // 'head'
}

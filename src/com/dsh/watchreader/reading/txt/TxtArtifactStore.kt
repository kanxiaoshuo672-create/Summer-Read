package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.reading.SingleFlight
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

internal class TxtArtifacts(
    val body: File,
    val index: TxtChapterIndex,
)

/**
 * 持久化规范化正文与章节索引。
 *
 * - 索引头部带格式版本、源文件身份和 CRC；
 * - 正文与索引都用同目录临时文件 + 原子改名发布，异常退出不会留下半份索引；
 * - 同一路径的并发打开由 SingleFlight 合并，后来者直接复用结果；
 * - 源文件大小/修改时间/inode/首中尾摘要任一变化都会触发重建。
 */
internal object TxtArtifactStore {
    private const val CACHE_DIR = ".summer-read-txt"
    private const val INDEX_VERSION_HINT = "index-v1"

    private val inFlight = SingleFlight<String, TxtArtifacts>()
    private val cleanedDirectories = ConcurrentHashMap.newKeySet<String>()

    fun load(source: File): TxtArtifacts {
        val key = cacheKey(source)
        return inFlight.run(key) { ensure(source, key) }
    }

    /** 书籍文件删除后清理对应的规范化正文与索引，失败不影响书架删除结果。 */
    fun discard(source: File) {
        runCatching {
            val directory = cacheDirectory(source)
            val prefix = "txt-${cacheKey(source)}-"
            directory.listFiles().orEmpty()
                .filter { it.isFile && (it.name.startsWith(prefix) || it.name == "${cacheKey(source)}.body" ||
                    it.name == "${cacheKey(source)}.idx") }
                .forEach { it.delete() }
        }
    }

    private fun ensure(source: File, key: String): TxtArtifacts {
        val directory = cacheDirectory(source)
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("无法创建 TXT 缓存目录")
        }
        if (cleanedDirectories.add(directory.absolutePath)) cleanupStaleTemps(directory)
        val body = File(directory, "$key.body")
        val indexFile = File(directory, "$key.idx")
        loadExisting(source, body, indexFile)?.let { return it }
        var lastError: Throwable? = null
        repeat(2) {
            try {
                return build(source, key, directory, body, indexFile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw lastError as? IOException ?: IOException("TXT 缓存构建失败", lastError)
    }

    private fun loadExisting(source: File, body: File, indexFile: File): TxtArtifacts? {
        if (!body.isFile || !indexFile.isFile) return null
        val index = try {
            TxtChapterIndexCodec.read(indexFile)
        } catch (_: Exception) {
            return null
        }
        if (index.normalizedBytes != body.length()) return null
        val bodySample = try {
            TxtFileStamp.bodySample(body)
        } catch (_: Exception) {
            return null
        }
        if (!index.bodySample.contentEquals(bodySample)) return null
        val current = try {
            TxtFileStamp.of(source)
        } catch (_: Exception) {
            return null
        }
        if (!index.source.sameContent(current)) return null
        return TxtArtifacts(body, index)
    }

    private fun build(source: File, key: String, directory: File, body: File, indexFile: File): TxtArtifacts {
        val tempBody = File.createTempFile("txt-$key-", ".body.tmp", directory)
        val tempIndex = File.createTempFile("txt-$key-", ".idx.tmp", directory)
        try {
            repeat(2) {
                val before = TxtFileStamp.of(source)
                val choice = TxtStreamEncoding.detect(source)
                val normalized = TxtNormalizer(source, choice, tempBody, before.size).normalize()
                val after = TxtFileStamp.of(source)
                if (!before.sameContent(after)) return@repeat
                val chapters = normalized.chapters
                    ?: TxtFallbackIndexBuilder.build(tempBody, normalized.normalizedChars, normalized.normalizedBytes)
                val index = TxtChapterIndex(
                    source = before,
                    chapters = chapters,
                    normalizedBytes = normalized.normalizedBytes,
                    normalizedChars = normalized.normalizedChars,
                    totalSourceChars = normalized.totalSourceChars,
                    totalCharCount = normalized.totalCharCount,
                    charsetLabel = choice.label,
                    author = normalized.author,
                    checkpoints = normalized.checkpoints,
                    bodySample = TxtFileStamp.bodySample(tempBody),
                )
                TxtChapterIndexCodec.write(tempIndex, index)
                if (!before.sameContent(TxtFileStamp.of(source))) return@repeat
                moveReplacing(tempBody, body)
                moveReplacing(tempIndex, indexFile)
                return TxtArtifacts(body, index)
            }
            throw IOException("TXT 文件在建立索引期间发生变化")
        } finally {
            if (tempBody.exists()) tempBody.delete()
            if (tempIndex.exists()) tempIndex.delete()
        }
    }

    /** 崩溃留下的临时文件不是有效缓存；只清理超过一小时的，避免误删并发构建。 */
    private fun cleanupStaleTemps(directory: File) {
        val cutoff = System.currentTimeMillis() - 60L * 60L * 1000L
        directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("txt-") && it.name.endsWith(".tmp") && it.lastModified() < cutoff }
            .forEach { it.delete() }
    }

    private fun cacheDirectory(source: File): File {
        val parent = source.absoluteFile.parentFile ?: throw IOException("TXT 文件路径无效")
        return File(parent, CACHE_DIR)
    }

    private fun moveReplacing(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun cacheKey(source: File): String {
        val path = source.absoluteFile.normalize().path
        val digest = MessageDigest.getInstance("SHA-256").digest((INDEX_VERSION_HINT + "\n" + path).toByteArray())
        return digest.take(16).joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}

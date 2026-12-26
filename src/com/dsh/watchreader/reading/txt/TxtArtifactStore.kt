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
import java.util.concurrent.atomic.AtomicLong

internal class TxtArtifacts(
    val body: File,
    val index: TxtChapterIndex,
)

/** Test hook points during a build; production code leaves this null. */
internal enum class TxtBuildPhase { SOURCE_DETECTED, BODY, INDEX }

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
    private val generationCounter = AtomicLong(System.currentTimeMillis())

    fun load(source: File): TxtArtifacts = loadForTest(source, buildHook = null, forceRebuild = false)

    /**
     * @param buildHook test-only injection after detection/publication steps.
     * @param forceRebuild test-only path that exercises publication while a valid old pair exists.
     */
    internal fun loadForTest(
        source: File,
        buildHook: ((TxtBuildPhase) -> Unit)?,
        forceRebuild: Boolean,
    ): TxtArtifacts {
        val key = cacheKey(source)
        return inFlight.run(key) { ensure(source, key, buildHook, forceRebuild) }
    }

    /** 书籍文件删除后清理对应的规范化正文与索引，失败不影响书架删除结果。 */
    fun discard(source: File) {
        runCatching {
            val directory = cacheDirectory(source)
            val prefix = "txt-${cacheKey(source)}-"
            val generationPrefix = "${cacheKey(source)}-g"
            directory.listFiles().orEmpty()
                .filter { it.isFile && (it.name.startsWith(prefix) || it.name.startsWith(generationPrefix) ||
                    it.name == "${cacheKey(source)}.body" || it.name == "${cacheKey(source)}.idx") }
                .forEach { it.delete() }
        }
    }

    private fun ensure(
        source: File,
        key: String,
        buildHook: ((TxtBuildPhase) -> Unit)?,
        forceRebuild: Boolean,
    ): TxtArtifacts {
        val directory = cacheDirectory(source)
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("无法创建 TXT 缓存目录")
        }
        if (cleanedDirectories.add(directory.absolutePath)) cleanupStaleTemps(directory)
        if (!forceRebuild) loadExisting(source, key, directory)?.let { return it }
        var lastError: Throwable? = null
        repeat(2) {
            try {
                return build(source, key, directory, buildHook)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw lastError as? IOException ?: IOException("TXT 缓存构建失败", lastError)
    }

    private fun loadExisting(source: File, key: String, directory: File): TxtArtifacts? {
        // New layout: generation-named pairs. Select the newest complete, valid pair;
        // a newer orphan/corrupt pair must never make an older published pair unusable.
        val prefix = "$key-g"
        val generations = directory.listFiles().orEmpty()
            .asSequence()
            .filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".idx") }
            .mapNotNull { it.name.removePrefix(prefix).removeSuffix(".idx").toLongOrNull() }
            .sortedDescending()
            .toList()
        for (generation in generations) {
            val body = generationFile(directory, key, generation, "body")
            val indexFile = generationFile(directory, key, generation, "idx")
            loadPair(source, body, indexFile, generation)?.let { return it }
        }
        // Compatibility with caches written before generation-paired files existed.
        val body = File(directory, "$key.body")
        val indexFile = File(directory, "$key.idx")
        return loadPair(source, body, indexFile, expectedGeneration = null)
    }

    private fun loadPair(
        source: File,
        body: File,
        indexFile: File,
        expectedGeneration: Long?,
    ): TxtArtifacts? {
        if (!body.isFile || !indexFile.isFile) return null
        val index = try {
            TxtChapterIndexCodec.read(indexFile)
        } catch (_: Exception) {
            return null
        }
        if (expectedGeneration != null && index.generation != expectedGeneration) return null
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
        if (!contentStillMatches(index.source, current, source)) return null
        return TxtArtifacts(body, index)
    }

    /** Fast stat/sample identity first; only a mismatch pays for a full SHA-256 comparison. */
    private fun contentStillMatches(stored: TxtSourceStamp, current: TxtSourceStamp, source: File): Boolean {
        if (stored.sameContent(current)) return true
        if (stored.size != current.size || !stored.sample.contentEquals(current.sample)) return false
        val expected = stored.contentHash ?: return false
        val actual = try {
            TxtFileStamp.contentHash(source)
        } catch (_: Exception) {
            return false
        }
        return expected.contentEquals(actual)
    }

    private fun build(
        source: File,
        key: String,
        directory: File,
        buildHook: ((TxtBuildPhase) -> Unit)?,
    ): TxtArtifacts {
        val generation = nextGeneration(directory, key)
        val tempBody = File.createTempFile("txt-$key-", ".body.tmp", directory)
        val tempIndex = File.createTempFile("txt-$key-", ".idx.tmp", directory)
        val body = generationFile(directory, key, generation, "body")
        val indexFile = generationFile(directory, key, generation, "idx")
        var published = false
        try {
            repeat(2) {
                val before = TxtFileStamp.of(source, includeContentHash = true)
                val choice = TxtStreamEncoding.detect(source)
                buildHook?.invoke(TxtBuildPhase.SOURCE_DETECTED)
                val normalized = TxtNormalizer(source, choice, tempBody, before.size).normalize()
                val after = TxtFileStamp.of(source, includeContentHash = true)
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
                    generation = generation,
                )
                TxtChapterIndexCodec.write(tempIndex, index)
                if (!before.sameContent(TxtFileStamp.of(source, includeContentHash = true))) return@repeat

                // Keep the old pair untouched until both new files are complete. Orphans
                // from a failed second publish are removed; the old files remain loadable.
                moveReplacing(tempBody, body)
                buildHook?.invoke(TxtBuildPhase.BODY)
                moveReplacing(tempIndex, indexFile)
                buildHook?.invoke(TxtBuildPhase.INDEX)
                val verified = TxtChapterIndexCodec.read(indexFile)
                if (verified.generation != generation || body.length() != verified.normalizedBytes) {
                    throw IOException("TXT 缓存发布校验失败")
                }
                published = true
                cleanupOldGenerations(directory, key, generation)
                return TxtArtifacts(body, verified)
            }
            throw IOException("TXT 文件在建立索引期间发生变化")
        } finally {
            if (tempBody.exists()) tempBody.delete()
            if (tempIndex.exists()) tempIndex.delete()
            if (!published) {
                if (body.exists()) body.delete()
                if (indexFile.exists()) indexFile.delete()
            }
        }
    }

    private fun nextGeneration(directory: File, key: String): Long {
        val prefix = "$key-g"
        val highest = directory.listFiles().orEmpty()
            .asSequence()
            .filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".idx") }
            .mapNotNull { it.name.removePrefix(prefix).removeSuffix(".idx").toLongOrNull() }
            .maxOrNull() ?: 0L
        return generationCounter.updateAndGet { previous -> maxOf(previous + 1L, highest + 1L) }
    }

    private fun generationFile(directory: File, key: String, generation: Long, extension: String): File =
        File(directory, "$key-g$generation.$extension")

    private fun cleanupOldGenerations(directory: File, key: String, currentGeneration: Long) {
        runCatching {
            val prefix = "$key-g"
            val keepBody = "$prefix$currentGeneration.body"
            val keepIndex = "$prefix$currentGeneration.idx"
            directory.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith(prefix) && it.name != keepBody && it.name != keepIndex }
                .forEach { it.delete() }
            File(directory, "$key.body").delete()
            File(directory, "$key.idx").delete()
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

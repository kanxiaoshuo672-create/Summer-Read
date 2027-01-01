package com.dsh.watchreader.reading

/**
 * 把候选卷标题分成真正的卷分组和普通章节。
 *
 * 一本书里“第X卷”可能只是卷末后记或只有卷名、后面没有章节。只有当前卷标题与
 * 下一个卷标题之间至少有一个非卷章节时，它才建立一组；否则降级为普通章节，
 * 避免空卷和错误分组。卷标题本身仍是一条可读章节，内容不会因为分组而丢失。
 */
internal object TxtVolumeRules {
    class Assignment(
        val volumeHeaders: BooleanArray,
        val volumeIndexes: IntArray,
        val volumeCount: Int,
    )

    fun assign(candidates: BooleanArray): Assignment {
        val headers = BooleanArray(candidates.size)
        val indexes = IntArray(candidates.size) { -1 }
        if (candidates.isEmpty()) return Assignment(headers, indexes, 0)

        val valid = BooleanArray(candidates.size)
        for (index in candidates.indices) {
            if (!candidates[index]) continue
            var next = index + 1
            var hasChapter = false
            while (next < candidates.size && !candidates[next]) {
                hasChapter = true
                next++
            }
            valid[index] = hasChapter
        }

        var currentVolume = -1
        var nextVolume = 0
        for (index in candidates.indices) {
            if (candidates[index] && valid[index]) {
                currentVolume = nextVolume++
                headers[index] = true
            }
            indexes[index] = currentVolume
        }
        return Assignment(headers, indexes, nextVolume)
    }
}

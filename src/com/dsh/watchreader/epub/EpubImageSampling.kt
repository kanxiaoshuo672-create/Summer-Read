package com.dsh.watchreader.epub

/**
 * Power-of-two sampling bounded by the rendered dimensions and a per-image pixel budget.
 *
 * 所有尺寸都用 Long 计算：16000×32000 这类异常封面在 `decodedWidth *
 * decodedHeight` 上不会溢出，最终采样也能落到 1 像素级别，而不是退化成 0 或负数。
 */
internal fun epubImageSampleSize(
    width: Int,
    height: Int,
    targetWidth: Int,
    targetHeight: Int,
    maxPixels: Int,
): Int {
    if (width <= 0 || height <= 0 || targetWidth <= 0 || targetHeight <= 0 || maxPixels <= 0) return 1
    val sourceWidth = width.toLong()
    val sourceHeight = height.toLong()
    val drawnWidth = minOf(sourceWidth, targetWidth.toLong())
    val drawnHeight = minOf(
        sourceHeight,
        targetHeight.toLong(),
        (sourceHeight * drawnWidth + sourceWidth - 1) / sourceWidth,
    ).coerceAtLeast(1L)

    var sample = 1L
    while (sample < MAX_SAMPLE) {
        val decodedWidth = (sourceWidth + sample - 1) / sample
        val decodedHeight = (sourceHeight + sample - 1) / sample
        val enoughDetail = sourceWidth / (2L * sample) >= drawnWidth &&
            sourceHeight / (2L * sample) >= drawnHeight
        if (!enoughDetail && decodedWidth * decodedHeight <= maxPixels) break
        sample *= 2
    }
    return sample.coerceAtMost(MAX_SAMPLE).toInt()
}

private const val MAX_SAMPLE = 1L shl 30

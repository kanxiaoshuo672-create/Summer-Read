package com.dsh.watchreader

/** Power-of-two sampling bounded by the rendered dimensions and a per-image pixel budget. */
internal fun epubImageSampleSize(width: Int, height: Int, targetWidth: Int, targetHeight: Int, maxPixels: Int): Int {
    val drawnWidth = minOf(width, targetWidth)
    val drawnHeight = minOf(height.toLong(), targetHeight.toLong(),
        (height.toLong() * drawnWidth + width - 1) / width)
    var sample = 1
    while (sample < (1 shl 30)) {
        val decodedWidth = (width.toLong() + sample - 1) / sample
        val decodedHeight = (height.toLong() + sample - 1) / sample
        val enoughDetail = width / (2L * sample) >= drawnWidth && height / (2L * sample) >= drawnHeight
        if (!enoughDetail && decodedWidth * decodedHeight <= maxPixels) break
        sample *= 2
    }
    return sample
}

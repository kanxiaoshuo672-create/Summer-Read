package com.dsh.watchreader.epub

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** OOM 必须降级为缺图，取消必须原样透传，其他异常不能静默。 */
class ImageDecodeSafetyTest {
    @Test
    fun outOfMemoryBecomesPlaceholder() {
        assertNull(ImageDecodeSafety.run("test") { throw OutOfMemoryError("bitmap too large") })
    }

    @Test
    fun cancellationIsNotSwallowed() {
        assertThrows(CancellationException::class.java) {
            ImageDecodeSafety.run("test") { throw CancellationException("book closed") }
        }
    }

    @Test
    fun successAndOrdinaryFailureKeepTheirSemantics() {
        assertEquals(7, ImageDecodeSafety.run("test") { 7 })
        assertThrows(IllegalStateException::class.java) {
            ImageDecodeSafety.run("test") { throw IllegalStateException("bad archive") }
        }
    }
}

package com.dsh.watchreader

import com.dsh.watchreader.data.SeriesTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesTitleTest {
    private fun title(name: String) = SeriesTitle.of(name).title

    @Test
    fun stripsCommonVolumeSuffixes() {
        assertEquals("刀剑神域", title("刀剑神域 01.epub"))
        assertEquals("刀剑神域", title("刀剑神域 第3卷.epub"))
        assertEquals("刀剑神域", title("刀剑神域 Vol.2.epub"))
        assertEquals("刀剑神域", title("刀剑神域 v03.epub"))
        assertEquals("刀剑神域", title("刀剑神域02.epub"))
        assertEquals("刀剑神域", title("刀剑神域 上.epub"))
        assertEquals("刀剑神域", title("刀剑神域（1）.epub"))
    }

    @Test
    fun stripsChinesePeriodVolumeSuffixes() {
        for (index in 1..3) {
            val candidate = SeriesTitle.of("朔与茉莉。$index.epub")
            assertEquals("朔与茉莉", candidate.title)
            assertTrue(candidate.volume)
            assertEquals(index, candidate.index)
        }
    }

    @Test
    fun chineseAndAsciiPeriodsShareTheSameSeriesKey() {
        val chinese = SeriesTitle.of("朔与茉莉。1.epub")
        val ascii = SeriesTitle.of("朔与茉莉.2.epub")
        assertEquals("朔与茉莉", chinese.title)
        assertEquals("朔与茉莉", ascii.title)
        assertEquals(SeriesTitle.keyOf(chinese), SeriesTitle.keyOf(ascii))
    }

    @Test
    fun stripsChineseAndJapaneseVolumeWords() {
        assertEquals("刀剑神域", title("刀剑神域 卷2.epub"))
        assertEquals("刀剑神域", title("刀剑神域 2卷.epub"))
        assertEquals("刀剑神域", title("刀剑神域 第2话.epub"))
        assertEquals("刀剑神域", title("刀剑神域 第2話.epub"))
        assertEquals("刀剑神域", title("刀剑神域 第2巻.epub"))
        assertEquals("刀剑神域", title("刀剑神域 十二冊.epub"))
        assertEquals("刀剑神域", title("刀剑神域 上册.epub"))
        assertEquals("刀剑神域", title("刀剑神域 下巻.epub"))
        assertEquals("刀剑神域", title("刀剑神域 前篇.epub"))
        assertEquals("刀剑神域", title("刀剑神域：上.epub"))
    }

    @Test
    fun stripsBracketedAndSymbolVolumeMarks() {
        assertEquals("刀剑神域", title("刀剑神域（二）.epub"))
        assertEquals("刀剑神域", title("刀剑神域(2).epub"))
        assertEquals("刀剑神域", title("刀剑神域［3］.epub"))
        assertEquals("刀剑神域", title("刀剑神域 ②.epub"))
        assertEquals("刀剑神域", title("刀剑神域 Ⅲ.epub"))
    }

    @Test
    fun stripsLatinVolumeWords() {
        assertEquals("刀剑神域", title("刀剑神域 Ep.3.epub"))
        assertEquals("刀剑神域", title("刀剑神域 Episode 3.epub"))
        assertEquals("刀剑神域", title("刀剑神域 Book 3.epub"))
        assertEquals("刀剑神域", title("刀剑神域 Part 2.epub"))
        assertEquals("刀剑神域", title("刀剑神域 Volume 3.epub"))
        assertEquals("刀剑神域", title("刀剑神域 #3.epub"))
    }

    @Test
    fun keepsSubtitleInsideParentheses() {
        assertEquals("ソードアート・オンライン（プログレッシブ）", title("ソードアート・オンライン（プログレッシブ）1.epub"))
        assertEquals("刀剑神域（进击篇）", title("刀剑神域（进击篇）01.epub"))
    }

    @Test
    fun treatsReleaseTagsAsVolatileButNotTitles() {
        assertEquals("书", title("书[epub].epub"))
        assertEquals("书", title("书（作者：某某）01.epub"))
        assertEquals("书", title("【精校】书 01.epub"))
        assertEquals("书（番外故事）", title("书（番外故事）.epub"))
    }

    @Test
    fun releaseTagsAreNotVolumeEvidence() {
        val tagged = SeriesTitle.of("书【精校】.epub")
        assertEquals("书", tagged.title)
        assertTrue(tagged.stripped)
        assertFalse(tagged.volume)

        val author = SeriesTitle.of("书_作者：某某.epub")
        assertEquals("书", author.title)
        assertFalse(author.volume)

        val numbered = SeriesTitle.of("书 01.epub")
        assertTrue(numbered.volume)
        assertTrue(SeriesTitle.of("刀剑神域（二）.epub").volume)
        assertTrue(SeriesTitle.of("刀剑神域 Book 3.epub").volume)
    }

    @Test
    fun neverStripsAmbiguousTitles() {
        assertEquals("1Q84", title("1Q84.epub"))
        assertEquals("三体", title("三体.epub"))
        assertEquals("86-不存在的战区", title("86-不存在的战区-01.epub"))
        assertEquals("一人之下", title("一人之下.epub"))
        assertEquals("三千鸦杀", title("三千鸦杀.epub"))
        assertEquals("V2", title("V2.epub"))
        assertFalse(SeriesTitle.of("1Q84.epub").stripped)
        assertTrue(SeriesTitle.of("书 01.epub").stripped)
        assertFalse(SeriesTitle.of("一人之下.epub").volume)
    }

    @Test
    fun matchesRealLightNovelLibraryNames() {
        assertEquals("反文字的数秘术师", title("反文字的数秘术师5.epub"))
        assertEquals("反文字的数秘术师", title("反文字的数秘术师1.epub"))
        assertEquals("拜托了，让我再睡五分钟！", title("拜托了，让我再睡五分钟！1.epub"))
        assertEquals("勇者我和魔王她的客厅之战", title("勇者我和魔王她的客厅之战2.epub"))
        assertEquals("我依然心系于你", title("我依然心系于你1.epub"))
        assertEquals("音韵织成的召唤魔法", title("音韵织成的召唤魔法3.epub"))
        assertEquals("欺骗色的青春", title("欺骗色的青春 1.epub"))
        assertEquals(
            "让可爱而过渡谨慎的大小姐绽放笑容的方法",
            title("让可爱而过渡谨慎的大小姐绽放笑容的方法2_作者：りんごかげき.epub"),
        )
        assertEquals("莉可丽丝 Ordinary days", title("莉可丽丝 Ordinary days 作者：アサウラ.epub"))
        assertEquals("1Q84", title("1Q84.epub"))
        assertEquals("1984", title("1984.epub"))
    }

    @Test
    fun volumeNumbersDriveCollectionOrder() {
        assertEquals(3, SeriesTitle.of("书 第3卷.epub").index)
        assertEquals(2, SeriesTitle.of("书 卷2.epub").index)
        assertEquals(12, SeriesTitle.of("书 十二冊.epub").index)
        assertEquals(2, SeriesTitle.of("书（二）.epub").index)
        assertEquals(2, SeriesTitle.of("书 ②.epub").index)
        assertEquals(3, SeriesTitle.of("书 Ⅲ.epub").index)
        assertEquals(3, SeriesTitle.of("书 Vol.3.epub").index)
        assertEquals(1, SeriesTitle.of("书 上.epub").index)
        assertEquals(999, SeriesTitle.of("书 续篇.epub").index)
        assertNull(SeriesTitle.of("书.epub").index)
    }

    @Test
    fun recognizesDuplicateCopies() {
        assertEquals("书", SeriesTitle.duplicateBase("书（副本）.epub"))
        assertEquals("书", SeriesTitle.duplicateBase("书 -1.epub"))
        assertEquals("书", SeriesTitle.duplicateBase("书 (1).epub"))
        assertNull(SeriesTitle.duplicateBase("书-01.epub"))
        assertNull(SeriesTitle.duplicateBase("书 01.epub"))
    }

    @Test
    fun isIdempotentAndSaferForShortNames() {
        val once = title("书 01.epub")
        assertEquals(once, title("$once.txt"))
        assertEquals("书", title("书.epub"))
        assertEquals("", title(""))
    }
}

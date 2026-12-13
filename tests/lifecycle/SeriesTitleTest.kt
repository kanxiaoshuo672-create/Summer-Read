package com.dsh.watchreader

import com.dsh.watchreader.data.SeriesTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun neverStripsAmbiguousTitles() {
        assertEquals("1Q84", title("1Q84.epub"))
        assertEquals("三体", title("三体.epub"))
        assertEquals("86-不存在的战区", title("86-不存在的战区-01.epub"))
        assertFalse(SeriesTitle.of("1Q84.epub").stripped)
        assertTrue(SeriesTitle.of("书 01.epub").stripped)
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
    fun isIdempotentAndSaferForShortNames() {
        val once = title("书 01.epub")
        assertEquals(once, title("$once.txt"))
        assertEquals("书", title("书.epub"))
        assertEquals("", title(""))
    }
}

package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicRegion

class ComicInfoTest {

    @Test
    fun `同一作者在不同角色下只出现一次`() {
        val info = ComicInfo(
            writer = "Alan Moore",
            penciller = "Dave Gibbons",
            letterer = "Todd Klein"
        )
        assertEquals("Alan Moore, Dave Gibbons, Todd Klein", info.getAllAuthors())
    }

    @Test
    fun `逗号分隔的多作者被拆开后去重`() {
        val info = ComicInfo(writer = "Alan Moore, Alan Moore", penciller = "Alan Moore")
        assertEquals("Alan Moore", info.getAllAuthors())
    }

    @Test
    fun `没有任何作者字段时返回 null 而不是空串`() {
        assertEquals(null, ComicInfo().getAllAuthors())
        assertEquals(null, ComicInfo(writer = "  ").getAllAuthors())
    }

    @Test
    fun `Manga 字段映射到阵营`() {
        assertEquals(ComicRegion.MANGA, ComicInfo(manga = "Yes").mangaRegion())
        assertEquals(ComicRegion.COMIC, ComicInfo(manga = "No").mangaRegion())
        assertEquals(ComicRegion.UNKNOWN, ComicInfo(manga = null).mangaRegion())
    }
}

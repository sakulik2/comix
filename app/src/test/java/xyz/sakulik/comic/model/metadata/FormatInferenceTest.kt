package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicFormat

class FormatInferenceTest {

    @Test
    fun `Omnibus 不会被 Vol 字样误判成 TPB`() {
        assertEquals(ComicFormat.OMNIBUS, FormatInference.infer("Batman Omnibus Vol. 1"))
        assertEquals(ComicFormat.OMNIBUS, FormatInference.infer("Saga Compendium One"))
    }

    @Test
    fun `精装优先于平装`() {
        assertEquals(ComicFormat.HC, FormatInference.infer("Watchmen Deluxe Edition Vol. 2"))
        assertEquals(ComicFormat.HC, FormatInference.infer("Batman HC"))
    }

    @Test
    fun `hc 不做词边界匹配不会误中普通单词`() {
        // "Chicago" 含 hc，但不是精装
        assertEquals(ComicFormat.UNKNOWN, FormatInference.infer("Chicago"))
        assertEquals(ComicFormat.UNKNOWN, FormatInference.infer("Much Ado"))
    }

    @Test
    fun `期号标识识别为单期`() {
        assertEquals(ComicFormat.ISSUE, FormatInference.infer("Batman #12"))
        assertEquals(ComicFormat.ISSUE, FormatInference.infer("Batman Issue 12"))
    }

    @Test
    fun `Vol 标题识别为 TPB`() {
        assertEquals(ComicFormat.TPB, FormatInference.infer("Batman Vol. 1: The Court of Owls"))
    }

    @Test
    fun `无法判断时返回 UNKNOWN 而不是瞎猜 ISSUE`() {
        assertEquals(ComicFormat.UNKNOWN, FormatInference.infer("Batman"))
        assertEquals(ComicFormat.UNKNOWN, FormatInference.infer(""))
    }

    @Test
    fun `从系列名提取系列卷次`() {
        assertEquals(3f, FormatInference.seriesVolume("Batman Vol. 3"))
        assertEquals(1f, FormatInference.seriesVolume("Batman Volume 1"))
        assertEquals(2f, FormatInference.seriesVolume("The Flash vol.2"))
    }
    @Test
    fun `没有卷次标记时返回 null`() {
        // ComicVine 上多个重启前后的 Batman 系列名字完全一样，没有 Vol. 就无从区分
        assertEquals(null, FormatInference.seriesVolume("Batman"))
        assertEquals(null, FormatInference.seriesVolume("Saga"))
    }

    @Test
    fun `从合订本卷标题提取卷号与卷标题`() {
        // ComicVine 的 TPB 名称形如 "Vol. 1: Last Dust of Krypton"
        assertEquals(1f, FormatInference.volumeNumberFromTitle("Vol. 1: Last Dust of Krypton"))
        assertEquals(3f, FormatInference.volumeNumberFromTitle("Vol. 3 - The Neverending Begins"))
        assertEquals("Last Dust of Krypton", FormatInference.volumeTitleFromName("Vol. 1: Last Dust of Krypton"))
        assertEquals(
            "The Neverending Begins",
            FormatInference.volumeTitleFromName("Vol. 3 - The Neverending Begins")
        )
    }

    @Test
    fun `卷标题不含 Vol 前缀时原样保留`() {
        assertEquals(null, FormatInference.volumeNumberFromTitle("The Neverending Begins"))
        assertEquals("The Neverending Begins", FormatInference.volumeTitleFromName("The Neverending Begins"))
    }

    @Test
    fun `正传单期的名字不会被当成卷标题`() {
        // "Last Dust of Krypton - Part One" 没有 Vol. 前缀，卷号应为空
        assertEquals(
            null,
            FormatInference.volumeNumberFromTitle("Last Dust of Krypton - Part One: Down in the Dirt")
        )
    }
}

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
}

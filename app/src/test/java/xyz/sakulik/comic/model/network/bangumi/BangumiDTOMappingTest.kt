package xyz.sakulik.comic.model.network.bangumi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicRegion
import xyz.sakulik.comic.model.metadata.ScrapeSource

/**
 * 字段名取自 api.bgm.tv/v0/subjects/{id} 的真实响应结构。
 */
class BangumiDTOMappingTest {

    private fun subject(
        date: String? = null,
        tags: List<BangumiTag>? = null,
        infobox: List<BangumiInfoBoxItem>? = null,
        score: Double? = null
    ) = BangumiSubject(
        id = 46378,
        name = "Vassalord.",
        nameCn = "吸血鬼同盟",
        summary = "概要",
        images = BangumiImages(large = "https://example/large.jpg", common = "https://example/common.jpg"),
        date = date,
        tags = tags,
        infobox = infobox,
        rating = BangumiRating(score = score)
    )

    @Test
    fun `中文名优先于日文名`() {
        assertEquals("吸血鬼同盟", subject().toDomainModel().title)
    }

    @Test
    fun `中文名为空时回落到原名`() {
        val s = subject().copy(nameCn = "")
        assertEquals("Vassalord.", s.toDomainModel().title)
    }

    @Test
    fun `评分从 10 分制换算到 100 分制`() {
        assertEquals(78f, subject(score = 7.8).toDomainModel().rating)
    }

    @Test
    fun `顶层 date 提取年份`() {
        assertEquals("2012", subject(date = "2012-03-15").toDomainModel().year)
    }

    @Test
    fun `没有顶层 date 时回落到 infobox 发售日`() {
        val infobox = listOf(BangumiInfoBoxItem("发售日", "2004-05-01"))
        assertEquals("2004", subject(infobox = infobox).toDomainModel().year)
    }

    @Test
    fun `infobox 值为数组时逐个读取出版社`() {
        val infobox = listOf(
            BangumiInfoBoxItem("出版社", listOf("东立出版社", "台湾东立"))
        )
        assertEquals("东立出版社", subject(infobox = infobox).toDomainModel().publisher)
    }

    @Test
    fun `作者支持原作与作画两个键`() {
        val infobox = listOf(
            BangumiInfoBoxItem("原作", "鸟山明"),
            BangumiInfoBoxItem("作画", "丰太郎")
        )
        assertEquals(
            listOf("鸟山明", "丰太郎"),
            subject(infobox = infobox).toDomainModel().authors
        )
    }

    @Test
    fun `作者值里用斜杠并列多人时拆开`() {
        val infobox = listOf(BangumiInfoBoxItem("作者", "甲 / 乙"))
        assertEquals(listOf("甲", "乙"), subject(infobox = infobox).toDomainModel().authors)
    }

    @Test
    fun `没有作者信息时返回空列表而不是 null 字符串`() {
        assertTrue(subject().toDomainModel().authors.isEmpty())
    }

    @Test
    fun `标签按出现顺序去重并截断`() {
        val tags = (1..12).map { BangumiTag("标签$it") } + listOf(BangumiTag("标签1"))
        val genres = subject(tags = tags).toDomainModel().genres
        assertEquals(8, genres.size)
        assertEquals(listOf("标签1", "标签2", "标签3"), genres.take(3))
    }

    @Test
    fun `infobox value 为意外类型时不会崩溃`() {
        val infobox = listOf(BangumiInfoBoxItem("出版社", mapOf("weird" to "shape")))
        assertNull(subject(infobox = infobox).toDomainModel().publisher)
    }

    @Test
    fun `阵营固定为日漫`() {
        assertEquals(ComicRegion.MANGA, subject().toDomainModel().region)
        assertEquals(ScrapeSource.BANGUMI, subject().toDomainModel().source)
    }
}

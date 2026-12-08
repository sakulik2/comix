package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.db.ComicRegion

/**
 * 钉住匹配权重与阈值。之前「0 分也当选」「Omnibus 永远判成 TPB」
 * 这两类错误正是因为评分逻辑没有测试才活了下来。
 */
class MetadataMatcherTest {

    private fun comic(
        seriesName: String = "Batman",
        title: String = "Batman",
        year: String? = null,
        format: ComicFormat = ComicFormat.ISSUE
    ) = ComicEntity(
        title = title,
        uri = "content://test/1",
        extension = "cbz",
        seriesName = seriesName,
        year = year,
        format = format
    )

    private fun result(
        title: String,
        format: ComicFormat = ComicFormat.UNKNOWN,
        year: String? = null,
        summary: String? = null,
        remoteId: String? = "1",
        source: ScrapeSource = ScrapeSource.COMIC_VINE
    ) = ScrapedComicInfo(
        title = title,
        coverUrl = null,
        authors = emptyList(),
        summary = summary,
        genres = emptyList(),
        publisher = null,
        rating = null,
        source = source,
        region = ComicRegion.COMIC,
        format = format,
        remoteId = remoteId,
        year = year
    )

    @Test
    fun `标题完全一致时达到阈值`() {
        val match = MetadataMatcher.pickBest(comic(), listOf(result("Batman")))
        assertNotNull(match)
        assertEquals(100, match!!.score)
    }

    @Test
    fun `完全无关的标题不会被选中`() {
        assertNull(MetadataMatcher.pickBest(comic(), listOf(result("Saga of the Swamp Thing"))))
    }

    @Test
    fun `空候选返回 null`() {
        assertNull(MetadataMatcher.pickBest(comic(), emptyList()))
    }

    @Test
    fun `年份一致加权后胜出`() {
        val candidate = result(title = "Batman", year = "2011")
        val match = MetadataMatcher.pickBest(comic(year = "2011"), listOf(candidate))
        assertEquals(180, match!!.score)
    }

    @Test
    fun `年份对不上不扣分`() {
        // ComicVine 的 start_year 是系列起始年，与本条目的发行年常常不一致
        val withWrongYear = MetadataMatcher.score(comic(year = "2011"), result("Batman", year = "1999"))
        val withoutYear = MetadataMatcher.score(comic(year = "2011"), result("Batman"))
        assertEquals(withoutYear, withWrongYear)
    }

    @Test
    fun `合订本文件不会匹配到单期结果`() {
        // 合订本文件 → 单期候选：应当低于阈值
        val collected = comic(format = ComicFormat.TPB)
        val issueResult = result("Batman", format = ComicFormat.ISSUE)
        assertNull(MetadataMatcher.pickBest(collected, listOf(issueResult)))
    }

    @Test
    fun `单期文件不会匹配到合订本结果`() {
        val issue = comic(format = ComicFormat.ISSUE)
        val collectedResult = result("Batman", format = ComicFormat.OMNIBUS)
        assertNull(MetadataMatcher.pickBest(issue, listOf(collectedResult)))
    }

    @Test
    fun `并列第一名视为不确定，不擅自改写`() {
        val a = result("Batman", remoteId = "a")
        val b = result("Batman", remoteId = "b")
        assertNull(MetadataMatcher.pickBest(comic(), listOf(a, b)))
    }

    @Test
    fun `特征词 New 52 加成`() {
        val plain = MetadataMatcher.score(comic(), result("Batman"))
        val new52 = MetadataMatcher.score(
            comic(title = "Batman New 52"),
            result("Batman", summary = "Part of the New 52 relaunch")
        )
        assert(new52 > plain)
    }

    @Test
    fun `部分词重合可以进入候选但分数较低`() {
        val score = MetadataMatcher.score(comic(seriesName = "Batman Beyond"), result("Batman"))
        assert(score in 25..59)
    }
}

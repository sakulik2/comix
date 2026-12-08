package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat

/**
 * 搜索词决定能不能命中正确的卷。ComicVine 的 volume 名不含卷号与卷标题，
 * 所以合订本必须把这两样都拼进去，并且不能重复。
 */
class MetadataScraperQueryTest {

    private fun comic(
        seriesName: String = "Absolute Superman",
        title: String = "Absolute Superman Vol. 1 - Last Dust of Krypton (TPB) (2025)",
        format: ComicFormat = ComicFormat.TPB,
        volumeNumber: Float? = 1f,
        issueNumber: Float? = null,
        issueTitle: String? = "Last Dust of Krypton"
    ) = ComicEntity(
        title = title,
        uri = "content://test/1",
        extension = "cbz",
        seriesName = seriesName,
        format = format,
        volumeNumber = volumeNumber,
        issueNumber = issueNumber,
        issueTitle = issueTitle
    )

    @Test
    fun `合订本搜索词带上卷号与卷标题`() {
        assertEquals(
            "Absolute Superman Vol. 1 Last Dust of Krypton",
            MetadataScraper.buildQuery(comic())
        )
    }

    @Test
    fun `没有卷标题时只带卷号`() {
        assertEquals(
            "Absolute Superman Vol. 3",
            MetadataScraper.buildQuery(comic(volumeNumber = 3f, issueTitle = null))
        )
    }

    @Test
    fun `卷标题与系列名相同时不重复拼接`() {
        assertEquals(
            "Absolute Superman Vol. 1",
            MetadataScraper.buildQuery(comic(issueTitle = "Absolute Superman"))
        )
    }

    @Test
    fun `issueTitle 自带 Vol 前缀时不会拼出两个 Vol`() {
        assertEquals(
            "Absolute Superman Vol. 1 Last Dust of Krypton",
            MetadataScraper.buildQuery(comic(issueTitle = "Vol. 1: Last Dust of Krypton"))
        )
    }

    @Test
    fun `没有卷号时只用系列名`() {
        assertEquals(
            "Absolute Superman",
            MetadataScraper.buildQuery(comic(volumeNumber = null))
        )
    }

    @Test
    fun `单期搜索词带期号`() {
        assertEquals(
            "Absolute Superman 5",
            MetadataScraper.buildQuery(
                comic(format = ComicFormat.ISSUE, volumeNumber = null, issueNumber = 5f, issueTitle = null)
            )
        )
    }

    @Test
    fun `系列名为空时从标题清洗出关键词`() {
        // FilenameCleaner 去掉年份、括号与扩展名，但保留卷标题——对搜索反而更有用
        val query = MetadataScraper.buildQuery(comic(seriesName = "", issueTitle = null, volumeNumber = null))
        assertEquals("Absolute Superman Last Dust of Krypton", query)
    }
}

package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.db.ComicRegion

/**
 * 自动刮削与手动选择共用同一份合并规则，这里钉住它的取舍顺序。
 */
class MetadataMergerTest {

    private fun local(overrides: ComicEntity.() -> ComicEntity = { this }) = ComicEntity(
        id = 1,
        title = "Absolute Superman Vol. 1 - Last Dust of Krypton (TPB)",
        uri = "content://test/1",
        extension = "cbz",
        seriesName = "Absolute Superman",
        format = ComicFormat.TPB,
        volumeNumber = 1f,
        year = "2025",
        authors = "Local Author"
    ).overrides()

    private fun scraped(overrides: ScrapedComicInfo.() -> ScrapedComicInfo = { this }) = ScrapedComicInfo(
        title = "Absolute Superman",
        coverUrl = null,
        authors = listOf("Scott Snyder", "Greg Capullo"),
        summary = "Remote summary",
        genres = listOf("Superhero"),
        publisher = "DC Comics",
        rating = 80f,
        source = ScrapeSource.COMIC_VINE,
        region = ComicRegion.COMIC,
        format = ComicFormat.ISSUE,
        remoteId = "168589",
        issueTitle = "Last Dust of Krypton",
        issueNumber = 1f,
        volumeNumber = 1f,
        year = "2025"
    ).overrides()

    @Test
    fun `刮削字段覆盖本地已有值`() {
        val merged = MetadataMerger.merge(local(), scraped())
        assertEquals("Scott Snyder, Greg Capullo", merged.authors)
        assertEquals("Remote summary", merged.summary)
        assertEquals("DC Comics", merged.publisher)
        assertEquals(80f, merged.rating)
    }

    @Test
    fun `本地字段在刮削结果为空时保留`() {
        val merged = MetadataMerger.merge(
            local { copy(rating = 55f) },
            scraped { copy(summary = null, rating = null, publisher = null, year = null) }
        )
        assertEquals(55f, merged.rating)
        assertEquals("Absolute Superman", merged.seriesName)
        assertEquals("2025", merged.year)
    }

    @Test
    fun `期名与系列名相同就清空`() {
        val merged = MetadataMerger.merge(local(), scraped { copy(issueTitle = "Absolute Superman") })
        assertNull(merged.issueTitle)
    }

    @Test
    fun `单期结果不会把期号写成卷号`() {
        // 单期结果里的 volumeNumber 来自期名解析，不应当写进本地的卷号字段
        val merged = MetadataMerger.merge(
            local { copy(format = ComicFormat.ISSUE, volumeNumber = null) },
            scraped { copy(format = ComicFormat.ISSUE, volumeNumber = 7f) }
        )
        assertNull(merged.volumeNumber)
    }

    @Test
    fun `合订本卷号会被写入`() {
        val merged = MetadataMerger.merge(
            local { copy(volumeNumber = null) },
            scraped { copy(format = ComicFormat.TPB, volumeNumber = 3f) }
        )
        assertEquals(3f, merged.volumeNumber)
    }

    @Test
    fun `本地已有卷号时不会被覆盖`() {
        val merged = MetadataMerger.merge(
            local { copy(volumeNumber = 1f) },
            scraped { copy(format = ComicFormat.TPB, volumeNumber = 9f) }
        )
        assertEquals(1f, merged.volumeNumber)
    }

    @Test
    fun `手动流程用用户选中的系列名`() {
        val series = scraped { copy(title = "Absolute Superman") }
        val issue = scraped { copy(title = "Absolute Superman", issueTitle = "Son of the Demon") }
        val merged = MetadataMerger.merge(local(), issue, series = series)
        assertEquals("Absolute Superman", merged.seriesName)
        assertEquals("Son of the Demon", merged.issueTitle)
    }

    @Test
    fun `手动流程在期级缺字段时回落到系列级`() {
        val series = scraped {
            copy(title = "Absolute Superman", summary = "Series summary", publisher = "DC Comics")
        }
        val issue = scraped { copy(summary = null, publisher = null) }
        val merged = MetadataMerger.merge(local(), issue, series = series)
        assertEquals("Series summary", merged.summary)
        assertEquals("DC Comics", merged.publisher)
    }

    @Test
    fun `自动流程没有系列级时直接用期级信息`() {
        val merged = MetadataMerger.merge(local(), scraped())
        assertEquals("Absolute Superman", merged.seriesName)
        assertEquals("Last Dust of Krypton", merged.issueTitle)
    }

    @Test
    fun `封面路径为空时保留本地封面`() {
        val merged = MetadataMerger.merge(local { copy(coverCachePath = "/local/cover.webp") }, scraped())
        assertEquals("/local/cover.webp", merged.coverCachePath)
    }

    @Test
    fun `提供新封面时替换`() {
        val merged = MetadataMerger.merge(
            local { copy(coverCachePath = "/local/cover.webp") },
            scraped(),
            coverPath = "/new/cover.webp"
        )
        assertEquals("/new/cover.webp", merged.coverCachePath)
    }

    @Test
    fun `未知格式不会覆盖本地格式`() {
        val merged = MetadataMerger.merge(local(), scraped { copy(format = ComicFormat.UNKNOWN) })
        assertEquals(ComicFormat.TPB, merged.format)
    }

    @Test
    fun `系列卷次被带入`() {
        val merged = MetadataMerger.merge(local(), scraped { copy(seriesVolumeNumber = 3f) })
        assertEquals(3f, merged.seriesVolumeNumber)
    }
}

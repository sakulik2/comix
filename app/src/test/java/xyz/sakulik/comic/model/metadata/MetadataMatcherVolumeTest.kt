package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.db.ComicRegion

/**
 * 用 ComicVine 的真实数据形状钉住匹配行为。
 *
 * 这些用例来自实测：Absolute Superman 在 ComicVine 上有 5 个同名 volume，
 * 起始年全是 2025，卷号与卷标题只出现在 issue 名里。
 */
class MetadataMatcherVolumeTest {

    private fun localComic(
        seriesName: String = "Absolute Superman",
        title: String = "Absolute Superman Vol. 1 - Last Dust of Krypton (TPB) (2025)",
        format: ComicFormat = ComicFormat.TPB,
        volumeNumber: Float? = 1f,
        issueTitle: String? = "Last Dust of Krypton",
        year: String? = "2025"
    ) = ComicEntity(
        title = title,
        uri = "content://test/1",
        extension = "cbz",
        seriesName = seriesName,
        format = format,
        volumeNumber = volumeNumber,
        issueTitle = issueTitle,
        year = year
    )

    private fun tpbIssue(name: String, issueNumber: Float?, year: String? = "2025") = ScrapedComicInfo(
        title = "Absolute Superman",
        coverUrl = null,
        authors = emptyList(),
        summary = null,
        genres = emptyList(),
        publisher = null,
        rating = null,
        source = ScrapeSource.COMIC_VINE,
        region = ComicRegion.COMIC,
        format = ComicFormat.ISSUE,
        remoteId = "168589",
        issueTitle = name,
        issueNumber = issueNumber,
        volumeNumber = FormatInference.volumeNumberFromTitle(name),
        year = year
    )

    @Test
    fun `卷 1 与卷 3 是同系列不同卷，能靠卷号分开`() {
        val volume1 = tpbIssue("Vol. 1: Last Dust of Krypton", 1f)
        val volume3 = tpbIssue("Vol. 3: The Neverending Begins", 3f)

        val matched = MetadataMatcher.pickBest(localComic(volumeNumber = 1f), listOf(volume3, volume1))
        assertNotNull(matched)
        assertEquals("Vol. 1: Last Dust of Krypton", matched!!.info.issueTitle)
    }

    @Test
    fun `卷 3 匹配到卷 3 而不是卷 1`() {
        val volume1 = tpbIssue("Vol. 1: Last Dust of Krypton", 1f)
        val volume3 = tpbIssue("Vol. 3: The Neverending Begins", 3f)

        val comic = localComic(
            title = "Absolute Superman Vol. 3 - The Neverending Begins",
            volumeNumber = 3f,
            issueTitle = "The Neverending Begins"
        )
        val matched = MetadataMatcher.pickBest(comic, listOf(volume1, volume3))
        assertEquals("Vol. 3: The Neverending Begins", matched!!.info.issueTitle)
    }

    @Test
    fun `同名但系列卷次不同的候选会被卷号压低`() {
        val local = localComic(volumeNumber = 2f, issueTitle = "Son of the Demon")
        val wrong = tpbIssue("Vol. 1: Last Dust of Krypton", 1f)
        val right = tpbIssue("Vol. 2: Son of the Demon", 2f)
        assertEquals(
            "Vol. 2: Son of the Demon",
            MetadataMatcher.pickBest(local, listOf(wrong, right))!!.info.issueTitle
        )
    }

    @Test
    fun `正传单期与同名合订本靠格式区分`() {
        // ComicVine 上正传第 1 期也叫 "Last Dust of Krypton - Part One"，与 TPB 同名同号
        val regularIssue = tpbIssue("Last Dust of Krypton - Part One: Down in the Dirt", 1f)
            .copy(format = ComicFormat.ISSUE, volumeNumber = null)
        val collected = tpbIssue("Vol. 1: Last Dust of Krypton", 1f)

        val matched = MetadataMatcher.pickBest(localComic(), listOf(regularIssue, collected))
        assertEquals("Vol. 1: Last Dust of Krypton", matched!!.info.issueTitle)
    }

    @Test
    fun `年份全部相同时不会因为年份相同而误判`() {
        // 5 个 Absolute Superman volume 的 start_year 全是 2025
        val candidates = (1..5).map { tpbIssue("Vol. $it: Title $it", it.toFloat()) }
        val comic = localComic(volumeNumber = 3f, issueTitle = "Title 3")
        val matched = MetadataMatcher.pickBest(comic, candidates)
        assertEquals("Vol. 3: Title 3", matched!!.info.issueTitle)
    }

    @Test
    fun `年份对不上不扣分，仍然可以匹配`() {
        // 本地写 2024，ComicVine 的系列起始年是 2025
        val comic = localComic(year = "2024", volumeNumber = 1f, issueTitle = "Last Dust of Krypton")
        val match = MetadataMatcher.pickBest(comic, listOf(tpbIssue("Vol. 1: Last Dust of Krypton", 1f)))
        assertNotNull(match)
    }

    @Test
    fun `候选彼此难分时不会瞎选`() {
        // 两条标题、卷号、年份、格式全部一样的候选，无法区分
        val a = tpbIssue("Vol. 1: Last Dust of Krypton", 1f).copy(remoteId = "a")
        val b = tpbIssue("Vol. 1: Last Dust of Krypton", 1f).copy(remoteId = "b")
        assertNull(MetadataMatcher.pickBest(localComic(), listOf(a, b)))
    }

    @Test
    fun `本地没有卷号时仅靠卷标题也能判断`() {
        val comic = localComic(volumeNumber = null, issueTitle = "The Neverending Begins")
        val v1 = tpbIssue("Vol. 1: Last Dust of Krypton", 1f)
        val v3 = tpbIssue("Vol. 3: The Neverending Begins", 3f)
        assertEquals(
            "Vol. 3: The Neverending Begins",
            MetadataMatcher.pickBest(comic, listOf(v1, v3))!!.info.issueTitle
        )
    }
}

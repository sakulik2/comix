package xyz.sakulik.comic.model.network.comicvine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.metadata.ScrapeSource

class ComicVineDTOMappingTest {

    @Test
    fun `person_credits 里只保留作者位的人`() {
        val item = ComicVineSearchResultItem(
            id = 1,
            name = "Batman",
            resourceType = "volume",
            deck = "The Dark Knight",
            description = null,
            image = null,
            publisher = ComicVinePublisher("DC Comics"),
            startYear = "2011",
            issueNumber = null,
            volume = null,
            personCredits = listOf(
                ComicVineCredit("Scott Snyder", "writer"),
                ComicVineCredit("Greg Capullo", "penciller, inker"),
                ComicVineCredit("Dave Stewart", "colorist"),
                ComicVineCredit("Scott Snyder", "writer") // 重复
            ),
            concepts = listOf(ComicVineConcept("Superhero"), ComicVineConcept("Superhero")),
            communityRating = 4.0
        )
        val domain = item.toDomainModel()
        assertEquals(listOf("Scott Snyder", "Greg Capullo"), domain.authors)
        assertEquals(listOf("Superhero"), domain.genres)
        assertEquals(80f, domain.rating)
        assertEquals(ScrapeSource.COMIC_VINE, domain.source)
        assertEquals(ComicFormat.UNKNOWN, domain.format)
    }

    @Test
    fun `缺角色时会保留人名而不是整条丢弃`() {
        val credits = listOf(ComicVineCredit("Someone", null))
        assertEquals(listOf("Someone"), credits.toAuthorNames())
    }

    @Test
    fun `description 的 HTML 被剥成纯文本`() {
        val item = ComicVineSearchResultItem(
            id = 1,
            name = "Batman",
            resourceType = "volume",
            deck = null,
            description = "<p>Hello&nbsp;<b>world</b></p><script>x()</script>",
            image = null,
            publisher = null,
            startYear = null,
            issueNumber = null,
            volume = null
        )
        assertEquals("Hello world", item.toDomainModel().summary)
    }

    @Test
    fun `没有评分时不产生 0 分`() {
        val item = ComicVineSearchResultItem(
            id = 1,
            name = "Batman",
            resourceType = "volume",
            deck = null,
            description = null,
            image = null,
            publisher = null,
            startYear = null,
            issueNumber = null,
            volume = null,
            communityRating = 0.0
        )
        assertNull(item.toDomainModel().rating)
    }

    @Test
    fun `issue 结果沿用 volume 的 id 与标题`() {
        val item = ComicVineSearchResultItem(
            id = 999,
            name = "The Court of Owls",
            resourceType = "issue",
            deck = null,
            description = null,
            image = null,
            publisher = null,
            startYear = "2011",
            issueNumber = "1",
            volume = ComicVineVolumeShort(id = 42, name = "Batman")
        )
        val domain = item.toDomainModel()
        assertEquals("Batman", domain.title)
        assertEquals("42", domain.remoteId)
        assertEquals("The Court of Owls", domain.issueTitle)
        assertEquals(1f, domain.issueNumber)
    }
}

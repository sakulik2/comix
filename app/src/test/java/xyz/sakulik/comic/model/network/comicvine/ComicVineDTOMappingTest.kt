package xyz.sakulik.comic.model.network.comicvine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.metadata.ScrapeSource

class ComicVineDTOMappingTest {

    @Test
    fun `volume 详情的 concepts 转成题材标签`() {
        val volume = ComicVineVolume(
            id = 1,
            name = "Batman",
            deck = "The Dark Knight",
            description = null,
            image = null,
            publisher = ComicVinePublisher("DC Comics"),
            startYear = "2011",
            countOfIssues = 52,
            concepts = listOf(ComicVineConcept("Superhero"), ComicVineConcept("Superhero")),
            personCredits = listOf(ComicVineCredit("Scott Snyder", "writer"))
        )
        val domain = volume.toDomainModel()
        assertEquals(listOf("Superhero"), domain.genres)
        assertEquals(listOf("Scott Snyder"), domain.authors)
        assertEquals("DC Comics", domain.publisher)
        assertEquals(ScrapeSource.COMIC_VINE, domain.source)
    }

    @Test
    fun `issue 详情的 concept_credits 转成题材标签`() {
        val detail = ComicVineIssueDetail(
            id = 760231,
            name = "The Case of the Chemical Syndicate",
            issueNumber = "1",
            deck = null,
            description = null,
            image = null,
            volume = ComicVineVolumeShort(126840, "Batman"),
            coverDate = "1954-04-10",
            personCredits = listOf(
                ComicVineCredit("Bob Kane", "artist"),
                ComicVineCredit("Henry Boltinoff", "writer, artist")
            ),
            conceptCredits = listOf(ComicVineConcept("Crossover"))
        )
        val domain = detail.toDomainModel()
        assertEquals(listOf("Bob Kane", "Henry Boltinoff"), domain.authors)
        assertEquals(listOf("Crossover"), domain.genres)
        assertEquals("1954", domain.year)
        assertEquals("Batman", domain.title)
        assertEquals(ComicFormat.ISSUE, domain.format)
    }

    @Test
    fun `person_credits 保留作者与画面、上色、嵌字`() {
        val credits = listOf(
            ComicVineCredit("Scott Snyder", "writer"),
            ComicVineCredit("Greg Capullo", "penciller, inker"),
            ComicVineCredit("Dave Stewart", "colorist"),
            ComicVineCredit("Todd Klein", "letterer"),
            ComicVineCredit("Some Editor", "editor"),
            ComicVineCredit("Scott Snyder", "writer")
        )
        assertEquals(
            listOf("Scott Snyder", "Greg Capullo", "Dave Stewart", "Todd Klein"),
            credits.toAuthorNames()
        )
    }

    @Test
    fun `英式拼写的 colourist 也认得`() {
        val credits = listOf(ComicVineCredit("Jamie Grant", "colourist"))
        assertEquals(listOf("Jamie Grant"), credits.toAuthorNames())
    }

    @Test
    fun `缺角色时会保留人名而不是整条丢弃`() {
        assertEquals(listOf("Someone"), listOf(ComicVineCredit("Someone", null)).toAuthorNames())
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
    fun `搜索结果没有作者和题材字段`() {
        // search 端点只返回基础字段，这是 API 的事实；补全靠详情端点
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
            volume = null
        )
        val domain = item.toDomainModel()
        assertTrue(domain.authors.isEmpty())
        assertTrue(domain.genres.isEmpty())
        assertNull(domain.rating)
    }

    @Test
    fun `变体封面不算题材`() {
        // Saga 的 volume 详情里 concepts 全是变体封面标签
        val concepts = listOf(
            ComicVineConcept("Variant Cover"),
            ComicVineConcept("Variant Exclusive: C2E2"),
            ComicVineConcept("Variant Theme: We Believe in Comics"),
            ComicVineConcept("Science Fiction")
        )
        assertEquals(listOf("Science Fiction"), concepts.toGenreLabels())
    }

    @Test
    fun `奖项不算题材`() {
        // Watchmen 的 concepts 里混着 "Eisner Awards"
        val concepts = listOf(
            ComicVineConcept("Eisner Awards"),
            ComicVineConcept("Hugo Award"),
            ComicVineConcept("Sexual Violence")
        )
        assertEquals(listOf("Sexual Violence"), concepts.toGenreLabels())
    }

    @Test
    fun `搜索结果的 volume 详情没有作者时为空列表`() {
        // ComicVine 的 volume 级 person_credits 始终返回空，作者在 issue 详情里
        val volume = ComicVineVolume(
            id = 46568,
            name = "Saga",
            deck = null,
            description = null,
            image = null,
            publisher = ComicVinePublisher("Image"),
            startYear = "2012",
            countOfIssues = 60,
            personCredits = emptyList()
        )
        assertTrue(volume.toDomainModel().authors.isEmpty())
    }

    @Test
    fun `issue 搜索结果沿用 volume 的 id 与标题`() {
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

package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import xyz.sakulik.comic.model.db.ComicRegion

/**
 * ComicInfo.xml 的解析行为。
 *
 * 走 Robolectric 是因为 XmlPullParserFactory 属于 Android API，纯 JVM 测试里是未实现的桩。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalComicInfoParserTest {

    private fun parse(xml: String) = LocalComicInfoParser.parseXml(xml.byteInputStream())

    @Test
    fun `完整 ComicInfo 的字段全部读出`() {
        val info = parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo>
                <Title>The Court of Owls</Title>
                <Series>Batman</Series>
                <Number>1</Number>
                <Count>52</Count>
                <Volume>3</Volume>
                <Year>2011</Year>
                <Month>11</Month>
                <Day>5</Day>
                <Writer>Scott Snyder</Writer>
                <Penciller>Greg Capullo</Penciller>
                <Inker>Jonathan Glapion</Inker>
                <Letterer>Todd Klein</Letterer>
                <CoverArtist>Greg Capullo</CoverArtist>
                <Editor>Mike Marts</Editor>
                <Publisher>DC Comics</Publisher>
                <Genre>Superhero, Crime</Genre>
                <Summary>A dark night.</Summary>
                <Manga>No</Manga>
                <CommunityRating>4.5</CommunityRating>
            </ComicInfo>
            """.trimIndent()
        )
        assertEquals("The Court of Owls", info.title)
        assertEquals("Batman", info.series)
        assertEquals("1", info.number)
        assertEquals(52, info.count)
        assertEquals(3, info.volume)
        assertEquals(2011, info.year)
        assertEquals(11, info.month)
        assertEquals(5, info.day)
        assertEquals("Scott Snyder", info.writer)
        assertEquals("Greg Capullo", info.penciller)
        assertEquals("Jonathan Glapion", info.inker)
        assertEquals("Todd Klein", info.letterer)
        assertEquals("Mike Marts", info.editor)
        assertEquals("DC Comics", info.publisher)
        assertEquals("Superhero, Crime", info.genre)
        assertEquals("A dark night.", info.summary)
        assertEquals(ComicRegion.COMIC, info.mangaRegion())
        // 0-5 的 CommunityRating 换算到 0-100 存储
        assertEquals(90f, info.rating)
    }

    @Test
    fun `缺失字段保持 null 而不是空串`() {
        val info = parse("<ComicInfo><Series>X</Series></ComicInfo>")
        assertEquals("X", info.series)
        assertNull(info.title)
        assertNull(info.writer)
        assertNull(info.count)
        assertNull(info.rating)
        assertNull(info.summary)
    }

    @Test
    fun `空元素的文本被忽略`() {
        val info = parse("<ComicInfo><Series>Batman</Series><Writer></Writer></ComicInfo>")
        assertEquals("Batman", info.series)
        assertNull(info.writer)
    }

    @Test
    fun `Summary 中的换行被保留`() {
        val info = parse(
            "<ComicInfo><Summary>First line.\nSecond line.\nThird line.</Summary></ComicInfo>"
        )
        assertEquals("First line.\nSecond line.\nThird line.", info.summary)
    }

    @Test
    fun `Summary 被拆成多个文本节点时用空格拼接`() {
        // 内联标记会让 XmlPullParser 产生多个 TEXT 事件
        val info = parse(
            "<ComicInfo><Summary>A dark <i>and</i> stormy night.</Summary></ComicInfo>"
        )
        assertEquals("A dark and stormy night.", info.summary)
    }

    @Test
    fun `非数字的数值字段被忽略而不是崩溃`() {
        val info = parse("<ComicInfo><Count>many</Count><Year>unknown</Year></ComicInfo>")
        assertNull(info.count)
        assertNull(info.year)
    }

    @Test
    fun `实体被正确解码`() {
        val info = parse("<ComicInfo><Writer>A &amp; B</Writer><Series>C &lt;D&gt;</Series></ComicInfo>")
        assertEquals("A & B", info.writer)
        assertEquals("C <D>", info.series)
    }

    @Test
    fun `Manga 为 Yes 时判为日漫`() {
        assertEquals(ComicRegion.MANGA, parse("<ComicInfo><Manga>Yes</Manga></ComicInfo>").mangaRegion())
        assertEquals(
            ComicRegion.MANGA,
            parse("<ComicInfo><Manga>YesAndRightToLeft</Manga></ComicInfo>").mangaRegion()
        )
        assertEquals(
            ComicRegion.UNKNOWN,
            parse("<ComicInfo><Manga>Maybe</Manga></ComicInfo>").mangaRegion()
        )
    }

    @Test
    fun `超长字段被截断`() {
        val huge = "x".repeat(10_000)
        val info = parse("<ComicInfo><Series>$huge</Series></ComicInfo>")
        assertEquals(4_096, info.series!!.length)
    }

    @Test
    fun `ComicInfo 以外的标签不会污染结果`() {
        val info = parse(
            "<ComicInfo><Series>Real</Series><UnknownTag>Ignored</UnknownTag></ComicInfo>"
        )
        assertEquals("Real", info.series)
        assertNull(info.title)
        assertTrue(info.getAllAuthors() == null)
    }
}

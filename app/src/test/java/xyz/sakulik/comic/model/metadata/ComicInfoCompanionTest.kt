package xyz.sakulik.comic.model.metadata

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 伴生 ComicInfo.xml 的定位与读写。
 *
 * 覆盖 file:// 路径；SAF（content://）分支依赖 DocumentsContract 的 provider 行为，
 * 需要真实设备或自定义 ContentProvider 才能验证。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComicInfoCompanionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `同级存在 ComicInfo xml 时能找到`() {
        val comicFile = tempFolder.newFile("Batman 001.cbz")
        val xml = tempFolder.newFile(ComicInfoCompanion.FILE_NAME)

        val located = ComicInfoCompanion.locate(context, Uri.fromFile(comicFile), create = false)
        assertEquals(Uri.fromFile(xml), located)
    }

    @Test
    fun `同级没有 xml 且不要求创建时返回 null`() {
        val comicFile = tempFolder.newFile("Batman 001.cbz")
        assertNull(ComicInfoCompanion.locate(context, Uri.fromFile(comicFile), create = false))
    }

    @Test
    fun `路径为空时不会崩溃`() {
        assertNull(ComicInfoCompanion.locate(context, Uri.parse("file://"), create = false))
    }

    @Test
    fun `非 content 且非文件路径的 scheme 返回 null`() {
        assertNull(
            ComicInfoCompanion.locate(context, Uri.parse("https://example.com/a.cbz"), create = false)
        )
    }

    @Test
    fun `生成的 XML 能被解析器读回`() {
        val comic = xyz.sakulik.comic.model.db.ComicEntity(
            id = 1,
            title = "Batman #1",
            uri = "content://test/1",
            extension = "cbz",
            seriesName = "Batman",
            issueNumber = 1f,
            authors = "Scott Snyder",
            genres = "Superhero",
            summary = "A dark night.",
            year = "2011",
            totalIssues = 52
        )
        val xml = LocalComicInfoWriter.generateXml(comic)
        val parsed = LocalComicInfoParser.parseXml(xml.byteInputStream())

        assertEquals("Batman", parsed.series)
        assertEquals("1", parsed.number)
        assertEquals("Scott Snyder", parsed.writer)
        assertEquals("Superhero", parsed.genre)
        assertEquals("A dark night.", parsed.summary)
        assertEquals(2011, parsed.year)
        assertEquals(52, parsed.count)
    }

    @Test
    fun `换行写出的 xml 仍然合法`() {
        val comic = xyz.sakulik.comic.model.db.ComicEntity(
            id = 1,
            title = "X",
            uri = "content://test/1",
            extension = "cbz",
            seriesName = "S",
            summary = "Line one.\nLine two.",
            authors = "A & B"
        )
        val xml = LocalComicInfoWriter.generateXml(comic)
        val parsed = LocalComicInfoParser.parseXml(xml.byteInputStream())
        assertEquals("A & B", parsed.writer)
        assertEquals("Line one.\nLine two.", parsed.summary)
    }
}

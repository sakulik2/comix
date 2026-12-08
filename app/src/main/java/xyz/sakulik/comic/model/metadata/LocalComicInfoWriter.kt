package xyz.sakulik.comic.model.metadata

import android.content.Context
import android.net.Uri
import android.util.Log
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.db.ComicRegion

/**
 * 负责将 ComicEntity 的元数据导出为标准的 ComicInfo.xml
 */
object LocalComicInfoWriter {

    /** ComicInfo 的 Pages 列表上限：完整列目录没有意义，只要标出封面所在位置即可 */
    private const val MAX_PAGE_ENTRIES = 1

    /**
     * 生成 XML 字符串
     */
    fun generateXml(comic: ComicEntity): String {
        val writer = java.io.StringWriter()
        val serializer = Xml.newSerializer()
        try {
            serializer.setOutput(writer)
            serializer.startDocument("UTF-8", true)
            serializer.setFeature("http://xmlpull.org/v1/doc/features.html#indent-output", true)

            serializer.startTag(null, "ComicInfo")

            writeTag(serializer, "Title", comic.issueTitle ?: comic.title)
            writeTag(serializer, "Series", comic.seriesName)

            // Number 是「期号」，Volume 是「系列卷次」（Batman Vol.3）。
            // 这本书自身是第几卷由 Series 字段里的 "Vol. 3" 或文件名表达，没有独立标签。
            val isCollected = comic.format in COLLECTED_FORMATS
            writeTag(serializer, "Number", if (!isCollected) comic.issueNumber?.formatNumber() else null)
            writeTag(serializer, "Volume", comic.seriesVolumeNumber?.toInt()?.takeIf { it > 0 }?.toString())
            writeTag(serializer, "Writer", comic.authors)
            writeTag(serializer, "Publisher", comic.publisher)
            writeTag(serializer, "Genre", comic.genres)
            writeTag(serializer, "Summary", comic.summary)
            writeTag(serializer, "Year", comic.year)
            writeTag(serializer, "CommunityRating", RatingScale.toFivePoint(comic.rating))
            writeTag(serializer, "Manga", if (comic.region == ComicRegion.MANGA) "Yes" else "No")
            writeTag(serializer, "PageCount", comic.totalPages.takeIf { it > 0 }?.toString())

            // 只标出封面页，避免为每一页生成一个 <Page> 节点
            val coverIndex = comic.customCoverPage?.takeIf { it >= 0 }
            if (coverIndex != null) {
                serializer.startTag(null, "Pages")
                repeat(minOf(MAX_PAGE_ENTRIES, comic.totalPages.coerceAtLeast(1))) {
                    serializer.startTag(null, "Page")
                    serializer.attribute(null, "Image", coverIndex.toString())
                    serializer.attribute(null, "Type", "FrontCover")
                    serializer.endTag(null, "Page")
                }
                serializer.endTag(null, "Pages")
            }

            serializer.endTag(null, "ComicInfo")
            serializer.endDocument()
            return writer.toString()
        } catch (e: Exception) {
            Log.e("ComicInfoWriter", "Failed to generate XML", e)
            return ""
        }
    }

    private fun writeTag(serializer: org.xmlpull.v1.XmlSerializer, tag: String, value: String?) {
        if (value.isNullOrEmpty()) return
        serializer.startTag(null, tag)
        // 作者名和简介里常有 & 与 <，XmlSerializer 不会自动转义，手写出来会是非法 XML
        serializer.text(value.toXmlText())
        serializer.endTag(null, tag)
    }

    /** 去掉 XML 1.0 不允许的控制字符，再转义五个预定义实体 */
    internal fun String.toXmlText(): String = buildString(length) {
        for (ch in this@toXmlText) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                // XML 1.0 合法范围：\t \n \r 以及 >= 0x20
                '\t', '\n', '\r' -> append(ch)
                else -> if (ch >= ' ') append(ch)
            }
        }
    }

    private fun Float.formatNumber(): String = if (this % 1f == 0f) toInt().toString() else toString()

    /**
     * 尝试在漫画文件同级目录下写入 .xml 文件（主要针对 PDF/CBR）
     */
    suspend fun writeCompanionXml(context: Context, comic: ComicEntity): Boolean = withContext(Dispatchers.IO) {
        try {
            val xml = generateXml(comic)
            if (xml.isEmpty()) return@withContext false

            val comicUri = Uri.parse(comic.location)
            val targetUri = ComicInfoCompanion.locate(context, comicUri, create = true)
                ?: return@withContext false
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                out.write(xml.toByteArray())
            } ?: return@withContext false
            true
        } catch (e: Exception) {
            Log.e("ComicInfoWriter", "Failed to write companion XML", e)
            false
        }
    }

    private val COLLECTED_FORMATS = setOf(
        ComicFormat.TPB,
        ComicFormat.HC,
        ComicFormat.OMNIBUS,
        ComicFormat.TANKOBON
    )
}

package xyz.sakulik.comic.model.metadata

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.util.zip.ZipInputStream
import xyz.sakulik.comic.model.loader.ArchiveResourceLimits

/**
 * 本地规范外挂元数据解析器
 * 用于提取 CBZ/ZIP 压缩包内部可能包含的 ComicInfo.xml
 */
object LocalComicInfoParser {

    /**
     * 优先读压缩包内的 ComicInfo.xml，其次读同级的伴生文件。
     *
     * 伴生文件由 [LocalComicInfoWriter] 在用户更换封面时写出，两条路径都要覆盖。
     */
    suspend fun parse(context: Context, uri: Uri): ComicInfo? = withContext(Dispatchers.IO) {
        parseFromZip(context, uri) ?: parseCompanion(context, uri)
    }

    suspend fun parseCompanion(context: Context, uri: Uri): ComicInfo? = withContext(Dispatchers.IO) {
        try {
            val xmlUri = ComicInfoCompanion.locate(context, uri, create = false)
                ?: return@withContext null
            ComicInfoCompanion.open(context, xmlUri)?.use { stream ->
                return@withContext parseXml(
                    ArchiveResourceLimits.limitedInputStream(
                        stream,
                        ArchiveResourceLimits.MAX_METADATA_BYTES
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("LocalComicInfoParser", "Failed to parse companion ComicInfo.xml", e)
        }
        null
    }

    /**
     * @return 映射出的元数据集合；如果在 Zip 内没发现 xml 则返回 null
     */
    suspend fun parseFromZip(context: Context, uri: Uri): ComicInfo? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ZipInputStream(stream).use { zis ->
                    var entryCount = 0L
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        entryCount++
                        ArchiveResourceLimits.requireEntryCount(entryCount)
                        if (entry.name.equals("ComicInfo.xml", ignoreCase = true)) {
                            return@withContext parseXml(
                                ArchiveResourceLimits.limitedInputStream(
                                    zis,
                                    ArchiveResourceLimits.MAX_METADATA_BYTES
                                )
                            )
                        }
                        zis.closeEntry()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LocalComicInfoParser", "Failed to parse ComicInfo.xml", e)
        }
        return@withContext null
    }

    fun parseXml(inputStream: InputStream): ComicInfo {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(inputStream, "UTF-8")

        val info = ComicInfo()
        var eventType = parser.eventType
        var currentTag = ""

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> currentTag = parser.name
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim()
                    if (!text.isNullOrEmpty()) {
                        when (currentTag) {
                            "Title" -> info.title = text.take(MAX_FIELD_CHARS)
                            "Series" -> info.series = text.take(MAX_FIELD_CHARS)
                            "Number" -> info.number = text
                            "Count" -> info.count = text.toIntOrNull()
                            "Volume" -> info.volume = text.toIntOrNull()
                            "Year" -> info.year = text.toIntOrNull()
                            "Month" -> info.month = text.toIntOrNull()
                            "Day" -> info.day = text.toIntOrNull()
                            "Writer" -> info.writer = text.take(MAX_FIELD_CHARS)
                            "Penciller" -> info.penciller = text.take(MAX_FIELD_CHARS)
                            "Inker" -> info.inker = text.take(MAX_FIELD_CHARS)
                            "Letterer" -> info.letterer = text.take(MAX_FIELD_CHARS)
                            "CoverArtist" -> info.coverArtist = text.take(MAX_FIELD_CHARS)
                            "Editor" -> info.editor = text.take(MAX_FIELD_CHARS)
                            "Publisher" -> info.publisher = text.take(MAX_FIELD_CHARS)
                            "Genre" -> info.genre = text.take(MAX_FIELD_CHARS)
                            "Summary" -> info.summary = (info.summary.orEmpty() + text).take(MAX_SUMMARY_CHARS)
                            "Manga" -> info.manga = text
                            "CommunityRating" -> info.rating = RatingScale.fromFivePoint(text.toDoubleOrNull())
                        }
                    }
                }
                XmlPullParser.END_TAG -> currentTag = ""
            }
            eventType = parser.next()
        }
        return info
    }

    /**
     * ComicInfo 的 Summary 常含换行，XmlPullParser 会把它拆成多个 TEXT 事件；
     * 单字段上限防止畸形 XML 把整段文本堆进内存。
     */
    private const val MAX_FIELD_CHARS = 4_096
    private const val MAX_SUMMARY_CHARS = 200_000
}

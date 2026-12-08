package xyz.sakulik.comic.model.metadata

import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat

/**
 * 把刮削结果合并进本地记录。
 *
 * 自动刮削与手动选择刮削以前各写一套合并规则，两边在卷号回填、issueTitle 去重、
 * 系列级兜底上慢慢漂移。这里收成一份纯逻辑，两边共用，可以单测。
 */
object MetadataMerger {

    /**
     * @param comic 本地记录
     * @param info 已补全详情、且已被选中的刮削结果
     * @param series 手动流程里用户先选中的系列；自动流程为 null
     * @param coverPath 已下载好的封面路径，null 表示沿用本地
     */
    fun merge(
        comic: ComicEntity,
        info: ScrapedComicInfo,
        series: ScrapedComicInfo? = null,
        coverPath: String? = null
    ): ComicEntity {
        val seriesName = series?.title?.takeIf { it.isNotBlank() } ?: info.title

        // 期名与系列名相同就没有信息量，清空交给 UI 拼出 "#5"
        val issueTitle = info.issueTitle
            ?.takeIf { !it.trim().equals(seriesName, ignoreCase = true) }

        val format = info.format.takeIf { it != ComicFormat.UNKNOWN } ?: comic.format

        // 卷号：本地已有值优先（来自文件名，比远端搜索结果可靠）；
        // 本地没有时，只有合订本才采用远端的卷号——单期结果里的 volumeNumber
        // 是从期名解析出来的，不属于这本书自身的卷号
        val volumeNumber = when {
            comic.volumeNumber != null -> comic.volumeNumber
            format in COLLECTED_FORMATS -> info.volumeNumber
            else -> null
        }

        return comic.copy(
            seriesName = seriesName,
            issueTitle = issueTitle,
            issueNumber = info.issueNumber ?: comic.issueNumber,
            volumeNumber = volumeNumber,
            seriesVolumeNumber = info.seriesVolumeNumber ?: comic.seriesVolumeNumber,
            coverCachePath = coverPath ?: comic.coverCachePath,
            remoteSeriesId = series?.remoteId ?: info.remoteId ?: comic.remoteSeriesId,
            region = info.region,
            format = format,
            authors = pickText(info.authors, series?.authors, comic.authors),
            summary = info.summary ?: series?.summary ?: comic.summary,
            genres = pickText(info.genres, series?.genres, comic.genres),
            publisher = info.publisher ?: series?.publisher ?: comic.publisher,
            rating = info.rating ?: comic.rating,
            year = info.year ?: series?.year ?: comic.year
        )
    }

    /** 优先本次结果，其次系列级，最后保留本地已有值 */
    private fun pickText(
        primary: List<String>,
        seriesLevel: List<String>?,
        fallback: String?
    ): String? = primary.joinToString(", ").takeIf { it.isNotEmpty() }
        ?: seriesLevel?.joinToString(", ")?.takeIf { it.isNotEmpty() }
        ?: fallback

    private val COLLECTED_FORMATS = setOf(
        ComicFormat.TPB,
        ComicFormat.HC,
        ComicFormat.OMNIBUS,
        ComicFormat.TANKOBON
    )
}

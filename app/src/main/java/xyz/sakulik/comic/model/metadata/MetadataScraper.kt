package xyz.sakulik.comic.model.metadata

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import xyz.sakulik.comic.R
import xyz.sakulik.comic.model.db.AppDatabase
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.loader.ArchiveResourceLimits
import xyz.sakulik.comic.model.network.RetrofitClient
import xyz.sakulik.comic.utils.UiText
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * 自动刮削的结果。
 *
 * 必须是可区分的返回值而不是 Unit：调用方要能分辨「已应用」「无可靠匹配」「请求失败」，
 * 断网、401 与正常的空结果不能被报告成同一种状态。
 */
sealed interface AutoScrapeResult {
    data class Applied(val seriesName: String) : AutoScrapeResult

    /** 请求正常但没有任何候选达到 [MetadataMatcher.MIN_MATCH_SCORE] */
    data object NoConfidentMatch : AutoScrapeResult

    data class Failed(val text: UiText) : AutoScrapeResult
}

/**
 * 核心刮削调度引擎 —— 解耦自 ViewModel，允许在 Worker 中异步静默执行
 */
object MetadataScraper {

    private val client: OkHttpClient by lazy { OkHttpClient() }

    suspend fun autoScrape(context: Context, comic: ComicEntity): AutoScrapeResult =
        withContext(Dispatchers.IO) {
            // 后台 Worker 可能先于任何 ViewModel 启动，自己把凭据读进来
            RetrofitClient.ensureCredentialsLoaded(context)

            val dao = AppDatabase.getDatabase(context).comicDao()
            val repository = MetadataRepository(context)

            try {
                val query = buildQuery(comic)
                val candidates = repository.searchComic(
                    keyword = query,
                    strategy = ScrapeStrategy.SMART_FALLBACK,
                    collectedEdition = comic.format in COLLECTED_FORMATS
                )

                val match = MetadataMatcher.pickBest(comic, candidates)
                    ?: return@withContext AutoScrapeResult.NoConfidentMatch

                // 两个源的搜索接口都只给基础字段：ComicVine 的作者/题材在详情端点，
                // Bangumi 的作者/评分/出版社在 /v0/subjects/{id}
                val bestVolume = when (match.info.source) {
                    ScrapeSource.BANGUMI -> repository.enrichBangumiDetail(match.info)
                    ScrapeSource.COMIC_VINE -> repository.enrichComicVineDetail(match.info)
                }

                var issueTitle = comic.issueTitle
                var issueNumber = comic.issueNumber
                var volumeNumber = comic.volumeNumber
                var coverPath = comic.coverCachePath

                // Layer 2：搜索结果直接命中某期时，用期级信息替换系列级信息
                if (bestVolume.format == ComicFormat.ISSUE && bestVolume.issueNumber != null) {
                    issueNumber = bestVolume.issueNumber
                    issueTitle = bestVolume.issueTitle
                }

                // ComicVine 的 volume 搜索结果缺封面/期名，需要再查一次 precision issue
                if (
                    bestVolume.source == ScrapeSource.COMIC_VINE &&
                    bestVolume.remoteId != null &&
                    issueNumber != null
                ) {
                    val issueInfo = runCatching {
                        repository.searchIssue(bestVolume.remoteId, issueNumber!!)
                    }.getOrNull()
                    if (issueInfo != null) {
                        issueInfo.coverUrl?.let { url ->
                            downloadCover(context, url)?.let { coverPath = it }
                        }
                        issueTitle = issueInfo.issueTitle ?: issueTitle
                        issueNumber = issueInfo.issueNumber ?: issueNumber
                    }
                }

                if (coverPath.isNullOrBlank() || !File(coverPath!!).exists()) {
                    bestVolume.coverUrl?.let { url ->
                        downloadCover(context, url)?.let { coverPath = it }
                    }
                }

                // 期名与系列名相同就清空，交给 UI 拼装出 "#5"
                if (issueTitle != null && issueTitle.trim().equals(bestVolume.title, ignoreCase = true)) {
                    issueTitle = null
                }

                // 卷号与期号是不同概念，分别写回各自字段
                if (
                    volumeNumber == null &&
                    bestVolume.format in COLLECTED_FORMATS &&
                    bestVolume.volumeNumber != null
                ) {
                    volumeNumber = bestVolume.volumeNumber
                }

                val oldSeriesName = comic.seriesName.takeIf { it.isNotBlank() }
                val newSeriesName = bestVolume.title.takeIf { it.isNotBlank() }

                val updated = comic.copy(
                    coverCachePath = coverPath,
                    seriesName = newSeriesName ?: comic.seriesName,
                    issueTitle = issueTitle,
                    issueNumber = issueNumber,
                    volumeNumber = volumeNumber,
                    seriesVolumeNumber = bestVolume.seriesVolumeNumber ?: comic.seriesVolumeNumber,
                    remoteSeriesId = bestVolume.remoteId ?: comic.remoteSeriesId,
                    region = bestVolume.region,
                    format = bestVolume.format.takeIf { it != ComicFormat.UNKNOWN } ?: comic.format,
                    authors = bestVolume.authors.joinToString(", ").takeIf { it.isNotEmpty() } ?: comic.authors,
                    summary = bestVolume.summary ?: comic.summary,
                    genres = bestVolume.genres.joinToString(", ").takeIf { it.isNotEmpty() } ?: comic.genres,
                    publisher = bestVolume.publisher ?: comic.publisher,
                    rating = bestVolume.rating ?: comic.rating,
                    year = bestVolume.year ?: comic.year
                )
                dao.update(updated)

                if (newSeriesName != null) {
                    propagateSeriesMetadata(
                        dao = dao,
                        oldSeriesName = oldSeriesName,
                        updated = updated
                    )
                }

                AutoScrapeResult.Applied(updated.seriesName)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                AutoScrapeResult.Failed(e.toScrapeUiText())
            }
        }

    /**
     * 系列级传播。
     *
     * 同系列其他条目通常还挂着文件名解析出的旧系列名，所以先把旧名整体改写成新名，
     * 再给同系列其他条目补上空字段。
     */
    private suspend fun propagateSeriesMetadata(
        dao: xyz.sakulik.comic.model.db.ComicDao,
        oldSeriesName: String?,
        updated: ComicEntity
    ) {
        if (oldSeriesName != null && oldSeriesName != updated.seriesName) {
            dao.renameSeries(oldSeriesName, updated.seriesName)
        }
        // COALESCE 语义：只补空，不覆盖用户手改过的值
        dao.updateSeriesMetadata(
            seriesName = updated.seriesName,
            excludeId = updated.id,
            authors = updated.authors,
            summary = updated.summary,
            genres = updated.genres,
            publisher = updated.publisher,
            year = updated.year,
            remoteId = updated.remoteSeriesId
        )
    }

    /**
     * 搜索词。
     *
     * 单期带上期号，合订本带上卷号与卷标题：ComicVine 的 volume 名不区分卷，
     * 只有 issue 名 "Vol. 1: Last Dust of Krypton" 能唯一定位到某一卷。
     */
    internal fun buildQuery(comic: ComicEntity): String {
        val series = comic.seriesName.ifBlank { FilenameCleaner.clean(comic.title) }
        if (comic.format !in COLLECTED_FORMATS) {
            return comic.issueNumber?.let { "$series ${it.formatNumber()}" } ?: series
        }

        val volumeLabel = comic.volumeNumber?.let { "Vol. ${it.formatNumber()}" }
            ?: return series
        val volumeTitle = comic.issueTitle
            ?.let { FormatInference.volumeTitleFromName(it) }
            ?.takeIf { it.isNotEmpty() && !it.equals(series, ignoreCase = true) }

        return if (volumeTitle != null) "$series $volumeLabel $volumeTitle" else "$series $volumeLabel"
    }

    private fun Float.formatNumber(): String = if (this % 1f == 0f) toInt().toString() else toString()

    private fun Throwable.toScrapeUiText(): UiText =
        if (this is ScrapeException) uiText
        else UiText.Res(
            R.string.scrape_request_failed,
            listOf(message ?: this::class.simpleName.orEmpty())
        )

    /**
     * 下载并校验封面。手动刮削路径也复用这里，避免两边各写一套限制。
     */
    suspend fun downloadCover(context: Context, url: String): String? = withContext(Dispatchers.IO) {
        var pendingFile: File? = null
        try {
            val request = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                )
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body ?: return@withContext null
                if (body.contentLength() > ArchiveResourceLimits.MAX_COVER_SOURCE_BYTES) return@withContext null

                val directory = File(context.filesDir, "covers").apply { mkdirs() }
                val file = File(directory, "${UUID.randomUUID()}.webp")
                pendingFile = file
                body.byteStream().use { stream ->
                    FileOutputStream(file).use { out ->
                        ArchiveResourceLimits.copyWithLimit(
                            stream,
                            out,
                            ArchiveResourceLimits.MAX_COVER_SOURCE_BYTES
                        )
                    }
                }

                if (!isDecodableCover(file)) return@withContext null
                pendingFile = null
                file.absolutePath
            }
        } catch (e: Exception) {
            null
        } finally {
            pendingFile?.delete()
        }
    }

    private fun isDecodableCover(file: File): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth !in 1..ArchiveResourceLimits.MAX_IMAGE_DIMENSION) return false
        if (options.outHeight !in 1..ArchiveResourceLimits.MAX_IMAGE_DIMENSION) return false
        val pixels = options.outWidth.toLong() * options.outHeight.toLong()
        return pixels in 1..ArchiveResourceLimits.MAX_DECODED_COVER_PIXELS
    }

    private val COLLECTED_FORMATS = setOf(
        ComicFormat.TPB,
        ComicFormat.HC,
        ComicFormat.OMNIBUS,
        ComicFormat.TANKOBON
    )
}

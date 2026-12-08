package xyz.sakulik.comic.model.metadata

import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.db.ComicRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import xyz.sakulik.comic.R
import xyz.sakulik.comic.model.network.RetrofitClient
import xyz.sakulik.comic.model.network.bangumi.BangumiService
import xyz.sakulik.comic.model.network.comicvine.ComicVineService
import xyz.sakulik.comic.utils.UiText
/**
 * 元数据仓库类；负责协调不同来源（如 ComicVine, Bangumi）的元数据刮削。
 *
 * 单个源失败时记录错误；只有被选中的源全部失败才抛 [ScrapeException]，
 * 这样 UI 能区分「搜不到」和「请求失败 / 没配 Key」。
 */
class MetadataRepository(private val context: android.content.Context) {

    private val comicVineService by lazy {
        RetrofitClient.createService(context, "https://comicvine.gamespot.com/", ComicVineService::class.java)
    }

    private val bangumiService by lazy {
        RetrofitClient.createService(context, "https://api.bgm.tv/", BangumiService::class.java)
    }

    /**
     * @param keyword 搜索关键词
     * @param strategy 刮削引擎选择策略
     * @throws ScrapeException 所有被选中的源都失败时抛出
     */
    suspend fun searchComic(keyword: String, strategy: ScrapeStrategy): List<ScrapedComicInfo> =
        withContext(Dispatchers.IO) {
            // SMART 模式下两个源互不依赖，必须并发；串行会让用户先等满 ComicVine 的 15 秒超时
            val fetchers: List<suspend () -> List<ScrapedComicInfo>> = when (strategy) {
                ScrapeStrategy.COMIC_VINE_ONLY -> listOf({ searchComicVine(keyword) })
                ScrapeStrategy.BANGUMI_ONLY -> listOf({ searchBangumi(keyword) })
                ScrapeStrategy.SMART_FALLBACK -> listOf(
                    { searchComicVine(keyword) },
                    { searchBangumi(keyword) }
                )
            }

            // supervisorScope：一个源失败不能取消另一个源
            val outcomes: List<Result<List<ScrapedComicInfo>>> = supervisorScope {
                fetchers.map { fetch ->
                    async {
                        try {
                            Result.success(fetch())
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure<List<ScrapedComicInfo>>(e)
                        }
                    }
                }.map { it.await() }
            }

            val results = outcomes.mapNotNull { it.getOrNull() }.flatten()
            if (results.isEmpty()) {
                // 每个源都抛了异常才认定为失败；有源正常返回（哪怕是空列表）就是「没搜到」
                val failures = outcomes.mapNotNull { it.exceptionOrNull() }
                if (failures.isNotEmpty() && failures.size == outcomes.size) {
                    throw failures.first().toScrapeException()
                }
            }
            results.distinctBy { it.identityKey() }
        }

    /**
     * 针对特定系列 (Volume) 下的特定分期 (Issue) 进行精准抓取
     * @param volumeId ComicVine 的 Volume ID
     * @param issueNumber 期号
     */
    suspend fun searchIssue(volumeId: String, issueNumber: Float): ScrapedComicInfo? =
        withContext(Dispatchers.IO) {
            try {
                val response = comicVineService.getIssues(
                    filter = "volume:$volumeId,issue_number:${formatNumber(issueNumber)}"
                )
                response.results?.firstOrNull()?.toDomainModel()
            } catch (e: Exception) {
                throw e.toScrapeException()
            }
        }

    /**
     * 获取指定系列下的所有分期列表
     */
    suspend fun getIssuesByVolumeId(volumeId: String): List<ScrapedComicInfo> =
        withContext(Dispatchers.IO) {
            try {
                val response = comicVineService.getIssues(filter = "volume:$volumeId")
                response.results?.map { it.toDomainModel() } ?: emptyList()
            } catch (e: Exception) {
                throw e.toScrapeException()
            }
        }

    private suspend fun searchComicVine(keyword: String): List<ScrapedComicInfo> {
        val key = RetrofitClient.comicVineApiKey()
        if (key.isNullOrBlank()) {
            throw ScrapeException(
                UiText.Res(R.string.scrape_not_configured),
                "ComicVine API key is not configured"
            )
        }

        // volume 与 issue 的字段集不同，分开请求；单期命中时能直接拿到期名与期号
        val volumeResults = searchComicVineResource(
            keyword,
            resources = "volume",
            fieldList = ComicVineService.VOLUME_FIELD_LIST
        )
        val issueResults = runCatching {
            searchComicVineResource(
                keyword,
                resources = "issue",
                fieldList = ComicVineService.ISSUE_FIELD_LIST
            )
        }.getOrDefault(emptyList())

        return volumeResults + issueResults
    }

    private suspend fun searchComicVineResource(
        keyword: String,
        resources: String,
        fieldList: String
    ): List<ScrapedComicInfo> {
        val response = comicVineService.searchMetadata(
            query = keyword,
            resources = resources,
            fieldList = fieldList
        )
        val error = response.error
        if (!error.isNullOrBlank() && error != "OK") {
            throw ScrapeException(
                UiText.Raw(error),
                "ComicVine returned error: $error"
            )
        }
        return response.results.orEmpty().map { it.toDomainModel() }
    }

    private suspend fun searchBangumi(keyword: String): List<ScrapedComicInfo> {
        val response = bangumiService.searchSubjects(keywords = keyword)
        return response.list.orEmpty().map { it.toDomainModel() }
    }

    /**
     * Bangumi 搜索结果不含作者、出版社与评分，需要按 id 再查一次详情。
     *
     * 只在真正被选中的条目上调用，避免为每条候选多发一次请求。
     * 详情请求失败时返回原条目，搜索结果本身仍然可用。
     */
    suspend fun enrichBangumiDetail(info: ScrapedComicInfo): ScrapedComicInfo =
        withContext(Dispatchers.IO) {
            val id = info.remoteId ?: return@withContext info
            try {
                val detail = bangumiService.getSubject(id).toDomainModel()
                info.copy(
                    authors = detail.authors.ifEmpty { info.authors },
                    summary = detail.summary ?: info.summary,
                    genres = detail.genres.ifEmpty { info.genres },
                    publisher = detail.publisher ?: info.publisher,
                    rating = detail.rating ?: info.rating,
                    year = detail.year ?: info.year
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                info
            }
        }

    private fun formatNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun Throwable.toScrapeException(): ScrapeException =
        if (this is ScrapeException) this else ScrapeException(
            UiText.Res(R.string.scrape_request_failed, listOf(message ?: this::class.simpleName.orEmpty())),
            message ?: this::class.simpleName.orEmpty(),
            this
        )
}

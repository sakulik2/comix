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
import xyz.sakulik.comic.model.network.comicvine.toAuthorNames
import xyz.sakulik.comic.model.network.comicvine.toGenreLabels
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
     * @param collectedEdition 本地文件是否为合订本（TPB/HC/Omnibus）；决定 ComicVine 的搜索顺序
     * @throws ScrapeException 所有被选中的源都失败时抛出
     */
    suspend fun searchComic(
        keyword: String,
        strategy: ScrapeStrategy,
        collectedEdition: Boolean = false
    ): List<ScrapedComicInfo> =
        withContext(Dispatchers.IO) {
            // SMART 模式下两个源互不依赖，必须并发；串行会让用户先等满 ComicVine 的 15 秒超时
            val fetchers: List<suspend () -> List<ScrapedComicInfo>> = when (strategy) {
                ScrapeStrategy.COMIC_VINE_ONLY -> listOf({ searchComicVine(keyword, collectedEdition) })
                ScrapeStrategy.BANGUMI_ONLY -> listOf({ searchBangumi(keyword) })
                ScrapeStrategy.SMART_FALLBACK -> listOf(
                    { searchComicVine(keyword, collectedEdition) },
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
                    filter = "volume:$volumeId,issue_number:${issueNumber.formatNumber()}"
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

    /**
     * ComicVine 的搜索结果里没有卷号与卷标题，对于合订本（TPB/HC/Omnibus）
     * 按 volume 名搜索会选中一个和书名对不上的条目：Absolute Superman 在
     * ComicVine 上有 5 个同名 volume，只有 issue 名 "Vol. 1: Last Dust of
     * Krypton" 才能区分。
     *
     * 所以合订本按「含卷标题的完整关键词」先搜 issue，再补 volume 结果兜底。
     */
    private suspend fun searchComicVine(
        keyword: String,
        collectedEdition: Boolean
    ): List<ScrapedComicInfo> {
        val key = RetrofitClient.comicVineApiKey()
        if (key.isNullOrBlank()) {
            throw ScrapeException(
                UiText.Res(R.string.scrape_not_configured),
                "ComicVine API key is not configured"
            )
        }

        val issueResults = runCatching {
            searchComicVineResource(keyword, resources = "issue")
        }.getOrDefault(emptyList())

        if (collectedEdition && issueResults.any { it.volumeNumber != null }) {
            // issue 名里带得出卷号，说明命中了合订本条目，volume 结果只会引入噪声
            return issueResults
        }

        val volumeResults = searchComicVineResource(keyword, resources = "volume")
        return issueResults + volumeResults
    }

    private suspend fun searchComicVineResource(
        keyword: String,
        resources: String
    ): List<ScrapedComicInfo> {
        val response = comicVineService.searchMetadata(query = keyword, resources = resources)
        val error = response.error
        if (!error.isNullOrBlank() && error != "OK") {
            throw ScrapeException(
                UiText.Raw(error),
                "ComicVine returned error: $error"
            )
        }
        return response.results.orEmpty().map { it.toDomainModel() }
    }

    /**
     * ComicVine 的作者与题材分布在两个详情端点上，search 结果里都没有：
     * - /api/volume/4050-{id} 提供 concepts（题材）与出版社
     * - /api/issue/4000-{id} 提供 person_credits（作者）
     *
     * 只对最终被选中的条目调用，避免每条候选都多打两次请求。
     * 任一步失败都返回已拿到的部分，不抛异常中断刮削。
     */
    suspend fun enrichComicVineDetail(info: ScrapedComicInfo): ScrapedComicInfo =
        withContext(Dispatchers.IO) {
            val volumeId = info.remoteId ?: return@withContext info
            var enriched = info

            runCatching { comicVineService.getVolume(volumeId) }.getOrNull()
                ?.takeIf { it.error == "OK" }
                ?.results
                ?.toDomainModel()
                ?.let { detail ->
                    enriched = enriched.copy(
                        authors = detail.authors.ifEmpty { enriched.authors },
                        summary = enriched.summary ?: detail.summary,
                        genres = detail.genres.ifEmpty { enriched.genres },
                        publisher = enriched.publisher ?: detail.publisher,
                        year = enriched.year ?: detail.year
                    )
                }

            // ComicVine 的 volume 级 person_credits 始终为空，作者只能从 issue 详情取。
            // 合订本没有期号，退回取该 volume 的第一期：它收录的正是这一卷的内容。
            val issueId = findIssueIdForCredits(volumeId, enriched.issueNumber)
            if (issueId != null) {
                runCatching { comicVineService.getIssue(issueId) }
                    .getOrNull()
                    ?.takeIf { it.error == "OK" }
                    ?.results
                    ?.let { detail ->
                        val issueAuthors = detail.personCredits.orEmpty().toAuthorNames()
                        val issueGenres = detail.conceptCredits.orEmpty().toGenreLabels()
                        enriched = enriched.copy(
                            authors = issueAuthors.ifEmpty { enriched.authors },
                            genres = enriched.genres.ifEmpty { issueGenres },
                            issueTitle = enriched.issueTitle ?: detail.name,
                            year = enriched.year ?: detail.coverDate?.take(4)
                                ?.takeIf { it.toIntOrNull() != null }
                        )
                    }
            }

            enriched
        }

    private suspend fun findIssueIdForCredits(volumeId: String, issueNumber: Float?): String? {
        val matches = runCatching {
            comicVineService.getIssues(
                filter = if (issueNumber != null) {
                    "volume:$volumeId,issue_number:${issueNumber.formatNumber()}"
                } else {
                    "volume:$volumeId"
                },
                limit = 1
            )
        }.getOrNull()
            ?.takeIf { it.error == "OK" }
            ?.results
            .orEmpty()
        return matches.firstOrNull()?.id?.toString()
    }

    private fun Float.formatNumber(): String =
        if (this % 1f == 0f) toInt().toString() else toString()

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

    private fun Throwable.toScrapeException(): ScrapeException =
        if (this is ScrapeException) this else ScrapeException(
            UiText.Res(R.string.scrape_request_failed, listOf(message ?: this::class.simpleName.orEmpty())),
            message ?: this::class.simpleName.orEmpty(),
            this
        )
}

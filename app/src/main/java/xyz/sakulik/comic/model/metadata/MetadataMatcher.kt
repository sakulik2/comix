package xyz.sakulik.comic.model.metadata

import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat

/**
 * 远程搜索结果与本地漫画的匹配评分。
 *
 * 从 MetadataScraper 里抽出来的纯逻辑：不碰网络、数据库和 Context，
 * 这样权重和阈值可以单测钉住。改动这里的权重必须同步更新 MetadataMatcherTest。
 */
object MetadataMatcher {

    /** 低于这个分数视为「不可信匹配」，宁可不动数据也不要改错书名 */
    const val MIN_MATCH_SCORE = 60

    /** 超过这个分差时，第一名足以胜过第二名，不需要额外的年份/期号校验 */
    private const val UNAMBIGUOUS_MARGIN = 40

    data class Match(val info: ScrapedComicInfo, val score: Int)

    /**
     * 为所有候选打分并选出最佳匹配；最高分低于阈值时返回 null。
     */
    fun pickBest(comic: ComicEntity, candidates: List<ScrapedComicInfo>): Match? {
        if (candidates.isEmpty()) return null
        val scored = candidates
            .map { Match(it, score(comic, it)) }
            .sortedByDescending { it.score }
        val best = scored.first()
        if (best.score < MIN_MATCH_SCORE) return null

        // 存在并列第一名时，不能随便挑一个改掉用户的系列名
        val runnerUp = scored.getOrNull(1)
        if (runnerUp != null && runnerUp.score == best.score) return null
        return best
    }

    fun score(comic: ComicEntity, result: ScrapedComicInfo): Int {
        var score = scoreTitle(comic, result)
        score += scoreYear(comic, result)
        score += scoreFormat(comic, result)
        score += scoreDistinctiveTokens(comic, result)
        return score
    }

    private fun scoreTitle(comic: ComicEntity, result: ScrapedComicInfo): Int {
        val remote = result.title.trim()
        if (remote.isEmpty()) return 0
        val localName = comic.seriesName.trim().ifEmpty { comic.title.trim() }
        if (localName.isEmpty()) return 0

        if (remote.equals(localName, ignoreCase = true)) return 100

        // 远程标题是本地名的超集（"Batman" vs "Batman Vol. 2"）视为高置信
        if (remote.contains(localName, ignoreCase = true)) return 50
        // 反过来也可能是本地名带噪声（"Batman 2011" vs "Batman"），但证据更弱
        if (localName.contains(remote, ignoreCase = true)) return 35
        // 标题里的词有一半以上重合
        val localTokens = localName.lowercase().split(TOKEN_SEPARATOR).filter { it.isNotBlank() }
        val remoteTokens = remote.lowercase().split(TOKEN_SEPARATOR).filter { it.isNotBlank() }.toSet()
        if (localTokens.isEmpty()) return 0
        val overlap = localTokens.count { it in remoteTokens }
        return if (overlap * 2 >= localTokens.size) 25 else 0
    }

    private fun scoreYear(comic: ComicEntity, result: ScrapedComicInfo): Int {
        val localYear = comic.year?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        val remoteYear = result.year?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        return when {
            remoteYear == localYear -> 80
            // 同一系列的不同年代表（"2011" vs "2011-2012"）
            remoteYear.split('-').any { it.trim() == localYear } -> 60
            else -> -30
        }
    }

    private fun scoreFormat(comic: ComicEntity, result: ScrapedComicInfo): Int {
        // 远程端没给出信息，不奖不罚
        if (result.format == ComicFormat.UNKNOWN) return 0
        val localIsCollected = comic.format in COLLECTED_FORMATS
        val remoteIsCollected = result.format in COLLECTED_FORMATS
        return when {
            localIsCollected && remoteIsCollected -> 40
            // 合订本文件配上单期结果通常不成立：即使标题完全相同也压到阈值以下
            localIsCollected && result.format == ComicFormat.ISSUE -> -60
            comic.format == ComicFormat.ISSUE && remoteIsCollected -> -60
            comic.format == ComicFormat.ISSUE && result.format == ComicFormat.ISSUE -> 20
            else -> 0
        }
    }

    /**
     * 区分同名不同时期作品的特征词（如 New 52）；两边都有才加分，一边有一边无不加分。
     */
    private fun scoreDistinctiveTokens(comic: ComicEntity, result: ScrapedComicInfo): Int {
        val haystack = buildString {
            append(result.title)
            append(' ')
            append(result.summary.orEmpty())
        }.lowercase()
        val source = comic.title.lowercase()
        return DISTINCTIVE_TOKENS.count { token -> token in source && token in haystack } * 30
    }

    private val COLLECTED_FORMATS = setOf(
        ComicFormat.TPB,
        ComicFormat.HC,
        ComicFormat.OMNIBUS,
        ComicFormat.TANKOBON
    )

    private val DISTINCTIVE_TOKENS = listOf(
        "new 52", "n52", "rebirth", "ultimate", "all-new", "all new",
        "deluxe", "absolute", "later printing"
    )

    private val TOKEN_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")
}

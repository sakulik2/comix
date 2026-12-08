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

    data class Match(val info: ScrapedComicInfo, val score: Int)

    /**
     * 为所有候选打分并选出最佳匹配；最高分低于阈值时返回 null。
     *
     * 分数相同意味着打分无法区分这几个候选。此时只有「本地数据能唯一指向其中一个」
     * 才接受，否则宁可不动——随便挑一个会把用户的卷号改错。
     */
    fun pickBest(comic: ComicEntity, candidates: List<ScrapedComicInfo>): Match? {
        if (candidates.isEmpty()) return null
        val scored = candidates
            .map { Match(it, score(comic, it)) }
            .sortedByDescending { it.score }
        val best = scored.first()
        if (best.score < MIN_MATCH_SCORE) return null

        val tied = scored.filter { it.score == best.score }
        if (tied.size > 1 && !localDataIsUnique(comic, tied.map { it.info })) return null
        return best
    }

    /**
     * 并列候选中，本地卷号或卷标题是否只指向其中一个。
     * 本地什么都没给时无法区分，返回 false。
     */
    private fun localDataIsUnique(comic: ComicEntity, tied: List<ScrapedComicInfo>): Boolean {
        if (comic.volumeNumber != null) {
            val byVolume = tied.filter { it.volumeNumber == comic.volumeNumber }
            if (byVolume.size == 1) return true
        }
        val localTitle = comic.issueTitle?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        val byTitle = tied.filter { it.issueTitle?.trim()?.lowercase() == localTitle }
        return byTitle.size == 1
    }

    fun score(comic: ComicEntity, result: ScrapedComicInfo): Int {
        var score = scoreTitle(comic, result)
        score += scoreVolumeIdentity(comic, result)
        score += scoreYear(comic, result)
        score += scoreFormat(comic, result)
        score += scoreDistinctiveTokens(comic, result)
        return score
    }

    /**
     * 卷号与卷标题的区分。
     *
     * 同名系列（Absolute Superman 在 ComicVine 上有 5 个 volume）以及同系列
     * 不同卷（Vol. 1 / Vol. 3）只能靠这两个信号分开：年份和系列名都可能完全相同。
     * 卷标题来自 ComicVine issue 的 name（"Vol. 1: Last Dust of Krypton"）。
     */
    private fun scoreVolumeIdentity(comic: ComicEntity, result: ScrapedComicInfo): Int {
        var score = 0

        val localVolume = comic.volumeNumber
        val remoteVolume = result.volumeNumber
        if (localVolume != null && remoteVolume != null) {
            score += if (localVolume == remoteVolume) 50 else -70
        }

        val localTitle = comic.issueTitle?.trim().orEmpty()
        val remoteTitle = result.issueTitle?.trim().orEmpty()
        if (localTitle.isNotEmpty() && remoteTitle.isNotEmpty()) {
            score += when {
                localTitle.equals(remoteTitle, ignoreCase = true) -> 60
                remoteTitle.contains(localTitle, ignoreCase = true) -> 40
                localTitle.contains(remoteTitle, ignoreCase = true) -> 30
                else -> 0
            }
        }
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

    /**
     * 年份只加分不扣分。
     *
     * ComicVine 的 start_year 是「系列起始年」，不是单本合订本的发行年：
     * Absolute Superman 的 5 个 volume 全是 2025，拿本地的 2024 去比会误杀。
     * 所以两边对得上才加权，对不上保持中性。
     */
    private fun scoreYear(comic: ComicEntity, result: ScrapedComicInfo): Int {
        val localYear = comic.year?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        val remoteYear = result.year?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        return when {
            remoteYear == localYear -> 80
            // 同一系列的不同年代表（"2011" vs "2011-2012"）
            remoteYear.split('-').any { it.trim() == localYear } -> 60
            else -> 0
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
     *
     * "absolute" 不在此列：它是 Absolute 系列名的一部分，每个候选都含，
     * 放进特征词只会给所有候选同时加分，没有任何区分作用。
     */
    private fun scoreDistinctiveTokens(comic: ComicEntity, result: ScrapedComicInfo): Int {
        val haystack = buildString {
            append(result.title)
            append(' ')
            append(result.issueTitle.orEmpty())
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
        "deluxe", "later printing"
    )

    private val TOKEN_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")
}

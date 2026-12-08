package xyz.sakulik.comic.model.network.comicvine

import com.google.gson.annotations.SerializedName
import xyz.sakulik.comic.model.metadata.FormatInference
import xyz.sakulik.comic.model.metadata.RatingScale
import xyz.sakulik.comic.model.metadata.ScrapeSource
import xyz.sakulik.comic.model.metadata.ScrapedComicInfo

import xyz.sakulik.comic.model.db.ComicRegion
import xyz.sakulik.comic.model.db.ComicFormat

/**
 * 欧美地区强大的漫画资料库 ComicVine 的响应体
 */
data class ComicVineResponse(
    val error: String,
    val results: List<ComicVineSearchResultItem>?
)

data class ComicVineSearchResultItem(
    val id: Long,
    val name: String?,
    @SerializedName("resource_type") val resourceType: String?,
    val deck: String?,
    val description: String?,
    val image: ComicVineImage?,
    val publisher: ComicVinePublisher?,
    @SerializedName("start_year") val startYear: String?,
    // Issue specific
    @SerializedName("issue_number") val issueNumber: String?,
    val volume: ComicVineVolumeShort?,
    @SerializedName("person_credits") val personCredits: List<ComicVineCredit>? = null,
    val concepts: List<ComicVineConcept>? = null,
    @SerializedName("community_rating") val communityRating: Double? = null
) {
    fun toDomainModel(): ScrapedComicInfo {
        val titleStr = if (resourceType == "issue") volume?.name.orEmpty() else name.orEmpty()
        return ScrapedComicInfo(
            title = titleStr,
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = personCredits.orEmpty().toAuthorNames(),
            summary = deck ?: description?.stripHtml(),
            genres = concepts.orEmpty().toGenreLabels(),
            publisher = publisher?.name,
            rating = RatingScale.fromFivePoint(communityRating),
            source = ScrapeSource.COMIC_VINE,
            region = ComicRegion.COMIC,
            format = FormatInference.infer(titleStr),
            remoteId = volume?.id?.toString() ?: id.toString(),
            issueTitle = if (resourceType == "issue") name else null,
            issueNumber = if (resourceType == "issue") issueNumber?.toFloatOrNull() else null,
            year = startYear
        )
    }
}

data class ComicVineIssueResponse(
    val error: String,
    val results: List<ComicVineIssue>?
)

data class ComicVineVolume(
    val id: Long,
    val name: String?,
    val deck: String?,           // 简短摘要
    val description: String?,    // 详细 HTML 描述
    val image: ComicVineImage?,
    val publisher: ComicVinePublisher?,
    @SerializedName("start_year") val startYear: String?,
    @SerializedName("count_of_issues") val countOfIssues: Int?,
    @SerializedName("person_credits") val personCredits: List<ComicVineCredit>? = null,
    val concepts: List<ComicVineConcept>? = null,
    @SerializedName("community_rating") val communityRating: Double? = null
) {
    /**
     * 将第三方脏数据防腐转换为统一领域模型
     */
    fun toDomainModel(): ScrapedComicInfo {
        val titleStr = name.orEmpty()
        return ScrapedComicInfo(
            title = titleStr,
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = personCredits.orEmpty().toAuthorNames(),
            summary = deck ?: description?.stripHtml(), // 剥去 HTML 标签
            genres = concepts.orEmpty().toGenreLabels(),
            publisher = publisher?.name,
            rating = RatingScale.fromFivePoint(communityRating),
            source = ScrapeSource.COMIC_VINE,
            region = ComicRegion.COMIC,
            format = FormatInference.infer(titleStr),
            remoteId = id.toString(),
            year = startYear
        )
    }
}

data class ComicVineIssue(
    val id: Long,
    val name: String?,
    @SerializedName("issue_number") val issueNumber: String?,
    val deck: String?,
    val description: String?,
    val image: ComicVineImage?,
    @SerializedName("volume") val volume: ComicVineVolumeShort?,
    @SerializedName("person_credits") val personCredits: List<ComicVineCredit>? = null,
    val concepts: List<ComicVineConcept>? = null,
    @SerializedName("community_rating") val communityRating: Double? = null
) {
    fun toDomainModel(): ScrapedComicInfo {
        return ScrapedComicInfo(
            title = volume?.name.orEmpty(),
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = personCredits.orEmpty().toAuthorNames(),
            summary = deck ?: description?.stripHtml(),
            genres = concepts.orEmpty().toGenreLabels(),
            publisher = null, // Issue 详情中通常不直接带出版社，需要从 Volume 获取
            rating = RatingScale.fromFivePoint(communityRating),
            source = ScrapeSource.COMIC_VINE,
            region = ComicRegion.COMIC,
            format = ComicFormat.ISSUE,
            remoteId = volume?.id?.toString(),
            issueTitle = name,
            issueNumber = issueNumber?.toFloatOrNull(),
            year = null
        )
    }
}

data class ComicVineVolumeShort(
    val id: Long,
    val name: String?
)

data class ComicVineImage(
    @SerializedName("original_url") val originalUrl: String?,
    @SerializedName("super_url") val superUrl: String?
)

data class ComicVinePublisher(
    val name: String?
)

/**
 * person_credits 里同一个人可能以多个 role 出现（"writer, penciller"）。
 * 解析角色后按责任分工保留作者，纯上色/编辑不进作者列表。
 */
data class ComicVineCredit(
    val name: String?,
    val role: String?
)

/**
 * concepts 是 ComicVine 的题材标签（"Superhero", "Magic" 等）。
 */
data class ComicVineConcept(
    val name: String?
)

/** 取所有出现在作者位的人名，按首次出现顺序去重 */
internal fun List<ComicVineCredit>.toAuthorNames(): List<String> =
    asSequence()
        .filter { credit -> credit.role.isAuthorRole() }
        .mapNotNull { it.name?.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

private fun String?.isAuthorRole(): Boolean {
    val value = this?.lowercase() ?: return true // 没给 role 时不擅自丢人
    return AUTHOR_ROLES.any { it in value }
}

private val AUTHOR_ROLES = listOf("writer", "penciller", "artist", "inker", "cover")

internal fun List<ComicVineConcept>.toGenreLabels(): List<String> =
    asSequence()
        .mapNotNull { it.name?.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

/**
 * ComicVine 的 description 是 HTML。先剥标签，再把实体和连续空白收敛，
 * 否则简介里会出现 &amp;nbsp; 之类的噪声。
 */
internal fun String.stripHtml(): String = this
    .replace(Regex("""(?is)<(script|style)\b.*?</\1>"""), " ")
    .replace(Regex("""(?s)<[^>]*>"""), " ")
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace(Regex("""\s+"""), " ")
    .trim()

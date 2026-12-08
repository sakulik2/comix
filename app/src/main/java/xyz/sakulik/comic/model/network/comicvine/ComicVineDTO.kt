package xyz.sakulik.comic.model.network.comicvine

import com.google.gson.annotations.SerializedName
import xyz.sakulik.comic.model.metadata.FormatInference
import xyz.sakulik.comic.model.metadata.ScrapeSource
import xyz.sakulik.comic.model.metadata.ScrapedComicInfo
import xyz.sakulik.comic.model.db.ComicRegion
import xyz.sakulik.comic.model.db.ComicFormat

/**
 * 欧美地区强大的漫画资料库 ComicVine 的响应体
 *
 * 字段可见性按端点不同，已对照真实响应确认：
 * search 与 issues 只返回基础字段，且不支持 field_list（传了会把结果截断到只剩 id/name）；
 * 作者在 issue 详情里，题材在 volume 详情的 concepts 里，评分任何端点都不提供。
 */
data class ComicVineSearchResponse(
    val error: String,
    val results: List<ComicVineSearchResultItem>?
)

data class ComicVineIssueResponse(
    val error: String,
    val results: List<ComicVineIssue>?
)

data class ComicVineVolumeResponse(
    val error: String,
    val results: ComicVineVolume?
)

data class ComicVineIssueDetailResponse(
    val error: String,
    val results: ComicVineIssueDetail?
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
    @SerializedName("issue_number") val issueNumber: String?,
    val volume: ComicVineVolumeShort?
) {
    fun toDomainModel(): ScrapedComicInfo {
        val titleStr = if (resourceType == "issue") volume?.name.orEmpty() else name.orEmpty()
        val issueName = name?.takeIf { resourceType == "issue" }
        return ScrapedComicInfo(
            title = titleStr,
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = emptyList(),
            summary = deck ?: description?.stripHtml(),
            genres = emptyList(),
            publisher = publisher?.name,
            rating = null,
            source = ScrapeSource.COMIC_VINE,
            region = ComicRegion.COMIC,
            format = FormatInference.infer(titleStr),
            remoteId = volume?.id?.toString() ?: id.toString(),
            issueTitle = issueName,
            issueNumber = if (resourceType == "issue") issueNumber?.toFloatOrNull() else null,
            // 合订本的期名形如 "Vol. 1: Last Dust of Krypton"，卷号要从这里取
            volumeNumber = issueName?.let { FormatInference.volumeNumberFromTitle(it) },
            year = startYear
        )
    }
}

/** /api/volume/4050-{id} —— 题材与出版社的主要来源 */
data class ComicVineVolume(
    val id: Long,
    val name: String?,
    val deck: String?,
    val description: String?,
    val image: ComicVineImage?,
    val publisher: ComicVinePublisher?,
    @SerializedName("start_year") val startYear: String?,
    @SerializedName("count_of_issues") val countOfIssues: Int?,
    val concepts: List<ComicVineConcept>? = null,
    @SerializedName("person_credits") val personCredits: List<ComicVineCredit>? = null
) {
    fun toDomainModel(): ScrapedComicInfo {
        val titleStr = name.orEmpty()
        return ScrapedComicInfo(
            title = titleStr,
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = personCredits.orEmpty().toAuthorNames(),
            summary = deck ?: description?.stripHtml(),
            genres = concepts.orEmpty().toGenreLabels(),
            publisher = publisher?.name,
            rating = null,
            source = ScrapeSource.COMIC_VINE,
            region = ComicRegion.COMIC,
            format = FormatInference.infer(titleStr),
            remoteId = id.toString(),
            seriesVolumeNumber = FormatInference.seriesVolume(titleStr),
            year = startYear
        )
    }
}

/** /api/issues/ 列表项：只有基础字段 */
data class ComicVineIssue(
    val id: Long,
    val name: String?,
    @SerializedName("issue_number") val issueNumber: String?,
    val deck: String?,
    val description: String?,
    val image: ComicVineImage?,
    @SerializedName("volume") val volume: ComicVineVolumeShort?
) {
    fun toDomainModel(): ScrapedComicInfo {
        return ScrapedComicInfo(
            title = volume?.name.orEmpty(),
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = emptyList(),
            summary = deck ?: description?.stripHtml(),
            genres = emptyList(),
            publisher = null,
            rating = null,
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

/**
 * /api/issue/4000-{id} —— 作者名单的唯一来源。
 * 注意题材字段在这里叫 concept_credits，而不是 volume 上的 concepts。
 */
data class ComicVineIssueDetail(
    val id: Long,
    val name: String?,
    @SerializedName("issue_number") val issueNumber: String?,
    val deck: String?,
    val description: String?,
    val image: ComicVineImage?,
    val volume: ComicVineVolumeShort?,
    @SerializedName("cover_date") val coverDate: String?,
    @SerializedName("person_credits") val personCredits: List<ComicVineCredit>? = null,
    @SerializedName("concept_credits") val conceptCredits: List<ComicVineConcept>? = null
) {
    fun toDomainModel(): ScrapedComicInfo {
        return ScrapedComicInfo(
            title = volume?.name.orEmpty(),
            coverUrl = image?.originalUrl ?: image?.superUrl,
            authors = personCredits.orEmpty().toAuthorNames(),
            summary = deck ?: description?.stripHtml(),
            genres = conceptCredits.orEmpty().toGenreLabels(),
            publisher = null,
            rating = null,
            source = ScrapeSource.COMIC_VINE,
            region = ComicRegion.COMIC,
            format = ComicFormat.ISSUE,
            remoteId = volume?.id?.toString(),
            issueTitle = name,
            issueNumber = issueNumber?.toFloatOrNull(),
            year = coverDate?.take(4)?.takeIf { it.toIntOrNull() != null }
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
 * 解析角色后保留创作岗位的人名；ComicVine 的 role 用词很粗，
 * 既有 "writer" 也有 "colourist" 这种英式拼法。
 */
data class ComicVineCredit(
    val name: String?,
    val role: String?
)

/** concepts / concept_credits 的题材标签 */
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

private val AUTHOR_ROLES = listOf(
    "writer", "penciller", "artist", "inker",
    "cover", "colorist", "colourist", "color", "letterer", "lettering"
)

/**
 * concepts 是 ComicVine 的题材标签，但也混进了出版信息而不是题材：
 * 变体封面（"Variant Cover"、"Variant Exclusive: C2E2"）和奖项（"Eisner Awards"）。
 */
internal fun List<ComicVineConcept>.toGenreLabels(): List<String> =
    asSequence()
        .mapNotNull { it.name?.trim() }
        .filter { it.isNotEmpty() }
        .filterNot { it.isPublishingMetadata() }
        .distinct()
        .toList()

private fun String.isPublishingMetadata(): Boolean {
    val value = lowercase()
    return value.startsWith("variant") ||
        value.endsWith("award") || value.endsWith("awards") ||
        value.contains(" award ")
}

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

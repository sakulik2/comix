package xyz.sakulik.comic.model.network.bangumi

import com.google.gson.annotations.SerializedName
import xyz.sakulik.comic.model.db.ComicRegion
import xyz.sakulik.comic.model.metadata.RatingScale
import xyz.sakulik.comic.model.metadata.ScrapeSource
import xyz.sakulik.comic.model.metadata.ScrapedComicInfo

/**
 * Bangumi API v0 的原生条目响应格式
 */
data class BangumiSearchResponse(
    val results: Int,
    val list: List<BangumiSubject>?
)

data class BangumiSubject(
    val id: Long,
    val name: String?,
    @SerializedName("name_cn") val nameCn: String?,
    val summary: String?,
    val images: BangumiImages?,
    /** 顶层发行日期，格式 2012-03-15；没有时才回落到 infobox 的「发售日」 */
    val date: String? = null,
    /** 搜索接口只给 summary 与封面；tags / infobox / rating 来自详情接口 */
    val tags: List<BangumiTag>? = null,
    val infobox: List<BangumiInfoBoxItem>? = null,
    val rating: BangumiRating? = null
) {
    /**
     * 防腐转换扩展函数，优先提取中文翻译名称
     */
    fun toDomainModel(): ScrapedComicInfo {
        // 兜底留空串，由 UI 层决定显示什么，映射层不产出用户文案
        val finalTitle = nameCn?.takeIf { it.isNotBlank() } ?: name ?: ""
        val box = infobox.orEmpty()
        return ScrapedComicInfo(
            title = finalTitle,
            coverUrl = images?.large ?: images?.common,
            authors = box.toAuthors(),
            summary = summary,
            genres = tags.orEmpty().toGenreLabels(),
            publisher = box.toPublisher(),
            rating = RatingScale.fromTenPoint(rating?.score),
            source = ScrapeSource.BANGUMI,
            region = ComicRegion.MANGA,
            remoteId = id.toString(),
            year = date?.let { YEAR_PATTERN.find(it)?.value } ?: box.toYear()
        )
    }
}

data class BangumiImages(
    val large: String?,
    val common: String?
)

data class BangumiTag(
    val name: String?,
    val count: Int? = null
)

/** infobox 的 key 是中文（"作者"、"出版社"），value 可能是字符串或字符串数组 */
data class BangumiInfoBoxItem(
    val key: String?,
    val value: Any? = null
)

data class BangumiRating(
    val score: Double? = null,
    val total: Int? = null
)

private val AUTHOR_KEYS = setOf("作者", "原作", "漫画", "作画", "author", "mangaka")
private val PUBLISHER_KEYS = setOf("出版社", "连载杂志", "文库", "publisher")
private val DATE_KEYS = setOf("发售日", "出版日", "date")

/** 标签里混着"TV"、"漫画"这类形态词，只取有实际内容的前若干个 */
private const val MAX_GENRE_TAGS = 8

internal fun List<BangumiTag>.toGenreLabels(): List<String> =
    asSequence()
        .mapNotNull { it.name?.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(MAX_GENRE_TAGS)
        .toList()

internal fun List<BangumiInfoBoxItem>.toAuthors(): List<String> =
    asSequence()
        .filter { item -> item.key.matchesAny(AUTHOR_KEYS) }
        .flatMap { infoBoxValues(it.value).asSequence() }
        .flatMap { splitNames(it).asSequence() }
        .distinct()
        .toList()

internal fun List<BangumiInfoBoxItem>.toPublisher(): String? =
    asSequence()
        .firstOrNull { item -> item.key.matchesAny(PUBLISHER_KEYS) }
        ?.let { infoBoxValues(it.value).firstOrNull() }

internal fun List<BangumiInfoBoxItem>.toYear(): String? =
    asSequence()
        .firstOrNull { item -> item.key.matchesAny(DATE_KEYS) }
        ?.let { infoBoxValues(it.value).firstOrNull() }
        ?.let { YEAR_PATTERN.find(it)?.value }

private fun String?.matchesAny(keys: Set<String>): Boolean {
    val normalized = this?.trim()?.lowercase() ?: return false
    return keys.any { it.lowercase() == normalized }
}

/**
 * infobox 的 value 可能是字符串，也可能是 ["东立出版社", "台湾东立"] 这样的数组。
 * 这里走 Gson 转换器，数组会反序列化成 List<*>，不是 kotlinx 的 JsonElement。
 */
private fun infoBoxValues(element: Any?): List<String> = when (element) {
    is String -> listOfNotNull(element.trim().takeIf { it.isNotEmpty() })
    is Number -> listOf(element.toString())
    is List<*> -> element.mapNotNull { item ->
        when (item) {
            is String -> item.trim().takeIf { it.isNotEmpty() }
            is Number -> item.toString()
            else -> null
        }
    }
    else -> emptyList()
}

/** "原作: 鸟山明 / 作画: 丰太郎" 这类值里可能用斜杠或逗号并列多人 */
private fun splitNames(value: String): List<String> =
    value.split('/', '、', ',', '，')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

private val YEAR_PATTERN = Regex("""(19|20)\d{2}""")

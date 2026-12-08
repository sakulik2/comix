package xyz.sakulik.comic.model.metadata

/**
 * 评分量纲换算。
 *
 * 三个来源用的刻度不同：
 * - ComicRack 的 CommunityRating 与 ComicVine 的 community_rating 都是 0–5
 * - Bangumi 的 rating.score 是 0–10
 * - ComicEntity.rating 统一存 0–100
 *
 * 不换算就会出现「4.5 分（满分 5）」被当成「4.5 分（满分 100）」显示。
 */
object RatingScale {

    const val MAX = 100f

    fun fromFivePoint(value: Double?): Float? = value?.let { fromSource(it.toFloat(), 5f) }

    fun fromTenPoint(value: Double?): Float? = value?.let { fromSource(it.toFloat(), 10f) }

    /**
     * 转成 ComicInfo.xml 的 CommunityRating（0–5）。
     * 写回时保留两位小数，避免 83.33 变成 83.33333。
     */
    fun toFivePoint(rating: Float?): String? = rating?.let {
        val scaled = (it.coerceIn(0f, MAX) / MAX * 5f)
        String.format(java.util.Locale.US, "%.2f", scaled).trimEnd('0').trimEnd('.')
    }

    /** 换算并夹到 0–100；来源给出 0 或负数视为「没有评分」 */
    private fun fromSource(value: Float, sourceMax: Float): Float? {
        if (value <= 0f) return null
        return (value / sourceMax * MAX).coerceIn(0f, MAX)
    }
}

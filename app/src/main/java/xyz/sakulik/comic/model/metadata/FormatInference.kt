package xyz.sakulik.comic.model.metadata

import xyz.sakulik.comic.model.db.ComicFormat

/**
 * 从远程标题推断发行格式。
 *
 * 顺序是规则本身的一部分：Omnibus 标题几乎总同时含有 "Vol."，
 * 所以 omnibus 必须先于 vol 判断。
 * "hc" 用词边界，避免 Chicago / Much 这类词误中。
 */
internal object FormatInference {

    private val OMNIBUS = Regex("""(?i)\b(omnibus|compendium|absolute)\b""")
    private val HARDCOVER = Regex("""(?i)\b(hc|hardcover|hardback|deluxe( edition)?|library edition|ohc)\b""")
    private val PAPERBACK = Regex("""(?i)\b(tpb|trade paperback|sc|softcover)\b|\bvol(ume)?\.?\s*\d""")
    private val ISSUE = Regex("""(?i)(#\s*\d|\bissue\s*\d)""")

    fun infer(title: String): ComicFormat {
        if (title.isBlank()) return ComicFormat.UNKNOWN
        return when {
            OMNIBUS.containsMatchIn(title) -> ComicFormat.OMNIBUS
            HARDCOVER.containsMatchIn(title) -> ComicFormat.HC
            ISSUE.containsMatchIn(title) -> ComicFormat.ISSUE
            PAPERBACK.containsMatchIn(title) -> ComicFormat.TPB
            else -> ComicFormat.UNKNOWN
        }
    }

    /**
     * 从系列名里提取「系列自身卷次」：ComicVine 用 "Batman Vol. 3" 区分重启前后的同名系列。
     * 只认 Vol./Volume 前缀形式，避免把合订本的 "Vol. 1" 当成系列卷次。
     */
    fun seriesVolume(title: String): Float? =
        SERIES_VOLUME.find(title)?.groupValues?.getOrNull(1)?.toFloatOrNull()

    /**
     * 从合订本卷标题里提取卷号：ComicVine 的 TPB 名称形如
     * "Vol. 1: Last Dust of Krypton"，卷号在开头，卷标题在冒号之后。
     */
    fun volumeNumberFromTitle(title: String): Float? =
        LEADING_VOLUME.find(title)?.groupValues?.getOrNull(1)?.toFloatOrNull()

    /** 去掉 "Vol. N:" 前缀后的卷标题 */
    fun volumeTitleFromName(name: String): String =
        LEADING_VOLUME.replace(name, "").trim().trimStart(':', '-', '—').trim()

    private val SERIES_VOLUME = Regex("""(?i)\bvol(?:ume)?\.?\s*(\d+)""")
    private val LEADING_VOLUME = Regex("""(?i)^\s*vol(?:ume)?\.?\s*(\d+)\s*[:\-—]?""")
}

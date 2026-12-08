package xyz.sakulik.comic.model.metadata

import xyz.sakulik.comic.R
import xyz.sakulik.comic.utils.LocalizedThrowable
import xyz.sakulik.comic.utils.UiText

/**
 * 刮削失败。message 给 logcat 看，uiText 给用户看。
 */
class ScrapeException(
    override val uiText: UiText,
    technicalMessage: String,
    cause: Throwable? = null
) : Exception(technicalMessage, cause), LocalizedThrowable

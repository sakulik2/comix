package xyz.sakulik.comic.model.loader

import xyz.sakulik.comic.utils.LocalizedThrowable
import xyz.sakulik.comic.utils.UiText
import java.io.IOException
import kotlin.math.min
import kotlin.math.sqrt

/** PDF 单页渲染出的位图尺寸（像素） */
data class PdfRenderSize(val width: Int, val height: Int)

object PdfResourceLimits {
    /**
     * 单页渲染位图的像素上限。ARGB_8888 下约 80MB，与压缩包、远程页面的解码上限一致，
     * 也低于 Canvas 约 100MB 的单张位图绘制上限。
     */
    const val MAX_RENDER_PIXELS: Long = 80L * 1024 * 1024 / 4

    /** 相对 PDF 页面原始尺寸（pt）的最大放大倍数 */
    const val MAX_RENDER_SCALE: Double = 4.0

    /** 来源不支持随机读取时，复制到本地的镜像大小上限 */
    const val MAX_MIRROR_BYTES: Long = ArchiveResourceLimits.MAX_MIRROR_BYTES

    /**
     * 按目标显示宽度计算渲染尺寸：铺满宽度，最多放大 [MAX_RENDER_SCALE] 倍，
     * 像素总数不超过 [MAX_RENDER_PIXELS]。页面超大时会缩到 1 倍以下。
     *
     * 只看宽度不看高度：竖向滚动模式下容器高度在首次加载时只有加载指示器那么高，没有参考意义。
     *
     * @return 参数非法或页面极端细长、缩放后不足 1 像素时返回 null
     */
    fun renderSize(pageWidth: Int, pageHeight: Int, targetWidth: Int): PdfRenderSize? {
        if (pageWidth <= 0 || pageHeight <= 0 || targetWidth <= 0) return null
        val fitScale = min(targetWidth.toDouble() / pageWidth, MAX_RENDER_SCALE)
        val pixelCapScale = sqrt(MAX_RENDER_PIXELS / (pageWidth.toDouble() * pageHeight))
        val scale = min(fitScale, pixelCapScale)
        val width = (pageWidth * scale).toInt()
        val height = (pageHeight * scale).toInt()
        if (width < 1 || height < 1) return null
        return PdfRenderSize(width, height)
    }
}

/** PDF 无法打开（加密、损坏等）。message 只给 logcat 看，用户看到的是 uiText。 */
class PdfOpenException(
    override val uiText: UiText,
    technicalMessage: String,
    cause: Throwable? = null
) : IOException(technicalMessage, cause), LocalizedThrowable

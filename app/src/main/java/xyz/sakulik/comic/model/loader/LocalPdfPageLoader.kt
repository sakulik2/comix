package xyz.sakulik.comic.model.loader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.sakulik.comic.model.processor.ImageEnhanceEngine
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * 基于系统 [PdfRenderer] 的 PDF 页面加载器。
 *
 * - 按目标显示宽度渲染，尺寸规则见 [PdfResourceLimits.renderSize]。
 * - [PdfRenderer] 不是线程安全的，且同一时刻只能打开一页，所有访问都经由 [pdfMutex] 串行化。
 * - [close] 可能在渲染进行中被调用：此时只打标记，由持锁方在释放锁后负责关闭。
 */
class LocalPdfPageLoader(
    private val context: Context,
    private val uri: Uri
) : ComicPageLoader {

    private val pdfMutex = Mutex()

    // 以下两个字段只在持有 pdfMutex 时读写
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    @Volatile
    private var closed = false

    private val dimensionsCache = ConcurrentHashMap<Int, Pair<Int, Int>>()

    // 图像增强开关 (单本记忆)
    @Volatile
    private var isSharpenEnabled = false
    fun setSharpenEnabled(enabled: Boolean) { isSharpenEnabled = enabled }

    // Bitmap 复用池，减少 PDF 渲染的内存分配与 GC 抖动
    private val bitmapPool = java.util.Collections.synchronizedList(mutableListOf<Bitmap>())

    private fun obtainBitmap(w: Int, h: Int, config: Bitmap.Config): Bitmap {
        // 大页面的 w * h * 4 会溢出 Int，先升到 Long
        val requiredBytes = w.toLong() * h.toLong() * (if (config == Bitmap.Config.RGB_565) 2L else 4L)
        synchronized(bitmapPool) {
            val it = bitmapPool.iterator()
            while (it.hasNext()) {
                val b = it.next()
                if (!b.isRecycled && b.isMutable && b.allocationByteCount.toLong() >= requiredBytes) {
                    it.remove()
                    b.reconfigure(w, h, config)
                    b.eraseColor(android.graphics.Color.TRANSPARENT)
                    return b
                }
            }
        }
        return Bitmap.createBitmap(w, h, config)
    }

    private fun releaseBitmap(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        synchronized(bitmapPool) {
            if (bitmapPool.size < 12) {
                bitmapPool.add(bitmap)
            } else {
                bitmap.recycle()
            }
        }
    }

    /**
     * 持锁执行 [block]。打开或渲染失败时抛出异常，由调用方决定是上报还是吞掉。
     * 已关闭时返回 null。
     */
    private suspend fun <T> withRenderer(block: (PdfRenderer) -> T?): T? {
        val result = pdfMutex.withLock {
            if (closed) null else block(openRendererLocked())
        }
        // close() 若在我们持锁期间被调用，它的 tryLock 会失败，由这里补做释放
        if (closed) releaseIfIdle()
        return result
    }

    private suspend fun <T> withRendererOrNull(operation: String, block: (PdfRenderer) -> T?): T? = try {
        withRenderer(block)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "$operation failed: ${e.message}")
        null
    }

    private fun openRendererLocked(): PdfRenderer {
        renderer?.let { return it }
        val fd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw FileNotFoundException("cannot open pdf: $uri")
        val opened = try {
            PdfRenderer(fd)
        } catch (e: Exception) {
            runCatching { fd.close() }
            throw e
        }
        pfd = fd
        renderer = opened
        return opened
    }

    override suspend fun getPageCount(): Int = withContext(Dispatchers.IO) {
        withRendererOrNull("Open PDF") { it.pageCount } ?: 0
    }

    override suspend fun getPageSize(pageIndex: Int): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        dimensionsCache[pageIndex]?.let { return@withContext it }
        withRendererOrNull("Read size of page $pageIndex") { rend ->
            if (pageIndex !in 0 until rend.pageCount) return@withRendererOrNull null
            rend.openPage(pageIndex).use { page -> page.width to page.height }
        }?.also { dimensionsCache[pageIndex] = it }
    }

    override suspend fun getPageData(pageIndex: Int, width: Int, height: Int): Any? = withContext(Dispatchers.IO) {
        val bitmap = withRendererOrNull("Render page $pageIndex") { rend ->
            if (pageIndex !in 0 until rend.pageCount) return@withRendererOrNull null
            rend.openPage(pageIndex).use { page -> renderPage(page, pageIndex, width) }
        } ?: return@withContext null
        // 锐化不依赖 PdfRenderer，放在锁外，避免阻塞其他页的渲染
        processEnhancement(bitmap)
    }

    private fun renderPage(page: PdfRenderer.Page, pageIndex: Int, targetWidth: Int): Bitmap? {
        val size = PdfResourceLimits.renderSize(page.width, page.height, targetWidth)
        if (size == null) {
            Log.w(TAG, "Page $pageIndex has unrenderable size ${page.width}x${page.height}")
            return null
        }
        val bmp = obtainBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(android.graphics.Color.WHITE)
            val matrix = Matrix().apply {
                setScale(size.width.toFloat() / page.width, size.height.toFloat() / page.height)
            }
            page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } catch (e: Exception) {
            releaseBitmap(bmp)
            throw e
        }
        Log.d(TAG, "Rendered page $pageIndex at ${size.width}x${size.height}")
        return bmp
    }

    private fun processEnhancement(bitmap: Bitmap): Bitmap {
        return if (isSharpenEnabled) {
            val enhanced = ImageEnhanceEngine.enhance(bitmap) { w, h, cfg ->
                obtainBitmap(w, h, cfg)
            }
            // 释放不再需要的原始位图
            releaseBitmap(bitmap)
            enhanced
        } else bitmap
    }

    override fun releasePageData(data: Any?) {
        if (data is Bitmap) {
            releaseBitmap(data)
        }
    }

    override fun close() {
        closed = true
        releaseIfIdle()
        dimensionsCache.clear()
        synchronized(bitmapPool) {
            bitmapPool.forEach { it.recycle() }
            bitmapPool.clear()
        }
    }

    /** 拿不到锁说明有渲染在进行，持锁方会在释放锁后再调一次这里。 */
    private fun releaseIfIdle() {
        if (!pdfMutex.tryLock()) return
        try {
            releaseResourcesLocked()
        } finally {
            pdfMutex.unlock()
        }
    }

    private fun releaseResourcesLocked() {
        // 持锁时不会有打开中的 Page，renderer.close() 不会因"页面未关闭"而失败；
        // 两者分开 try，保证一个失败不影响另一个关闭
        try {
            renderer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to close PdfRenderer: ${e.message}")
        }
        renderer = null
        try {
            pfd?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to close PDF descriptor: ${e.message}")
        }
        pfd = null
    }

    private companion object {
        const val TAG = "PdfLoader"
    }
}

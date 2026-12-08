package xyz.sakulik.comic.worker

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import androidx.work.CoroutineWorker
import androidx.work.Data
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import xyz.sakulik.comic.model.db.AppDatabase
import xyz.sakulik.comic.model.db.ComicDao
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicSource
import xyz.sakulik.comic.model.metadata.AutoScrapeResult
import xyz.sakulik.comic.model.metadata.LocalComicInfoParser
import xyz.sakulik.comic.model.metadata.MetadataScraper
import xyz.sakulik.comic.model.scanner.ComicNameParser
import xyz.sakulik.comic.model.scanner.CoverExtractor
import xyz.sakulik.comic.model.scanner.ParsedComicName
import xyz.sakulik.comic.model.preferences.SettingsDataStore
import kotlinx.coroutines.flow.first
import xyz.sakulik.comic.R
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * WorkManager 后台扫描任务
 *
 * 扫描指定文件夹（或全库）中的漫画档案文件，并将结果同步到数据库
 * 对每个新入库的书目自动触发元数据扫描
 */
class LibraryScanWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val KEY_URI = "SCAN_TARGET_URI"
        const val PROGRESS_MSG = "PROGRESS_MSG"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val comicDao = AppDatabase.getDatabase(applicationContext).comicDao()
        val contentResolver = applicationContext.contentResolver

        //\ 1 获取要扫描的范围如果有传入指定的 URI，则只扫这个；如果没有，则扫所有历史授权挂载点 (全量自动化)
        val uriString = inputData.getString(KEY_URI)
        val targetUris = if (uriString != null) {
            listOf(Uri.parse(uriString))
        } else {
            contentResolver.persistedUriPermissions.map { it.uri }
        }

        if (targetUris.isEmpty()) {
            setProgress(workDataOf(PROGRESS_MSG to applicationContext.getString(R.string.scan_no_authorized_dirs)))
            return@withContext Result.success()
        }

        setProgress(workDataOf(PROGRESS_MSG to applicationContext.getString(R.string.scan_preparing, targetUris.size)))

        // 存活的独立文件列表（防重入哈希）
        // 多个解压任务并发写入，用线程安全集合，否则清理阶段会把已扫到的漫画误判成死链
        val aliveUriStrings = ConcurrentHashMap.newKeySet<String>()
        var foundCount = 0

        // 阶段一：新资源入库与已存在验证
        for (treeUri in targetUris) {
            val rootTree = DocumentFile.fromTreeUri(applicationContext, treeUri) ?: continue
            val allFiles = traverseTree(rootTree)
            
            // 并发限制信号量，防止大批量读取 archive 造成内存/句柄压力过大
            val semaphore = Semaphore(4)
            
            val deferreds = allFiles.mapIndexed { index, file ->
                async {
                    semaphore.withPermit {
                        val fileUriStr = file.uri.toString()
                        aliveUriStrings.add(fileUriStr)
                        
                        // 为了 UI 丝滑，每处理 10% 或 10 本书上报一次进度，而不是疯狂刷新
                        if (index % 10 == 0 || index == allFiles.size - 1) {
                            setProgress(workDataOf(PROGRESS_MSG to applicationContext.getString(
                                    R.string.scan_progress,
                                    index + 1,
                                    allFiles.size,
                                    file.name
                                )))
                        }

                        val existing = comicDao.getComicByUri(fileUriStr)
                        val needExtract = existing == null || existing.coverCachePath == null || !File(existing.coverCachePath).exists()
                        if (needExtract) {
                            Log.i("LibraryScanWorker", "Extracting cover for: ${file.name}")
                        }
                        
                        if (needExtract) {
                            val originalName = file.name ?: "Unknown"
                            val parsed = ComicNameParser.parse(originalName)
                            val extension = originalName.substringAfterLast('.', "").lowercase()

                            val coverDir = File(applicationContext.filesDir, "covers").apply { mkdirs() }
                            val coverFile = File(coverDir, "${java.util.UUID.randomUUID()}.webp")
                            
                            val extractSuccess = CoverExtractor.extractCover(applicationContext, file.uri, extension, coverFile)
                            val newCoverPath = if (extractSuccess && coverFile.exists()) coverFile.absolutePath else null

                            if (existing == null) {
                                val entity = buildEntity(
                                    fileUriStr = fileUriStr,
                                    originalName = originalName,
                                    extension = extension,
                                    coverPath = newCoverPath,
                                    parsed = parsed
                                )
                                val insertedId = comicDao.insert(entity)

                                // 入库后触发元数据嗅探（仅在用户开启“元数据匹配”时执行）
                                if (insertedId != -1L) {
                                    val metadataEnabled = SettingsDataStore.getMetadataEnabledFlow(applicationContext).first()
                                    if (metadataEnabled) {
                                        val result = MetadataScraper.autoScrape(
                                            applicationContext,
                                            entity.copy(id = insertedId)
                                        )
                                        // 后台没有 UI 承接失败，至少留下可诊断的日志
                                        if (result !is AutoScrapeResult.Applied) {
                                            Log.i(
                                                "LibraryScanWorker",
                                                "Auto scrape for ${file.name} -> $result"
                                            )
                                        }
                                    }
                                }
                            } else {
                                comicDao.update(existing.copy(coverCachePath = newCoverPath))
                            }
                        }
                    }
                }
            }
            deferreds.awaitAll()
            foundCount += allFiles.size
        }

        // 阶段二：废墟自动清理（严格镜像剔除）
        // [极重要修复]：如果是局部扫描（uriString != null），则只清理该目录下的死链，不可动全局！
        setProgress(workDataOf(PROGRESS_MSG to applicationContext.getString(R.string.scan_cleanup)))
        val allDbComics = comicDao.getAllComicsUnordered()
        var deletedCount = 0

        for (comic in allDbComics) {
            // 如果是指定的单目录扫描，先判定该漫画是否位于该目录下
            val isWithinCurrentScanScope = if (uriString != null) {
                isUriInScope(comic.uri, uriString)
            } else {
                // 如果是全量扫描，作用域覆盖所有历史授权目录
                targetUris.any { isUriInScope(comic.uri, it.toString()) }
            }

            if (isWithinCurrentScanScope && !aliveUriStrings.contains(comic.uri)) {
                // 仅对在扫描范围内但未探测到活体的记录进行物理验证
                val doc = DocumentFile.fromSingleUri(applicationContext, Uri.parse(comic.uri))
                if (doc == null || !doc.exists()) {
                    // 同时删除无用的本地封面残躯
                    comic.coverCachePath?.let { File(it).delete() }
                    comicDao.delete(comic)
                    deletedCount++
                }
            }
        }

        // 英文语序不同，不拼接半句，整句拆成两个 key
        val doneMsg = if (deletedCount > 0) {
            applicationContext.getString(R.string.scan_done_with_removals, foundCount, deletedCount)
        } else {
            applicationContext.getString(R.string.scan_done, foundCount)
        }
        setProgress(workDataOf(PROGRESS_MSG to doneMsg))
        return@withContext Result.success()
    }

    /**
     * 合并文件名解析结果与 ComicInfo.xml。
     *
     * 顺序约定：XML 是权威来源，文件名解析只补 XML 缺失的字段。
     * 唯一的例外是 Year：ComicInfo 的 Year 是出版年份，比文件名里的猜测更可靠，优先级更高。
     */
    private suspend fun buildEntity(
        fileUriStr: String,
        originalName: String,
        extension: String,
        coverPath: String?,
        parsed: ParsedComicName
    ): ComicEntity {
        val local = if (extension == "cbz" || extension == "zip" || extension == "cbr") {
            runCatching { LocalComicInfoParser.parse(applicationContext, Uri.parse(fileUriStr)) }
                .onFailure { Log.e("LibraryScanWorker", "Failed to parse ComicInfo.xml: ${it.message}") }
                .getOrNull()
        } else {
            null
        }

        val series = local?.series?.takeIf { it.isNotBlank() } ?: parsed.seriesName
        val issueNum = local?.number?.toFloatOrNull() ?: parsed.issueNumber
        // ComicInfo 的 Volume 是系列卷次，文件名里的 "Vol. N" 是这本书自身的卷号，两者不能互相顶替
        val seriesVolNum = local?.volume?.toFloat()
        val volNum = parsed.volumeNumber
        val year = local?.year?.toString() ?: parsed.year

        val title = buildString {
            append(series)
            if (volNum != null) append(" Vol.$volNum")
            if (issueNum != null) append(" #$issueNum")
        }.trim().ifEmpty { originalName.substringBeforeLast('.') }

        return ComicEntity(
            title = title,
            uri = fileUriStr,
            extension = extension,
            coverCachePath = coverPath,
            seriesName = series,
            region = parsed.region,
            format = parsed.format,
            issueNumber = issueNum,
            volumeNumber = volNum,
            seriesVolumeNumber = seriesVolNum,
            totalIssues = local?.count,
            year = year,
            authors = local?.getAllAuthors(),
            summary = local?.summary,
            genres = local?.genre,
            publisher = local?.publisher,
            rating = local?.rating,
            totalPages = local?.pages?.pageList?.size ?: 0,
            addedTime = System.currentTimeMillis(),
            source = ComicSource.LOCAL,
            location = fileUriStr
        )
    }

    private fun traverseTree(doc: DocumentFile): List<DocumentFile> {        val result = mutableListOf<DocumentFile>()
        doc.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                result.addAll(traverseTree(child))
            } else {
                val name = child.name?.lowercase() ?: ""
                if (name.endsWith(".cbz") || name.endsWith(".cbr") || name.endsWith(".zip") || name.endsWith(".pdf") || name.endsWith(".rar")) {
                    result.add(child)
                }
            }
        }
        return result
    }

    /** 按路径段比对，避免 /Comics2 被 /Comics 的作用域吞掉。 */
    private fun isUriInScope(uri: String, scope: String): Boolean {
        val normalizedScope = scope.trimEnd('/')
        return uri == normalizedScope || uri.startsWith("$normalizedScope/")
    }
}

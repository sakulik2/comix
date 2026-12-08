package xyz.sakulik.comic.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import xyz.sakulik.comic.R
import xyz.sakulik.comic.utils.LocalizedIllegalStateException
import xyz.sakulik.comic.utils.UiText
import xyz.sakulik.comic.utils.toUiText
import xyz.sakulik.comic.model.preferences.SettingsDataStore
import xyz.sakulik.comic.model.db.ComicDao
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.db.ComicRegion
import xyz.sakulik.comic.model.db.ComicSource
import xyz.sakulik.comic.model.network.ComicApiService
import xyz.sakulik.comic.model.network.RetrofitClient
import xyz.sakulik.comic.model.loader.RemoteCacheManager
import xyz.sakulik.comic.model.loader.RemoteResourceLimits
import xyz.sakulik.comic.model.metadata.AutoScrapeResult
import xyz.sakulik.comic.model.metadata.FilenameCleaner
import xyz.sakulik.comic.model.metadata.MetadataRepository
import xyz.sakulik.comic.model.metadata.MetadataScraper
import xyz.sakulik.comic.model.metadata.ScrapeStrategy
import xyz.sakulik.comic.worker.LibraryScanWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.lifecycle.SavedStateHandle
import androidx.work.workDataOf
import java.io.File
import java.util.UUID
import android.content.Intent

enum class SortOrder(@param:androidx.annotation.StringRes val labelRes: Int) {
    LAST_READ(R.string.sort_last_read),
    ADDED_TIME(R.string.sort_added_time),
    TITLE_AZ(R.string.sort_title_az)
}

// ==== 数据组合体，代表合并后在 UI 中的堆叠文件夹 ====
data class SeriesGroupData(
    val seriesName: String,
    val coverComic: ComicEntity, 
    val bookCount: Int,          
    val books: List<ComicEntity>, 
    val disambiguation: String? = null,
    val displayTitle: String = seriesName,
    val displayBadge: String? = disambiguation
)

// ==== 书架网格呈现基础元素，允许单一实体，也允许聚合体并排存在 ====
sealed class BookshelfItem {
    data class SingleComic(
        val comic: ComicEntity, 
        val disambiguation: String? = null,
        val displayTitle: String = "",
        val displayBadge: String? = null
    ) : BookshelfItem()
    data class SeriesGroup(val group: SeriesGroupData) : BookshelfItem()
    data class Collection(val collection: xyz.sakulik.comic.model.db.CollectionWithComics) : BookshelfItem()
}

class BookshelfViewModel(
    application: Application,
    private val dao: xyz.sakulik.comic.model.db.ComicDao,
    private val collectionDao: xyz.sakulik.comic.model.db.CollectionDao,
    private val savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {

    private val uselessKeywords = setOf(
        "chapter", "ch", "volume", "vol", "issue", "part", "page", "pages",
        "read", "online", "english", "raw", "scan", "digital", "complete"
    )

    private val sharedOkHttpClient = OkHttpClient()
    

    private val _sortOrder = savedStateHandle.getStateFlow("sortOrder", SortOrder.LAST_READ)
    val sortOrder = _sortOrder

    private val _searchQuery = savedStateHandle.getStateFlow("searchQuery", "")
    val searchQuery = _searchQuery

    private val _selectedRegionFilter = savedStateHandle.getStateFlow<ComicRegion?>("regionFilter", null)
    val selectedRegionFilter = _selectedRegionFilter

    private val _selectedFormatFilter = savedStateHandle.getStateFlow<ComicFormat?>("formatFilter", null)
    val selectedFormatFilter = _selectedFormatFilter

    // 云端同步开关状态
    val remoteEnabled = SettingsDataStore.getRemoteEnabledFlow(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    // 服务器是否可达状态；冷启动与检测期间默认不可见，成功后再显示远程漫画
    private val _isServerReachable = MutableStateFlow(false)
    val isServerReachable = _isServerReachable.asStateFlow()
    private var serverConnectivityJob: kotlinx.coroutines.Job? = null

    // 决定远程漫画是否实际可见（结合设置开关与服务器连通性）
    val remoteVisible = combine(remoteEnabled, isServerReachable) { enabled, reachable ->
        enabled && reachable
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // 元数据启用状态开关
    val metadataEnabled = SettingsDataStore.getMetadataEnabledFlow(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    // 远程服务器配置地址
    val comixBaseUrl = SettingsDataStore.getComicApiBaseUrlFlow(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    // 远程服务器 Token
    val comixToken = SettingsDataStore.getComicApiTokenFlow(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    // ======= 核心重构：打通 WorkManager 返回的数据管道 =======
    val scanProgress: StateFlow<String?> = WorkManager.getInstance(application)
        .getWorkInfosByTagFlow("SCAN_LIBRARY_WORK")
        .map { workInfos ->
            val workInfo = workInfos.firstOrNull()
            if (workInfo != null && workInfo.state == WorkInfo.State.RUNNING) {
                // 仅在任务真正运行时返回进度，触发 UI 进度条
                workInfo.progress.getString(LibraryScanWorker.PROGRESS_MSG)
            } else {
                // 任务完成（SUCCEEDED）或未开始时返回 null，隐藏进度条
                null
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // 合集数据流
    val collections: StateFlow<List<xyz.sakulik.comic.model.db.CollectionWithComics>> = collectionDao.getAllCollectionsWithComics()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * 将数据库流与搜索/过滤/排序状态组合，输出最终用于书架 UI 的内容列表
     * 运用 combine 并发结合数据库与多种交互参数
     * 为了避免超过 5 个参数导致类型推断失败，我们将过滤器参数先行聚合
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val groupedItems: StateFlow<List<BookshelfItem>> = combine(
        combine(
            _selectedRegionFilter,
            _selectedFormatFilter,
            remoteVisible,
            metadataEnabled
        ) { region, format, remoteVis, metadata ->
            Quadruple(region, format, remoteVis, metadata)
        },
        _sortOrder,
        _searchQuery
    ) { filters, order, query ->
        Triple(filters, order, query)
    }.flatMapLatest { (filters, order, query) ->
        val (regionFilter, formatFilter, remoteVis, metadataEnabled) = filters
        
        // 发掘底层原始列表
        val sourceFlow = when (order) {
            SortOrder.ADDED_TIME -> dao.getAllComicsByAddedTimeFlow()
            SortOrder.LAST_READ -> dao.getAllComicsByLastReadFlow() 
            SortOrder.TITLE_AZ -> dao.getAllComicsByTitleFlow()
        }.let { flow ->
            if (query.isNotBlank()) {
                // If there's a search query, use search instead
                dao.searchComics(query)
            } else {
                flow
            }
        }
        val filters = Triple(regionFilter, formatFilter, remoteVis)
        val metadata = metadataEnabled
        
        sourceRefine(sourceFlow, regionFilter, formatFilter, remoteVis, metadata)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    init {
        // 冷启动即刻自动排查全部记录与图鉴，实现绝对同步
        scanAllFolders()
        // 订阅双端 API Key 变更并同步推送给 RetrofitClient，使拦截器无需 runBlocking
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                SettingsDataStore.getComicVineApiKeyFlow(application),
                SettingsDataStore.getComicApiTokenFlow(application),
                SettingsDataStore.getComicApiBaseUrlFlow(application)
            ) { vineKey, comixToken, comixBaseUrl ->
                Triple(vineKey, comixToken, comixBaseUrl)
            }.collect { (vineKey, comixToken, comixBaseUrl) ->
                RetrofitClient.updateCredentials(vineKey, comixToken, comixBaseUrl)
            }
        }
        // 启动后台自动清理过期的远程漫画本地 L2 缓存 (LRU 算法，限制总大小不超过 500MB)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                RemoteCacheManager.trim(application)
            } catch (e: Exception) {
                Log.e("BookshelfVM", "自动清理远程缓存异常", e)
            }
        }
        // 监控远程配置变更（Base URL 与 Token），实时/冷启动时触发连通性校验以刷新可见性状态
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                SettingsDataStore.getComicApiBaseUrlFlow(application),
                SettingsDataStore.getComicApiTokenFlow(application)
            ) { url, token ->
                url to token
            }.collectLatest { (url, token) ->
                checkServerConnectivity()
            }
        }
    }
    
    // 私有提炼流水线装配工段
    private fun sourceRefine(sourceFlow: Flow<List<ComicEntity>>, regionFilter: ComicRegion?, formatFilter: ComicFormat?, remoteVisible: Boolean, metadataEnabled: Boolean): Flow<List<BookshelfItem>> {
        val formatsToStrip = listOf("HC - ", "SC - ", "TPB - ", "OHC - ", "Absolute ")

        return sourceFlow.map { rawList ->
            //\ 1 处理过滤
            var filteredList = rawList
            if (!remoteVisible) filteredList = filteredList.filter { it.source != ComicSource.REMOTE }
            if (regionFilter != null) filteredList = filteredList.filter { it.region == regionFilter }
            if (formatFilter != null) filteredList = filteredList.filter { it.format == formatFilter }

            if (!metadataEnabled) {
                // 如果没有开启元数据清洗，直接展示原始标题
                return@map filteredList.map { 
                    BookshelfItem.SingleComic(it, null, it.title, null) 
                }
            }

            //\ 2 初步按系列聚合
            val tempGroups = mutableListOf<BookshelfItem>()
            // 同一系列名的不同卷次（Batman Vol.3 与 Batman Vol.1）是两个系列，必须参与分组
            val groupedMap = filteredList.groupBy {
                "${it.seriesName}|${it.format}|${it.year}|${it.remoteSeriesId}|${it.seriesVolumeNumber}"
            }

            for ((_, booksInSeries) in groupedMap) {
                val firstBook = booksInSeries.first()
                val seriesName = firstBook.seriesName
                if (seriesName.isBlank() || booksInSeries.size == 1) {
                    booksInSeries.forEach { tempGroups.add(BookshelfItem.SingleComic(it)) }
                } else {
                    val ascendingBooks = booksInSeries.sortedWith(compareBy({ it.volumeNumber ?: 9999f }, { it.issueNumber ?: 9999f }))
                    tempGroups.add(BookshelfItem.SeriesGroup(SeriesGroupData(seriesName, ascendingBooks.first(), booksInSeries.size, ascendingBooks)))
                }
            }

            //\ 3 统计名称重名，以便后续进行 Disambiguation 处理
            val nameCountMap = tempGroups.groupBy { 
                when(it) {
                    is BookshelfItem.SingleComic -> it.comic.seriesName
                    is BookshelfItem.SeriesGroup -> it.group.seriesName
                    is BookshelfItem.Collection -> "" // 合集不参与系列聚合重名统计
                }
            }.mapValues { it.value.size }

            //\ 4 重构结果并计算所有 UI 展示所需标题与角标
            tempGroups.map { item ->
                when (item) {
                    is BookshelfItem.Collection -> item
                    is BookshelfItem.SingleComic -> {
                        val comic = item.comic
                        val sName = comic.seriesName
                        val rawITitle = comic.issueTitle ?: comic.title
                        
                        //\ 1 清洗标题前缀
                        var cleanedITitle = rawITitle
                        formatsToStrip.forEach { if (cleanedITitle.startsWith(it, true)) cleanedITitle = cleanedITitle.substring(it.length).trim() }
                        
                        //\ 2 计算冲突辨识 (Disambiguation)
                        val disambiguation = if (!sName.isNullOrBlank() && (nameCountMap[sName] ?: 0) > 1) {
                            listOfNotNull(comic.year, comic.format.name.takeIf { it != "UNKNOWN" }).joinToString(", ")
                        } else null

                        //\ 3 决定最终展示标题
                        // 优先级：用户备注 > 解析出的系列+期号 > 原始标题
                        val displayTitle = if (!comic.remark.isNullOrBlank()) {
                            comic.remark
                        } else if (!sName.isNullOrBlank()) {
                            val sNorm = sName.lowercase().filter { it.isLetterOrDigit() }
                            val iNorm = cleanedITitle.lowercase().filter { it.isLetterOrDigit() }
                            val isUseless = uselessKeywords.contains(cleanedITitle.lowercase().trim())
                            
                            if (!isUseless && sNorm != iNorm && !iNorm.contains(sNorm) && !sNorm.contains(iNorm)) {
                                "$sName - $cleanedITitle"
                            } else if (isUseless) sName else cleanedITitle
                        } else cleanedITitle

                        item.copy(disambiguation = disambiguation, displayTitle = displayTitle, displayBadge = disambiguation)
                    }
                    is BookshelfItem.SeriesGroup -> {
                        val group = item.group
                        val sName = group.seriesName
                        val disambiguation = if ((nameCountMap[sName] ?: 0) > 1) {
                            listOfNotNull(
                                group.coverComic.seriesVolumeNumber
                                    ?.let { "Vol. ${it.toInt()}" },
                                group.coverComic.year,
                                group.coverComic.format.name.takeIf { it != "UNKNOWN" }
                            ).joinToString(", ")
                        } else null

                        BookshelfItem.SeriesGroup(group.copy(disambiguation = disambiguation, displayBadge = disambiguation))
                    }
                }
            }
        }.flowOn(Dispatchers.Default) // [核心优化] 强制在计算线程执行，守护 UI 60 帧
    }

    fun onSortOrderChanged(order: SortOrder) { savedStateHandle["sortOrder"] = order }
    fun onSearchQueryChanged(query: String) { savedStateHandle["searchQuery"] = query }
    fun setRegionFilter(region: ComicRegion?) { savedStateHandle["regionFilter"] = region }
    fun setFormatFilter(format: ComicFormat?) { savedStateHandle["formatFilter"] = format }

    fun addFolder(treeUri: Uri) {
        // 关键：持久化 SAF 树 URI 的读取权限
        // 没有这一行，授权仅在当前会话有效，进程重启或切后台就会报 SecurityException
        try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            e.printStackTrace() // 部分设备可能不支持 write，寄失不报
        }

        // 添加后仅扫该单个分支即可，速度比全盘排摸更快
        val workRequest = OneTimeWorkRequestBuilder<LibraryScanWorker>()
            .setInputData(workDataOf(LibraryScanWorker.KEY_URI to treeUri.toString()))
            .addTag("SCAN_LIBRARY_WORK")
            .build()
        WorkManager.getInstance(getApplication()).enqueueUniqueWork(
            "LibraryScan_Single", ExistingWorkPolicy.REPLACE, workRequest
        )
    }

    // 全量刷新：核对已授权表与 DB 的镜像差异，并顺便更新服务器连通性状态
    fun scanAllFolders() {
        val workRequest = OneTimeWorkRequestBuilder<LibraryScanWorker>()
            .addTag("SCAN_LIBRARY_WORK")
            .build()
        WorkManager.getInstance(getApplication()).enqueueUniqueWork(
            "LibraryScan_All", ExistingWorkPolicy.KEEP, workRequest
        )
        // 顺便校验一次服务器，实现一键刷新全连通
        checkServerConnectivity()
    }

    /**
     * 主动检测 Comix 远程服务器的连通性并更新可见状态
     */
    fun checkServerConnectivity() {
        _isServerReachable.value = false
        serverConnectivityJob?.cancel()
        serverConnectivityJob = viewModelScope.launch {
            val context = getApplication<Application>()
            val baseUrl = SettingsDataStore.getComicApiBaseUrlFlow(context).firstOrNull()
            if (baseUrl.isNullOrBlank()) {
                return@launch
            }
            withContext(Dispatchers.IO) {
                try {
                    val apiService = RetrofitClient.createService(
                        context = context,
                        baseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/",
                        serviceClass = ComicApiService::class.java
                    )
                    // 限时 3 秒请求书架，校验连通状态
                    kotlinx.coroutines.withTimeout(3000) {
                        apiService.getComics()
                    }
                    _isServerReachable.value = true
                    Log.d("BookshelfVM", "主动校验服务器连通成功: $baseUrl, 远程漫画已显示。")
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.e("BookshelfVM", "主动校验服务器连通失败: $baseUrl, 已隐藏远程漫画: ${e.message}")
                    _isServerReachable.value = false
                }
            }
        }
    }

    // 自动刮削相关状态
    private val _autoScrapeState = MutableStateFlow<AutoScrapeState>(AutoScrapeState.Idle)
    val autoScrapeState = _autoScrapeState.asStateFlow()

    /**
     * 一键自动层层 SMART_FALLBACK 刷射并自动应用最佳第一条匹配结果，放山无人等待
     */
    fun autoScrape(comic: ComicEntity) {
        viewModelScope.launch {
            _autoScrapeState.value = AutoScrapeState.Loading(comic.id)
            when (val result = MetadataScraper.autoScrape(getApplication(), comic)) {
                is AutoScrapeResult.Applied ->
                    _autoScrapeState.value = AutoScrapeState.Done(comic.id)
                AutoScrapeResult.NoConfidentMatch ->
                    _autoScrapeState.value = AutoScrapeState.Error(
                        comic.id,
                        UiText.Res(R.string.scrape_no_match)
                    )
                is AutoScrapeResult.Failed ->
                    _autoScrapeState.value = AutoScrapeState.Error(comic.id, result.text)
            }
        }
    }

    fun resetComicProgress(comic: ComicEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.updateProgress(comic.id, 0, comic.totalPages, System.currentTimeMillis())
        }
    }

    fun deleteComic(comic: ComicEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            // [安全清理] 数据库记录删除前，先清理关联的物理封面缓存，防止存储泄漏
            comic.coverCachePath?.let { path ->
                if (!path.startsWith("http")) { // 仅清理本地产生的缓存图
                    val file = java.io.File(path)
                    if (file.exists()) file.delete()
                }
            }
            dao.delete(comic)
        }
    }

    /**
     * 物理级删除：从数据库移除，并尝试从本地磁盘/存储中永久删除文件
     */
    fun deleteComicAndFile(comic: ComicEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            // [安全清理] 先清理封面缓存
            comic.coverCachePath?.let { path ->
                if (!path.startsWith("http")) {
                    val file = java.io.File(path)
                    if (file.exists()) file.delete()
                }
            }
            
            if (comic.source == ComicSource.LOCAL) {
                try {
                    val uri = Uri.parse(comic.location)
                    if (uri.scheme == "content") {
                        // 使用 DocumentFile 处理 SAF（存储访问框架）删除逻辑
                        val doc = androidx.documentfile.provider.DocumentFile.fromSingleUri(getApplication(), uri)
                        if (doc?.exists() == true) {
                            val success = doc.delete()
                            if (!success) {
                                android.util.Log.e("BookshelfOps", "Physical delete failed for SAF Uri: $uri")
                            }
                        }
                    } else if (uri.scheme == "file" || comic.location.startsWith("/")) {
                        val path = uri.path ?: comic.location
                        val file = java.io.File(path)
                        if (file.exists()) {
                            file.delete()
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BookshelfOps", "Error deleting physical file: ${e.message}", e)
                }
            }
            // 无论物理文件删除是否成功，都从数据库中剥离索引，防止重复加载死循环
            dao.delete(comic)
        }
    }

    fun clearScrapeState() { _autoScrapeState.value = AutoScrapeState.Idle }

    fun saveCloudApi(url: String) {
        viewModelScope.launch {
            SettingsDataStore.saveComicApiBaseUrl(getApplication(), url)
        }
    }

    fun saveCloudToken(token: String) {
        viewModelScope.launch {
            SettingsDataStore.saveComicApiToken(getApplication(), token)
        }
    }

    /**
     * 从网络服务拉取远端漫画列表并同步到本地数据库
     */
    fun syncRemoteLibrary() {
        viewModelScope.launch {
            Log.d("BookshelfSync", "开始云端同步...")
            _autoScrapeState.value = AutoScrapeState.Loading(-1L)
            try {
                val context = getApplication<Application>()
                val baseUrl = SettingsDataStore.getComicApiBaseUrlFlow(context).firstOrNull()
                if (baseUrl.isNullOrBlank()) {
                    Log.w("BookshelfSync", "API 地址为空，取消同步")
                    _autoScrapeState.value = AutoScrapeState.Error(-1L, UiText.Res(R.string.error_remote_not_configured))
                    return@launch
                }
                
                Log.d("BookshelfSync", "使用 BaseURL: $baseUrl")

                val apiService = RetrofitClient.createService(
                    context = context,
                    baseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/",
                    serviceClass = ComicApiService::class.java
                )

                val remoteComics = apiService.getComics()
                if (remoteComics.size > RemoteResourceLimits.MAX_LIBRARY_ITEMS) {
                    throw LocalizedIllegalStateException(
                        UiText.Res(
                            R.string.error_remote_library_too_many,
                            listOf(remoteComics.size, RemoteResourceLimits.MAX_LIBRARY_ITEMS)
                        ),
                        "remote library item count out of range: ${remoteComics.size}"
                    )
                }
                val remoteIds = mutableSetOf<String>()
                val safeRemoteComics = remoteComics.mapNotNull { item ->
                    val safeId = try {
                        RemoteResourceLimits.validateComicId(item.id)
                    } catch (e: Exception) {
                        Log.w("BookshelfSync", "忽略非法远程漫画 ID", e)
                        return@mapNotNull null
                    }
                    val safePageCount = try {
                        RemoteResourceLimits.validatePageCount(
                            item.totalPages,
                            allowZero = !item.isReady
                        )
                    } catch (e: Exception) {
                        Log.w("BookshelfSync", "忽略页数异常的远程漫画: $safeId", e)
                        return@mapNotNull null
                    }
                    remoteIds += safeId
                    item.copy(id = safeId, totalPages = safePageCount)
                }
                Log.d("BookshelfSync", "获取到 ${remoteComics.size} 本远程漫画")
                
                withContext(Dispatchers.IO) {
                    // --- 自动清除已在云端物理删除的漫画记录 ---
                    val normalizedBaseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
                    val allLocalComics = dao.getAllComicsUnordered()
                    val localRemoteComics = allLocalComics.filter {
                        it.source == ComicSource.REMOTE && (it.uri?.startsWith(normalizedBaseUrl) == true)
                    }
                    val toDelete = localRemoteComics.filter { it.location !in remoteIds }
                    
                    toDelete.forEach { comic ->
                        Log.d("BookshelfSync", "自动清除云端已失效漫画: ${comic.title}")
                        // 清除本地封面图缓存以释放空间
                        comic.coverCachePath?.let { path ->
                            if (!path.startsWith("http")) {
                                val file = java.io.File(path)
                                if (file.exists()) file.delete()
                            }
                        }
                        dao.delete(comic)
                    }

                    // --- 插入或更新其余漫画 ---
                    safeRemoteComics.forEach { item ->
                        val existing = dao.getComicByLocation(item.id)
                        val remoteTitle = item.title
                            ?.takeIf { it.isNotBlank() }
                            ?: item.originalName.substringBeforeLast(".")
                        val remoteSeriesName = item.series
                            ?.takeIf { it.isNotBlank() }
                            ?: remoteTitle
                        
                        // 统一封面处理：拼接完整 URL
                        val absoluteCoverUrl = if (item.coverUrl.startsWith("http")) {
                            item.coverUrl
                        } else {
                            val relativePath = item.coverUrl.removePrefix("/")
                            "$normalizedBaseUrl$relativePath"
                        }

                        if (existing == null) {
                            Log.d("BookshelfSync", "新增漫画: ${item.originalName}")
                            val newComic = ComicEntity(
                                title = remoteTitle,
                                uri = absoluteCoverUrl,
                                extension = item.originalName.substringAfterLast(".", "cbr"),
                                totalPages = item.totalPages,
                                source = ComicSource.REMOTE,
                                location = item.id,
                                coverCachePath = absoluteCoverUrl,
                                seriesName = remoteSeriesName,
                                issueNumber = item.issueNumber?.toFloatOrNull(),
                                volumeNumber = item.volumeNumber?.toFloatOrNull(),
                                summary = item.summary,
                                authors = item.authors,
                                rating = item.rating,
                                genres = item.genres,
                                publisher = item.publisher,
                                year = item.year
                            )
                            dao.insert(newComic)
                        } else {
                            Log.d("BookshelfSync", "更新记录: ${item.originalName}")
                            val updated = existing.copy(
                                title = remoteTitle,
                                totalPages = item.totalPages,
                                coverCachePath = absoluteCoverUrl,
                                seriesName = remoteSeriesName,
                                issueNumber = item.issueNumber?.toFloatOrNull() ?: existing.issueNumber,
                                volumeNumber = item.volumeNumber?.toFloatOrNull() ?: existing.volumeNumber,
                                summary = item.summary ?: existing.summary,
                                authors = item.authors ?: existing.authors,
                                rating = item.rating ?: existing.rating,
                                genres = item.genres ?: existing.genres,
                                publisher = item.publisher ?: existing.publisher,
                                year = item.year ?: existing.year
                            )
                            dao.update(updated)
                        }
                    }
                }
                Log.d("BookshelfSync", "同步成功")
                _isServerReachable.value = true // 同步成功，说明服务器可达，更新状态以显示远程漫画
                _autoScrapeState.value = AutoScrapeState.Done(-1L)
            } catch (e: Exception) {
                Log.e("BookshelfSync", "同步失败: ${e.message}", e)
                _isServerReachable.value = false // 同步失败，判定服务器不可达，更新状态以隐藏远程漫画
                _autoScrapeState.value = AutoScrapeState.Error(
                    -1L,
                    UiText.Res(R.string.error_sync_failed, listOf(e.localizedMessage ?: ""))
                )
            }
        }
    }
    fun saveRemoteEnabled(enabled: Boolean) {
        viewModelScope.launch {
            SettingsDataStore.saveRemoteEnabled(getApplication(), enabled)
        }
    }

    fun getSeriesByName(name: String): Flow<SeriesGroupData?> {
        return groupedItems.map { items ->
            items.filterIsInstance<BookshelfItem.SeriesGroup>()
                .find { it.group.seriesName == name }
                ?.group
        }
    }

    /**
     * 删除所有来源为远端的漫画记录
     */

    fun clearRemoteLibrary() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                dao.deleteComicsBySource(ComicSource.REMOTE)
            }
        }
    }

    // ======= 合集管理逻辑 (Phase 3) =======

    fun createCollection(name: String) {
        viewModelScope.launch {
            val collection = xyz.sakulik.comic.model.db.CollectionEntity(name = name)
            collectionDao.insertCollection(collection)
        }
    }

    fun deleteCollection(collection: xyz.sakulik.comic.model.db.CollectionEntity) {
        viewModelScope.launch {
            collectionDao.deleteCollection(collection)
        }
    }

    fun addComicToCollection(collectionId: Long, comicId: Long) {
        viewModelScope.launch {
            collectionDao.addComicToCollection(xyz.sakulik.comic.model.db.CollectionComicCrossRef(collectionId, comicId))
        }
    }

    fun addComicsToCollection(collectionId: Long, comicIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            val crossRefs = comicIds.map { xyz.sakulik.comic.model.db.CollectionComicCrossRef(collectionId, it) }
            collectionDao.addComicsToCollection(crossRefs)
        }
    }

    fun addSeriesToCollection(collectionId: Long, seriesGroup: SeriesGroupData) {
        val comicIds = seriesGroup.books.map { it.id }
        addComicsToCollection(collectionId, comicIds)
    }

    /**
     * 拖拽合成/加入合集核心逻辑
     */
    fun combineItemsIntoCollection(draggedItem: BookshelfItem, targetItem: BookshelfItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val draggedComicIds = extractComicIds(draggedItem)
            val targetComicIds = extractComicIds(targetItem)

            when (targetItem) {
                is BookshelfItem.Collection -> {
                    val targetCollId = targetItem.collection.collection.id
                    addComicsToCollection(targetCollId, draggedComicIds)
                }
                is BookshelfItem.SingleComic, is BookshelfItem.SeriesGroup -> {
                    val suggestedName = when {
                        targetItem is BookshelfItem.SeriesGroup -> targetItem.group.seriesName
                        draggedItem is BookshelfItem.SeriesGroup -> draggedItem.group.seriesName
                        else -> getApplication<Application>().getString(R.string.collection_default_name)
                    }
                    val newCollId = collectionDao.insertCollection(xyz.sakulik.comic.model.db.CollectionEntity(name = suggestedName))
                    val allComicIds = (draggedComicIds + targetComicIds).distinct()
                    val crossRefs = allComicIds.map { xyz.sakulik.comic.model.db.CollectionComicCrossRef(newCollId, it) }
                    collectionDao.addComicsToCollection(crossRefs)
                }
            }
        }
    }

    private fun extractComicIds(item: BookshelfItem): List<Long> = when (item) {
        is BookshelfItem.SingleComic -> listOf(item.comic.id)
        is BookshelfItem.SeriesGroup -> item.group.books.map { it.id }
        is BookshelfItem.Collection -> item.collection.comics.map { it.id }
    }

    fun removeComicFromCollection(collectionId: Long, comicId: Long) {
        viewModelScope.launch {
            collectionDao.removeComicFromCollection(collectionId, comicId)
        }
    }

    fun renameCollection(id: Long, newName: String) {
        viewModelScope.launch {
            collectionDao.updateCollectionName(id, newName)
        }
    }

    fun updateCollectionCover(id: Long, comicId: Long) {
        viewModelScope.launch {
            collectionDao.updateCollectionCover(id, comicId)
        }
    }

    fun updateComicRemark(id: Long, remark: String) {
        viewModelScope.launch {
            dao.updateRemark(id, remark)
        }
    }

    /**
     * 更新漫画的所有元数据字段
     */
    fun updateComicMetadata(comic: ComicEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.update(comic)
        }
    }

}

// 辅助数据结构
data class Quadruple<out A, out B, out C, out D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
) : java.io.Serializable {
    override fun toString(): String = "($first, $second, $third, $fourth)"
}

sealed class AutoScrapeState {
    object Idle : AutoScrapeState()
    data class Loading(val comicId: Long) : AutoScrapeState()
    data class Done(val comicId: Long) : AutoScrapeState()
    data class Error(val comicId: Long, val text: UiText) : AutoScrapeState()
}

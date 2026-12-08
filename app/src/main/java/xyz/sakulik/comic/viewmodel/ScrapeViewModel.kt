package xyz.sakulik.comic.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.sakulik.comic.model.db.AppDatabase
import xyz.sakulik.comic.model.db.ComicDao
import xyz.sakulik.comic.model.db.ComicEntity
import xyz.sakulik.comic.model.db.ComicFormat
import xyz.sakulik.comic.model.metadata.FilenameCleaner
import xyz.sakulik.comic.model.metadata.MetadataRepository
import xyz.sakulik.comic.model.metadata.MetadataScraper
import xyz.sakulik.comic.model.metadata.ScrapeException
import xyz.sakulik.comic.model.metadata.ScrapeSource
import xyz.sakulik.comic.model.metadata.ScrapeStrategy
import xyz.sakulik.comic.model.metadata.ScrapedComicInfo
import xyz.sakulik.comic.utils.UiText
import xyz.sakulik.comic.utils.toUiText

enum class ScrapeStep {
    VOLUME, ISSUE
}

class ScrapeViewModel(
    application: Application,
    private val dao: ComicDao
) : AndroidViewModel(application) {
    private val repository = MetadataRepository(application)

    private val _isSearching = MutableStateFlow(false)
    val isSearching = _isSearching.asStateFlow()

    private val _searchResults = MutableStateFlow<List<ScrapedComicInfo>>(emptyList())
    val searchResults = _searchResults.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()

    private val _selectedStrategy = MutableStateFlow(ScrapeStrategy.SMART_FALLBACK)
    val selectedStrategy = _selectedStrategy.asStateFlow()

    /** 上一次搜索/抓取的错误；UI 据此区分请求失败与「没有结果」 */
    private val _error = MutableStateFlow<UiText?>(null)
    val error = _error.asStateFlow()

    // 多步状态管理
    private val _currentStep = MutableStateFlow(ScrapeStep.VOLUME)
    val currentStep = _currentStep.asStateFlow()

    private val _selectedVolume = MutableStateFlow<ScrapedComicInfo?>(null)
    val selectedVolume = _selectedVolume.asStateFlow()

    // 缓存目标漫画实体，用于后续更新数据库
    private var targetComic: ComicEntity? = null

    private val COLLECTED_FORMATS = setOf(
        ComicFormat.TPB,
        ComicFormat.HC,
        ComicFormat.OMNIBUS,
        ComicFormat.TANKOBON
    )

    fun loadAndInit(comicId: Long) {
        viewModelScope.launch {
            val comic = dao.getComicById(comicId) ?: return@launch
            targetComic = comic
            initSearch(comic)
        }
    }

    fun initSearch(comic: ComicEntity) {
        _searchQuery.value = FilenameCleaner.clean(comic.title)
        _searchResults.value = emptyList()
        _isSearching.value = false
        _currentStep.value = ScrapeStep.VOLUME
        _selectedVolume.value = null
        _selectedStrategy.value = ScrapeStrategy.SMART_FALLBACK
        _error.value = null
        // 加载后立即自动触发一次初扫，提升体验
        search()
    }

    fun onQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun onStrategyChanged(strategy: ScrapeStrategy) {
        _selectedStrategy.value = strategy
    }

    fun clearError() {
        _error.value = null
    }

    fun search() {
        val query = _searchQuery.value.trim()
        if (query.isEmpty()) return

        viewModelScope.launch {
            _isSearching.value = true
            _searchResults.value = emptyList()
            _currentStep.value = ScrapeStep.VOLUME
            _selectedVolume.value = null
            _error.value = null
            try {
                _searchResults.value = repository.searchComic(
                    keyword = query,
                    strategy = _selectedStrategy.value,
                    collectedEdition = targetComic?.format in COLLECTED_FORMATS
                )
            } catch (e: ScrapeException) {
                _error.value = e.uiText
            } catch (e: Exception) {
                _error.value = e.toUiText()
            } finally {
                _isSearching.value = false
            }
        }
    }

    // * 选择了系列后，立刻拉取该系列下的所有分期
    fun selectVolume(volume: ScrapedComicInfo) {
        val volumeId = volume.remoteId ?: return
        viewModelScope.launch {
            _isSearching.value = true
            _selectedVolume.value = volume
            _currentStep.value = ScrapeStep.ISSUE
            _error.value = null
            try {
                _searchResults.value = repository.getIssuesByVolumeId(volumeId)
            } catch (e: ScrapeException) {
                _error.value = e.uiText
                _searchResults.value = emptyList()
            } catch (e: Exception) {
                _error.value = e.toUiText()
                _searchResults.value = emptyList()
            } finally {
                _isSearching.value = false
            }
        }
    }

    fun goBackToVolumeSearch() {
        _currentStep.value = ScrapeStep.VOLUME
        _selectedVolume.value = null
        search() // 重新刷新搜索列表
    }

    /**
     * 将解析出的元数据应用到本地数据库，并下载封面图
     */
    fun applyMetadataBySelection(info: ScrapedComicInfo, onComplete: (Boolean) -> Unit) {
        val comic = targetComic ?: run {
            onComplete(false)
            return
        }
        val currentVol = _selectedVolume.value

        viewModelScope.launch(Dispatchers.IO) {
            // 两个源的搜索接口都只给基础字段，作者/题材/评分要按 id 补全
            val enriched = when (info.source) {
                ScrapeSource.BANGUMI -> repository.enrichBangumiDetail(info)
                ScrapeSource.COMIC_VINE -> repository.enrichComicVineDetail(info)
            }

            // 与自动刮削共用同一套封面下载与资源限制，避免手动路径 OOM
            val finalCoverPath = enriched.coverUrl?.let { url ->
                MetadataScraper.downloadCover(getApplication(), url)
            } ?: comic.coverCachePath

            // 合并逻辑：如果已经有了系列 (Volume)，则使用其标题
            val seriesName = currentVol?.title ?: enriched.title
            val issueTitle = if (currentVol != null) enriched.issueTitle else null
            val issueNumber = enriched.issueNumber ?: comic.issueNumber
            val volumeNumber = enriched.volumeNumber ?: comic.volumeNumber

            val updatedComic = comic.copy(
                seriesName = seriesName,
                issueTitle = if (issueTitle == seriesName) null else issueTitle, // 去重
                issueNumber = issueNumber,
                volumeNumber = volumeNumber,
                seriesVolumeNumber = enriched.seriesVolumeNumber ?: comic.seriesVolumeNumber,
                coverCachePath = finalCoverPath,
                remoteSeriesId = currentVol?.remoteId ?: enriched.remoteId,
                region = enriched.region,
                format = if (enriched.format != ComicFormat.UNKNOWN) enriched.format else comic.format,
                authors = enriched.authors.joinToString(", ").takeIf { it.isNotEmpty() }
                    ?: currentVol?.authors?.joinToString(", ")
                    ?: comic.authors,
                summary = enriched.summary ?: currentVol?.summary ?: comic.summary,
                genres = enriched.genres.joinToString(", ").takeIf { it.isNotEmpty() }
                    ?: currentVol?.genres?.joinToString(", ")
                    ?: comic.genres,
                publisher = enriched.publisher ?: currentVol?.publisher ?: comic.publisher,
                rating = enriched.rating ?: comic.rating,
                year = enriched.year ?: currentVol?.year ?: comic.year
            )
            dao.update(updatedComic)
            targetComic = updatedComic

            withContext(Dispatchers.Main) { onComplete(true) }
        }
    }
}

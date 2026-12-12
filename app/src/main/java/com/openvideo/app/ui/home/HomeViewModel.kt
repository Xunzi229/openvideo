package com.openvideo.app.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.app.PendingIntent
import com.openvideo.app.R
import com.openvideo.app.core.media.LocalMediaUriPolicy
import com.openvideo.app.core.metadata.MediaSmartListType
import com.openvideo.app.core.prefs.AppPrefs
import com.openvideo.app.data.local.FavoriteEntity
import com.openvideo.app.data.local.HistoryEntity
import com.openvideo.app.data.local.PlaylistDao
import com.openvideo.app.data.local.PlaylistEntity
import com.openvideo.app.data.model.VideoItem
import com.openvideo.app.data.repository.VideoRepository
import com.openvideo.app.data.scanner.VideoDeleteResult
import com.openvideo.app.data.scanner.VideoScanOutcome
import com.openvideo.app.ui.local.VideoFolderFilterPolicy
import com.openvideo.app.ui.local.VideoFolderGrouper
import com.openvideo.app.ui.local.VideoFolderSummary
import com.openvideo.app.ui.history.HistoryContinueWatchingLabels
import com.openvideo.app.ui.history.HistoryContinueWatchingPolicy
import com.openvideo.app.ui.playlist.PlaylistEditor
import android.net.Uri
import com.openvideo.app.ui.privacy.PrivacyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

enum class SortField(val labelRes: Int) {
    DATE(R.string.sort_by_date),
    NAME(R.string.sort_by_name),
    SIZE(R.string.sort_by_size),
    DURATION(R.string.sort_by_duration)
}

enum class ViewMode { LIST, GRID }

enum class HomeCategory { ALL, RECENT, FAVORITES }

@OptIn(FlowPreview::class)
internal fun Flow<String>.librarySearchQueries() = map { it.trim() }
    .distinctUntilChanged()
    .debounce { if (it.isEmpty()) 0L else 200L }

internal data class LibraryQuery(
    val videos: List<VideoItem>,
    val query: String,
    val filters: MediaLibraryAdvancedFilters,
    val field: SortField? = null,
    val ascending: Boolean = false
) {
    suspend fun applyLibraryFilters(): List<VideoItem> {
        val context = currentCoroutineContext()
        val nowEpochSec = System.currentTimeMillis() / 1000L
        val filtered = if (query.isBlank() && !filters.isActive()) videos else {
            videos.filterIndexed { index, video ->
                if (index % 128 == 0) context.ensureActive()
                MediaLibrarySearchPolicy.matchesLibrary(video, query, filters, nowEpochSec)
            }
        }
        if (field == null || filtered.size < 2) return filtered
        val comparator: Comparator<VideoItem> = when (field) {
            SortField.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            SortField.SIZE -> Comparator { left, right -> left.size.compareTo(right.size) }
            SortField.DURATION -> Comparator { left, right -> left.duration.compareTo(right.duration) }
            SortField.DATE -> Comparator { left, right -> left.dateAdded.compareTo(right.dateAdded) }
        }
        val order = if (ascending) comparator else comparator.reversed()
        if (field == SortField.DATE) {
            val ordered = (1 until filtered.size).all { index ->
                if (index % 128 == 0) context.ensureActive()
                order.compare(filtered[index - 1], filtered[index]) <= 0
            }
            if (ordered) return filtered
        }
        var comparisons = 0
        return filtered.sortedWith { left, right ->
            if (++comparisons % 1024 == 0) context.ensureActive()
            order.compare(left, right)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<LibraryQuery>.libraryResults() = mapLatest { request ->
    withContext(Dispatchers.Default) { request.applyLibraryFilters() }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repository: VideoRepository,
    private val appPrefs: AppPrefs,
    private val playlistDao: PlaylistDao,
    private val playlistEditor: PlaylistEditor,
    private val privacyManager: PrivacyManager
) : ViewModel() {

    private val continueWatchingLabels = HistoryContinueWatchingLabels.from(context.applicationContext)

    private val _videos = MutableStateFlow<List<VideoItem>>(emptyList())
    private val _scannedVideoCount = MutableStateFlow(0)
    private val _hiddenFilteredCount = MutableStateFlow(0)
    private val _hiddenFolders = MutableStateFlow<List<String>>(emptyList())
    private val _permissionDenied = MutableStateFlow(false)
    private val _scanError = MutableStateFlow(false)
    private val _searchQuery = MutableStateFlow("")
    private val searchQuery = _searchQuery.librarySearchQueries()
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    private val _advancedFilters = MutableStateFlow(MediaLibraryAdvancedFilters())
    val advancedFilters: StateFlow<MediaLibraryAdvancedFilters> = _advancedFilters
    val hasActiveAdvancedFilters: StateFlow<Boolean> = _advancedFilters
        .map { it.isActive() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    private val _sortField = MutableStateFlow(sortFieldFromPrefs(appPrefs.sortField))
    private val _sortAsc = MutableStateFlow(appPrefs.sortAsc)
    private val _categoryViewModes = MutableStateFlow(loadCategoryViewModes())
    private val _category = MutableStateFlow(HomeCategory.ALL)
    private val _selectedFolderKey = MutableStateFlow<String?>(null)
    private val _selectedSmartListType = MutableStateFlow<MediaSmartListType?>(null)
    private val _pinnedFolderKeys = MutableStateFlow(appPrefs.pinnedFolderKeys)

    val sortField: StateFlow<SortField> = _sortField
    val sortAsc: StateFlow<Boolean> = _sortAsc
    val categoryViewModes: StateFlow<Map<HomeCategory, ViewMode>> = _categoryViewModes
    val viewMode: StateFlow<ViewMode> = combine(_category, _categoryViewModes) { category, modes ->
        modes[category] ?: ViewMode.LIST
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ViewMode.LIST)
    val category: StateFlow<HomeCategory> = _category
    val selectedFolderKey: StateFlow<String?> = _selectedFolderKey
    val selectedSmartListType: StateFlow<MediaSmartListType?> = _selectedSmartListType
    val playlists: Flow<List<PlaylistEntity>> = playlistDao.getAll()

    private val historyRows = repository.getHistory()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)
    private val scannedById = _videos.map { videos -> videos.associateBy { it.id } }
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    private val recentCategoryVideos: Flow<List<VideoItem>> = combine(
        scannedById,
        historyRows,
        _hiddenFolders,
        _permissionDenied
    ) { scanned, history, hiddenFolders, permissionDenied ->
        videosFromHistory(scanned, history, hiddenFolders, permissionDenied)
    }.flowOn(Dispatchers.IO)

    private val favoriteCategoryVideos: Flow<List<VideoItem>> = combine(
        scannedById,
        repository.getFavorites(),
        _hiddenFolders,
        _permissionDenied
    ) { scanned, favorites, hiddenFolders, permissionDenied ->
        videosFromFavorites(scanned, favorites, hiddenFolders, permissionDenied)
    }.flowOn(Dispatchers.IO)

    val smartLists: StateFlow<List<HomeSmartListSection>> = combine(
        _videos,
        historyRows
    ) { videos, history ->
        HomeSmartListBuilder.build(
            videos = videos,
            history = history
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val smartFilteredAllCategoryVideos: Flow<List<VideoItem>> = combine(
        _videos,
        smartLists,
        selectedSmartListType
    ) { all, smartSections, selectedType ->
        if (selectedType == null) {
            all
        } else {
            smartSections.firstOrNull { section -> section.type == selectedType }?.videos ?: all
        }
    }.distinctUntilChanged { before, after -> before === after }

    private val allVideosForFolderChips = filteredSortedVideos(smartFilteredAllCategoryVideos)
    private val recentVideosForFolderChips = filteredRecentVideos(recentCategoryVideos)
    private val favoriteVideosForFolderChips = filteredSortedVideos(favoriteCategoryVideos)

    val allVideos = filterBySelectedFolder(allVideosForFolderChips)
    val recentVideos = filterBySelectedFolder(recentVideosForFolderChips)
    val favoriteVideos = filterBySelectedFolder(favoriteVideosForFolderChips)

    private val videosForFolderChips: StateFlow<List<VideoItem>> = combine(
        allVideosForFolderChips,
        recentVideosForFolderChips,
        favoriteVideosForFolderChips,
        _category
    ) { all, recent, favorites, category ->
        when (category) {
            HomeCategory.ALL -> all
            HomeCategory.RECENT -> recent
            HomeCategory.FAVORITES -> favorites
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<VideoFolderSummary>> = combine(
        videosForFolderChips,
        _pinnedFolderKeys
    ) { videos, pinnedKeys ->
        VideoFolderFilterPolicy.displayFolders(
            folders = VideoFolderGrouper.groupPaths(videos.map { it.libraryPath }),
            pinnedKeys = pinnedKeys
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentContinueWatchingBadges: StateFlow<Map<Long, ContinueWatchingBadge>> = combine(
        historyRows,
        scannedById
    ) { history, scanned ->
        val scannedIds = scanned.keys
        HistoryContinueWatchingPolicy.buildItems(
            history = history,
            labels = continueWatchingLabels,
            nowMs = System.currentTimeMillis(),
            isAvailable = { entity ->
                entity.videoId in scannedIds || LocalMediaUriPolicy.isPlayable(entity.path)
            }
        ).associate { item ->
            item.entity.videoId to ContinueWatchingBadge(
                watchedTimeLabel = item.watchedTimeLabel,
                progressLabel = item.progressLabel,
                isAvailable = item.isAvailable
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val videos: StateFlow<List<VideoItem>> = combine(
        allVideos, recentVideos, favoriteVideos, _category
    ) { all, recent, favorites, category ->
        when (category) {
            HomeCategory.ALL -> all
            HomeCategory.RECENT -> recent
            HomeCategory.FAVORITES -> favorites
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun filterBySelectedFolder(source: StateFlow<List<VideoItem>>) =
        combine(source, _selectedFolderKey) { videos, selectedFolderKey ->
            if (selectedFolderKey == null) videos
            else MediaLibraryPolicy.visibleVideos(videos, hiddenFolders = emptyList(), folderKey = selectedFolderKey)
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun filteredSortedVideos(
        source: Flow<List<VideoItem>>
    ): StateFlow<List<VideoItem>> = combine(
        source,
        searchQuery,
        _advancedFilters,
        _sortField,
        _sortAsc
    ) { list, query, filters, field, asc ->
        LibraryQuery(list, query, filters, field, asc)
    }.libraryResults().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun filteredRecentVideos(
        source: Flow<List<VideoItem>>
    ): StateFlow<List<VideoItem>> = combine(
        source,
        searchQuery,
        _advancedFilters
    ) { list, query, filters ->
        LibraryQuery(list, query, filters)
    }.libraryResults().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading
    private val _scanProgress = MutableStateFlow<MediaLibraryScanProgress?>(null)
    val scanProgress: StateFlow<MediaLibraryScanProgress?> = _scanProgress
    val emptyState: StateFlow<MediaLibraryEmptyState> = combine(
        _isLoading,
        _scannedVideoCount,
        videos,
        _hiddenFilteredCount,
        _permissionDenied,
        _scanError,
        _category,
        _selectedFolderKey,
        _selectedSmartListType,
        searchQuery,
        _advancedFilters
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val visibleVideos = values[2] as List<VideoItem>
        val category = values[6] as HomeCategory
        val selectedFolderKey = values[7] as String?
        val selectedSmartListType = values[8] as MediaSmartListType?
        val query = values[9] as String
        val filters = values[10] as MediaLibraryAdvancedFilters
        val smartListIsActive = category == HomeCategory.ALL && selectedSmartListType != null
        MediaLibraryPolicy.emptyState(
            isLoading = values[0] as Boolean,
            scannedCount = values[1] as Int,
            visibleCount = visibleVideos.size,
            hiddenFilteredCount = values[3] as Int,
            permissionDenied = values[4] as Boolean,
            scanError = values[5] as Boolean,
            category = category,
            hasActiveUserFilter = selectedFolderKey != null || smartListIsActive ||
                query.isNotBlank() || filters.isActive()
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MediaLibraryEmptyState.LOADING)

    init {
        observeVideos()
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setAdvancedFilters(filters: MediaLibraryAdvancedFilters) {
        _advancedFilters.value = filters
    }

    fun clearAdvancedFilters() {
        _advancedFilters.value = MediaLibraryAdvancedFilters()
    }

    fun setSortField(field: SortField) {
        _sortField.value = field
        appPrefs.sortField = field.name.lowercase()
    }

    fun toggleSortOrder() {
        _sortAsc.value = !_sortAsc.value
        appPrefs.sortAsc = _sortAsc.value
    }

    fun setViewMode(mode: ViewMode) {
        val currentCategory = _category.value
        _categoryViewModes.value = _categoryViewModes.value + (currentCategory to mode)
        saveViewModeForCategory(currentCategory, mode)
    }

    fun setCategory(category: HomeCategory) {
        _category.value = category
        if (category != HomeCategory.ALL) {
            _selectedSmartListType.value = null
        }
    }

    fun setFolderFilter(folderKey: String?) {
        _selectedFolderKey.value = folderKey
    }

    fun setSmartListFilter(type: MediaSmartListType?) {
        _selectedSmartListType.value = type
        _selectedFolderKey.value = null
    }

    fun recordNetworkRecentUrl(normalizedUrl: String, title: String) {
        viewModelScope.launch { repository.recordNetworkRecentUrl(normalizedUrl, title) }
    }

    fun clearNetworkRecentUrls() {
        viewModelScope.launch { repository.clearNetworkRecentUrls() }
    }

    fun togglePinnedFolder(folderKey: String) {
        val updated = VideoFolderFilterPolicy.togglePinned(_pinnedFolderKeys.value, folderKey)
        _pinnedFolderKeys.value = updated
        appPrefs.pinnedFolderKeys = updated
    }

    private fun sortFieldFromPrefs(key: String): SortField {
        return when (key) {
            "name" -> SortField.NAME
            "size" -> SortField.SIZE
            "duration" -> SortField.DURATION
            else -> SortField.DATE
        }
    }

    private fun viewModeFromPrefs(key: String): ViewMode {
        return when (key) {
            "grid" -> ViewMode.GRID
            else -> ViewMode.LIST
        }
    }

    private fun loadCategoryViewModes(): Map<HomeCategory, ViewMode> {
        return mapOf(
            HomeCategory.ALL to viewModeFromPrefs(appPrefs.homeAllViewMode),
            HomeCategory.RECENT to viewModeFromPrefs(appPrefs.homeRecentViewMode),
            HomeCategory.FAVORITES to viewModeFromPrefs(appPrefs.homeFavoriteViewMode)
        )
    }

    private fun saveViewModeForCategory(category: HomeCategory, mode: ViewMode) {
        val key = mode.name.lowercase()
        when (category) {
            HomeCategory.ALL -> appPrefs.homeAllViewMode = key
            HomeCategory.RECENT -> appPrefs.homeRecentViewMode = key
            HomeCategory.FAVORITES -> appPrefs.homeFavoriteViewMode = key
        }
    }

    fun loadVideos() {
        _isLoading.value = true
        _scanProgress.value = null
        repository.refreshLocalVideos()
    }

    fun refreshAccessIfNeeded() = repository.refreshLocalAccessIfNeeded()

    private fun observeVideos() {
        _isLoading.value = true
        viewModelScope.launch {
            combine(repository.scanLocalVideos(), privacyManager.hiddenFolders, ::Pair).collect { (outcome, hiddenFolders) ->
                when (outcome) {
                    is VideoScanOutcome.Progress -> {
                        _scanProgress.value = MediaLibraryScanProgress(outcome.scannedCount)
                    }
                    VideoScanOutcome.PermissionDenied -> {
                        _scanProgress.value = null
                        _permissionDenied.value = true
                        _scanError.value = false
                        _videos.value = emptyList()
                        _scannedVideoCount.value = 0
                        _isLoading.value = false
                    }
                    is VideoScanOutcome.Error -> {
                        _scanProgress.value = null
                        _permissionDenied.value = false
                        _scanError.value = true
                        _isLoading.value = false
                    }
                    is VideoScanOutcome.Success -> {
                        _scanProgress.value = null
                        _permissionDenied.value = false
                        _scanError.value = false
                        val list = outcome.videos
                        val (visibleVideos, availableFolderKeys) = withContext(Dispatchers.Default) {
                            val visible = MediaLibraryPolicy.visibleVideos(list, hiddenFolders)
                            visible to visible.mapTo(HashSet()) { VideoFolderGrouper.folderKey(it.libraryPath) }
                        }
                        _hiddenFolders.value = hiddenFolders
                        _scannedVideoCount.value = list.size
                        _hiddenFilteredCount.value = list.size - visibleVideos.size
                        val prunedPinned = VideoFolderFilterPolicy.prunePinnedKeys(
                            pinnedKeys = _pinnedFolderKeys.value,
                            availableKeys = availableFolderKeys
                        )
                        if (outcome.hasFullAccess && prunedPinned != _pinnedFolderKeys.value) {
                            _pinnedFolderKeys.value = prunedPinned
                            appPrefs.pinnedFolderKeys = prunedPinned
                        }
                        val validFolderKey = MediaLibraryPolicy.validFolderKey(
                            selectedFolderKey = _selectedFolderKey.value,
                            folderKeys = availableFolderKeys.toList()
                        )
                        if (validFolderKey != _selectedFolderKey.value) {
                            _selectedFolderKey.value = validFolderKey
                        }
                        _videos.value = visibleVideos
                        _isLoading.value = false
                    }
                }
            }
        }
    }

    fun toggleFavorite(video: VideoItem) {
        viewModelScope.launch {
            repository.toggleFavorite(video)
        }
    }

    suspend fun isFavorite(videoId: Long): Boolean = repository.isFavorite(videoId)

    fun deleteVideo(video: VideoItem) {
        viewModelScope.launch {
            if (repository.deleteVideo(video)) {
                _videos.value = _videos.value.filter { it.id != video.id }
            }
        }
    }

    fun deleteVideos(videos: List<VideoItem>) {
        viewModelScope.launch {
            val ids = videos
                .filter { repository.deleteVideo(it) }
                .map { it.id }
                .toSet()
            if (ids.isNotEmpty()) {
                _videos.value = _videos.value.filter { it.id !in ids }
            }
        }
    }

    fun deleteVideosWithResult(videos: List<VideoItem>, onResult: (VideoDeleteResult) -> Unit) {
        viewModelScope.launch {
            val result = repository.deleteVideos(videos)
            if (result is VideoDeleteResult.Deleted && result.uris.isNotEmpty()) {
                val deletedUris = result.uris
                _videos.value = _videos.value.filter { it.uri !in deletedUris }
            }
            onResult(result)
        }
    }

    fun createDeleteRequest(videos: List<VideoItem>): PendingIntent? {
        return repository.createDeleteRequest(videos)
    }

    fun addToPlaylist(playlistId: Long, video: VideoItem) {
        viewModelScope.launch {
            playlistEditor.addToPlaylist(playlistId, video)
        }
    }

    fun createPlaylistWithVideo(name: String, video: VideoItem) {
        viewModelScope.launch {
            playlistEditor.createPlaylistWithVideo(name, video)
        }
    }

    private fun videosFromHistory(
        scannedById: Map<Long, VideoItem>,
        history: List<HistoryEntity>,
        hiddenFolders: List<String>,
        permissionDenied: Boolean
    ): List<VideoItem> {
        return history
            .sortedByDescending { it.timestamp }
            .mapNotNull { item ->
                scannedById[item.videoId]?.copy(dateAdded = item.timestamp / 1000)
                    ?: item.toVideoItem().takeIf { video ->
                        MediaLibraryPolicy.shouldExposeStoredFallback(
                            path = video.path,
                            hiddenFolders = hiddenFolders,
                            permissionDenied = permissionDenied,
                            localFileExists = { candidatePath -> File(candidatePath).exists() }
                        )
                    }
            }
    }

    private fun videosFromFavorites(
        scannedById: Map<Long, VideoItem>,
        favorites: List<FavoriteEntity>,
        hiddenFolders: List<String>,
        permissionDenied: Boolean
    ): List<VideoItem> {
        return favorites
            .sortedByDescending { it.timestamp }
            .mapNotNull { item ->
                scannedById[item.videoId]?.copy(dateAdded = item.timestamp / 1000)
                    ?: item.toVideoItem().takeIf { video ->
                        MediaLibraryPolicy.shouldExposeStoredFallback(
                            path = video.path,
                            hiddenFolders = hiddenFolders,
                            permissionDenied = permissionDenied,
                            localFileExists = { candidatePath -> File(candidatePath).exists() }
                        )
                    }
            }
    }

    private fun HistoryEntity.toVideoItem(): VideoItem = VideoItem(
        id = videoId,
        title = title,
        path = path,
        uri = storedUri(path),
        duration = duration,
        size = 0,
        width = 0,
        height = 0,
        dateAdded = timestamp / 1000,
        thumbnailUri = null
    )

    private fun FavoriteEntity.toVideoItem(): VideoItem = VideoItem(
        id = videoId,
        title = title,
        path = path,
        uri = storedUri(path),
        duration = duration,
        size = 0,
        width = 0,
        height = 0,
        dateAdded = timestamp / 1000,
        thumbnailUri = null
    )

    private fun storedUri(path: String): Uri {
        return when {
            path.startsWith("content://") || path.startsWith("file://") -> Uri.parse(path)
            else -> Uri.fromFile(File(path))
        }
    }
}

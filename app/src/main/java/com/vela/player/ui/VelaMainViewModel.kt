package com.vela.player.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vela.player.VelaPlayerApp
import com.vela.player.data.downloader.AnalyzedMedia
import com.vela.player.data.downloader.DownloadFormatChoice
import com.vela.player.data.downloader.DownloadJob
import com.vela.player.data.local.MediaItemEntity
import com.vela.player.data.local.MediaType
import com.vela.player.data.local.UserSettings
import com.vela.player.ui.theme.ThemeMode
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

enum class GalleryScopeFilter(val label: String) {
    ALL("All"),
    STARRED("Starred")
}

enum class GalleryTypeFilter(val label: String) {
    ALL("Everything"),
    VIDEO("Videos"),
    AUDIO("Audio"),
    IMAGE("Images")
}

data class DownloaderUiState(
    val urlInput: String = "",
    val isAnalyzing: Boolean = false,
    val analyzedMedia: AnalyzedMedia? = null,
    val selectedChoice: DownloadFormatChoice? = null,
    val showFormatPicker: Boolean = false,
    val showInstagramLogin: Boolean = false,
    val snackbarMessage: String? = null
)

class VelaMainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as VelaPlayerApp
    private val mediaDao = app.database.mediaDao()
    private val prefs = app.preferences

    val engineReady: StateFlow<Boolean> = app.engineReady
    val engineError: StateFlow<String?> = app.engineError
    val downloadJobs: StateFlow<List<DownloadJob>> = app.downloadRepository.jobs

    val settings: StateFlow<UserSettings> = prefs.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings()
    )

    val totalCount: StateFlow<Int> = mediaDao.observeTotalCount().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0
    )

    val starredCount: StateFlow<Int> = mediaDao.observeStarredCount().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0
    )

    // Gallery filters
    private val _galleryScope = MutableStateFlow(GalleryScopeFilter.STARRED)
    val galleryScope: StateFlow<GalleryScopeFilter> = _galleryScope.asStateFlow()

    private val _galleryType = MutableStateFlow(GalleryTypeFilter.ALL)
    val galleryType: StateFlow<GalleryTypeFilter> = _galleryType.asStateFlow()

    private val _gallerySearch = MutableStateFlow("")
    val gallerySearch: StateFlow<String> = _gallerySearch.asStateFlow()

    private val _isScanningDevice = MutableStateFlow(false)
    val isScanningDevice: StateFlow<Boolean> = _isScanningDevice.asStateFlow()

    val filteredGalleryItems: StateFlow<List<MediaItemEntity>> = combine(
        mediaDao.observeAll(),
        _galleryScope,
        _galleryType,
        _gallerySearch
    ) { items, scopeFilter, typeFilter, query ->
        val trimmed = query.trim().lowercase()
        items.filter { item ->
            val matchesScope = scopeFilter == GalleryScopeFilter.ALL || item.isStarred
            val matchesType = when (typeFilter) {
                GalleryTypeFilter.ALL -> true
                GalleryTypeFilter.VIDEO -> item.parsedMediaType == MediaType.VIDEO
                GalleryTypeFilter.AUDIO -> item.parsedMediaType == MediaType.AUDIO
                GalleryTypeFilter.IMAGE -> item.parsedMediaType == MediaType.IMAGE
            }
            val matchesSearch = trimmed.isEmpty() ||
                item.title.lowercase().contains(trimmed) ||
                item.parsedSource.label.lowercase().contains(trimmed)
            matchesScope && matchesType && matchesSearch
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    // Downloader UI state
    private val _downloaderState = MutableStateFlow(DownloaderUiState())
    val downloaderState: StateFlow<DownloaderUiState> = _downloaderState.asStateFlow()
    private var analyzeJob: Job? = null

    // Settings status feedback
    private val _isUpdatingEngine = MutableStateFlow(false)
    val isUpdatingEngine: StateFlow<Boolean> = _isUpdatingEngine.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    val cookieStore get() = app.instagramCookieStore

    init {
        // Sync persisted Instagram login badge with actual cookie store on startup
        viewModelScope.launch {
            val loggedIn = withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.instagramCookieStore.hasValidSession()
            }
            prefs.setIgLoggedIn(loggedIn)
        }
    }

    // --- Gallery Controls ---
    fun setGalleryScope(scope: GalleryScopeFilter) {
        _galleryScope.value = scope
    }

    fun setGalleryType(type: GalleryTypeFilter) {
        _galleryType.value = type
    }

    fun setGallerySearch(query: String) {
        _gallerySearch.value = query
    }

    fun toggleStar(item: MediaItemEntity) {
        viewModelScope.launch {
            mediaDao.setStarred(item.id, !item.isStarred)
        }
    }

    fun hideMediaItem(item: MediaItemEntity) {
        viewModelScope.launch {
            mediaDao.setHidden(item.id, true)
            _statusBanner.value = "Removed \"${item.title}\" from library"
        }
    }

    fun deleteMediaFile(item: MediaItemEntity, onNeedsUserConsent: (android.net.Uri) -> Unit) {
        viewModelScope.launch {
            val deleted = withContext(kotlinx.coroutines.Dispatchers.IO) {
                deleteUnderlyingFile(item)
            }
            when (deleted) {
                FileDeleteResult.DELETED -> {
                    mediaDao.deleteById(item.id)
                    _statusBanner.value = "Deleted \"${item.title}\""
                }
                FileDeleteResult.MISSING -> {
                    mediaDao.deleteById(item.id)
                    _statusBanner.value = "Removed \"${item.title}\""
                }
                FileDeleteResult.NEEDS_CONSENT -> {
                    val uri = item.filePath.takeIf { it.startsWith("content://") }?.let { android.net.Uri.parse(it) }
                    if (uri != null) onNeedsUserConsent(uri) else {
                        _statusBanner.value = "Couldn't delete \"${item.title}\""
                    }
                }
                FileDeleteResult.FAILED -> {
                    _statusBanner.value = "Couldn't delete \"${item.title}\""
                }
            }
        }
    }

    fun onDeleteRequestGranted(itemId: Long, title: String) {
        viewModelScope.launch {
            mediaDao.deleteById(itemId)
            _statusBanner.value = "Deleted \"$title\""
        }
    }

    private enum class FileDeleteResult { DELETED, MISSING, NEEDS_CONSENT, FAILED }

    private fun deleteUnderlyingFile(item: MediaItemEntity): FileDeleteResult {
        return try {
            if (item.filePath.startsWith("content://")) {
                val uri = android.net.Uri.parse(item.filePath)
                val rows = app.contentResolver.delete(uri, null, null)
                if (rows > 0) FileDeleteResult.DELETED else FileDeleteResult.MISSING
            } else {
                val file = File(item.filePath)
                when {
                    !file.exists() -> FileDeleteResult.MISSING
                    file.delete() -> FileDeleteResult.DELETED
                    else -> FileDeleteResult.FAILED
                }
            }
        } catch (_: SecurityException) {
            FileDeleteResult.NEEDS_CONSENT
        } catch (_: Throwable) {
            FileDeleteResult.FAILED
        }
    }

    fun scanDeviceVideos(announce: Boolean = true) {
        if (_isScanningDevice.value) return
        viewModelScope.launch {
            _isScanningDevice.value = true
            try {
                app.mediaLibrarySync.startObservingIfPermitted()
                val result = app.mediaLibrarySync.sync()
                if (announce) {
                    _statusBanner.value = when {
                        result.skippedNoPermission -> "Allow media access to sync the library"
                        result.inserted > 0 || result.removed > 0 ->
                            "Library synced • ${result.inserted} added • ${result.removed} removed"
                        else -> "Library is up to date"
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _statusBanner.value = "Couldn't sync library: ${err.message?.take(80) ?: "unknown error"}"
            } finally {
                _isScanningDevice.value = false
            }
        }
    }

    fun onMediaPermissionResult(granted: Boolean) {
        if (granted) {
            scanDeviceVideos()
        } else {
            _statusBanner.value = "Media access is required to keep the library in sync"
        }
    }

    // --- Downloader Controls ---
    fun updateUrlInput(input: String) {
        _downloaderState.value = _downloaderState.value.copy(
            urlInput = input,
            analyzedMedia = null,
            selectedChoice = null,
            showFormatPicker = false,
            snackbarMessage = null
        )
    }

    fun handleSharedLink(sharedText: String) {
        val extracted = app.linkAnalyzer.extractSupportedUrl(sharedText) ?: sharedText.trim()
        _downloaderState.value = _downloaderState.value.copy(urlInput = extracted)
        analyzeCurrentLink()
    }

    fun analyzeCurrentLink() {
        val raw = _downloaderState.value.urlInput.trim()
        if (raw.isEmpty()) return

        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch {
            _downloaderState.value = _downloaderState.value.copy(
                isAnalyzing = true,
                analyzedMedia = null,
                selectedChoice = null,
                showFormatPicker = false,
                snackbarMessage = null
            )
            val ready = withTimeoutOrNull(25_000L) {
                app.engineReady.first { it }
                true
            } ?: false
            if (!ready) {
                _downloaderState.value = _downloaderState.value.copy(
                    isAnalyzing = false,
                    analyzedMedia = AnalyzedMedia(
                        url = raw,
                        platform = app.linkAnalyzer.detectPlatform(raw),
                        title = "Engine still starting",
                        errorMessage = app.engineError.value
                            ?: "The download engine is still starting. Wait a moment and try again."
                    )
                )
                return@launch
            }
            val result = app.linkAnalyzer.analyze(raw)
            _downloaderState.value = _downloaderState.value.copy(
                isAnalyzing = false,
                analyzedMedia = result,
                selectedChoice = null,
                showFormatPicker = result.formatChoices.isNotEmpty() && result.errorMessage == null,
                showInstagramLogin = false
            )
        }
    }

    fun selectDownloadChoice(choice: DownloadFormatChoice) {
        _downloaderState.value = _downloaderState.value.copy(
            selectedChoice = choice,
            showFormatPicker = false
        )
    }

    fun openFormatPicker() {
        if (_downloaderState.value.analyzedMedia?.formatChoices?.isNotEmpty() == true) {
            _downloaderState.value = _downloaderState.value.copy(showFormatPicker = true)
        }
    }

    fun dismissFormatPicker() {
        _downloaderState.value = _downloaderState.value.copy(showFormatPicker = false)
    }

    fun startSelectedDownload() {
        val state = _downloaderState.value
        val analyzed = state.analyzedMedia ?: return
        val choice = state.selectedChoice ?: run {
            openFormatPicker()
            return
        }
        if (analyzed.formatChoices.isEmpty()) return

        app.downloadRepository.enqueueDownload(analyzed, choice)
        _statusBanner.value = "Downloading ${analyzed.title} (${choice.label})"
    }

    fun cancelDownload(jobId: String) {
        app.downloadRepository.cancelJob(jobId)
    }

    fun dismissDownload(jobId: String) {
        app.downloadRepository.dismissJob(jobId)
    }

    fun openInstagramLogin() {
        _downloaderState.value = _downloaderState.value.copy(showInstagramLogin = true)
    }

    fun closeInstagramLogin() {
        _downloaderState.value = _downloaderState.value.copy(showInstagramLogin = false)
    }

    fun onInstagramAuthenticated() {
        viewModelScope.launch {
            prefs.setIgLoggedIn(true)
            _downloaderState.value = _downloaderState.value.copy(showInstagramLogin = false)
            _statusBanner.value = "Instagram connected — retrying link"
            if (_downloaderState.value.urlInput.isNotBlank()) {
                analyzeCurrentLink()
            }
        }
    }

    // --- Settings Controls ---
    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefs.setThemeMode(mode) }
    }

    fun setDefaultQuality(qualityId: String) {
        viewModelScope.launch { prefs.setDefaultQuality(qualityId) }
    }

    fun logoutInstagram() {
        viewModelScope.launch {
            app.instagramCookieStore.clearSession()
            prefs.setIgLoggedIn(false)
            _statusBanner.value = "Signed out of Instagram and cleared local cookies"
        }
    }

    fun updateYtDlpEngine() {
        if (_isUpdatingEngine.value) return
        viewModelScope.launch {
            _isUpdatingEngine.value = true
            val result = runCatching { app.downloadRepository.updateYtDlpEngine() }
            _isUpdatingEngine.value = false
            result.onSuccess { status ->
                prefs.setLastYtdlpUpdateMs(System.currentTimeMillis())
                _statusBanner.value = when (status) {
                    YoutubeDL.UpdateStatus.DONE -> "yt-dlp engine updated to latest release"
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "yt-dlp engine is already up to date"
                    null -> "Update check finished"
                }
            }.onFailure { err ->
                _statusBanner.value = "Engine update failed: ${err.message?.take(80) ?: "network error"}"
            }
        }
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }
}

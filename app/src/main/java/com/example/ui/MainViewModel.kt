package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.AppThemeMode
import com.example.data.model.NewsArticle
import com.example.data.model.NewsCategory
import com.example.data.model.ReaderFontSize
import com.example.data.model.ReleaseInfo
import com.example.data.model.UserPreferences
import com.example.data.repository.NewsRepository
import com.example.util.SharedArticlePayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data object UpToDate : UpdateCheckState
    data class UpdateAvailable(val releaseInfo: ReleaseInfo) : UpdateCheckState
    data class Error(val message: String) : UpdateCheckState
}

data class DeepLinkTarget(
    val articleId: String,
    val isFromDeepLink: Boolean = true
)

class MainViewModel(
    private val newsRepository: NewsRepository,
    private val preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val _selectedCategory = MutableStateFlow(NewsCategory.ALL)
    val selectedCategory: StateFlow<NewsCategory> = _selectedCategory.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastUpdatedEpochMs = MutableStateFlow<Long?>(null)
    val lastUpdatedEpochMs: StateFlow<Long?> = _lastUpdatedEpochMs.asStateFlow()

    private val _feedStatusMessage = MutableStateFlow<String?>(null)
    val feedStatusMessage: StateFlow<String?> = _feedStatusMessage.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val updateState: StateFlow<UpdateCheckState> = _updateState.asStateFlow()

    private val _pendingDeepLink = MutableStateFlow<DeepLinkTarget?>(null)
    val pendingDeepLink: StateFlow<DeepLinkTarget?> = _pendingDeepLink.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = UserPreferences()
        )

    val filteredArticles: StateFlow<List<NewsArticle>> = combine(
        newsRepository.observeAllArticles(),
        _selectedCategory,
        _searchQuery,
        preferences
    ) { articles, category, query, prefs ->
        val trimmedQuery = query.trim()
        articles.filter { article ->
            val sourceEnabled = article.sourceId !in prefs.disabledSourceIds || article.sourceId == "shared"
            val categoryMatch = category == NewsCategory.ALL || article.category == category.name
            val queryMatch = trimmedQuery.isBlank() ||
                article.title.contains(trimmedQuery, ignoreCase = true) ||
                article.summary.contains(trimmedQuery, ignoreCase = true) ||
                article.sourceName.contains(trimmedQuery, ignoreCase = true)
            sourceEnabled && categoryMatch && queryMatch
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val bookmarkedArticles: StateFlow<List<NewsArticle>> = newsRepository.observeBookmarkedArticles()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    init {
        refreshFeeds()
    }

    fun refreshFeeds() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            _feedStatusMessage.value = null
            try {
                val currentPrefs = preferencesRepository.preferencesFlow.first()
                val outcome = newsRepository.refreshFeeds(currentPrefs.disabledSourceIds)
                if (outcome.succeededSources > 0) {
                    _lastUpdatedEpochMs.value = System.currentTimeMillis()
                    if (outcome.failedSources > 0) {
                        _feedStatusMessage.value = "برخی منابع خبری موقتاً در دسترس نبودند"
                    }
                } else if (outcome.failedSources > 0) {
                    _feedStatusMessage.value = "اتصال به منابع خبری برقرار نشد؛ نمایش خبرهای ذخیره‌شده"
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun selectCategory(category: NewsCategory) {
        _selectedCategory.value = category
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleBookmark(article: NewsArticle) {
        viewModelScope.launch {
            newsRepository.toggleBookmark(article)
            val message = if (article.isBookmarked) "از نشان‌شده‌ها حذف شد" else "در نشان‌شده‌ها ذخیره شد"
            _snackbarEvents.tryEmit(message)
        }
    }

    fun observeArticle(id: String): Flow<NewsArticle?> = newsRepository.observeArticleById(id)

    fun toggleSourceEnabled(sourceId: String, enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.toggleSourceEnabled(sourceId, enabled)
            if (enabled) {
                refreshFeeds()
            }
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            preferencesRepository.setThemeMode(mode)
        }
    }

    fun setReaderFontSize(size: ReaderFontSize) {
        viewModelScope.launch {
            preferencesRepository.setReaderFontSize(size)
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            newsRepository.clearCache()
            _snackbarEvents.tryEmit("حافظه موقت خبرها پاک شد")
        }
    }

    fun checkForUpdates() {
        if (_updateState.value is UpdateCheckState.Checking) return
        viewModelScope.launch {
            _updateState.value = UpdateCheckState.Checking
            val result = newsRepository.checkLatestRelease()
            _updateState.value = result.fold(
                onSuccess = { release ->
                    if (release.versionCode > BuildConfig.VERSION_CODE) {
                        UpdateCheckState.UpdateAvailable(release)
                    } else {
                        UpdateCheckState.UpToDate
                    }
                },
                onFailure = {
                    UpdateCheckState.Error("امکان بررسی نسخه جدید در حال حاضر وجود ندارد")
                }
            )
        }
    }

    fun handleDeepLink(payload: SharedArticlePayload) {
        viewModelScope.launch {
            val resolved = newsRepository.resolveOrCreateSharedArticle(payload)
            _pendingDeepLink.value = DeepLinkTarget(articleId = resolved.id, isFromDeepLink = true)
        }
    }

    fun consumePendingDeepLink() {
        _pendingDeepLink.value = null
    }

    class Factory(
        private val newsRepository: NewsRepository,
        private val preferencesRepository: UserPreferencesRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(newsRepository, preferencesRepository) as T
        }
    }
}

package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.FootballMatch
import com.example.data.model.MatchPhase
import com.example.data.model.StreamResolutionResult
import com.example.data.remote.FootballLiveClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class FootballFilter(val labelFa: String) {
    ALL("همه بازی‌ها"),
    LIVE_ONLY("زنده / در جریان"),
    UPCOMING("آغاز نشده"),
    FINISHED("پایان یافته")
}

sealed interface PlayerResolutionUiState {
    data object Idle : PlayerResolutionUiState
    data object Loading : PlayerResolutionUiState
    data class Ready(val result: StreamResolutionResult) : PlayerResolutionUiState
}

class FootballLiveViewModel(
    private val client: FootballLiveClient = FootballLiveClient()
) : ViewModel() {

    private val _allMatches = MutableStateFlow<List<FootballMatch>>(emptyList())
    private val _selectedFilter = MutableStateFlow(FootballFilter.ALL)
    val selectedFilter: StateFlow<FootballFilter> = _selectedFilter.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _lastUpdatedEpochMs = MutableStateFlow<Long?>(null)
    val lastUpdatedEpochMs: StateFlow<Long?> = _lastUpdatedEpochMs.asStateFlow()

    private val _sourceStatusBanner = MutableStateFlow<String?>(null)
    val sourceStatusBanner: StateFlow<String?> = _sourceStatusBanner.asStateFlow()

    private val _selectedMatch = MutableStateFlow<FootballMatch?>(null)
    val selectedMatch: StateFlow<FootballMatch?> = _selectedMatch.asStateFlow()

    private val _playerResolution = MutableStateFlow<PlayerResolutionUiState>(PlayerResolutionUiState.Idle)
    val playerResolution: StateFlow<PlayerResolutionUiState> = _playerResolution.asStateFlow()

    val filteredMatches: StateFlow<List<FootballMatch>> = combine(
        _allMatches,
        _selectedFilter
    ) { list, filter ->
        when (filter) {
            FootballFilter.ALL -> list
            FootballFilter.LIVE_ONLY -> list.filter {
                it.phase == MatchPhase.LIVE ||
                    it.phase == MatchPhase.HALF_TIME ||
                    it.phase == MatchPhase.PENALTIES ||
                    it.phase == MatchPhase.PAUSED ||
                    it.hasFootballiLiveFlag ||
                    it.hasFootball360LiveFlag
            }
            FootballFilter.UPCOMING -> list.filter { it.phase == MatchPhase.NOT_STARTED }
            FootballFilter.FINISHED -> list.filter { it.phase == MatchPhase.FINISHED }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    init {
        refreshMatches()
        viewModelScope.launch {
            while (isActive) {
                delay(30_000L)
                refreshMatches(silent = true)
            }
        }
    }

    fun selectFilter(filter: FootballFilter) {
        _selectedFilter.value = filter
    }

    fun refreshMatches(silent: Boolean = false) {
        if (_isLoading.value && !silent) return
        viewModelScope.launch {
            if (!silent) _isLoading.value = true
            try {
                val res = client.fetchLiveMatches()
                _allMatches.value = res.matches
                _lastUpdatedEpochMs.value = res.fetchedAtEpochMs

                // Also keep currently viewed match status synced with fresh live data
                val currentKey = _selectedMatch.value?.matchKey
                if (currentKey != null) {
                    res.matches.firstOrNull { it.matchKey == currentKey }?.let { updated ->
                        _selectedMatch.value = updated
                    }
                }

                _sourceStatusBanner.value = when {
                    !res.football360Ok && !res.footballiOk ->
                        "اتصال به سرورهای فوتبالی و فوتبال ۳۶۰ برقرار نشد"
                    !res.football360Ok ->
                        "دریافت زنده از فوتبالی (فوتبال ۳۶۰ موقتاً در دسترس نبود)"
                    !res.footballiOk ->
                        "دریافت زنده از فوتبال ۳۶۰ (فوتبالی موقتاً در دسترس نبود)"
                    else -> null
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun openMatchStream(match: FootballMatch) {
        _selectedMatch.value = match
        _playerResolution.value = PlayerResolutionUiState.Loading
        viewModelScope.launch {
            val resolved = client.resolveStreamForMatch(match)
            _playerResolution.value = PlayerResolutionUiState.Ready(resolved)
        }
    }

    fun retryMatchStream() {
        val current = _selectedMatch.value ?: return
        openMatchStream(current)
    }

    fun selectMatchByKey(matchKey: String) {
        val found = _allMatches.value.firstOrNull { it.matchKey == matchKey } ?: return
        if (_selectedMatch.value?.matchKey != matchKey || _playerResolution.value is PlayerResolutionUiState.Idle) {
            openMatchStream(found)
        }
    }
}

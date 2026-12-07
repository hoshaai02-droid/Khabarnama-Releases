package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.CarPriceEntry
import com.example.data.model.CarPriceFeedStats
import com.example.data.model.ManufactureOrigin
import com.example.data.remote.CarPriceClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CarPricesUiState(
    val entries: List<CarPriceEntry> = emptyList(),
    val stats: CarPriceFeedStats? = null,
    val availableBrands: List<String> = emptyList(),
    val availableModels: List<String> = emptyList(),
    val availableYears: List<Int> = emptyList()
)

class CarPricesViewModel(
    private val client: CarPriceClient = CarPriceClient()
) : ViewModel() {

    private val _rawEntries = MutableStateFlow<List<CarPriceEntry>>(emptyList())
    private val _stats = MutableStateFlow<CarPriceFeedStats?>(null)

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedOrigin = MutableStateFlow(ManufactureOrigin.ALL)
    val selectedOrigin: StateFlow<ManufactureOrigin> = _selectedOrigin.asStateFlow()

    private val _selectedBrand = MutableStateFlow<String?>(null)
    val selectedBrand: StateFlow<String?> = _selectedBrand.asStateFlow()

    private val _selectedModel = MutableStateFlow<String?>(null)
    val selectedModel: StateFlow<String?> = _selectedModel.asStateFlow()

    private val _selectedYear = MutableStateFlow<Int?>(null)
    val selectedYear: StateFlow<Int?> = _selectedYear.asStateFlow()

    private data class FilterParams(
        val query: String,
        val origin: ManufactureOrigin,
        val brand: String?,
        val model: String?,
        val year: Int?
    )

    private val filterFlow = combine(
        _searchQuery,
        _selectedOrigin,
        _selectedBrand,
        _selectedModel,
        _selectedYear
    ) { q, o, b, m, y ->
        FilterParams(q, o, b, m, y)
    }

    val uiState: StateFlow<CarPricesUiState> = combine(
        _rawEntries,
        _stats,
        filterFlow
    ) { entries, stats, filters ->
        val originFiltered = if (filters.origin == ManufactureOrigin.ALL) {
            entries
        } else {
            entries.filter { it.origin == filters.origin }
        }

        val brands = originFiltered.map { it.brand }.filter { it.isNotBlank() }.distinct().sorted()

        val brandFiltered = if (filters.brand == null) {
            originFiltered
        } else {
            originFiltered.filter { it.brand == filters.brand }
        }

        val models = brandFiltered.map { it.model }.filter { it.isNotBlank() }.distinct().sorted()

        val modelFiltered = if (filters.model == null) {
            brandFiltered
        } else {
            brandFiltered.filter { it.model == filters.model }
        }

        val years = modelFiltered.mapNotNull { it.year }.distinct().sortedDescending()

        val q = filters.query.trim()
        val finalEntries = modelFiltered.filter { entry ->
            val yearOk = filters.year == null || entry.year == filters.year
            val queryOk = q.isBlank() ||
                entry.displayName.contains(q, ignoreCase = true) ||
                entry.brand.contains(q, ignoreCase = true) ||
                entry.model.contains(q, ignoreCase = true) ||
                entry.trim.contains(q, ignoreCase = true)
            yearOk && queryOk
        }

        CarPricesUiState(
            entries = finalEntries,
            stats = stats,
            availableBrands = brands,
            availableModels = models,
            availableYears = years
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = CarPricesUiState()
    )

    init {
        refreshPrices()
    }

    fun refreshPrices() {
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            runCatching { client.fetchAllCarPrices() }
                .onSuccess { res ->
                    _rawEntries.value = res.entries
                    _stats.value = res.stats
                    if (!res.stats.iranjibOk && !res.stats.bamaOk) {
                        _errorMessage.value = "خطا در دریافت اطلاعات از ایران‌جیب و باما"
                    }
                }
                .onFailure {
                    _errorMessage.value = "خطا در دریافت لیست قیمت خودروها"
                }
            _isLoading.value = false
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectOrigin(origin: ManufactureOrigin) {
        _selectedOrigin.value = origin
        _selectedBrand.value = null
        _selectedModel.value = null
        _selectedYear.value = null
    }

    fun selectBrand(brand: String?) {
        _selectedBrand.value = brand
        _selectedModel.value = null
        _selectedYear.value = null
    }

    fun selectModel(model: String?) {
        _selectedModel.value = model
        _selectedYear.value = null
    }

    fun selectYear(year: Int?) {
        _selectedYear.value = year
    }

    fun resetFilters() {
        _searchQuery.value = ""
        _selectedOrigin.value = ManufactureOrigin.ALL
        _selectedBrand.value = null
        _selectedModel.value = null
        _selectedYear.value = null
    }
}

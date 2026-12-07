package com.example.data.model

enum class ManufactureOrigin(val labelFa: String) {
    ALL("همه خودروها"),
    DOMESTIC("داخلی"),
    ASSEMBLED("مونتاژی"),
    IMPORTED("وارداتی")
}

enum class PriceSourceName(val labelFa: String) {
    IRANJIB("ایران‌جیب"),
    BAMA("باما")
}

data class SourcePriceQuote(
    val source: PriceSourceName,
    val priceToman: Long,
    val updatedLabel: String
)

data class CarPriceEntry(
    val id: String,
    val brand: String,
    val model: String,
    val trim: String,
    val year: Int?,
    val displayName: String,
    val origin: ManufactureOrigin,
    val factoryQuotes: List<SourcePriceQuote>,
    val marketQuotes: List<SourcePriceQuote>,
    val updatedAtDisplay: String
) {
    val primaryFactoryPrice: Long?
        get() = factoryQuotes.firstOrNull()?.priceToman

    val primaryMarketPrice: Long?
        get() = marketQuotes.firstOrNull()?.priceToman

    val hasFactoryDivergence: Boolean
        get() = hasSignificantDivergence(factoryQuotes)

    val hasMarketDivergence: Boolean
        get() = hasSignificantDivergence(marketQuotes)

    val sourcesSummary: String
        get() = (factoryQuotes.map { it.source.labelFa } + marketQuotes.map { it.source.labelFa })
            .distinct()
            .joinToString(" • ")

    private fun hasSignificantDivergence(quotes: List<SourcePriceQuote>): Boolean {
        if (quotes.size < 2) return false
        val min = quotes.minOf { it.priceToman }.toDouble()
        val max = quotes.maxOf { it.priceToman }.toDouble()
        if (min <= 0.0) return false
        return ((max - min) / min) > 0.08
    }
}

data class CarPriceFeedStats(
    val iranjibRawCount: Int,
    val iranjibDomesticCount: Int,
    val iranjibImportedCount: Int,
    val bamaRawRecordCount: Int,
    val bamaVehicleCount: Int,
    val finalMergedCount: Int,
    val missingFactoryCount: Int,
    val missingMarketCount: Int,
    val iranjibOk: Boolean,
    val bamaOk: Boolean,
    val iranjibUpdatedLabel: String?,
    val bamaUpdatedLabel: String?,
    val fetchedAtEpochMs: Long
)

data class CarPriceFeedResult(
    val entries: List<CarPriceEntry>,
    val stats: CarPriceFeedStats
)

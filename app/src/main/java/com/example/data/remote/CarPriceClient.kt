package com.example.data.remote

import android.text.Html
import com.example.data.model.CarPriceEntry
import com.example.data.model.CarPriceFeedResult
import com.example.data.model.CarPriceFeedStats
import com.example.data.model.ManufactureOrigin
import com.example.data.model.PriceSourceName
import com.example.data.model.SourcePriceQuote
import com.example.util.PersianFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

class CarPriceClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    suspend fun fetchAllCarPrices(): CarPriceFeedResult = withContext(Dispatchers.IO + SupervisorJob()) {
        val ijDomesticDeferred = async {
            runCatching { fetchIranjibPage(IRANJIB_DOMESTIC_URL, isImportedPage = false) }
        }
        val ijImportedDeferred = async {
            runCatching { fetchIranjibPage(IRANJIB_IMPORTED_URL, isImportedPage = true) }
        }
        val bamaDeferred = async {
            runCatching { fetchBamaHierarchy() }
        }

        val ijDomestic = ijDomesticDeferred.await().getOrNull()
        val ijImported = ijImportedDeferred.await().getOrNull()
        val bamaResult = bamaDeferred.await().getOrNull()

        val ijItems = (ijDomestic?.items.orEmpty()) + (ijImported?.items.orEmpty())
        val ijUpdated = ijDomestic?.updatedLabel ?: ijImported?.updatedLabel
        val bamaItems = bamaResult?.items.orEmpty()

        val merged = mergeSources(
            iranjibItems = ijItems,
            bamaItems = bamaItems
        )

        val stats = CarPriceFeedStats(
            iranjibRawCount = ijItems.size,
            iranjibDomesticCount = ijDomestic?.items?.size ?: 0,
            iranjibImportedCount = ijImported?.items?.size ?: 0,
            bamaRawRecordCount = bamaResult?.rawRecordCount ?: 0,
            bamaVehicleCount = bamaItems.size,
            finalMergedCount = merged.size,
            missingFactoryCount = merged.count { it.primaryFactoryPrice == null },
            missingMarketCount = merged.count { it.primaryMarketPrice == null },
            iranjibOk = ijDomestic != null || ijImported != null,
            bamaOk = bamaResult != null,
            iranjibUpdatedLabel = ijUpdated,
            bamaUpdatedLabel = bamaResult?.updatedLabel,
            fetchedAtEpochMs = System.currentTimeMillis()
        )

        CarPriceFeedResult(entries = merged, stats = stats)
    }

    private fun fetchIranjibPage(url: String, isImportedPage: Boolean): IranjibParseResult {
        val html = httpGet(url)
        val tableRegex = Regex("""<table[^>]*>(.*?)</table>""", RegexOption.DOT_MATCHES_ALL)
        val tables = tableRegex.findAll(html).map { it.groupValues[1] }.toList()

        // Table 0 holds the update date string (e.g. "دوشنبه، ۱۶ آذر ۱۴۰۵")
        val dateText = tables.getOrNull(0)?.let { stripHtml(it) }
            ?.replace(Regex("""December.*$"""), "")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "به‌روزرسانی امروز"

        val mainTable = tables.getOrNull(1) ?: return IranjibParseResult(emptyList(), dateText)
        val rowRegex = Regex("""<tr[^>]*>(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
        val cellRegex = Regex("""<t[hd][^>]*>(.*?)</t[hd]>""", RegexOption.DOT_MATCHES_ALL)

        var currentBrand = if (isImportedPage) "وارداتی" else "داخلی"
        val parsed = mutableListOf<SourceVehicleRecord>()
        val seen = HashSet<String>()

        for (rowMatch in rowRegex.findAll(mainTable)) {
            val rowHtml = rowMatch.groupValues[1]
            val cells = cellRegex.findAll(rowHtml)
                .map { stripHtml(it.groupValues[1]).replace(Regex("""\s+"""), " ").trim() }
                .toList()

            if (cells.isEmpty() || cells.all { it.isBlank() }) continue

            // Single-cell brand header row
            if (cells.size == 1) {
                currentBrand = cleanIranjibBrand(cells[0])
                continue
            }

            val nameRaw = cells.getOrNull(0).orEmpty()
            if (nameRaw.isBlank() || nameRaw == "نام خودرو" || nameRaw == "توضیحات") continue

            val marketRaw = cells.getOrNull(1).orEmpty()
            val factoryRaw = cells.getOrNull(2).orEmpty()

            val marketToman = parseValidatedTomanPrice(marketRaw)
            val factoryToman = parseValidatedTomanPrice(factoryRaw)
            if (marketToman == null && factoryToman == null) continue

            val (model, trim, year) = splitNameTrimYear(nameRaw)
            val origin = classifyIranjibOrigin(currentBrand, isImportedPage)

            val dedupKey = buildExactVehicleKey(currentBrand, model, trim, year)
            if (!seen.add(dedupKey)) continue

            parsed += SourceVehicleRecord(
                source = PriceSourceName.IRANJIB,
                brand = currentBrand,
                model = model,
                trim = trim,
                year = year,
                displayName = buildDisplayName(currentBrand, model, trim),
                origin = origin,
                factoryPriceToman = factoryToman,
                marketPriceToman = marketToman,
                updatedLabel = dateText,
                exactKey = dedupKey
            )
        }

        return IranjibParseResult(items = parsed, updatedLabel = dateText)
    }

    private fun fetchBamaHierarchy(): BamaParseResult {
        val raw = httpGet(BAMA_HIERARCHY_URL, referer = "https://bama.ir/price")
        val root = json.parseToJsonElement(raw).jsonObject
        val metaUpdated = root["metadata"]?.let { it as? JsonObject }
            ?.get("last_update")?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val brandsArr = root["data"] as? JsonArray ?: return BamaParseResult(emptyList(), 0, metaUpdated)

        var rawRecordCount = 0
        val grouped = LinkedHashMap<String, MutableBamaVehicle>()

        for (brandElem in brandsArr) {
            val brandObj = brandElem as? JsonObject ?: continue
            val items = brandObj["items"] as? JsonArray ?: continue
            for (itemElem in items) {
                val it = itemElem as? JsonObject ?: continue
                rawRecordCount++

                val brandFa = it["brand_fa"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val modelFa = it["model_fa"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val trimFa = it["trim_fa"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val year = it["model_year"]?.jsonPrimitive?.intOrNull
                val priceRaw = it["price"]?.jsonPrimitive?.longOrNull
                val priceDate = it["price_date"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val priceType = (it["price_type"] as? JsonObject)?.get("value")?.jsonPrimitive?.contentOrNull.orEmpty()
                val mfgValue = (it["manufacture_type"] as? JsonObject)?.get("value")?.jsonPrimitive?.contentOrNull.orEmpty()

                if (brandFa.isBlank() && modelFa.isBlank()) continue
                val validPrice = validateNumericTomanPrice(priceRaw) ?: continue

                val origin = when (mfgValue.lowercase(Locale.US)) {
                    "iranian" -> ManufactureOrigin.DOMESTIC
                    "montage" -> ManufactureOrigin.ASSEMBLED
                    "imported" -> ManufactureOrigin.IMPORTED
                    else -> ManufactureOrigin.ASSEMBLED
                }

                val exactKey = buildExactVehicleKey(brandFa, modelFa, trimFa, year)
                val bucket = grouped.getOrPut(exactKey) {
                    MutableBamaVehicle(
                        brand = brandFa,
                        model = modelFa,
                        trim = trimFa,
                        year = year,
                        origin = origin,
                        updatedLabel = priceDate.ifBlank { metaUpdated ?: "به‌روز" },
                        exactKey = exactKey
                    )
                }

                when (priceType) {
                    "MarketPrice" -> {
                        if (bucket.marketPrice == null) bucket.marketPrice = validPrice
                    }
                    "FactoryPrice", "AgencyPrice" -> {
                        // Prefer FactoryPrice over AgencyPrice if both exist
                        if (bucket.factoryPrice == null || priceType == "FactoryPrice") {
                            bucket.factoryPrice = validPrice
                        }
                    }
                }
                if (priceDate.isNotBlank() && bucket.updatedLabel.isBlank()) {
                    bucket.updatedLabel = priceDate
                }
            }
        }

        val items = grouped.values.mapNotNull { b ->
            if (b.factoryPrice == null && b.marketPrice == null) return@mapNotNull null
            SourceVehicleRecord(
                source = PriceSourceName.BAMA,
                brand = b.brand,
                model = b.model,
                trim = b.trim,
                year = b.year,
                displayName = buildDisplayName(b.brand, b.model, b.trim),
                origin = b.origin,
                factoryPriceToman = b.factoryPrice,
                marketPriceToman = b.marketPrice,
                updatedLabel = b.updatedLabel,
                exactKey = b.exactKey
            )
        }

        return BamaParseResult(
            items = items,
            rawRecordCount = rawRecordCount,
            updatedLabel = metaUpdated
        )
    }

    private fun mergeSources(
        iranjibItems: List<SourceVehicleRecord>,
        bamaItems: List<SourceVehicleRecord>
    ): List<CarPriceEntry> {
        val merged = mutableListOf<CarPriceEntry>()
        val matchedIjIndices = HashSet<Int>()

        // Match newest model years first so current-year Iranjib listings never attribute to older years
        val sortedBama = bamaItems.sortedByDescending { it.year ?: 0 }

        for (bama in sortedBama) {
            val ijIdx = findMatchingIranjibIndex(bama, iranjibItems, matchedIjIndices)
            val ij = if (ijIdx >= 0) {
                matchedIjIndices.add(ijIdx)
                iranjibItems[ijIdx]
            } else null

            val factoryQuotes = buildValidatedQuotes(
                bamaPrice = bama.factoryPriceToman,
                bamaDate = bama.updatedLabel,
                ijPrice = ij?.factoryPriceToman,
                ijDate = ij?.updatedLabel
            )
            val marketQuotes = buildValidatedQuotes(
                bamaPrice = bama.marketPriceToman,
                bamaDate = bama.updatedLabel,
                ijPrice = ij?.marketPriceToman,
                ijDate = ij?.updatedLabel
            )

            merged += CarPriceEntry(
                id = "bama_${bama.exactKey}",
                brand = bama.brand,
                model = bama.model,
                trim = bama.trim,
                year = bama.year,
                displayName = bama.displayName,
                origin = bama.origin,
                factoryQuotes = factoryQuotes,
                marketQuotes = marketQuotes,
                updatedAtDisplay = bama.updatedLabel.ifBlank { ij?.updatedLabel.orEmpty() }
            )
        }

        // Add all remaining Iranjib vehicles that didn't match an exact Bama vehicle
        iranjibItems.forEachIndexed { idx, ij ->
            if (idx in matchedIjIndices) return@forEachIndexed

            val factoryQuotes = ij.factoryPriceToman?.let {
                listOf(SourcePriceQuote(PriceSourceName.IRANJIB, it, ij.updatedLabel))
            } ?: emptyList()
            val marketQuotes = ij.marketPriceToman?.let {
                listOf(SourcePriceQuote(PriceSourceName.IRANJIB, it, ij.updatedLabel))
            } ?: emptyList()

            merged += CarPriceEntry(
                id = "ij_${ij.exactKey}_$idx",
                brand = ij.brand,
                model = ij.model,
                trim = ij.trim,
                year = ij.year,
                displayName = ij.displayName,
                origin = ij.origin,
                factoryQuotes = factoryQuotes,
                marketQuotes = marketQuotes,
                updatedAtDisplay = ij.updatedLabel
            )
        }

        return merged.sortedWith(
            compareBy<CarPriceEntry>(
                { it.brand },
                { it.model },
                { -(it.year ?: 0) },
                { it.trim }
            )
        )
    }

    private fun buildValidatedQuotes(
        bamaPrice: Long?,
        bamaDate: String,
        ijPrice: Long?,
        ijDate: String?
    ): List<SourcePriceQuote> {
        val list = mutableListOf<SourcePriceQuote>()
        var cleanBama = bamaPrice
        var cleanIj = ijPrice

        // Cross-source 10x Rial/zero anomaly check
        if (cleanBama != null && cleanIj != null) {
            val ratio = cleanBama.toDouble() / cleanIj.toDouble()
            if (ratio in 8.5..11.5 && cleanBama > 50_000_000_000L) {
                cleanBama /= 10L
            } else if (ratio in 0.085..0.115 && cleanIj > 50_000_000_000L) {
                cleanIj /= 10L
            }
        }

        if (cleanBama != null) {
            list += SourcePriceQuote(PriceSourceName.BAMA, cleanBama, bamaDate)
        }
        if (cleanIj != null) {
            list += SourcePriceQuote(PriceSourceName.IRANJIB, cleanIj, ijDate.orEmpty())
        }
        return list
    }

    private fun findMatchingIranjibIndex(
        bama: SourceVehicleRecord,
        iranjibItems: List<SourceVehicleRecord>,
        usedIndices: Set<Int>
    ): Int {
        val bBrand = canonicalBrand(bama.brand)
        val bFullWithBrand = normalizeText("${bama.brand} ${bama.model} ${bama.trim}")
        val bModelTrimTokens = vehicleTokens("${bama.model} ${bama.trim}")
        val bAllTokens = vehicleTokens("${bama.brand} ${bama.model} ${bama.trim}")

        var bestIdx = -1
        var bestScore = -1.0

        iranjibItems.forEachIndexed { idx, ij ->
            if (idx in usedIndices) return@forEachIndexed
            // Never combine vehicles with explicitly different model years
            if (bama.year != null && ij.year != null && bama.year != ij.year) return@forEachIndexed

            val ijBrand = canonicalBrand(ij.brand)
            val ijFull = normalizeText("${ij.model} ${ij.trim}")
            val isConglomerate = CONGLOMERATE_BRANDS.any { ijBrand.contains(it) }

            val bTokens: Set<String>
            if (!isConglomerate) {
                val brandMatches = bBrand == ijBrand ||
                    bBrand.contains(ijBrand) ||
                    ijBrand.contains(bBrand)
                if (!brandMatches) return@forEachIndexed
                bTokens = bModelTrimTokens
            } else {
                // For Iran Khodro, Saipa, MVM, Kerman, Bahman, and سایر شرکت ها, Bama's brand must appear inside Iranjib's full model name
                val subBrandInModel = ijFull.contains(bBrand) || brandAliasMatch(bBrand, ijBrand)
                if (!subBrandInModel) return@forEachIndexed
                if (!ijFull.contains(bBrand) && !bFullWithBrand.contains(ijBrand)) {
                    // Ensure at least the primary token of bama's brand is in ijFull (e.g., "پژو", "سورن", "لاماری")
                    val bBrandLead = bBrand.split(" ").firstOrNull().orEmpty()
                    if (bBrandLead.length < 2 || !ijFull.contains(bBrandLead)) return@forEachIndexed
                }
                bTokens = bAllTokens
            }

            val ijTokens = vehicleTokens("${ij.model} ${ij.trim}")
            if (bTokens.isEmpty() || ijTokens.isEmpty()) return@forEachIndexed

            // Enforce discriminator parity so different engines/gearboxes/trims never merge
            if (!discriminatorsMatch(bTokens, ijTokens)) return@forEachIndexed

            val intersection = bTokens.count { it in ijTokens }.toDouble()
            val union = (bTokens + ijTokens).size.toDouble()
            val jaccard = if (union > 0.0) intersection / union else 0.0

            if (bTokens == ijTokens) {
                return idx
            } else if (jaccard >= 0.72 && jaccard > bestScore) {
                bestScore = jaccard
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun discriminatorsMatch(t1: Set<String>, t2: Set<String>): Boolean {
        for (d in CRITICAL_DISCRIMINATORS) {
            if ((d in t1) != (d in t2)) return false
        }
        return true
    }

    private fun vehicleTokens(input: String): Set<String> {
        return normalizeText(input)
            .split(" ")
            .asSequence()
            .filter { token -> (token.length >= 2 || token.all { it.isDigit() }) && token !in STOP_TOKENS }
            .toSet()
    }

    private fun canonicalBrand(raw: String): String {
        val n = normalizeText(raw)
        return BRAND_SYNONYMS[n] ?: n
    }

    private fun brandAliasMatch(bamaBrand: String, ijBrand: String): Boolean {
        val pairs = listOf(
            "ایران خودرو" to setOf("پژو", "سمند", "سورن", "دنا", "تارا", "رانا", "هایما", "ریرا", "آریسان", "لونا"),
            "سایپا" to setOf("پراید", "تیبا", "ساینا", "کوییک", "شاهین", "اطلس", "سهند", "چانگان", "پارس نوآ"),
            "مدیران خودرو" to setOf("ام وی ام", "م وی ام", "فونیکس", "اکستریم", "تیگو", "آریزو"),
            "کرمان موتور" to setOf("جک", "کی ام سی", "kmc", "کیاموتورز", "بک"),
            "بهمن موتور" to setOf("دیگنیتی", "فیدلیتی", "ریسپکت", "کاپرا", "اینرودز")
        )
        for ((group, subBrands) in pairs) {
            val ng = normalizeText(group)
            if (ijBrand.contains(ng) && subBrands.any { bamaBrand.contains(normalizeText(it)) }) {
                return true
            }
        }
        return false
    }

    private fun parseValidatedTomanPrice(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed == "---" || trimmed == "-" || trimmed == "ناموجود") return null
        val asciiDigits = toAsciiDigits(trimmed).filter { it in '0'..'9' }
        val value = asciiDigits.toLongOrNull() ?: return null
        return validateNumericTomanPrice(value)
    }

    private fun validateNumericTomanPrice(rawValue: Long?): Long? {
        if (rawValue == null || rawValue <= 0L) return null
        // Reject impossible < 50M Toman values (missing zero / corrupted field)
        if (rawValue < 50_000_000L) return null
        // Convert unmistakable Rial values (> 300B Toman) back to Toman
        return if (rawValue > 300_000_000_000L) rawValue / 10L else rawValue
    }

    private fun cleanIranjibBrand(raw: String): String {
        val part = raw.split(" - ").firstOrNull()?.trim().orEmpty()
        return part.ifBlank { raw.trim() }
    }

    private fun classifyIranjibOrigin(brand: String, isImportedPage: Boolean): ManufactureOrigin {
        if (isImportedPage) return ManufactureOrigin.IMPORTED
        val n = normalizeText(brand)
        return when {
            n.contains("ایران خودرو") || n.contains("سایپا") -> ManufactureOrigin.DOMESTIC
            n.contains("مدیران") || n.contains("کرمان") || n.contains("بهمن") -> ManufactureOrigin.ASSEMBLED
            else -> ManufactureOrigin.ASSEMBLED
        }
    }

    private fun splitNameTrimYear(rawName: String): Triple<String, String, Int?> {
        val ascii = toAsciiDigits(rawName)
        val yearMatch = Regex("""\b(139\d|140\d|202\d)\b""").find(ascii)
        val year = yearMatch?.groupValues?.getOrNull(1)?.toIntOrNull()

        val parenMatch = Regex("""\(([^)]+)\)""").find(rawName)
        val trim = parenMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val model = rawName
            .replace(Regex("""\([^)]+\)"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return Triple(model.ifBlank { rawName }, trim, year)
    }

    private fun buildDisplayName(brand: String, model: String, trim: String): String {
        val base = if (model.contains(brand, ignoreCase = true) || brand == "سایر شرکت ها") {
            model
        } else {
            "$brand $model"
        }
        return if (trim.isBlank()) base.trim() else "$base ($trim)".trim()
    }

    private fun buildExactVehicleKey(brand: String, model: String, trim: String, year: Int?): String {
        return "${canonicalBrand(brand)}|${normalizeText(model)}|${normalizeText(trim)}|${year ?: 0}"
    }

    private fun normalizeText(input: String): String {
        return toAsciiDigits(input)
            .replace('ي', 'ی')
            .replace('ك', 'ک')
            .replace('ة', 'ه')
            .replace("\u200c", " ")
            .replace("+", " پلاس ")
            .replace(Regex("""[\(\)\[\]\-_،,]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .lowercase(Locale.US)
            .trim()
    }

    private fun toAsciiDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun stripHtml(raw: String): String {
        return Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT)
            .toString()
            .replace('\uFFFC', ' ')
            .trim()
    }

    private fun httpGet(url: String, referer: String? = null): String {
        val builder = Request.Builder()
            .url(url)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", mobileUa)
            .header("Accept-Language", "fa-IR,fa;q=0.9,en;q=0.8")
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body?.string().orEmpty()
        }
    }

    private data class SourceVehicleRecord(
        val source: PriceSourceName,
        val brand: String,
        val model: String,
        val trim: String,
        val year: Int?,
        val displayName: String,
        val origin: ManufactureOrigin,
        val factoryPriceToman: Long?,
        val marketPriceToman: Long?,
        val updatedLabel: String,
        val exactKey: String
    )

    private data class IranjibParseResult(
        val items: List<SourceVehicleRecord>,
        val updatedLabel: String?
    )

    private data class BamaParseResult(
        val items: List<SourceVehicleRecord>,
        val rawRecordCount: Int,
        val updatedLabel: String?
    )

    private data class MutableBamaVehicle(
        val brand: String,
        val model: String,
        val trim: String,
        val year: Int?,
        val origin: ManufactureOrigin,
        var updatedLabel: String,
        val exactKey: String,
        var factoryPrice: Long? = null,
        var marketPrice: Long? = null
    )

    companion object {
        const val IRANJIB_DOMESTIC_URL =
            "https://www.iranjib.ir/showgroup/45/%D9%82%DB%8C%D9%85%D8%AA-%D8%AE%D9%88%D8%AF%D8%B1%D9%88/"
        const val IRANJIB_IMPORTED_URL =
            "https://www.iranjib.ir/showgroup/46/%D9%82%DB%8C%D9%85%D8%AA-%D8%AE%D9%88%D8%AF%D8%B1%D9%88-%D9%88%D8%A7%D8%B1%D8%AF%D8%A7%D8%AA%DB%8C/"
        const val BAMA_HIERARCHY_URL =
            "https://bama.ir/cad/api/price/hierarchy?pageSize=100"

        private val CONGLOMERATE_BRANDS = setOf(
            "ایران خودرو",
            "سایپا",
            "مدیران خودرو",
            "کرمان موتور",
            "بهمن موتور",
            "سایر شرکت ها"
        )

        private val BRAND_SYNONYMS = mapOf(
            "بی ام و" to "ب ام و",
            "ب ام و" to "ب ام و",
            "ام وی ام" to "م وی ام",
            "فولکس واگن" to "فولکس",
            "مرسدس بنز" to "بنز",
            "کی ام سی" to "kmc"
        )

        private val STOP_TOKENS = setOf(
            "خودرو", "سدان", "هاچبک", "شاسی", "کراس", "ساده", "معمولی", "لیتر", "موتور"
        )

        private val CRITICAL_DISCRIMINATORS = setOf(
            "توربو", "هیبرید", "برقی", "اتوماتیک", "دنده", "پانوراما",
            "فولادی", "آلومینیومی", "دوگانه", "tu3", "tu5", "tu5p",
            "xu7p", "ef7p", "v1", "v4", "mt6", "4wd", "awd",
            "پلاس", "پرو", "مکس", "پرایم", "پرستیژ", "3", "5"
        )

        fun formatToman(amount: Long?): String {
            if (amount == null) return "—"
            val formatted = String.format(Locale.US, "%,d", amount)
            return "${PersianFormatter.toPersianDigits(formatted)} تومان"
        }
    }
}

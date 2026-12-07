package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

enum class NewsCategory(val labelFa: String) {
    ALL("همه"),
    GENERAL("عمومی"),
    SPORTS("فوتبال و ورزش"),
    TECH("فناوری"),
    ECONOMY("اقتصاد"),
    WORLD("بین‌الملل");

    companion object {
        fun fromNameOrDefault(name: String): NewsCategory =
            entries.firstOrNull { it.name == name } ?: GENERAL
    }
}

data class NewsSource(
    val id: String,
    val name: String,
    val description: String,
    val rssUrl: String,
    val category: NewsCategory,
    val siteHost: String
)

object DefaultNewsSources {
    val all: List<NewsSource> = listOf(
        NewsSource(
            id = "isna",
            name = "ایسنا",
            description = "خبرگزاری دانشجویان ایران — اخبار سیاسی، اجتماعی و عمومی",
            rssUrl = "https://www.isna.ir/rss",
            category = NewsCategory.GENERAL,
            siteHost = "isna.ir"
        ),
        NewsSource(
            id = "mehrnews",
            name = "خبرگزاری مهر",
            description = "پوشش لحظه‌ای اخبار ایران و جهان",
            rssUrl = "https://www.mehrnews.com/rss",
            category = NewsCategory.GENERAL,
            siteHost = "mehrnews.com"
        ),
        NewsSource(
            id = "varzesh3",
            name = "ورزش سه",
            description = "تازه‌ترین خبرهای فوتبال ایران، لیگ برتر و فوتبال اروپا",
            rssUrl = "https://www.varzesh3.com/rss/all",
            category = NewsCategory.SPORTS,
            siteHost = "varzesh3.com"
        ),
        NewsSource(
            id = "tarafdari",
            name = "طرفداری",
            description = "اخبار، حواشی و تحلیل‌های فوتبالی و ورزشی",
            rssUrl = "https://www.tarafdari.com/rss.xml",
            category = NewsCategory.SPORTS,
            siteHost = "tarafdari.com"
        ),
        NewsSource(
            id = "zoomit",
            name = "زومیت",
            description = "فناوری، موبایل، هوش مصنوعی و علم",
            rssUrl = "https://www.zoomit.ir/feed/",
            category = NewsCategory.TECH,
            siteHost = "zoomit.ir"
        ),
        NewsSource(
            id = "digiato",
            name = "دیجیاتو",
            description = "فناوری، استارتاپ، خودرو و بازی‌های ویدیویی",
            rssUrl = "https://digiato.com/feed",
            category = NewsCategory.TECH,
            siteHost = "digiato.com"
        ),
        NewsSource(
            id = "khabaronline",
            name = "خبرآنلاین",
            description = "اخبار اقتصادی، بازار سرمایه، طلا و ارز",
            rssUrl = "https://www.khabaronline.ir/rss",
            category = NewsCategory.ECONOMY,
            siteHost = "khabaronline.ir"
        ),
        NewsSource(
            id = "euronews_fa",
            name = "یورونیوز فارسی",
            description = "تازه‌ترین رویدادهای بین‌المللی و اروپا",
            rssUrl = "https://parsi.euronews.com/rss",
            category = NewsCategory.WORLD,
            siteHost = "parsi.euronews.com"
        )
    )
}

@Entity(tableName = "articles")
@Serializable
data class NewsArticle(
    @PrimaryKey val id: String,
    val title: String,
    val summary: String,
    val fullContent: String,
    val url: String,
    val imageUrl: String?,
    val sourceId: String,
    val sourceName: String,
    val category: String,
    val publishedAtEpochMs: Long,
    val isBookmarked: Boolean = false,
    val cachedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class ReleaseInfo(
    val versionCode: Int = 0,
    val versionName: String = "",
    val downloadUrl: String = "",
    val sha256: String = "",
    val fileSizeBytes: Long = 0L,
    val tagName: String = "",
    val publishedAt: String = "",
    val releaseNotes: String = "",
    val forceUpdate: Boolean = false
)

enum class AppThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

enum class ReaderFontSize(val bodySp: Int, val titleSp: Int) {
    SMALL(15, 20),
    MEDIUM(17, 22),
    LARGE(19, 25)
}

data class UserPreferences(
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val readerFontSize: ReaderFontSize = ReaderFontSize.MEDIUM,
    val disabledSourceIds: Set<String> = emptySet()
)

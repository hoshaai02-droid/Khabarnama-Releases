package com.example.data.repository

import com.example.data.local.ArticleDao
import com.example.data.model.DefaultNewsSources
import com.example.data.model.NewsArticle
import com.example.data.model.NewsCategory
import com.example.data.model.ReleaseInfo
import com.example.data.remote.NewsNetworkClient
import com.example.util.SharedArticlePayload
import kotlinx.coroutines.flow.Flow

data class RefreshOutcome(
    val fetchedCount: Int,
    val succeededSources: Int,
    val failedSources: Int
)

class NewsRepository(
    private val articleDao: ArticleDao,
    private val networkClient: NewsNetworkClient = NewsNetworkClient()
) {
    fun observeAllArticles(): Flow<List<NewsArticle>> = articleDao.observeAllArticles()

    fun observeBookmarkedArticles(): Flow<List<NewsArticle>> = articleDao.observeBookmarkedArticles()

    fun observeArticleById(id: String): Flow<NewsArticle?> = articleDao.observeArticleById(id)

    suspend fun getArticleById(id: String): NewsArticle? = articleDao.getArticleById(id)

    suspend fun refreshFeeds(disabledSourceIds: Set<String>): RefreshOutcome {
        val enabledSources = DefaultNewsSources.all.filterNot { it.id in disabledSourceIds }
        val batch = networkClient.fetchFeeds(enabledSources)

        if (batch.articles.isNotEmpty()) {
            val bookmarkedIds = articleDao.getBookmarkedIds().toHashSet()
            val merged = batch.articles.map { article ->
                if (article.id in bookmarkedIds) article.copy(isBookmarked = true) else article
            }
            articleDao.upsertArticles(merged)
        }

        return RefreshOutcome(
            fetchedCount = batch.articles.size,
            succeededSources = batch.succeededSources,
            failedSources = batch.failedSources
        )
    }

    suspend fun toggleBookmark(article: NewsArticle) {
        val existing = articleDao.getArticleById(article.id)
        if (existing == null) {
            articleDao.upsertArticle(article.copy(isBookmarked = true))
        } else {
            articleDao.setBookmarked(article.id, !existing.isBookmarked)
        }
    }

    suspend fun resolveOrCreateSharedArticle(payload: SharedArticlePayload): NewsArticle {
        val existing = articleDao.getArticleById(payload.id)
        if (existing != null) return existing

        val stub = NewsArticle(
            id = payload.id,
            title = payload.title.ifBlank { "یک خبر برای شما ارسال شده است" },
            summary = "این خبر از طریق لینک اشتراک‌گذاری خبرنما باز شده است. برای خواندن متن کامل می‌توانید نسخه اصلی را در سایت منبع مشاهده کنید.",
            fullContent = "این خبر از طریق لینک اشتراک‌گذاری خبرنما باز شده است. برای مشاهده متن کامل خبر و جزئیات بیشتر از دکمه «مطالعه کامل در سایت منبع» در پایین صفحه استفاده کنید.",
            url = payload.url,
            imageUrl = null,
            sourceId = "shared",
            sourceName = payload.source.ifBlank { "خبرنما" },
            category = NewsCategory.GENERAL.name,
            publishedAtEpochMs = System.currentTimeMillis(),
            isBookmarked = false
        )
        articleDao.upsertArticle(stub)
        return stub
    }

    suspend fun clearCache() {
        articleDao.clearNonBookmarkedCache()
    }

    suspend fun checkLatestRelease(): Result<ReleaseInfo> = networkClient.fetchLatestRelease()
}

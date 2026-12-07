package com.example.data.remote

import com.example.data.model.NewsArticle
import com.example.data.model.NewsSource
import com.example.data.model.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class FeedBatchResult(
    val articles: List<NewsArticle>,
    val succeededSources: Int,
    val failedSources: Int
)

class NewsNetworkClient(
    private val parser: RssFeedParser = RssFeedParser()
) {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun fetchFeeds(sources: List<NewsSource>): FeedBatchResult = withContext(Dispatchers.IO + SupervisorJob()) {
        if (sources.isEmpty()) {
            return@withContext FeedBatchResult(emptyList(), 0, 0)
        }

        val deferred = sources.map { source ->
            async {
                runCatching {
                    val request = Request.Builder()
                        .url(source.rssUrl)
                        .header("User-Agent", "Khabarnama/1.0 (Android News Reader)")
                        .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml")
                        .build()

                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            error("HTTP ${response.code}")
                        }
                        val body = response.body?.string().orEmpty()
                        parser.parse(body, source)
                    }
                }
            }
        }

        val results = deferred.awaitAll()
        val allArticles = mutableListOf<NewsArticle>()
        var succeeded = 0
        var failed = 0

        for (res in results) {
            val list = res.getOrNull()
            if (list != null) {
                allArticles += list
                succeeded++
            } else {
                failed++
            }
        }

        FeedBatchResult(
            articles = allArticles.sortedByDescending { it.publishedAtEpochMs },
            succeededSources = succeeded,
            failedSources = failed
        )
    }

    suspend fun fetchLatestRelease(): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(LATEST_JSON_URL)
                .header("User-Agent", "Khabarnama/1.0 (Android)")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val raw = response.body?.string().orEmpty()
                json.decodeFromString<ReleaseInfo>(raw)
            }
        }
    }

    companion object {
        const val LATEST_JSON_URL =
            "https://raw.githubusercontent.com/hoshaai02-droid/Khabarnama-Releases/main/latest.json"
        const val RELEASES_PAGE_URL =
            "https://github.com/hoshaai02-droid/Khabarnama-Releases/releases/latest"
        const val SHARE_LANDING_URL =
            "https://hoshaai02-droid.github.io/Khabarnama-Releases/"
    }
}

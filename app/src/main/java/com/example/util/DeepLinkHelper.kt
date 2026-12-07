package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.data.model.NewsArticle
import com.example.data.remote.NewsNetworkClient
import java.security.MessageDigest

data class SharedArticlePayload(
    val id: String,
    val url: String,
    val title: String,
    val source: String
)

object DeepLinkHelper {

    fun parseIntent(intent: Intent?): SharedArticlePayload? {
        val uri = intent?.data ?: return null
        val isCustomScheme = uri.scheme == "khabarnama" && uri.host == "article"
        val isHttpsPage = uri.scheme == "https" &&
            uri.host == "hoshaai02-droid.github.io" &&
            (uri.path?.startsWith("/Khabarnama-Releases") == true)

        if (!isCustomScheme && !isHttpsPage) return null

        val url = uri.getQueryParameter("u")
            ?: uri.getQueryParameter("url")
            ?: ""
        val idParam = uri.getQueryParameter("id").orEmpty()
        val title = uri.getQueryParameter("t")
            ?: uri.getQueryParameter("title")
            ?: ""
        val source = uri.getQueryParameter("s")
            ?: uri.getQueryParameter("source")
            ?: ""

        if (idParam.isBlank() && url.isBlank()) return null

        val resolvedId = idParam.ifBlank {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(url.toByteArray(Charsets.UTF_8))
            digest.take(12).joinToString("") { "%02x".format(it) }
        }

        return SharedArticlePayload(
            id = resolvedId,
            url = url,
            title = title,
            source = source
        )
    }

    fun buildShareLandingUrl(article: NewsArticle): String {
        return Uri.parse(NewsNetworkClient.SHARE_LANDING_URL)
            .buildUpon()
            .appendQueryParameter("id", article.id)
            .appendQueryParameter("t", article.title.take(180))
            .appendQueryParameter("s", article.sourceName.take(60))
            .appendQueryParameter("u", article.url)
            .build()
            .toString()
    }

    fun shareArticle(context: Context, article: NewsArticle) {
        val deepLinkUrl = buildShareLandingUrl(article)
        val shareText = buildString {
            append(article.title)
            append("\n")
            append("منبع: ${article.sourceName}")
            append("\n\n")
            append("باز کردن در خبرنما:\n")
            append(deepLinkUrl)
            if (article.url.isNotBlank()) {
                append("\n\nلینک مستقیم خبر:\n")
                append(article.url)
            }
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, article.title)
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        val chooser = Intent.createChooser(sendIntent, "اشتراک‌گذاری خبر")
        context.startActivity(chooser)
    }

    fun openInBrowser(context: Context, url: String) {
        if (url.isBlank()) return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        }
    }
}

package com.example.data.remote

import android.text.Html
import android.util.Xml
import com.example.data.model.NewsArticle
import com.example.data.model.NewsSource
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class RssFeedParser {

    private val imgRegex = Regex("""<img[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val rfcFormats = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z",
        "EEE, dd MMM yyyy HH:mm:ss z",
        "dd MMM yyyy HH:mm:ss Z",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm:ssZ",
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ"
    )

    fun parse(rawXml: String, source: NewsSource): List<NewsArticle> {
        val cleanedXml = rawXml.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (cleanedXml.isBlank()) return emptyList()

        val articles = mutableListOf<NewsArticle>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(cleanedXml))

        var insideEntry = false
        var title = ""
        var link = ""
        var guid = ""
        var description = ""
        var contentEncoded = ""
        var pubDateRaw = ""
        var imageUrl: String? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            val tagName = parser.name?.lowercase(Locale.US).orEmpty()
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    if (tagName == "item" || tagName == "entry") {
                        insideEntry = true
                        title = ""
                        link = ""
                        guid = ""
                        description = ""
                        contentEncoded = ""
                        pubDateRaw = ""
                        imageUrl = null
                    } else if (insideEntry) {
                        when (tagName) {
                            "title" -> title = safeNextText(parser)
                            "link" -> {
                                val href = parser.getAttributeValue(null, "href")
                                val text = safeNextText(parser)
                                if (link.isBlank()) {
                                    link = if (!href.isNullOrBlank()) href.trim() else text.trim()
                                }
                            }
                            "guid", "id" -> if (guid.isBlank()) guid = safeNextText(parser).trim()
                            "description", "summary" -> {
                                val raw = safeNextText(parser)
                                if (description.isBlank()) description = raw
                                if (imageUrl == null) imageUrl = extractImageFromHtml(raw)
                            }
                            "encoded", "content" -> {
                                val raw = safeNextText(parser)
                                if (contentEncoded.isBlank()) contentEncoded = raw
                                if (imageUrl == null) imageUrl = extractImageFromHtml(raw)
                            }
                            "pubdate", "published", "updated", "date" -> {
                                if (pubDateRaw.isBlank()) pubDateRaw = safeNextText(parser).trim()
                            }
                            "enclosure" -> {
                                val type = parser.getAttributeValue(null, "type").orEmpty()
                                val url = parser.getAttributeValue(null, "url").orEmpty()
                                if (imageUrl == null && url.isNotBlank() &&
                                    (type.startsWith("image") || url.hasImageExtension())
                                ) {
                                    imageUrl = normalizeImageUrl(url)
                                }
                            }
                            "thumbnail", "content" -> {
                                val ns = parser.namespace?.lowercase(Locale.US).orEmpty()
                                if (ns.contains("media") || tagName == "thumbnail") {
                                    val url = parser.getAttributeValue(null, "url").orEmpty()
                                    if (imageUrl == null && url.isNotBlank()) {
                                        imageUrl = normalizeImageUrl(url)
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (insideEntry && (tagName == "item" || tagName == "entry")) {
                        val cleanTitle = stripHtml(title).trim()
                        val resolvedLink = (link.ifBlank { guid }).trim()
                        if (cleanTitle.isNotBlank() && resolvedLink.isNotBlank()) {
                            val cleanSummary = stripHtml(description.ifBlank { contentEncoded })
                                .replace(Regex("\\s+"), " ")
                                .trim()
                            val cleanBody = stripHtml(contentEncoded.ifBlank { description })
                                .replace(Regex("\n{3,}"), "\n\n")
                                .trim()
                            val stableKey = resolvedLink.ifBlank { "${source.id}:$cleanTitle" }
                            articles += NewsArticle(
                                id = sha256Short(stableKey),
                                title = cleanTitle,
                                summary = cleanSummary.take(280),
                                fullContent = cleanBody.ifBlank { cleanSummary },
                                url = resolvedLink,
                                imageUrl = imageUrl,
                                sourceId = source.id,
                                sourceName = source.name,
                                category = source.category.name,
                                publishedAtEpochMs = parseDateEpoch(pubDateRaw)
                            )
                        }
                        insideEntry = false
                    }
                }
            }
            eventType = parser.next()
        }
        return articles
    }

    private fun safeNextText(parser: XmlPullParser): String {
        return runCatching {
            if (parser.next() == XmlPullParser.TEXT) {
                val result = parser.text.orEmpty()
                parser.nextTag()
                result
            } else {
                ""
            }
        }.getOrDefault("")
    }

    private fun extractImageFromHtml(html: String): String? {
        val match = imgRegex.find(html)?.groupValues?.getOrNull(1)
        return match?.let(::normalizeImageUrl)
    }

    private fun normalizeImageUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        return when {
            trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("http://") -> "https://" + trimmed.removePrefix("http://")
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> null
        }
    }

    private fun String.hasImageExtension(): Boolean {
        val lower = lowercase(Locale.US)
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".png") || lower.endsWith(".webp")
    }

    private fun stripHtml(raw: String): String {
        if (raw.isBlank()) return ""
        val decoded = Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT).toString()
        return decoded
            .replace('\uFFFC', ' ')
            .trim()
    }

    private fun parseDateEpoch(raw: String): Long {
        if (raw.isBlank()) return System.currentTimeMillis()
        runCatching { return Instant.parse(raw).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(raw, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() }
        runCatching { return ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }

        for (pattern in rfcFormats) {
            runCatching {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.isLenient = true
                val parsed = sdf.parse(raw)
                if (parsed != null) return parsed.time
            }
        }
        return System.currentTimeMillis()
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}

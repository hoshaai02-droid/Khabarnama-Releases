package com.example.data.remote

import com.example.data.model.FootballMatch
import com.example.data.model.MatchPhase
import com.example.data.model.ResolvedStreamCandidate
import com.example.data.model.StreamResolutionResult
import com.example.data.model.StreamSourceType
import com.example.util.PersianFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class FootballScheduleResult(
    val matches: List<FootballMatch>,
    val football360Ok: Boolean,
    val footballiOk: Boolean,
    val fetchedAtEpochMs: Long
)

class FootballLiveClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    suspend fun fetchLiveMatches(): FootballScheduleResult = withContext(Dispatchers.IO + SupervisorJob()) {
        val f360Deferred = async { runCatching { fetchFootball360Fixtures() } }
        val fbScoresDeferred = async { runCatching { fetchFootballiLiveScores() } }
        val fbProgramsDeferred = async { runCatching { fetchFootballiLivePrograms() } }

        val f360Matches = f360Deferred.await().getOrNull()
        val fbMatches = fbScoresDeferred.await().getOrNull()
        val fbPrograms = fbProgramsDeferred.await().getOrNull().orEmpty()

        val merged = mergeMatches(
            f360List = f360Matches.orEmpty(),
            fbList = fbMatches.orEmpty(),
            fbPrograms = fbPrograms
        )

        FootballScheduleResult(
            matches = merged,
            football360Ok = f360Matches != null,
            footballiOk = fbMatches != null || fbPrograms.isNotEmpty(),
            fetchedAtEpochMs = System.currentTimeMillis()
        )
    }

    suspend fun resolveStreamForMatch(match: FootballMatch): StreamResolutionResult =
        withContext(Dispatchers.IO + SupervisorJob()) {
            val candidates = mutableListOf<ResolvedStreamCandidate>()
            val diagnostics = mutableListOf<String>()

            // 1. Check Footballi (explicitly linked showId, or search /live programs strictly matching this match's teams)
            val showId = match.footballiShowId ?: findMatchingFootballiProgramId(match)
            if (showId != null) {
                resolveFromFootballiShow(showId, match, candidates, diagnostics)
            } else {
                diagnostics += "فوتبالی: برنامه پخش مستقیمی برای بازی «${match.homeTeam} - ${match.awayTeam}» در لیست پخش آنلاین ثبت نشده است"
            }

            // 2. Check Football360 (explicitly linked post_code for this exact match)
            val postCode = match.football360PostCode
            if (!postCode.isNullOrBlank()) {
                resolveFromFootball360Post(postCode, match, candidates, diagnostics)
            } else {
                diagnostics += "فوتبال ۳۶۰: صفحه پخش مستقیمی برای این مسابقه منتشر نشده است"
            }

            // 3. If live stream unavailable and match has ended with Footballi VOD highlights, expose as highlights
            if (candidates.isEmpty() && match.phase == MatchPhase.FINISHED && !match.footballiHighlightsUrl.isNullOrBlank()) {
                val ok = verifyM3u8Reachable(match.footballiHighlightsUrl, referer = "https://footballi.net/")
                if (ok) {
                    candidates += ResolvedStreamCandidate(
                        source = StreamSourceType.FOOTBALLI,
                        providerDetail = "خلاصه بازی فوتبالی (VOD)",
                        streamUrl = match.footballiHighlightsUrl,
                        isLiveStream = false,
                        headers = mapOf("Referer" to "https://footballi.net/")
                    )
                }
            }

            if (candidates.isNotEmpty()) {
                StreamResolutionResult.Playable(
                    primary = candidates.first(),
                    alternatives = candidates.drop(1),
                    diagnostics = diagnostics
                )
            } else {
                val fallbackWeb = when {
                    !match.football360PostCode.isNullOrBlank() ->
                        "https://football360.ir/live/${match.football360PostCode}/${match.football360Slug.orEmpty()}"
                    showId != null -> "https://footballi.net/live/show/$showId"
                    else -> null
                }
                StreamResolutionResult.Unavailable(
                    reason = "پخش زنده قابل پخش در برنامه برای این مسابقه فعال نیست",
                    diagnostics = diagnostics,
                    fallbackPageUrl = fallbackWeb
                )
            }
        }

    private fun resolveFromFootballiShow(
        showId: Int,
        expectedMatch: FootballMatch,
        outCandidates: MutableList<ResolvedStreamCandidate>,
        diagnostics: MutableList<String>
    ) {
        val html = runCatching {
            httpGet("https://footballi.net/live/show/$showId", referer = "https://footballi.net/live")
        }.getOrElse { err ->
            diagnostics += "فوتبالی: خطا در دریافت صفحه پخش #$showId (${err.message ?: "خطای شبکه"})"
            return
        }

        val rsc = extractNextFlightPayload(html)
        val selectedIdx = rsc.indexOf("\"selectedProgram\":{")
        val scoped = if (selectedIdx >= 0) {
            rsc.substring(selectedIdx, minOf(rsc.length, selectedIdx + 3500))
        } else {
            rsc
        }

        val isBroadcasting = Regex(""""is_broadcasting"\s*:\s*(true|false)""")
            .find(scoped)?.groupValues?.getOrNull(1) == "true"
        val secondsToStart = Regex(""""seconds_to_start"\s*:\s*(-?\d+)""")
            .find(scoped)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val statusText = Regex(""""status_text"\s*:\s*"([^"]*)"""")
            .find(scoped)?.groupValues?.getOrNull(1).orEmpty()
        val programTitle = Regex(""""title"\s*:\s*"([^"]*)"""")
            .find(scoped)?.groupValues?.getOrNull(1).orEmpty()

        // Ensure the selectedProgram belongs to the exact same match teams so one game's link is never reused for another
        val showHome = Regex(""""home_team"\s*:\s*\{[^}]*?"name_fa"\s*:\s*"([^"]*)"""")
            .find(scoped)?.groupValues?.getOrNull(1)
        val showAway = Regex(""""away_team"\s*:\s*\{[^}]*?"name_fa"\s*:\s*"([^"]*)"""")
            .find(scoped)?.groupValues?.getOrNull(1)
        val teamsAligned = when {
            !showHome.isNullOrBlank() && !showAway.isNullOrBlank() ->
                teamsMatch(expectedMatch.homeTeam, expectedMatch.awayTeam, showHome, showAway)
            programTitle.isNotBlank() ->
                titleContainsBothTeams(programTitle, expectedMatch.homeTeam, expectedMatch.awayTeam)
            else -> false
        }
        if (!teamsAligned) {
            diagnostics += "فوتبالی: صفحه #$showId متعلق به برنامه دیگری (${programTitle.ifBlank { "$showHome - $showAway" }}) بود و رد شد"
            return
        }

        if (!isBroadcasting) {
            diagnostics += if (secondsToStart != null && secondsToStart > 60) {
                "فوتبالی: پخش زنده این مسابقه هنوز آغاز نشده است (پخش شبکه پیش از شروع مسابقه غیرفعال نگه داشته شد تا بازی اشتباهی پخش نشود)"
            } else {
                "فوتبالی: پخش زنده این صفحه در حال حاضر فعال نیست (is_broadcasting=false، وضعیت: ${statusText.ifBlank { "نامشخص" }})"
            }
            return
        }

        val channelBlock = Regex(""""channel"\s*:\s*\{([^}]*)\}""").find(scoped)?.groupValues?.getOrNull(1).orEmpty()
        val channelUrl = Regex(""""url"\s*:\s*"([^"]+)"""").find(channelBlock)?.groupValues?.getOrNull(1)
            ?: Regex("""https?://[^\s"\\]+\.m3u8[^\s"\\]*""").find(scoped)?.value

        if (channelUrl.isNullOrBlank()) {
            diagnostics += "فوتبالی: هنوز لینک استریم (.m3u8) برای این مسابقه صادر نشده است"
            return
        }

        val headers = mapOf("Referer" to "https://footballi.net/")
        if (verifyM3u8Reachable(channelUrl, referer = "https://footballi.net/")) {
            outCandidates += ResolvedStreamCandidate(
                source = StreamSourceType.FOOTBALLI,
                providerDetail = "پخش مستقیم فوتبالی (HLS)",
                streamUrl = channelUrl,
                isLiveStream = true,
                headers = headers
            )
        } else {
            diagnostics += "فوتبالی: استریم یافت شد ولی سرور پخش در دسترس نبود ($channelUrl)"
        }
    }

    private fun resolveFromFootball360Post(
        postCode: String,
        expectedMatch: FootballMatch,
        outCandidates: MutableList<ResolvedStreamCandidate>,
        diagnostics: MutableList<String>
    ) {
        val raw = runCatching {
            httpGet("https://football360.ir/api/cms/v3/posts/$postCode/")
        }.getOrElse { err ->
            diagnostics += "فوتبال ۳۶۰: خطا در دریافت جزئیات پخش (${err.message ?: "خطای شبکه"})"
            return
        }

        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val post = root["result"]?.jsonObject?.get("post")?.jsonObject ?: return
        val liveDetail = post["live_detail"]?.jsonObject ?: return

        // Verify match teams match before resolving streams
        val matchObj = liveDetail["match"]?.jsonObject
        val hName = matchObj?.get("home_team")?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull
        val aName = matchObj?.get("away_team")?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull
        if (!hName.isNullOrBlank() && !aName.isNullOrBlank() &&
            !teamsMatch(expectedMatch.homeTeam, expectedMatch.awayTeam, hName, aName)
        ) {
            diagnostics += "فوتبال ۳۶۰: صفحه پخش #$postCode متعلق به بازی دیگری است و استفاده نشد"
            return
        }

        val isLiveNow = liveDetail["is_live_now"]?.jsonPrimitive?.booleanOrNull == true
        val streamsArr = liveDetail["streams"] as? JsonArray
        val primaryStream = liveDetail["stream"] as? JsonObject

        // 1. Check primary stream hls_playlist
        val primaryStatus = primaryStream?.get("stream_status")?.jsonPrimitive?.contentOrNull
        val primaryHls = primaryStream?.get("hls_playlist")?.jsonPrimitive?.contentOrNull
        if (primaryStatus == "OnStream" && !primaryHls.isNullOrBlank()) {
            if (verifyM3u8Reachable(primaryHls, referer = "https://football360.ir/")) {
                outCandidates += ResolvedStreamCandidate(
                    source = StreamSourceType.FOOTBALL360,
                    providerDetail = "فوتبال ۳۶۰ (HLS مستقیم)",
                    streamUrl = primaryHls,
                    isLiveStream = isLiveNow,
                    headers = mapOf("Referer" to "https://football360.ir/")
                )
            }
        }

        var sawArvanOff = false
        var aparatBlockReason: String? = null

        streamsArr?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val provider = obj["provider"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val meta = obj["meta"] as? JsonObject ?: return@forEach
            val status = meta["stream_status"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val commentator = obj["commentator"]?.jsonObject?.get("fullname")?.jsonPrimitive?.contentOrNull

            if (provider.equals("ARVAN", ignoreCase = true)) {
                val hls = meta["hls_playlist"]?.jsonPrimitive?.contentOrNull
                if (status == "OnStream" && !hls.isNullOrBlank()) {
                    if (verifyM3u8Reachable(hls, referer = "https://football360.ir/")) {
                        outCandidates += ResolvedStreamCandidate(
                            source = StreamSourceType.FOOTBALL360,
                            providerDetail = "فوتبال ۳۶۰ (سرور آروان)",
                            streamUrl = hls,
                            isLiveStream = isLiveNow,
                            headers = mapOf("Referer" to "https://football360.ir/"),
                            commentator = commentator
                        )
                    }
                } else {
                    sawArvanOff = true
                }
            } else if (provider.equals("APARAT", ignoreCase = true)) {
                val getHlsUrl = meta["get_hls_url"]?.jsonPrimitive?.contentOrNull
                if ((status == "OnStream" || isLiveNow) && !getHlsUrl.isNullOrBlank()) {
                    val (resolvedAparat, errDetail) = tryResolveAparatSportHls(getHlsUrl)
                    if (resolvedAparat != null) {
                        outCandidates += ResolvedStreamCandidate(
                            source = StreamSourceType.FOOTBALL360,
                            providerDetail = "فوتبال ۳۶۰ (آپارات‌اسپرت)",
                            streamUrl = resolvedAparat,
                            isLiveStream = true,
                            headers = mapOf("Referer" to "https://football360.ir/"),
                            commentator = commentator
                        )
                    } else {
                        aparatBlockReason = errDetail
                    }
                }
            }
        }

        if (outCandidates.none { it.source == StreamSourceType.FOOTBALL360 }) {
            when {
                aparatBlockReason != null && sawArvanOff ->
                    diagnostics += "فوتبال ۳۶۰: سرور آروان غیرفعال است (OffStream) و $aparatBlockReason"
                aparatBlockReason != null ->
                    diagnostics += "فوتبال ۳۶۰: $aparatBlockReason"
                sawArvanOff ->
                    diagnostics += "فوتبال ۳۶۰: پخش زنده این مسابقه در سرورهای فوتبال ۳۶۰ در وضعیت غیرفعال یا آماده پخش است"
                else ->
                    diagnostics += "فوتبال ۳۶۰: جریان پخش مستقیمی در این صفحه فعال نیست"
            }
        }
    }

    private fun tryResolveAparatSportHls(getHlsUrl: String): Pair<String?, String?> {
        return runCatching {
            val req = Request.Builder()
                .url(getHlsUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("User-Agent", mobileUa)
                .header("Accept", "application/json, text/plain, */*")
                .header("Referer", "https://football360.ir/")
                .header("Origin", "https://football360.ir")
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val isVpnBlock = body.contains("VPN Error", ignoreCase = true)
                    val reason = if (resp.code == 403 && isVpnBlock) {
                        "سرور آپارات‌اسپرت دسترسی از خارج ایران یا با VPN را مسدود کرده است (HTTP 403 - VPN Error)"
                    } else {
                        "سرور آپارات‌اسپرت خطای HTTP ${resp.code} برگرداند"
                    }
                    return@runCatching null to reason
                }
                val m3u8 = Regex("""https?://[^\s"\\]+\.m3u8[^\s"\\]*""").find(body)?.value
                if (!m3u8.isNullOrBlank() && verifyM3u8Reachable(m3u8, "https://football360.ir/")) {
                    m3u8 to null
                } else {
                    null to "لینک استریم معتبر (.m3u8) در پاسخ آپارات‌اسپرت یافت نشد"
                }
            }
        }.getOrElse { err ->
            null to "خطا در ارتباط با آپارات‌اسپرت (${err.message ?: "خطای شبکه"})"
        }
    }

    private fun verifyM3u8Reachable(url: String, referer: String? = null): Boolean {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("User-Agent", mobileUa)
            if (!referer.isNullOrBlank()) {
                builder.header("Referer", referer)
            }
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching false
                val text = resp.body?.string().orEmpty()
                text.contains("#EXTM3U")
            }
        }.getOrDefault(false)
    }

    private fun fetchFootball360Fixtures(): List<RawF360Match> {
        val tehranToday = LocalDate.now(ZoneId.of("Asia/Tehran"))
            .format(DateTimeFormatter.ISO_LOCAL_DATE)
        val url = "https://football360.ir/api/base/v2/competition-trends/fixtures/$tehranToday/?live_detail=yes&slugs="
        val body = httpGet(url)
        val root = json.parseToJsonElement(body).jsonObject
        val comps = root["data"] as? JsonArray ?: return emptyList()

        val result = mutableListOf<RawF360Match>()
        for (compElem in comps) {
            val comp = compElem as? JsonObject ?: continue
            val compTitle = comp["title"]?.jsonPrimitive?.contentOrNull
                ?: comp["english_name"]?.jsonPrimitive?.contentOrNull
                ?: "مسابقات فوتبال"
            val stages = comp["competition_trend_stages"] as? JsonArray ?: continue
            for (stageElem in stages) {
                val stage = stageElem as? JsonObject ?: continue
                val matches = stage["matches"] as? JsonArray ?: continue
                for (mElem in matches) {
                    val m = mElem as? JsonObject ?: continue
                    val homeObj = m["home_team"] as? JsonObject ?: continue
                    val awayObj = m["away_team"] as? JsonObject ?: continue
                    val homeTitle = homeObj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val awayTitle = awayObj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (homeTitle.isBlank() || awayTitle.isBlank()) continue

                    val sd = (m["status_details"] as? JsonObject)
                        ?: (m["status"] as? JsonObject)
                        ?: JsonObject(emptyMap())
                    val statusType = sd["status_type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val statusId = sd["status_id"]?.jsonPrimitive?.intOrNull
                    val statusTitle = sd["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val minute = m["minute"]?.jsonPrimitive?.intOrNull
                    val homeScore = m["home_score"]?.jsonPrimitive?.intOrNull
                    val awayScore = m["away_score"]?.jsonPrimitive?.intOrNull
                    val homePen = m["home_penalty_score"]?.jsonPrimitive?.intOrNull
                    val awayPen = m["away_penalty_score"]?.jsonPrimitive?.intOrNull
                    val holdsAt = m["holds_at"]?.jsonPrimitive?.longOrNull

                    val liveDetail = m["live_detail"] as? JsonObject
                    val postCode = liveDetail?.get("post_code")?.jsonPrimitive?.contentOrNull
                    val postSlug = liveDetail?.get("post_slug")?.jsonPrimitive?.contentOrNull
                    val isLiveNow = liveDetail?.get("is_live_now")?.jsonPrimitive?.booleanOrNull == true

                    val (phase, minDisplay, statusDisplay) = parseF360Status(
                        statusType = statusType,
                        statusId = statusId,
                        statusTitle = statusTitle,
                        minute = minute,
                        holdsAtSec = holdsAt
                    )

                    result += RawF360Match(
                        homeTeam = homeTitle,
                        awayTeam = awayTitle,
                        homeTeamEn = homeObj["english_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        awayTeamEn = awayObj["english_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        homeLogo = homeObj["logo"]?.jsonPrimitive?.contentOrNull,
                        awayLogo = awayObj["logo"]?.jsonPrimitive?.contentOrNull,
                        homeScore = homeScore,
                        awayScore = awayScore,
                        homePen = homePen,
                        awayPen = awayPen,
                        competition = compTitle,
                        phase = phase,
                        minuteDisplay = minDisplay,
                        statusDisplay = statusDisplay,
                        kickoffEpochSec = holdsAt,
                        postCode = postCode,
                        postSlug = postSlug,
                        isLiveStreamFlag = isLiveNow
                    )
                }
            }
        }
        return result
    }

    /**
     * Exact parity with Football360 live-score status rules:
     * Only status_id == 1 (or explicit half-time title) is HALF_TIME.
     * In-progress matches in 1st half (e.g. 9002), 2nd half (e.g. 2), or extra time display real live minute.
     */
    private fun parseF360Status(
        statusType: String,
        statusId: Int?,
        statusTitle: String,
        minute: Int?,
        holdsAtSec: Long?
    ): Triple<MatchPhase, String?, String> {
        return when (statusType.lowercase(Locale.US)) {
            "inprogress" -> {
                val lowerTitle = statusTitle.trim()
                val isExplicitHalftime = statusId == 1 ||
                    lowerTitle == "بین دو نیمه" ||
                    lowerTitle.equals("HT", ignoreCase = true)
                when {
                    isExplicitHalftime -> Triple(MatchPhase.HALF_TIME, null, "بین دو نیمه")
                    statusId == 4 -> Triple(MatchPhase.PENALTIES, null, statusTitle.ifBlank { "ضربات پنالتی" })
                    statusId in setOf(14, 20, 231, 271) ->
                        Triple(MatchPhase.PAUSED, null, statusTitle.ifBlank { "توقف موقت" })
                    else -> {
                        val minLabel = formatLiveMinute(minute)
                        val phaseLabel = statusTitle.ifBlank { "در حال برگزاری" }
                        val combined = if (minLabel != null) "$phaseLabel • $minLabel" else phaseLabel
                        Triple(MatchPhase.LIVE, minLabel, combined)
                    }
                }
            }

            "finished" -> Triple(MatchPhase.FINISHED, null, statusTitle.ifBlank { "پایان بازی" })
            "cancelled", "postponed" -> Triple(MatchPhase.CANCELLED, null, statusTitle.ifBlank { "لغو شده" })
            else -> {
                val timeLabel = holdsAtSec?.let(::formatTehranKickoff) ?: statusTitle.ifBlank { "آغاز نشده" }
                Triple(MatchPhase.NOT_STARTED, null, timeLabel)
            }
        }
    }

    private fun fetchFootballiLivePrograms(): List<FootballiProgram> {
        val html = httpGet("https://footballi.net/live")
        val programs = LinkedHashMap<Int, FootballiProgram>()

        // Primary: SSR anchor cards <a href="/live/show/{id}">...<img alt="...">...</a>
        val anchorRegex = Regex("""<a[^>]*href="/live/show/(\d+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        for (m in anchorRegex.findAll(html)) {
            val id = m.groupValues[1].toIntOrNull() ?: continue
            val inner = m.groupValues[2]
            val altTitle = Regex("""alt="([^"]+)"""").find(inner)?.groupValues?.getOrNull(1)?.trim()
            val plainText = inner.replace(Regex("""<[^>]+>"""), " ").replace(Regex("""\s+"""), " ").trim()
            val title = (altTitle?.takeIf { it.isNotBlank() } ?: plainText).trim()
            if (title.isBlank()) continue

            val isLive = inner.contains("زنده")
            val cleanTeams = title
                .replace(Regex("""^(?:پخش زنده\s+)?(?:بازی\s+|مسابقه\s+)?(?:فوتبال\s+)?"""), "")
                .trim()
            val teamParts = cleanTeams.split(Regex("""\s+[-–—]\s+|\s+و\s+"""), limit = 2)
                .map { it.trim() }
                .filter { it.isNotBlank() }

            programs[id] = FootballiProgram(
                id = id,
                title = title,
                isLive = isLive,
                homeName = teamParts.getOrNull(0),
                awayName = teamParts.getOrNull(1)
            )
        }

        // Secondary fallback: Next.js RSC inline program objects if present
        if (programs.isEmpty()) {
            val payload = extractNextFlightPayload(html)
            val rscRegex = Regex(
                """\{"id":(\d+),"title":"([^"]+)","coverUrl":"([^"]*)","isLive":(true|false)(?:,"homeTeam":(\{[^}]+\}|null),"awayTeam":(\{[^}]+\}|null))?"""
            )
            for (m in rscRegex.findAll(payload)) {
                val id = m.groupValues[1].toIntOrNull() ?: continue
                val title = m.groupValues[2]
                val isLive = m.groupValues[4] == "true"
                val homeName = Regex(""""name":"([^"]+)"""").find(m.groupValues[5])?.groupValues?.getOrNull(1)
                val awayName = Regex(""""name":"([^"]+)"""").find(m.groupValues[6])?.groupValues?.getOrNull(1)
                programs[id] = FootballiProgram(
                    id = id,
                    title = title,
                    isLive = isLive,
                    homeName = homeName,
                    awayName = awayName
                )
            }
        }

        return programs.values.toList()
    }

    private fun fetchFootballiLiveScores(): List<RawFbMatch> {
        val html = httpGet("https://footballi.net/live-scores")
        val payload = extractNextFlightPayload(html)
        val result = mutableListOf<RawFbMatch>()

        // Locate each "matches":[ ... ] array in the RSC JSON payload
        var searchIdx = 0
        while (true) {
            val idx = payload.indexOf("\"matches\":[", searchIdx)
            if (idx == -1) break
            val arrStart = payload.indexOf('[', idx)
            val arrJson = extractBalancedJsonArray(payload, arrStart) ?: break
            searchIdx = arrStart + arrJson.length

            val arr = runCatching { json.parseToJsonElement(arrJson).jsonArray }.getOrNull() ?: continue
            for (elem in arr) {
                val m = elem as? JsonObject ?: continue
                val homeObj = m["home_team"] as? JsonObject ?: continue
                val awayObj = m["away_team"] as? JsonObject ?: continue
                val homeFa = homeObj["name_fa"]?.jsonPrimitive?.contentOrNull
                    ?: homeObj["name_en"]?.jsonPrimitive?.contentOrNull
                    ?: continue
                val awayFa = awayObj["name_fa"]?.jsonPrimitive?.contentOrNull
                    ?: awayObj["name_en"]?.jsonPrimitive?.contentOrNull
                    ?: continue

                val started = m["match_started"]?.jsonPrimitive?.booleanOrNull == true
                val ended = m["match_ended"]?.jsonPrimitive?.booleanOrNull == true
                val statusRaw = m["status"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val homeScore = m["home_team_score"]?.jsonPrimitive?.intOrNull
                val awayScore = m["away_team_score"]?.jsonPrimitive?.intOrNull
                val homePen = m["home_team_pen"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }
                val awayPen = m["away_team_pen"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }
                val compName = (m["competition"] as? JsonObject)
                    ?.get("name_fa")?.jsonPrimitive?.contentOrNull
                    ?: (m["competition"] as? JsonObject)?.get("name_en")?.jsonPrimitive?.contentOrNull
                    ?: "فوتبال"
                val timestamp = m["timestamp"]?.jsonPrimitive?.longOrNull
                val hasLive = m["has_live"]?.jsonPrimitive?.booleanOrNull == true
                val playbackStream = (m["playback_video"] as? JsonObject)
                    ?.get("stream_url")?.jsonPrimitive?.contentOrNull

                val (phase, minDisplay, statusDisplay) = parseFootballiStatus(
                    started = started,
                    ended = ended,
                    statusRaw = statusRaw,
                    timestampSec = timestamp
                )

                result += RawFbMatch(
                    homeTeam = homeFa,
                    awayTeam = awayFa,
                    homeTeamEn = homeObj["name_en"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    awayTeamEn = awayObj["name_en"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    homeLogo = homeObj["logo"]?.jsonPrimitive?.contentOrNull,
                    awayLogo = awayObj["logo"]?.jsonPrimitive?.contentOrNull,
                    homeScore = if (started) homeScore else null,
                    awayScore = if (started) awayScore else null,
                    homePen = homePen,
                    awayPen = awayPen,
                    competition = compName,
                    phase = phase,
                    minuteDisplay = minDisplay,
                    statusDisplay = statusDisplay,
                    kickoffEpochSec = timestamp,
                    hasLive = hasLive,
                    highlightsUrl = playbackStream
                )
            }
        }
        return result
    }

    private fun parseFootballiStatus(
        started: Boolean,
        ended: Boolean,
        statusRaw: String,
        timestampSec: Long?
    ): Triple<MatchPhase, String?, String> {
        val clean = statusRaw.replace("\u2009", "").trim()
        return when {
            ended || clean == "پایان" -> Triple(MatchPhase.FINISHED, null, "پایان بازی")
            !started -> {
                val timeStr = clean.ifBlank {
                    timestampSec?.let(::formatTehranKickoff) ?: "آغاز نشده"
                }
                Triple(MatchPhase.NOT_STARTED, null, PersianFormatter.toPersianDigits(timeStr))
            }
            clean.contains("بین دو نیمه") || clean.equals("HT", ignoreCase = true) ->
                Triple(MatchPhase.HALF_TIME, null, "بین دو نیمه")
            clean.contains("پنالتی") ->
                Triple(MatchPhase.PENALTIES, null, "ضربات پنالتی")
            clean.contains("لغو") || clean.contains("تعویق") ->
                Triple(MatchPhase.CANCELLED, null, clean)
            else -> {
                val digits = Regex("""\d+(?:\+\d+)?""").find(clean)?.value
                val minDisplay = digits?.let { "${PersianFormatter.toPersianDigits(it)}'" }
                val label = if (minDisplay != null) "در حال برگزاری • $minDisplay" else "در حال برگزاری"
                Triple(MatchPhase.LIVE, minDisplay, label)
            }
        }
    }

    private fun findMatchingFootballiProgramId(match: FootballMatch): Int? {
        val programs = runCatching { fetchFootballiLivePrograms() }.getOrDefault(emptyList())
        return programs.firstOrNull { prog ->
            if (!prog.homeName.isNullOrBlank() && !prog.awayName.isNullOrBlank()) {
                teamsMatch(match.homeTeam, match.awayTeam, prog.homeName, prog.awayName)
            } else {
                titleContainsBothTeams(prog.title, match.homeTeam, match.awayTeam)
            }
        }?.id
    }

    private fun mergeMatches(
        f360List: List<RawF360Match>,
        fbList: List<RawFbMatch>,
        fbPrograms: List<FootballiProgram>
    ): List<FootballMatch> {
        val now = System.currentTimeMillis()
        val combined = mutableListOf<FootballMatch>()
        val matchedFbIndices = HashSet<Int>()

        fun findFbProgram(home: String, away: String, homeEn: String, awayEn: String): FootballiProgram? {
            return fbPrograms.firstOrNull { prog ->
                if (!prog.homeName.isNullOrBlank() && !prog.awayName.isNullOrBlank()) {
                    teamsMatch(home, away, prog.homeName, prog.awayName) ||
                        (homeEn.isNotBlank() && awayEn.isNotBlank() && teamsMatch(homeEn, awayEn, prog.homeName, prog.awayName))
                } else {
                    titleContainsBothTeams(prog.title, home, away)
                }
            }
        }

        // Start with Football360 matches (de-duplicated by team pair)
        val seenKeys = HashSet<String>()
        for (f360 in f360List) {
            val pairKey = "${normalizeTeam(f360.homeTeam)}|${normalizeTeam(f360.awayTeam)}"
            if (!seenKeys.add(pairKey)) continue

            val fbIdx = fbList.indexOfFirst { fb ->
                teamsMatch(f360.homeTeam, f360.awayTeam, fb.homeTeam, fb.awayTeam) ||
                    (f360.homeTeamEn.isNotBlank() && fb.homeTeamEn.isNotBlank() &&
                        teamsMatch(f360.homeTeamEn, f360.awayTeamEn, fb.homeTeamEn, fb.awayTeamEn))
            }
            val fb = if (fbIdx >= 0) {
                matchedFbIndices.add(fbIdx)
                fbList[fbIdx]
            } else null

            val prog = findFbProgram(f360.homeTeam, f360.awayTeam, f360.homeTeamEn, f360.awayTeamEn)

            val (phase, minDisp, statusDisp) = chooseMostAccurateLiveStatus(
                f360Phase = f360.phase,
                f360Min = f360.minuteDisplay,
                f360Status = f360.statusDisplay,
                fbPhase = fb?.phase,
                fbMin = fb?.minuteDisplay,
                fbStatus = fb?.statusDisplay
            )

            combined += FootballMatch(
                matchKey = pairKey,
                homeTeam = f360.homeTeam,
                awayTeam = f360.awayTeam,
                homeTeamLogo = f360.homeLogo ?: fb?.homeLogo,
                awayTeamLogo = f360.awayLogo ?: fb?.awayLogo,
                homeScore = f360.homeScore ?: fb?.homeScore,
                awayScore = f360.awayScore ?: fb?.awayScore,
                homePenaltyScore = f360.homePen ?: fb?.homePen,
                awayPenaltyScore = f360.awayPen ?: fb?.awayPen,
                competitionName = f360.competition,
                phase = phase,
                minuteDisplay = minDisp,
                statusDisplay = statusDisp,
                kickoffEpochSec = f360.kickoffEpochSec ?: fb?.kickoffEpochSec,
                footballiShowId = prog?.id,
                footballiHighlightsUrl = fb?.highlightsUrl,
                football360PostCode = f360.postCode,
                football360Slug = f360.postSlug,
                hasFootballiLiveFlag = prog?.isLive == true || fb?.hasLive == true,
                hasFootball360LiveFlag = f360.isLiveStreamFlag,
                updatedAtEpochMs = now
            )
        }

        // Add remaining Footballi matches that were not in Football360
        fbList.forEachIndexed { idx, fb ->
            if (idx in matchedFbIndices) return@forEachIndexed
            val pairKey = "${normalizeTeam(fb.homeTeam)}|${normalizeTeam(fb.awayTeam)}"
            if (!seenKeys.add(pairKey)) return@forEachIndexed

            val prog = findFbProgram(fb.homeTeam, fb.awayTeam, fb.homeTeamEn, fb.awayTeamEn)
            combined += FootballMatch(
                matchKey = pairKey,
                homeTeam = fb.homeTeam,
                awayTeam = fb.awayTeam,
                homeTeamLogo = fb.homeLogo,
                awayTeamLogo = fb.awayLogo,
                homeScore = fb.homeScore,
                awayScore = fb.awayScore,
                homePenaltyScore = fb.homePen,
                awayPenaltyScore = fb.awayPen,
                competitionName = fb.competition,
                phase = fb.phase,
                minuteDisplay = fb.minuteDisplay,
                statusDisplay = fb.statusDisplay,
                kickoffEpochSec = fb.kickoffEpochSec,
                footballiShowId = prog?.id,
                footballiHighlightsUrl = fb.highlightsUrl,
                football360PostCode = null,
                football360Slug = null,
                hasFootballiLiveFlag = prog?.isLive == true || fb.hasLive,
                hasFootball360LiveFlag = false,
                updatedAtEpochMs = now
            )
        }

        // Sort: Live first, then Half-Time/Penalties/Paused, then Not Started with broadcast, then others, then Finished
        return combined.sortedWith(
            compareBy<FootballMatch>(
                { phaseSortPriority(it.phase) },
                { if (it.hasAnyPotentialBroadcast) 0 else 1 },
                { it.kickoffEpochSec ?: Long.MAX_VALUE }
            )
        )
    }

    /**
     * Prevents stale or misclassified "بین دو نیمه" when a match is actively in play.
     * Prefer LIVE with an explicit minute over HALF_TIME or NOT_STARTED.
     */
    private fun chooseMostAccurateLiveStatus(
        f360Phase: MatchPhase,
        f360Min: String?,
        f360Status: String,
        fbPhase: MatchPhase?,
        fbMin: String?,
        fbStatus: String?
    ): Triple<MatchPhase, String?, String> {
        if (fbPhase == null || fbStatus == null) {
            return Triple(f360Phase, f360Min, f360Status)
        }
        return when {
            f360Phase == MatchPhase.LIVE && f360Min != null -> Triple(f360Phase, f360Min, f360Status)
            fbPhase == MatchPhase.LIVE && fbMin != null -> Triple(fbPhase, fbMin, fbStatus)
            f360Phase == MatchPhase.LIVE -> Triple(f360Phase, f360Min, f360Status)
            fbPhase == MatchPhase.LIVE -> Triple(fbPhase, fbMin, fbStatus)
            f360Phase == MatchPhase.FINISHED -> Triple(f360Phase, f360Min, f360Status)
            fbPhase == MatchPhase.FINISHED -> Triple(fbPhase, fbMin, fbStatus)
            else -> Triple(f360Phase, f360Min, f360Status)
        }
    }

    private fun phaseSortPriority(phase: MatchPhase): Int = when (phase) {
        MatchPhase.LIVE -> 0
        MatchPhase.PENALTIES -> 1
        MatchPhase.HALF_TIME -> 2
        MatchPhase.PAUSED -> 3
        MatchPhase.NOT_STARTED -> 4
        MatchPhase.FINISHED -> 5
        MatchPhase.CANCELLED -> 6
    }

    private fun formatLiveMinute(minute: Int?): String? {
        if (minute == null || minute <= 0) return null
        val text = when (minute) {
            45 -> "45+"
            90 -> "90+"
            105 -> "105+"
            120 -> "120+"
            else -> minute.toString()
        }
        return "${PersianFormatter.toPersianDigits(text)}'"
    }

    private fun formatTehranKickoff(epochSec: Long): String {
        val sdf = SimpleDateFormat("HH:mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Tehran")
        }
        return PersianFormatter.toPersianDigits(sdf.format(Date(epochSec * 1000L)))
    }

    private fun extractNextFlightPayload(html: String): String {
        val regex = Regex("""self\.__next_f\.push\(\[1,"(.*?)"\]\)""", RegexOption.DOT_MATCHES_ALL)
        val sb = StringBuilder()
        for (m in regex.findAll(html)) {
            sb.append(m.groupValues[1].replace("\\\"", "\""))
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun extractBalancedJsonArray(text: String, openBracketIdx: Int): String? {
        if (openBracketIdx < 0 || openBracketIdx >= text.length || text[openBracketIdx] != '[') return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in openBracketIdx until text.length) {
            val ch = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '[') depth++
                else if (ch == ']') {
                    depth--
                    if (depth == 0) {
                        return text.substring(openBracketIdx, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun teamsMatch(h1: String, a1: String, h2: String, a2: String): Boolean {
        val nh1 = normalizeTeam(h1)
        val na1 = normalizeTeam(a1)
        val nh2 = normalizeTeam(h2)
        val na2 = normalizeTeam(a2)
        if (nh1.isBlank() || na1.isBlank() || nh2.isBlank() || na2.isBlank()) return false
        return (teamSimilar(nh1, nh2) && teamSimilar(na1, na2)) ||
            (teamSimilar(nh1, na2) && teamSimilar(na1, nh2))
    }

    private fun titleContainsBothTeams(title: String, home: String, away: String): Boolean {
        val nt = normalizeTeam(title)
        val nh = normalizeTeam(home)
        val na = normalizeTeam(away)
        return nh.length >= 2 && na.length >= 2 && nt.contains(nh) && nt.contains(na)
    }

    private fun teamSimilar(t1: String, t2: String): Boolean {
        if (t1 == t2) return true
        return (t1.length >= 3 && t2.contains(t1)) || (t2.length >= 3 && t1.contains(t2))
    }

    private fun normalizeTeam(raw: String): String {
        return raw
            .replace('ي', 'ی')
            .replace('ك', 'ک')
            .replace('ة', 'ه')
            .replace("\u200c", "")
            .replace("تراکتورسازی", "تراکتور")
            .replace("فوتبال", "")
            .replace(Regex("""\b(?:fc|sc|ac)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[\s\-_]+"""), "")
            .lowercase(Locale.US)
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

    private data class FootballiProgram(
        val id: Int,
        val title: String,
        val isLive: Boolean,
        val homeName: String?,
        val awayName: String?
    )

    private data class RawF360Match(
        val homeTeam: String,
        val awayTeam: String,
        val homeTeamEn: String,
        val awayTeamEn: String,
        val homeLogo: String?,
        val awayLogo: String?,
        val homeScore: Int?,
        val awayScore: Int?,
        val homePen: Int?,
        val awayPen: Int?,
        val competition: String,
        val phase: MatchPhase,
        val minuteDisplay: String?,
        val statusDisplay: String,
        val kickoffEpochSec: Long?,
        val postCode: String?,
        val postSlug: String?,
        val isLiveStreamFlag: Boolean
    )

    private data class RawFbMatch(
        val homeTeam: String,
        val awayTeam: String,
        val homeTeamEn: String,
        val awayTeamEn: String,
        val homeLogo: String?,
        val awayLogo: String?,
        val homeScore: Int?,
        val awayScore: Int?,
        val homePen: Int?,
        val awayPen: Int?,
        val competition: String,
        val phase: MatchPhase,
        val minuteDisplay: String?,
        val statusDisplay: String,
        val kickoffEpochSec: Long?,
        val hasLive: Boolean,
        val highlightsUrl: String?
    )
}

package com.example.data.model

enum class MatchPhase(val labelFa: String) {
    LIVE("در حال برگزاری"),
    HALF_TIME("بین دو نیمه"),
    PENALTIES("ضربات پنالتی"),
    PAUSED("توقف موقت"),
    NOT_STARTED("آغاز نشده"),
    FINISHED("پایان بازی"),
    CANCELLED("لغو شده")
}

enum class StreamSourceType(val labelFa: String) {
    FOOTBALLI("فوتبالی"),
    FOOTBALL360("فوتبال ۳۶۰")
}

data class ResolvedStreamCandidate(
    val source: StreamSourceType,
    val providerDetail: String,
    val streamUrl: String,
    val isLiveStream: Boolean,
    val headers: Map<String, String> = emptyMap(),
    val commentator: String? = null
)

sealed interface StreamResolutionResult {
    data class Playable(
        val primary: ResolvedStreamCandidate,
        val alternatives: List<ResolvedStreamCandidate>,
        val diagnostics: List<String>
    ) : StreamResolutionResult

    data class Unavailable(
        val reason: String,
        val diagnostics: List<String>,
        val fallbackPageUrl: String? = null
    ) : StreamResolutionResult
}

data class FootballMatch(
    val matchKey: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeTeamLogo: String?,
    val awayTeamLogo: String?,
    val homeScore: Int?,
    val awayScore: Int?,
    val homePenaltyScore: Int?,
    val awayPenaltyScore: Int?,
    val competitionName: String,
    val phase: MatchPhase,
    val minuteDisplay: String?,
    val statusDisplay: String,
    val kickoffEpochSec: Long?,
    val footballiShowId: Int?,
    val footballiHighlightsUrl: String?,
    val football360PostCode: String?,
    val football360Slug: String?,
    val hasFootballiLiveFlag: Boolean,
    val hasFootball360LiveFlag: Boolean,
    val updatedAtEpochMs: Long
) {
    val hasAnyPotentialBroadcast: Boolean
        get() = footballiShowId != null || football360PostCode != null || !footballiHighlightsUrl.isNullOrBlank()
}

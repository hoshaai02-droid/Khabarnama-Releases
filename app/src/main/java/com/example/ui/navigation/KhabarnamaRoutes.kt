package com.example.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
data object FeedRoute

@Serializable
data object LiveFootballRoute

@Serializable
data object CarPricesRoute

@Serializable
data object SourcesRoute

@Serializable
data object BookmarksRoute

@Serializable
data object SettingsRoute

@Serializable
data class ArticleDetailRoute(
    val articleId: String,
    val isFromDeepLink: Boolean = false
)

@Serializable
data class LivePlayerRoute(
    val matchKey: String
)

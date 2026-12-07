package com.example.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.R
import com.example.ui.navigation.ArticleDetailRoute
import com.example.ui.navigation.BookmarksRoute
import com.example.ui.navigation.CarPricesRoute
import com.example.ui.navigation.FeedRoute
import com.example.ui.navigation.LiveFootballRoute
import com.example.ui.navigation.LivePlayerRoute
import com.example.ui.navigation.SettingsRoute
import com.example.ui.navigation.SourcesRoute
import com.example.ui.screens.ArticleDetailScreen
import com.example.ui.screens.BookmarksScreen
import com.example.ui.screens.CarPricesScreen
import com.example.ui.screens.FeedScreen
import com.example.ui.screens.LiveFootballScreen
import com.example.ui.screens.LivePlayerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SourcesScreen
import com.example.util.DeepLinkHelper
import kotlinx.coroutines.flow.collectLatest

private data class TopLevelTab(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val topLevelTabs = listOf(
    TopLevelTab(
        route = FeedRoute,
        labelRes = R.string.nav_feed,
        selectedIcon = Icons.Filled.Newspaper,
        unselectedIcon = Icons.Outlined.Newspaper,
        testTag = "nav_feed"
    ),
    TopLevelTab(
        route = LiveFootballRoute,
        labelRes = R.string.nav_live_football,
        selectedIcon = Icons.Filled.LiveTv,
        unselectedIcon = Icons.Outlined.LiveTv,
        testTag = "nav_live_football"
    ),
    TopLevelTab(
        route = CarPricesRoute,
        labelRes = R.string.nav_car_prices,
        selectedIcon = Icons.Filled.DirectionsCar,
        unselectedIcon = Icons.Outlined.DirectionsCar,
        testTag = "nav_car_prices"
    ),
    TopLevelTab(
        route = SourcesRoute,
        labelRes = R.string.nav_sources,
        selectedIcon = Icons.Filled.RssFeed,
        unselectedIcon = Icons.Outlined.RssFeed,
        testTag = "nav_sources"
    ),
    TopLevelTab(
        route = BookmarksRoute,
        labelRes = R.string.nav_bookmarks,
        selectedIcon = Icons.Filled.Bookmark,
        unselectedIcon = Icons.Outlined.BookmarkBorder,
        testTag = "nav_bookmarks"
    ),
    TopLevelTab(
        route = SettingsRoute,
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_settings"
    )
)

@Composable
fun KhabarnamaRoot(
    viewModel: MainViewModel,
    footballViewModel: FootballLiveViewModel = viewModel(),
    carPricesViewModel: CarPricesViewModel = viewModel(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val articles by viewModel.filteredArticles.collectAsStateWithLifecycle()
    val bookmarkedArticles by viewModel.bookmarkedArticles.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val lastUpdatedEpochMs by viewModel.lastUpdatedEpochMs.collectAsStateWithLifecycle()
    val feedStatusMessage by viewModel.feedStatusMessage.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val pendingDeepLink by viewModel.pendingDeepLink.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collectLatest { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(pendingDeepLink) {
        val target = pendingDeepLink ?: return@LaunchedEffect
        navController.navigate(
            ArticleDetailRoute(
                articleId = target.articleId,
                isFromDeepLink = target.isFromDeepLink
            )
        )
        viewModel.consumePendingDeepLink()
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val isFullScreenSubRoute = currentDestination?.hasRoute<ArticleDetailRoute>() == true ||
        currentDestination?.hasRoute<LivePlayerRoute>() == true

    fun navigateTopLevel(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun isTabSelected(tab: TopLevelTab): Boolean {
        return when (tab.route) {
            is FeedRoute -> currentDestination?.hasRoute<FeedRoute>() == true
            is LiveFootballRoute -> currentDestination?.hasRoute<LiveFootballRoute>() == true
            is CarPricesRoute -> currentDestination?.hasRoute<CarPricesRoute>() == true
            is SourcesRoute -> currentDestination?.hasRoute<SourcesRoute>() == true
            is BookmarksRoute -> currentDestination?.hasRoute<BookmarksRoute>() == true
            is SettingsRoute -> currentDestination?.hasRoute<SettingsRoute>() == true
            else -> false
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail && !isFullScreenSubRoute) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        topLevelTabs.forEach { tab ->
                            val selected = isTabSelected(tab)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail && !isFullScreenSubRoute) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        topLevelTabs.forEach { tab ->
                            val selected = isTabSelected(tab)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = FeedRoute
                    ) {
                        composable<FeedRoute> {
                            FeedScreen(
                                articles = articles,
                                selectedCategory = selectedCategory,
                                searchQuery = searchQuery,
                                isRefreshing = isRefreshing,
                                lastUpdatedEpochMs = lastUpdatedEpochMs,
                                statusMessage = feedStatusMessage,
                                onCategorySelected = viewModel::selectCategory,
                                onSearchQueryChange = viewModel::updateSearchQuery,
                                onRefresh = viewModel::refreshFeeds,
                                onArticleClick = { article ->
                                    navController.navigate(ArticleDetailRoute(article.id, isFromDeepLink = false))
                                },
                                onBookmarkClick = viewModel::toggleBookmark,
                                onShareClick = { article ->
                                    DeepLinkHelper.shareArticle(context, article)
                                }
                            )
                        }

                        composable<LiveFootballRoute> {
                            val matches by footballViewModel.filteredMatches.collectAsStateWithLifecycle()
                            val filter by footballViewModel.selectedFilter.collectAsStateWithLifecycle()
                            val loading by footballViewModel.isLoading.collectAsStateWithLifecycle()
                            val updated by footballViewModel.lastUpdatedEpochMs.collectAsStateWithLifecycle()
                            val banner by footballViewModel.sourceStatusBanner.collectAsStateWithLifecycle()

                            LiveFootballScreen(
                                matches = matches,
                                selectedFilter = filter,
                                isLoading = loading,
                                lastUpdatedEpochMs = updated,
                                statusBanner = banner,
                                onSelectFilter = footballViewModel::selectFilter,
                                onRefresh = { footballViewModel.refreshMatches() },
                                onMatchClick = { match ->
                                    footballViewModel.openMatchStream(match)
                                    navController.navigate(LivePlayerRoute(match.matchKey))
                                }
                            )
                        }

                        composable<LivePlayerRoute> { backStackEntry ->
                            val args = backStackEntry.toRoute<LivePlayerRoute>()
                            LaunchedEffect(args.matchKey) {
                                footballViewModel.selectMatchByKey(args.matchKey)
                            }
                            val selectedMatch by footballViewModel.selectedMatch.collectAsStateWithLifecycle()
                            val resolution by footballViewModel.playerResolution.collectAsStateWithLifecycle()

                            LivePlayerScreen(
                                match = selectedMatch,
                                resolutionState = resolution,
                                onBack = { navController.popBackStack() },
                                onRetry = footballViewModel::retryMatchStream,
                                onOpenFallbackWeb = { url -> DeepLinkHelper.openInBrowser(context, url) }
                            )
                        }

                        composable<CarPricesRoute> {
                            val state by carPricesViewModel.uiState.collectAsStateWithLifecycle()
                            val carSearch by carPricesViewModel.searchQuery.collectAsStateWithLifecycle()
                            val origin by carPricesViewModel.selectedOrigin.collectAsStateWithLifecycle()
                            val brand by carPricesViewModel.selectedBrand.collectAsStateWithLifecycle()
                            val model by carPricesViewModel.selectedModel.collectAsStateWithLifecycle()
                            val year by carPricesViewModel.selectedYear.collectAsStateWithLifecycle()
                            val loading by carPricesViewModel.isLoading.collectAsStateWithLifecycle()
                            val err by carPricesViewModel.errorMessage.collectAsStateWithLifecycle()

                            CarPricesScreen(
                                uiState = state,
                                searchQuery = carSearch,
                                selectedOrigin = origin,
                                selectedBrand = brand,
                                selectedModel = model,
                                selectedYear = year,
                                isLoading = loading,
                                errorMessage = err,
                                onSearchQueryChange = carPricesViewModel::updateSearchQuery,
                                onOriginSelected = carPricesViewModel::selectOrigin,
                                onBrandSelected = carPricesViewModel::selectBrand,
                                onModelSelected = carPricesViewModel::selectModel,
                                onYearSelected = carPricesViewModel::selectYear,
                                onResetFilters = carPricesViewModel::resetFilters,
                                onRefresh = carPricesViewModel::refreshPrices
                            )
                        }

                        composable<SourcesRoute> {
                            SourcesScreen(
                                disabledSourceIds = preferences.disabledSourceIds,
                                onToggleSource = viewModel::toggleSourceEnabled
                            )
                        }

                        composable<BookmarksRoute> {
                            BookmarksScreen(
                                bookmarkedArticles = bookmarkedArticles,
                                onArticleClick = { article ->
                                    navController.navigate(ArticleDetailRoute(article.id, isFromDeepLink = false))
                                },
                                onRemoveBookmark = viewModel::toggleBookmark,
                                onShareClick = { article ->
                                    DeepLinkHelper.shareArticle(context, article)
                                }
                            )
                        }

                        composable<SettingsRoute> {
                            SettingsScreen(
                                preferences = preferences,
                                updateState = updateState,
                                onThemeModeChange = viewModel::setThemeMode,
                                onFontSizeChange = viewModel::setReaderFontSize,
                                onCheckUpdates = viewModel::checkForUpdates,
                                onOpenUrl = { url -> DeepLinkHelper.openInBrowser(context, url) },
                                onClearCache = viewModel::clearCache
                            )
                        }

                        composable<ArticleDetailRoute> { backStackEntry ->
                            val args = backStackEntry.toRoute<ArticleDetailRoute>()
                            val article by viewModel.observeArticle(args.articleId)
                                .collectAsStateWithLifecycle(initialValue = null)

                            ArticleDetailScreen(
                                article = article,
                                isFromDeepLink = args.isFromDeepLink,
                                fontSize = preferences.readerFontSize,
                                onBack = { navController.popBackStack() },
                                onBookmarkClick = viewModel::toggleBookmark,
                                onShareClick = { item -> DeepLinkHelper.shareArticle(context, item) },
                                onOpenInBrowser = { url -> DeepLinkHelper.openInBrowser(context, url) }
                            )
                        }
                    }
                }
            }
        }
    }
}

package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.KhabarnamaRoot
import com.example.ui.MainViewModel
import com.example.ui.theme.KhabarnamaTheme
import com.example.util.DeepLinkHelper

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as KhabarnamaApp
        MainViewModel.Factory(app.newsRepository, app.preferencesRepository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        DeepLinkHelper.parseIntent(intent)?.let { payload ->
            viewModel.handleDeepLink(payload)
        }

        setContent {
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                KhabarnamaTheme(themeMode = prefs.themeMode) {
                    KhabarnamaRoot(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DeepLinkHelper.parseIntent(intent)?.let { payload ->
            viewModel.handleDeepLink(payload)
        }
    }
}

package com.example

import android.app.Application
import com.example.data.local.KhabarnamaDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.repository.NewsRepository

class KhabarnamaApp : Application() {
    val database: KhabarnamaDatabase by lazy { KhabarnamaDatabase.getInstance(this) }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(this) }
    val newsRepository: NewsRepository by lazy { NewsRepository(database.articleDao()) }
}

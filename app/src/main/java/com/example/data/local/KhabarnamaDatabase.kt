package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.NewsArticle

@Database(entities = [NewsArticle::class], version = 1, exportSchema = false)
abstract class KhabarnamaDatabase : RoomDatabase() {
    abstract fun articleDao(): ArticleDao

    companion object {
        @Volatile
        private var instance: KhabarnamaDatabase? = null

        fun getInstance(context: Context): KhabarnamaDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KhabarnamaDatabase::class.java,
                    "khabarnama.db"
                ).build().also { instance = it }
            }
        }
    }
}

package com.cardashcam.app.data.local.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.cardashcam.app.data.local.database.daos.RecordingSessionDao
import com.cardashcam.app.data.local.database.daos.VideoSegmentDao
import com.cardashcam.app.data.local.database.entities.RecordingSessionEntity
import com.cardashcam.app.data.local.database.entities.VideoSegmentEntity

@Database(
    entities = [
        RecordingSessionEntity::class,
        VideoSegmentEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class DashCamDatabase : RoomDatabase() {
    abstract fun recordingSessionDao(): RecordingSessionDao
    abstract fun videoSegmentDao(): VideoSegmentDao

    companion object {
        const val DATABASE_NAME = "dashcam_database.db"

        @Volatile
        private var instance: DashCamDatabase? = null

        fun getInstance(context: Context): DashCamDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DashCamDatabase::class.java,
                    DATABASE_NAME
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }

        fun createInMemory(context: Context): DashCamDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                DashCamDatabase::class.java
            )
                .allowMainThreadQueries()
                .build()
        }
    }
}

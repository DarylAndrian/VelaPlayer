package com.vela.player.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MediaItemEntity::class],
    version = 2,
    exportSchema = true
)
abstract class VelaDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    companion object {
        @Volatile
        private var INSTANCE: VelaDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media_items ADD COLUMN mediaStoreId INTEGER")
                db.execSQL("ALTER TABLE media_items ADD COLUMN dateModifiedSec INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE media_items ADD COLUMN relativePath TEXT")
                db.execSQL("ALTER TABLE media_items ADD COLUMN displayName TEXT")
                db.execSQL("ALTER TABLE media_items ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE media_items
                    SET mediaStoreId = CAST(
                        substr(filePath, length('content://media/external/video/media/') + 1) AS INTEGER
                    )
                    WHERE filePath LIKE 'content://media/external/video/media/%'
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE media_items
                    SET mediaStoreId = CAST(
                        substr(filePath, length('content://media/external/audio/media/') + 1) AS INTEGER
                    )
                    WHERE mediaStoreId IS NULL
                      AND filePath LIKE 'content://media/external/audio/media/%'
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_media_items_mediaStoreId ON media_items(mediaStoreId)"
                )
            }
        }

        fun getInstance(context: Context): VelaDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    VelaDatabase::class.java,
                    "velaplayer.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

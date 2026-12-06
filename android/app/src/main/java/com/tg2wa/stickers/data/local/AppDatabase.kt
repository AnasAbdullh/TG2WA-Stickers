package com.tg2wa.stickers.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [StickerPackEntity::class, StickerEntity::class],
    version = 4,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun stickerPackDao(): StickerPackDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE stickers ADD COLUMN isSelected INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL("UPDATE stickers SET isSelected = 1")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Heal any pack upgraded or imported earlier that ended up with >0 stickers but 0 selected
                db.execSQL(
                    """
                    UPDATE stickers
                    SET isSelected = 1
                    WHERE packIdentifier IN (
                        SELECT packIdentifier
                        FROM stickers
                        GROUP BY packIdentifier
                        HAVING COUNT(*) > 0
                           AND COALESCE(SUM(CASE WHEN isSelected = 1 THEN 1 ELSE 0 END), 0) = 0
                    )
                    AND id IN (
                        SELECT s2.id
                        FROM stickers s2
                        WHERE s2.packIdentifier = stickers.packIdentifier
                        ORDER BY s2.id ASC
                        LIMIT 30
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE sticker_packs ADD COLUMN hasPendingChanges INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "tg2wa_stickers.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { instance = it }
            }
        }

        internal fun resetForTests() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }
    }
}

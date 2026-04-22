package com.fadevt.kismetcompanion.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SessionEntity::class,
        NetworkEntity::class,
        ObservationEntity::class,
        RoutePointEntity::class,
        FilterEntity::class,
        WigleUploadEntity::class,
        WigleDiscoveredEntity::class,
        KismetServerEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun networkDao(): NetworkDao
    abstract fun observationDao(): ObservationDao
    abstract fun routePointDao(): RoutePointDao
    abstract fun filterDao(): FilterDao
    abstract fun wigleUploadDao(): WigleUploadDao
    abstract fun wigleDiscoveredDao(): WigleDiscoveredDao
    abstract fun kismetServerDao(): KismetServerDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `filters` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`kind` TEXT NOT NULL, " +
                        "`patternType` TEXT NOT NULL, " +
                        "`pattern` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_filters_kind_patternType` " +
                        "ON `filters` (`kind`, `patternType`)"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `networks` ADD COLUMN `type` TEXT NOT NULL DEFAULT 'ap'")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_networks_type` ON `networks` (`type`)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `kismet_servers` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`label` TEXT NOT NULL, " +
                        "`host` TEXT NOT NULL, " +
                        "`port` INTEGER NOT NULL, " +
                        "`useTls` INTEGER NOT NULL, " +
                        "`apiKey` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL)"
                )
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `wigle_discovered` (" +
                        "`bssid` TEXT PRIMARY KEY NOT NULL, " +
                        "`syncedAt` INTEGER NOT NULL)"
                )
            }
        }

        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "kismet-companion.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}

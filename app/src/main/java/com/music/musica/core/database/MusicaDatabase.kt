package com.music.musica.core.database

import android.content.Context
import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File

@Database(
    entities = [
        SongEntity::class,
        PlaylistEntity::class,
        PlaylistSongCrossRef::class,
        PlayHistoryEntity::class,
        SearchHistoryEntity::class,
        CachedLyricsEntity::class,
        DownloadEntity::class,
        SubscribedArtistEntity::class,
        SavedCollectionEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class MusicaDatabase : RoomDatabase() {
    abstract fun songDao(): SongDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun historyDao(): HistoryDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun lyricsCacheDao(): LyricsCacheDao
    abstract fun downloadDao(): DownloadDao
    abstract fun subscribedArtistDao(): SubscribedArtistDao
    abstract fun savedCollectionDao(): SavedCollectionDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN isPinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE playlists ADD COLUMN pinnedAtMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE songs ADD COLUMN isDisliked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN collectionId TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN collectionTitle TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `subscribed_artists` (
                        `browseId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `subscribedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`browseId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_collections` (
                        `browseId` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `subtitle` TEXT,
                        `thumbnailUrl` TEXT,
                        `savedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`browseId`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `search_history_v3` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `subtitle` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `entityType` TEXT NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `isExplicit` INTEGER NOT NULL,
                        `artistId` TEXT,
                        `albumId` TEXT,
                        `albumName` TEXT,
                        `searchedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO `search_history_v3` (
                        `id`, `title`, `subtitle`, `thumbnailUrl`, `entityType`,
                        `durationMs`, `isExplicit`, `artistId`, `albumId`, `albumName`, `searchedAtMs`
                    )
                    SELECT
                        'q:' || `query`, `query`, '', NULL, 'QUERY',
                        0, 0, NULL, NULL, NULL, `searchedAtMs`
                    FROM `search_history`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `search_history`")
                db.execSQL("ALTER TABLE `search_history_v3` RENAME TO `search_history`")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN failureReason TEXT")
            }
        }

        const val DB_NAME = "musica.db"
        private const val TAG = "MusicaDatabase"

        @Volatile
        var recoveredFromMigrationFailure: Boolean = false
            internal set

        fun build(context: Context): MusicaDatabase {
            val appCtx = context.applicationContext
            return Room.databaseBuilder(
                appCtx,
                MusicaDatabase::class.java,
                DB_NAME,
            )
                .openHelperFactory(
                    SafeMigrationOpenHelperFactory(
                        delegateFactory = FrameworkSQLiteOpenHelperFactory(),
                        dbFileProvider = { name -> appCtx.getDatabasePath(name) },
                        onRecovered = { recoveredFromMigrationFailure = true },
                    ),
                )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}

/**
 * Safety net around SQLite open/migration: if an unexpected schema mismatch, corrupt DB file,
 * or mid-migration [SQLiteException] occurs on launch, backs up the existing database file to
 * `<db>.corrupt.bak`, clears the broken files, and retries cleanly on a fresh database instead
 * of trapping the user in an unrecoverable startup crash loop.
 */
internal class SafeMigrationOpenHelperFactory(
    private val delegateFactory: SupportSQLiteOpenHelper.Factory,
    private val dbFileProvider: (String) -> File,
    private val onRecovered: () -> Unit = {},
    private val onError: (String, Throwable) -> Unit = { msg, err -> Log.e("MusicaDatabase", msg, err) },
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val delegate = delegateFactory.create(configuration)
        val name = configuration.name ?: return delegate
        return SafeMigrationOpenHelper(
            delegate = delegate,
            dbFileProvider = { dbFileProvider(name) },
            onRecovered = onRecovered,
            onError = onError,
        )
    }
}

internal class SafeMigrationOpenHelper(
    private val delegate: SupportSQLiteOpenHelper,
    private val dbFileProvider: () -> File,
    private val onRecovered: () -> Unit = {},
    private val onError: (String, Throwable) -> Unit = { msg, err -> Log.e("MusicaDatabase", msg, err) },
) : SupportSQLiteOpenHelper by delegate {

    override val writableDatabase: SupportSQLiteDatabase
        get() = openSafely { delegate.writableDatabase }

    override val readableDatabase: SupportSQLiteDatabase
        get() = openSafely { delegate.readableDatabase }

    private fun openSafely(open: () -> SupportSQLiteDatabase): SupportSQLiteDatabase {
        return try {
            open()
        } catch (err: Throwable) {
            if (err !is SQLiteException && err !is IllegalStateException) throw err
            onError("Room database open/migration failed; backing up and resetting database", err)
            runCatching { delegate.close() }
            backupAndResetFiles(dbFileProvider())
            onRecovered()
            open()
        }
    }

    private fun backupAndResetFiles(dbFile: File) {
        runCatching {
            if (dbFile.isFile && dbFile.length() > 0L) {
                val backupFile = File(dbFile.parentFile, "${dbFile.name}.corrupt.bak")
                dbFile.copyTo(backupFile, overwrite = true)
            }
        }
        listOf(
            dbFile,
            File("${dbFile.path}-wal"),
            File("${dbFile.path}-shm"),
            File("${dbFile.path}-journal"),
        ).forEach { file ->
            runCatching { if (file.exists()) file.delete() }
        }
    }
}

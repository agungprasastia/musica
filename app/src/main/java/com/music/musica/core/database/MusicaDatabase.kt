package com.music.musica.core.database

import android.content.Context
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
import android.database.sqlite.SQLiteTableLockedException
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
    version = 6,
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

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN remoteSongCount INTEGER")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_isLiked_likedAtMs` ON `songs` (`isLiked`, `likedAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_isDisliked` ON `songs` (`isDisliked`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_songs_playlistId_position` ON `playlist_songs` (`playlistId`, `position`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_status_updatedAtMs` ON `downloads` (`status`, `updatedAtMs`)")
            }
        }

        const val DB_NAME = "musica.db"

        @Volatile
        var recoveredFromMigrationFailure: Boolean = false
            internal set

        /** Atomically reads and clears [recoveredFromMigrationFailure] for one-time UI notices. */
        fun consumeRecoveredFromMigrationFailure(): Boolean {
            val wasRecovered = recoveredFromMigrationFailure
            if (wasRecovered) recoveredFromMigrationFailure = false
            return wasRecovered
        }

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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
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

    private val openLock = Any()

    override val writableDatabase: SupportSQLiteDatabase
        get() = openSafely { delegate.writableDatabase }

    override val readableDatabase: SupportSQLiteDatabase
        get() = openSafely { delegate.readableDatabase }

    private fun openSafely(open: () -> SupportSQLiteDatabase): SupportSQLiteDatabase = synchronized(openLock) {
        try {
            open()
        } catch (err: Throwable) {
            if (!isRecoverableSchemaOrCorruptionError(err)) throw err
            onError("Room database open/migration failed; backing up and resetting database", err)
            runCatching { delegate.close() }
            if (!backupAndResetFiles(dbFileProvider())) {
                throw err
            }
            onRecovered()
            open()
        }
    }

    internal fun isRecoverableSchemaOrCorruptionError(err: Throwable): Boolean {
        if (err is SQLiteDatabaseCorruptException) return true
        if (err is SQLiteFullException ||
            err is SQLiteDatabaseLockedException ||
            err is SQLiteDiskIOException ||
            err is SQLiteCantOpenDatabaseException ||
            err is SQLiteAccessPermException ||
            err is SQLiteOutOfMemoryException ||
            err is SQLiteTableLockedException
        ) {
            return false
        }
        val msg = err.message.orEmpty()
        return when (err) {
            is SQLiteException -> {
                val transientMsg = msg.contains("locked", ignoreCase = true) ||
                    msg.contains("busy", ignoreCase = true) ||
                    msg.contains("disk i/o", ignoreCase = true) ||
                    msg.contains("disk full", ignoreCase = true) ||
                    msg.contains("disk is full", ignoreCase = true) ||
                    msg.contains("full", ignoreCase = true) ||
                    msg.contains("no space", ignoreCase = true) ||
                    msg.contains("permission", ignoreCase = true) ||
                    msg.contains("i/o", ignoreCase = true)
                !transientMsg && (
                    msg.contains("corrupt", ignoreCase = true) ||
                        msg.contains("malformed", ignoreCase = true) ||
                        msg.contains("not a database", ignoreCase = true) ||
                        msg.contains("migration", ignoreCase = true) ||
                        msg.contains("no such table", ignoreCase = true) ||
                        msg.contains("no such column", ignoreCase = true) ||
                        msg.contains("duplicate column", ignoreCase = true)
                    )
            }
            is IllegalStateException -> {
                msg.contains("Room cannot verify", ignoreCase = true) ||
                    msg.contains("Migration", ignoreCase = true) ||
                    msg.contains("Pre-packaged database", ignoreCase = true)
            }
            else -> false
        }
    }

    private fun backupAndResetFiles(dbFile: File): Boolean {
        val walFile = File("${dbFile.path}-wal")
        val shmFile = File("${dbFile.path}-shm")
        val journalFile = File("${dbFile.path}-journal")

        if (dbFile.isFile && dbFile.length() > 0L) {
            val backupBase = File(dbFile.parentFile, "${dbFile.name}.corrupt.bak")
            val backupWal = File("${backupBase.path}-wal")
            val backupShm = File("${backupBase.path}-shm")
            val backedUp = runCatching {
                dbFile.copyTo(backupBase, overwrite = true)
                if (walFile.isFile && walFile.length() > 0L) {
                    walFile.copyTo(backupWal, overwrite = true)
                } else if (backupWal.exists()) {
                    backupWal.delete()
                }
                if (shmFile.isFile && shmFile.length() > 0L) {
                    shmFile.copyTo(backupShm, overwrite = true)
                } else if (backupShm.exists()) {
                    backupShm.delete()
                }
                true
            }.getOrElse { copyErr ->
                onError("Failed to back up database before reset; aborting destructive wipe", copyErr)
                false
            }
            if (!backedUp) return false
        }

        listOf(dbFile, walFile, shmFile, journalFile).forEach { file ->
            runCatching { if (file.exists()) file.delete() }
        }
        return true
    }
}

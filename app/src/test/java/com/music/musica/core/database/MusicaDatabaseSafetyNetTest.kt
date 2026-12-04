package com.music.musica.core.database

import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

class MusicaDatabaseSafetyNetTest {

    // On JVM unit tests (android.jar stubs with isReturnDefaultValues=true), SQLiteException(msg)
    // drops its constructor message; override message explicitly to simulate real Android exceptions.
    private fun sqliteException(msg: String?): SQLiteException = object : SQLiteException() {
        override val message: String? = msg
    }

    @Test
    fun safeMigrationOpenHelper_backsUpCorruptDbResetsFilesAndReopensCleanly() {
        val tmpDir = Files.createTempDirectory("musica_db_safetynet").toFile()
        try {
            val dbFile = File(tmpDir, "musica.db").apply { writeText("corrupt-sqlite-bytes") }
            val walFile = File(tmpDir, "musica.db-wal").apply { writeText("stale-wal") }
            val dummyDb = Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, method, _ ->
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            } as SupportSQLiteDatabase

            var openAttempts = 0
            var closeCount = 0
            val delegate = object : SupportSQLiteOpenHelper {
                override val databaseName: String = "musica.db"
                override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
                override val writableDatabase: SupportSQLiteDatabase
                    get() {
                        openAttempts++
                        if (openAttempts == 1) {
                            throw IllegalStateException("Room cannot verify the data integrity")
                        }
                        return dummyDb
                    }
                override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
                override fun close() { closeCount++ }
            }

            var recoveredCount = 0
            val safe = SafeMigrationOpenHelper(
                delegate = delegate,
                dbFileProvider = { dbFile },
                onRecovered = { recoveredCount++ },
                onError = { _, _ -> },
            )

            val opened = safe.writableDatabase
            assertSame(dummyDb, opened)
            assertEquals(2, openAttempts)
            assertEquals(1, closeCount)
            assertEquals(1, recoveredCount)
            assertFalse("Original broken DB file must be deleted before retry", dbFile.exists())
            assertFalse("Stale WAL file must be deleted before retry", walFile.exists())

            val backupFile = File(tmpDir, "musica.db.corrupt.bak")
            assertTrue("Corrupt DB must be backed up before reset", backupFile.isFile)
            assertEquals("corrupt-sqlite-bytes", backupFile.readText())
            val backupWal = File(tmpDir, "musica.db.corrupt.bak-wal")
            assertTrue("Corrupt WAL must also be backed up before reset", backupWal.isFile)
            assertEquals("stale-wal", backupWal.readText())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun safeMigrationOpenHelper_doesNotWipeDatabaseOnTransientDiskFullLockOrGenericIllegalState() {
        val transientFailures = listOf<Throwable>(
            android.database.sqlite.SQLiteFullException("disk full"),
            android.database.sqlite.SQLiteDatabaseLockedException("database is locked"),
            sqliteException(""),
            sqliteException(null),
            IllegalStateException("connection pool closed"),
        )
        for (failure in transientFailures) {
            val tmpDir = Files.createTempDirectory("musica_db_nowipe").toFile()
            try {
                val dbFile = File(tmpDir, "musica.db").apply { writeText("precious-user-data") }
                val delegate = object : SupportSQLiteOpenHelper {
                    override val databaseName: String = "musica.db"
                    override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
                    override val writableDatabase: SupportSQLiteDatabase get() = throw failure
                    override val readableDatabase: SupportSQLiteDatabase get() = throw failure
                    override fun close() = Unit
                }
                var recovered = false
                val safe = SafeMigrationOpenHelper(
                    delegate = delegate,
                    dbFileProvider = { dbFile },
                    onRecovered = { recovered = true },
                    onError = { _, _ -> },
                )

                var threw = false
                try {
                    safe.writableDatabase
                } catch (_: Throwable) {
                    threw = true
                }
                assertTrue("Transient failure ${failure::class.simpleName} must rethrow", threw)
                assertFalse("Transient failure must NOT trigger destructive recovery", recovered)
                assertTrue("User database file must remain intact", dbFile.isFile)
                assertEquals("precious-user-data", dbFile.readText())
            } finally {
                tmpDir.deleteRecursively()
            }
        }
    }

    @Test
    fun safeMigrationOpenHelper_alsoRecoversFromMidMigrationSqliteException() {
        val tmpDir = Files.createTempDirectory("musica_db_sqlerr").toFile()
        try {
            val dbFile = File(tmpDir, "musica.db").apply { writeText("v2-bytes") }
            val dummyDb = Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, _, _ -> null } as SupportSQLiteDatabase

            var attempts = 0
            val delegate = object : SupportSQLiteOpenHelper {
                override val databaseName: String = "musica.db"
                override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
                override val writableDatabase: SupportSQLiteDatabase
                    get() {
                        attempts++
                        if (attempts == 1) throw sqliteException("MIGRATION_2_3 failed")
                        return dummyDb
                    }
                override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
                override fun close() = Unit
            }

            var recovered = false
            val safe = SafeMigrationOpenHelper(
                delegate = delegate,
                dbFileProvider = { dbFile },
                onRecovered = { recovered = true },
                onError = { _, _ -> },
            )

            assertSame(dummyDb, safe.readableDatabase)
            assertTrue(recovered)
            assertEquals(2, attempts)
            assertTrue(File(tmpDir, "musica.db.corrupt.bak").isFile)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun safeMigrationOpenHelper_removesStaleCorruptBackupWalAndShmSidecarsWhenSecondBackupHasNone() {
        val tmpDir = Files.createTempDirectory("musica_db_sidecar").toFile()
        try {
            val dbFile = File(tmpDir, "musica.db").apply { writeText("second-corrupt-db") }
            val staleBakWal = File(tmpDir, "musica.db.corrupt.bak-wal").apply { writeText("stale-first-wal") }
            val staleBakShm = File(tmpDir, "musica.db.corrupt.bak-shm").apply { writeText("stale-first-shm") }
            val dummyDb = Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, _, _ -> null } as SupportSQLiteDatabase

            var attempts = 0
            val delegate = object : SupportSQLiteOpenHelper {
                override val databaseName: String = "musica.db"
                override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
                override val writableDatabase: SupportSQLiteDatabase
                    get() {
                        attempts++
                        if (attempts == 1) throw sqliteException("file is not a database")
                        return dummyDb
                    }
                override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
                override fun close() = Unit
            }

            val safe = SafeMigrationOpenHelper(
                delegate = delegate,
                dbFileProvider = { dbFile },
                onError = { _, _ -> },
            )

            assertSame(dummyDb, safe.writableDatabase)
            assertTrue(File(tmpDir, "musica.db.corrupt.bak").isFile)
            assertEquals("second-corrupt-db", File(tmpDir, "musica.db.corrupt.bak").readText())
            assertFalse("Stale .corrupt.bak-wal must be deleted", staleBakWal.exists())
            assertFalse("Stale .corrupt.bak-shm must be deleted", staleBakShm.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun consumeRecoveredFromMigrationFailure_readsAndResetsFlagAtomically() {
        MusicaDatabase.recoveredFromMigrationFailure = true
        assertTrue(MusicaDatabase.consumeRecoveredFromMigrationFailure())
        assertFalse(MusicaDatabase.recoveredFromMigrationFailure)
        assertFalse(MusicaDatabase.consumeRecoveredFromMigrationFailure())
    }

    @Test
    fun safeMigrationOpenHelper_recoversFromCanonicalDatabaseDiskImageMalformedSqliteException() {
        val tmpDir = Files.createTempDirectory("musica_db_malformed").toFile()
        try {
            val dbFile = File(tmpDir, "musica.db").apply { writeText("corrupt-bytes") }
            val dummyDb = Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, _, _ -> null } as SupportSQLiteDatabase

            var attempts = 0
            val delegate = object : SupportSQLiteOpenHelper {
                override val databaseName: String = "musica.db"
                override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
                override val writableDatabase: SupportSQLiteDatabase
                    get() {
                        attempts++
                        if (attempts == 1) throw sqliteException("database disk image is malformed (code 11 SQLITE_CORRUPT)")
                        return dummyDb
                    }
                override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
                override fun close() = Unit
            }

            var recovered = false
            val safe = SafeMigrationOpenHelper(
                delegate = delegate,
                dbFileProvider = { dbFile },
                onRecovered = { recovered = true },
                onError = { _, _ -> },
            )

            assertSame(dummyDb, safe.writableDatabase)
            assertTrue("Canonical 'database disk image is malformed' must trigger corruption recovery", recovered)
            assertEquals(2, attempts)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}

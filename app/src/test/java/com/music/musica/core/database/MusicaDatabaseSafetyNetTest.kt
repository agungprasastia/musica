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
        } finally {
            tmpDir.deleteRecursively()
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
                        if (attempts == 1) throw SQLiteException("MIGRATION_2_3 failed")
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
}

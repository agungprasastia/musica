package com.music.musica.data.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InnerTubeXSourceCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun safePlayerCache_blocksPathTraversalAndKeepsAllFilesInsideCacheDir() {
        val root = tempFolder.newFolder("app_private")
        val sensitive = File(root, "musica_secure_auth.xml").apply { writeText("SECRET_AUTH_TOKEN") }
        val cacheDir = File(root, "no_backup/itx_players").apply { mkdirs() }

        val traversalKey = "../../musica_secure_auth.xml"
        val resolved = InnerTubeXSource.resolveSafePlayerCacheFile(cacheDir, traversalKey)
        assertNotNull(resolved)
        assertEquals(cacheDir.canonicalFile, resolved!!.canonicalFile.parentFile)

        // Reading traversal key must NEVER read sensitive file outside cacheDir
        assertNull(InnerTubeXSource.readSafePlayerCacheFile(cacheDir, traversalKey))

        // Writing & deleting traversal key must NEVER modify or delete sensitive file outside cacheDir
        InnerTubeXSource.writeSafePlayerCacheFile(cacheDir, traversalKey, "window.player = 1;")
        assertEquals("SECRET_AUTH_TOKEN", sensitive.readText())
        assertEquals("window.player = 1;", InnerTubeXSource.readSafePlayerCacheFile(cacheDir, traversalKey))

        InnerTubeXSource.writeSafePlayerCacheFile(cacheDir, traversalKey, null)
        assertTrue("External file must not be deleted", sensitive.exists())
        assertNull(InnerTubeXSource.readSafePlayerCacheFile(cacheDir, traversalKey))
    }

    @Test
    fun safePlayerCache_enforcesMaxBytesAndBlankKeyRejection() {
        val cacheDir = tempFolder.newFolder("itx_players")
        assertNull(InnerTubeXSource.resolveSafePlayerCacheFile(cacheDir, "   "))

        InnerTubeXSource.writeSafePlayerCacheFile(cacheDir, "oversized", "x".repeat(200), maxBytes = 100)
        assertNull(InnerTubeXSource.readSafePlayerCacheFile(cacheDir, "oversized", maxBytes = 100))

        InnerTubeXSource.writeSafePlayerCacheFile(cacheDir, "ok", "hello", maxBytes = 100)
        assertEquals("hello", InnerTubeXSource.readSafePlayerCacheFile(cacheDir, "ok", maxBytes = 100))
        // Oversized existing file on disk must not be read when over maxBytes
        assertNull(InnerTubeXSource.readSafePlayerCacheFile(cacheDir, "ok", maxBytes = 2))
        assertFalse(cacheDir.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }
}

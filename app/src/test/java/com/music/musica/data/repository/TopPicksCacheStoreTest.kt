package com.music.musica.data.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TopPicksCacheStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun concurrentSaveLoadAndClear_areSerializedWithoutCorruptingJson() = runTest {
        val file = File(tempFolder.root, "top_picks_v1.json")
        val store = TopPicksCacheStore(file)

        val jobs = (1..20).map { i ->
            async {
                store.save(
                    StoredTopPicks(
                        identity = "signed:abc$i",
                        hourSlot = "2026-12-03T06",
                        languageTag = "en",
                        artistPhotos = mapOf("v1|artist$i" to "https://is1-ssl.mzstatic.com/image/thumb/Features/v4/a$i.jpg"),
                    ),
                )
                val loaded = store.load()
                assertNotNull("Loaded snapshot must never be corrupt during concurrent writes", loaded)
            }
        }
        jobs.awaitAll()

        val finalSnapshot = store.load()
        assertNotNull(finalSnapshot)
        assertEquals("2026-12-03T06", finalSnapshot!!.hourSlot)

        store.clear()
        assertNull(store.load())
    }
}

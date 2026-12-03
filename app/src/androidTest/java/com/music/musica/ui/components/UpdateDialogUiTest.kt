package com.music.musica.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.musica.R
import com.music.musica.core.model.ThemeMode
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.data.update.UpdateInfo
import com.music.musica.ui.theme.MusicaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UpdateDialogUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val sampleInfo = UpdateInfo(
        version = "1.1.0",
        releaseUrl = "https://github.com/agungprasastia/musica/releases/tag/v1.1.0",
        apkName = "musica-v1.1.0.apk",
        apkUrl = "https://github.com/agungprasastia/musica/releases/download/v1.1.0/musica-v1.1.0.apk",
        apkSize = 9_950_000L,
        notes = "## Added\n- In-app auto updater",
    )

    @Test
    fun idleState_showsReleaseNotesAndTriggersDownload() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        var downloadClicked = false

        rule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                UpdateAvailableDialog(
                    info = sampleInfo,
                    downloadState = UpdateDownloadState.Idle,
                    hazeState = null,
                    onDismiss = {},
                    onDownload = { downloadClicked = true },
                    onCancelDownload = {},
                    onInstall = {},
                    onOpenReleasePage = {},
                )
            }
        }

        rule.onNodeWithText(ctx.getString(R.string.update_available_title)).assertIsDisplayed()
        rule.onNodeWithText("• In-app auto updater", substring = true).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.update_download_now)).assertIsDisplayed().performClick()
        assertTrue(downloadClicked)
    }

    @Test
    fun readyState_showsInstallNowAndTriggersInstall() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        var installClicked = false

        rule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                UpdateAvailableDialog(
                    info = sampleInfo,
                    downloadState = UpdateDownloadState.Ready(File(ctx.cacheDir, "musica-v1.1.0.apk")),
                    hazeState = null,
                    onDismiss = {},
                    onDownload = {},
                    onCancelDownload = {},
                    onInstall = { installClicked = true },
                    onOpenReleasePage = {},
                )
            }
        }

        rule.onNodeWithText(ctx.getString(R.string.update_ready_body, "1.1.0")).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.update_install_now)).assertIsDisplayed().performClick()
        assertTrue(installClicked)
    }
}

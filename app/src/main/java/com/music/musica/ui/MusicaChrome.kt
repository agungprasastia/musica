package com.music.musica.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.music.musica.R
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportErrorKind
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.backup.FullBackupSerializer
import com.music.musica.data.backup.ParsedBackup
import com.music.musica.data.backup.UnsupportedBackupVersionException
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.BottomFadeScrim
import com.music.musica.ui.components.FloatingBarsTapGuard
import com.music.musica.ui.components.FloatingGlassNavBar
import com.music.musica.ui.components.LocalLiquidGlassEnabled
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.components.MiniPlayer
import com.music.musica.ui.components.NavTabItem
import com.music.musica.ui.onboarding.OnboardingScreen
import com.music.musica.ui.onboarding.YtMusicLoginWebView
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BackupLauncherActions(
    val launchExport: () -> Unit,
    val launchImport: () -> Unit,
    val executeImport: (String, BackupImportMode) -> Unit,
)

/**
 * Wires SAF create/open document launchers for full JSON backup export and atomic import.
 */
@Composable
internal fun rememberBackupLauncherActions(
    vm: MainViewModel,
    overlay: MusicaOverlayState,
    onApplyLanguage: (AppLanguage) -> Unit,
    onShowSnackbar: (String, String?, (() -> Unit)?) -> Unit,
): BackupLauncherActions {
    val appContext = LocalContext.current.applicationContext

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = vm.exportFullBackupJson()
                    val out = appContext.contentResolver.openOutputStream(uri, "wt")
                        ?: return@runCatching false
                    out.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    }
                    true
                }.getOrDefault(false)
            }
            val msgRes = if (ok) R.string.settings_backup_saved else R.string.settings_backup_failed
            onShowSnackbar(appContext.getString(msgRes), null, null)
        }
    }

    val executeBackupImport: (String, BackupImportMode) -> Unit = remember(vm, appContext, onApplyLanguage, onShowSnackbar) {
        { rawText, mode ->
            vm.viewModelScope.launch {
                val result = withContext(Dispatchers.IO) {
                    vm.importBackupJson(rawText, mode)
                }
                when (result) {
                    is BackupImportResult.Success -> {
                        onApplyLanguage(result.restoredLanguage)
                        val msg = if (result.schemaVersion >= 2) {
                            appContext.getString(
                                R.string.backup_import_success_detail,
                                result.songsImported,
                                result.playlistsImported,
                                result.historyImported,
                            )
                        } else {
                            appContext.getString(R.string.settings_backup_restored)
                        }
                        onShowSnackbar(msg, null, null)
                    }
                    is BackupImportResult.Failure -> {
                        val msg = when (result.kind) {
                            BackupImportErrorKind.UNSUPPORTED_VERSION -> appContext.getString(
                                R.string.backup_import_unsupported_version,
                                result.foundVersion ?: 0,
                                result.maxSupportedVersion,
                            )
                            else -> appContext.getString(R.string.backup_import_failed_detail, result.detail)
                        }
                        onShowSnackbar(msg, null, null)
                    }
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.viewModelScope.launch {
            val readAndParsed = withContext(Dispatchers.IO) {
                runCatching {
                    val text = appContext.contentResolver.openInputStream(uri)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Could not read selected file")
                    text to FullBackupSerializer.parse(text)
                }
            }
            readAndParsed.onSuccess { (rawText, parsed) ->
                when (parsed) {
                    is ParsedBackup.FullV2 -> overlay.pendingBackupImport = rawText to parsed.data
                    is ParsedBackup.SettingsOnlyV1 -> executeBackupImport(rawText, BackupImportMode.MERGE)
                }
            }.onFailure { err ->
                val msg = when (err) {
                    is UnsupportedBackupVersionException -> appContext.getString(
                        R.string.backup_import_unsupported_version,
                        err.foundVersion,
                        err.maxSupportedVersion,
                    )
                    else -> appContext.getString(
                        R.string.backup_import_failed_detail,
                        err.message ?: appContext.getString(R.string.settings_backup_failed),
                    )
                }
                onShowSnackbar(msg, null, null)
            }
        }
    }

    return remember(exportBackupLauncher, importBackupLauncher, executeBackupImport) {
        BackupLauncherActions(
            launchExport = { exportBackupLauncher.launch("musica-backup.json") },
            launchImport = {
                importBackupLauncher.launch(
                    arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"),
                )
            },
            executeImport = executeBackupImport,
        )
    }
}

@Composable
internal fun MusicaOnboardingGate(
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    isSignedIn: Boolean,
    onboardingLoginOpen: Boolean,
    onboardingCompleting: Boolean,
    onOpenLogin: () -> Unit,
    onCloseLogin: () -> Unit,
    onContinueGuest: () -> Unit,
    onCookieCaptured: (String) -> Unit,
) {
    CompositionLocalProvider(
        LocalLiquidGlassEnabled provides settings.frostedGlassEnabled,
        LocalReduceAnimation provides effectiveReduceAnimation,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            OnboardingScreen(
                reduceAnimation = effectiveReduceAnimation,
                isSignedIn = isSignedIn,
                backEnabled = !onboardingLoginOpen,
                onSignInWithGoogle = {
                    if (!onboardingCompleting) onOpenLogin()
                },
                onContinueGuest = {
                    if (!onboardingCompleting) onContinueGuest()
                },
            )
            if (onboardingLoginOpen) {
                BackHandler(onBack = onCloseLogin)
                YtMusicLoginWebView(
                    onCookieCaptured = onCookieCaptured,
                    onDismiss = onCloseLogin,
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.MusicaBottomChrome(
    showWideRail: Boolean,
    hasMiniPlayer: Boolean,
    darkBottomChrome: Boolean,
    bottomGlassActive: Boolean,
    playerState: PlayerUiState,
    tabs: List<NavTabItem>,
    selectedTab: Int,
    hazeState: HazeState,
    navInset: Dp,
    hideBehindOverlay: Modifier,
    onExpandNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSelectNavTab: (Int) -> Unit,
    onActiveNavTabTap: (Int) -> Unit,
) {
    val scrimColor = if (darkBottomChrome) Color.Black else MaterialTheme.colorScheme.background
    if (showWideRail) {
        if (hasMiniPlayer) {
            BottomFadeScrim(
                hasMiniPlayer = false,
                scrimColor = scrimColor,
                modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
            )
            FloatingBarsTapGuard(
                height = 76.dp,
                modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
            )
            MiniPlayer(
                playerState = playerState,
                hazeState = hazeState,
                frostedGlassEnabled = bottomGlassActive,
                onDarkBackdrop = darkBottomChrome,
                onExpand = onExpandNowPlaying,
                onTogglePlayPause = onTogglePlayPause,
                onSkipNext = onSkipNext,
                onSkipPrevious = onSkipPrevious,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navInset.coerceAtLeast(15.dp) + 6.dp)
                    .then(hideBehindOverlay),
            )
        }
    } else {
        BottomFadeScrim(
            hasMiniPlayer = hasMiniPlayer,
            scrimColor = scrimColor,
            modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
        )
        FloatingBarsTapGuard(
            height = if (hasMiniPlayer) 132.dp else 76.dp,
            modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
        )
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (hasMiniPlayer) {
                MiniPlayer(
                    playerState = playerState,
                    hazeState = hazeState,
                    frostedGlassEnabled = bottomGlassActive,
                    onDarkBackdrop = darkBottomChrome,
                    onExpand = onExpandNowPlaying,
                    onTogglePlayPause = onTogglePlayPause,
                    onSkipNext = onSkipNext,
                    onSkipPrevious = onSkipPrevious,
                )
                Spacer(Modifier.height(10.dp))
            }
            FloatingGlassNavBar(
                tabs = tabs,
                selectedIndex = selectedTab,
                hazeState = hazeState,
                frostedGlassEnabled = bottomGlassActive,
                onDarkBackdrop = darkBottomChrome,
                onSelectTab = onSelectNavTab,
                onActiveTabTap = onActiveNavTabTap,
            )
        }
    }
}

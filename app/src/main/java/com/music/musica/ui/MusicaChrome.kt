package com.music.musica.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.music.musica.R
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportErrorKind
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.backup.BackupTooLargeException
import com.music.musica.data.backup.FullBackupSerializer
import com.music.musica.data.backup.ParsedBackup
import com.music.musica.data.backup.UnsupportedBackupVersionException
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.BottomFadeScrim
import com.music.musica.ui.components.FLOATING_BAR_GUTTER
import com.music.musica.ui.components.FLOATING_BAR_MAX_WIDTH
import com.music.musica.ui.components.FloatingBarsTapGuard
import com.music.musica.ui.components.FloatingGlassNavBar
import com.music.musica.ui.components.FoldingTabBarScrollConnection
import com.music.musica.ui.components.LiquidGlassSnackbarHost
import com.music.musica.ui.components.LocalLiquidGlassEnabled
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.components.MiniPlayer
import com.music.musica.ui.components.NavTabItem
import com.music.musica.ui.components.backdrop.opticalLiquidGlass
import com.music.musica.ui.components.floatingBarInsets
import com.music.musica.ui.components.glassContentColor
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.onboarding.OnboardingScreen
import com.music.musica.ui.onboarding.YtMusicCapturedSession
import com.music.musica.ui.onboarding.YtMusicLoginWebView
import com.music.musica.ui.player.MiniPlayerPull
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BackupLauncherActions(
    val launchExport: () -> Unit,
    val launchImport: () -> Unit,
    val executeImport: (ParsedBackup, BackupImportMode) -> Unit,
)

/**
 * Wires SAF create/open document launchers for full JSON backup export and atomic import.
 */
@Composable
internal fun rememberBackupLauncherActions(
    vm: MainViewModel,
    onApplyLanguage: (AppLanguage) -> Unit,
): BackupLauncherActions {
    val appContext = LocalContext.current.applicationContext
    val currentResources by rememberUpdatedState(LocalResources.current)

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
            vm.postBackupNotice(currentResources.getString(msgRes))
        }
    }

    val executeBackupImport: (ParsedBackup, BackupImportMode) -> Unit = remember(vm, onApplyLanguage) {
        { parsed, mode ->
            vm.viewModelScope.launch {
                val result = vm.importParsedBackup(parsed, mode)
                when (result) {
                    is BackupImportResult.Success -> {
                        onApplyLanguage(result.restoredLanguage)
                        val msg = when {
                            result.schemaVersion >= 2 && result.skippedEntries > 0 -> {
                                currentResources.getString(
                                    R.string.backup_import_success_detail_with_skipped,
                                    result.songsImported,
                                    result.playlistsImported,
                                    result.historyImported,
                                    result.skippedEntries,
                                )
                            }
                            result.schemaVersion >= 2 -> {
                                currentResources.getString(
                                    R.string.backup_import_success_detail,
                                    result.songsImported,
                                    result.playlistsImported,
                                    result.historyImported,
                                )
                            }
                            else -> currentResources.getString(R.string.settings_backup_restored)
                        }
                        vm.postBackupNotice(msg)
                    }
                    is BackupImportResult.Failure -> {
                        val msg = when (result.kind) {
                            BackupImportErrorKind.UNSUPPORTED_VERSION -> currentResources.getString(
                                R.string.backup_import_unsupported_version,
                                result.foundVersion ?: 0,
                                result.maxSupportedVersion,
                            )
                            BackupImportErrorKind.FILE_TOO_LARGE -> currentResources.getString(
                                R.string.backup_import_file_too_large,
                                (FullBackupSerializer.MAX_BACKUP_FILE_BYTES / (1024 * 1024)).toInt(),
                            )
                            else -> currentResources.getString(R.string.backup_import_failed_detail, result.detail)
                        }
                        vm.postBackupNotice(msg)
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
            val parsedResult = withContext(Dispatchers.IO) {
                runCatching {
                    val text = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        FullBackupSerializer.readBoundedUtf8(stream)
                    } ?: throw IllegalStateException("Could not read selected file")
                    // Parse once and discard the raw UTF-8 string immediately instead of pinning up to 25 MB in UI state (#17).
                    FullBackupSerializer.parse(text)
                }
            }
            parsedResult.onSuccess { parsed ->
                when (parsed) {
                    is ParsedBackup.FullV2 -> vm.setPendingBackupImport(parsed)
                    is ParsedBackup.SettingsOnlyV1 -> executeBackupImport(parsed, BackupImportMode.MERGE)
                }
            }.onFailure { err ->
                val msg = when (err) {
                    is UnsupportedBackupVersionException -> currentResources.getString(
                        R.string.backup_import_unsupported_version,
                        err.foundVersion,
                        err.maxSupportedVersion,
                    )
                    is BackupTooLargeException -> currentResources.getString(
                        R.string.backup_import_file_too_large,
                        (err.maxBytes / (1024 * 1024)).toInt(),
                    )
                    else -> currentResources.getString(
                        R.string.backup_import_failed_detail,
                        err.message ?: currentResources.getString(R.string.settings_backup_failed),
                    )
                }
                vm.postBackupNotice(msg)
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
    snackbarHostState: SnackbarHostState,
    onOpenLogin: () -> Unit,
    onCloseLogin: () -> Unit,
    onContinueGuest: () -> Unit,
    onCookieCaptured: (String) -> Unit,
    onSessionCaptured: (YtMusicCapturedSession) -> Unit,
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
                    onSessionCaptured = onSessionCaptured,
                )
            }
            LiquidGlassSnackbarHost(
                hostState = snackbarHostState,
                hazeState = null,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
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
    onExpandNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSelectNavTab: (Int) -> Unit,
    onActiveNavTabTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
    miniPlayerPull: MiniPlayerPull? = null,
    foldingScrollConnection: FoldingTabBarScrollConnection? = null,
) {
    val scrimColor = if (darkBottomChrome) Color.Black else MaterialTheme.colorScheme.background
    val haptics = LocalMusicaHaptics.current
    val isInline = !showWideRail && hasMiniPlayer && foldingScrollConnection?.isInline == true

    if (showWideRail) {
        if (hasMiniPlayer) {
            BottomFadeScrim(
                hasMiniPlayer = false,
                scrimColor = scrimColor,
                modifier = Modifier.align(Alignment.BottomCenter).then(modifier),
            )
            FloatingBarsTapGuard(
                height = 76.dp,
                modifier = Modifier.align(Alignment.BottomCenter).then(modifier),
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
                pullHandler = miniPlayerPull,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navInset.coerceAtLeast(15.dp) + 6.dp)
                    .then(modifier),
            )
        }
    } else {
        BottomFadeScrim(
            hasMiniPlayer = hasMiniPlayer && !isInline,
            scrimColor = scrimColor,
            modifier = Modifier.align(Alignment.BottomCenter).then(modifier),
        )
        FloatingBarsTapGuard(
            height = when {
                isInline -> 62.dp
                hasMiniPlayer -> 132.dp
                else -> 76.dp
            },
            modifier = Modifier.align(Alignment.BottomCenter).then(modifier),
        )
        SharedTransitionLayout(
            modifier = Modifier.align(Alignment.BottomCenter).then(modifier),
        ) {
            AnimatedContent(
                targetState = isInline,
                transitionSpec = {
                    fadeIn(tween(220)) togetherWith fadeOut(tween(170))
                },
                contentAlignment = Alignment.BottomCenter,
                label = "ios26_folding_tab_bar",
            ) { folded ->
                if (folded && tabs.isNotEmpty()) {
                    val safeTab = selectedTab.coerceIn(0, tabs.lastIndex)
                    val activeTabItem = tabs[safeTab]
                    val searchTabItem = tabs.last()
                    val orbIconTint = when {
                        darkBottomChrome -> Color.White
                        bottomGlassActive -> glassContentColor()
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(floatingBarInsets)
                            .padding(horizontal = FLOATING_BAR_GUTTER)
                            .padding(bottom = 6.dp)
                            .widthIn(max = FLOATING_BAR_MAX_WIDTH),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 1. Active Tab Circle Orb — tap expands the full 5-tab bar
                        GlassOrbButton(
                            icon = activeTabItem.icon,
                            contentDescription = activeTabItem.label,
                            tint = orbIconTint,
                            hazeState = hazeState,
                            frostedGlassEnabled = bottomGlassActive,
                            onDarkBackdrop = darkBottomChrome,
                            onClick = {
                                haptics.play(MusicaHaptic.Expand)
                                foldingScrollConnection?.expand()
                            },
                        )

                        // 2. Compact Inline MiniPlayer sharing bounds + PlayerDock cover flight
                        MiniPlayer(
                            playerState = playerState,
                            hazeState = hazeState,
                            frostedGlassEnabled = bottomGlassActive,
                            onDarkBackdrop = darkBottomChrome,
                            onExpand = onExpandNowPlaying,
                            onTogglePlayPause = onTogglePlayPause,
                            onSkipNext = onSkipNext,
                            onSkipPrevious = onSkipPrevious,
                            pullHandler = miniPlayerPull,
                            inlineMode = true,
                            modifier = Modifier
                                .weight(1f)
                                .sharedBounds(
                                    sharedContentState = rememberSharedContentState(key = "mini_player_accessory"),
                                    animatedVisibilityScope = this@AnimatedContent,
                                ),
                        )

                        // 3. Detached Search Circle Orb — jumps straight into Search
                        GlassOrbButton(
                            icon = searchTabItem.icon,
                            contentDescription = searchTabItem.label,
                            tint = orbIconTint,
                            hazeState = hazeState,
                            frostedGlassEnabled = bottomGlassActive,
                            onDarkBackdrop = darkBottomChrome,
                            onClick = {
                                haptics.play(MusicaHaptic.Select)
                                foldingScrollConnection?.expand()
                                if (safeTab == tabs.lastIndex) {
                                    onActiveNavTabTap(tabs.lastIndex)
                                } else {
                                    onSelectNavTab(tabs.lastIndex)
                                }
                            },
                            modifier = Modifier.sharedBounds(
                                sharedContentState = rememberSharedContentState(key = "search_orb"),
                                animatedVisibilityScope = this@AnimatedContent,
                            ),
                        )
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
                                pullHandler = miniPlayerPull,
                                modifier = Modifier.sharedBounds(
                                    sharedContentState = rememberSharedContentState(key = "mini_player_accessory"),
                                    animatedVisibilityScope = this@AnimatedContent,
                                ),
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        FloatingGlassNavBar(
                            tabs = tabs,
                            selectedIndex = selectedTab,
                            hazeState = hazeState,
                            frostedGlassEnabled = bottomGlassActive,
                            onDarkBackdrop = darkBottomChrome,
                            onSelectTab = { idx ->
                                foldingScrollConnection?.expand()
                                onSelectNavTab(idx)
                            },
                            onActiveTabTap = { idx ->
                                foldingScrollConnection?.expand()
                                onActiveNavTabTap(idx)
                            },
                            searchTabModifier = Modifier.sharedBounds(
                                sharedContentState = rememberSharedContentState(key = "search_orb"),
                                animatedVisibilityScope = this@AnimatedContent,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassOrbButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    onDarkBackdrop: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pressSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(48.dp)
            .then(
                if (!frostedGlassEnabled) {
                    Modifier.shadow(
                        elevation = 12.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.28f),
                        spotColor = Color.Black.copy(alpha = 0.28f),
                    )
                } else {
                    Modifier
                },
            )
            .opticalLiquidGlass(
                shape = CircleShape,
                hazeState = hazeState,
                enabled = frostedGlassEnabled,
                onDarkBackdrop = onDarkBackdrop,
                interactive = true,
                interactionSource = pressSource,
            )
            .clickable(
                interactionSource = pressSource,
                indication = null,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}

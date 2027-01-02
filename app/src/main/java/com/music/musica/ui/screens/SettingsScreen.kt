package com.music.musica.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.musica.BuildConfig
import com.music.musica.R
import com.music.musica.core.model.AccountProfile
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.network.NetworkType
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.lyrics.LyricsTranslationEngine
import com.music.musica.ui.components.ContinuousCornerShape
import com.music.musica.ui.components.FrostedCircleButton
import com.music.musica.ui.components.GlassDialogButton
import com.music.musica.ui.components.IosSwitch
import com.music.musica.ui.components.LiquidGlassDialog
import com.music.musica.ui.components.LiquidGlassMenuRow
import com.music.musica.ui.components.LiquidGlassSheet
import com.music.musica.ui.components.PillSegmentedControl
import com.music.musica.ui.components.ThinSlider
import com.music.musica.ui.components.backdrop.isRenderEffectGlassSupported
import com.music.musica.ui.components.glassCard
import com.music.musica.ui.components.glassContentColor
import com.music.musica.ui.components.lightweightGlass
import com.music.musica.ui.theme.MusicaAccentRed
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

sealed interface SettingsModalRequest {
    data object ConfirmSignOut : SettingsModalRequest
    data object WifiQuality : SettingsModalRequest
    data object CellularQuality : SettingsModalRequest
    data object TranslationLanguage : SettingsModalRequest
    data object LyricsSources : SettingsModalRequest
}

/**
 * Apple iOS 26–styled Musica Settings screen:
 * - Live in-Settings search bar dynamically filtering 7 balanced grouped sections
 * - Monochrome 21dp leading icons, ContinuousCornerShape(20.dp) cards, and iOS group footers
 * - Unified 3-way Glass Style control (`Liquid | Light | Off`) replacing conflicting switches
 * - Compact `Lyrics Sources` chevron row opening a dedicated [LiquidGlassSheet] for provider order
 */
@Composable
fun SettingsScreen(
    settings: UserSettings,
    profile: AccountProfile?,
    isSignedIn: Boolean,
    networkType: NetworkType,
    audioCacheBytes: Long,
    downloadCacheBytes: Long = 0L,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onSetSyncYtmHistory: (Boolean) -> Unit = {},
    onSetCrossfade: (Int) -> Unit,
    onSetSkipSilence: (Boolean) -> Unit,
    onSetAutoplay: (Boolean) -> Unit,
    onOpenEqualizer: () -> Unit,
    onSetDownloadQuality: (AudioQuality) -> Unit = {},
    onSetWifiOnlyDownloads: (Boolean) -> Unit = {},
    onSetTheme: (ThemeMode) -> Unit,
    onSetPlayerTheme: (PlayerTheme) -> Unit,
    onSetFullBleedCover: (Boolean) -> Unit,
    onSetShowVolumeSlider: (Boolean) -> Unit,
    onSetShowRemainingTime: (Boolean) -> Unit,
    onSetFrostedGlass: (Boolean) -> Unit,
    onSetGlassPerformanceMode: (Boolean) -> Unit = {},
    onSetReduceAnimation: (Boolean) -> Unit,
    onSetHideTopPicks: (Boolean) -> Unit = {},
    onSetPreferWordLyrics: (Boolean) -> Unit,
    onSetBlurUnfocusedLyrics: (Boolean) -> Unit,
    onSetShowLyricsPreview: (Boolean) -> Unit,
    @Suppress("UNUSED_PARAMETER") onToggleLyricsSource: (LyricsSourceId, Boolean) -> Unit,
    @Suppress("UNUSED_PARAMETER") onMoveLyricsSourceUp: (LyricsSourceId) -> Unit,
    onSetAudioCacheLimitMb: (Int) -> Unit,
    onOpenDownloads: () -> Unit,
    onClearAudioCache: () -> Unit,
    onClearImageCache: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onSetLanguage: (AppLanguage) -> Unit,
    onOpenModal: (SettingsModalRequest) -> Unit,
    availableUpdateVersion: String? = null,
    checkingUpdate: Boolean = false,
    onCheckUpdates: () -> Unit = {},
) {
    val searchState = rememberTextFieldState()
    val searchQuery = searchState.text.toString()
    fun openModal(req: SettingsModalRequest) = onOpenModal(req)

    val secAccountTitle = stringResource(R.string.settings_section_account)
    val secPlaybackTitle = stringResource(R.string.settings_section_playback)
    val secAppearanceTitle = stringResource(R.string.settings_section_appearance)
    val secPlayerTitle = stringResource(R.string.settings_section_player)
    val secLyricsTitle = stringResource(R.string.settings_section_lyrics)
    val secStorageTitle = stringResource(R.string.settings_section_storage)
    val secAboutTitle = stringResource(R.string.settings_section_about)

    // 1. Account search matching
    val secAccountKeys = listOf(secAccountTitle, "account akun")
    val secAccountTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secAccountKeys)
    val rowAccountSession = shouldShowSettingsRow(
        searchQuery,
        secAccountTitleMatch,
        listOf(
            stringResource(R.string.auth_guest_mode),
            stringResource(R.string.auth_sign_in),
            stringResource(R.string.auth_sign_out),
            "account akun sign in sign out keluar masuk google guest tamu login",
        ),
        secAccountKeys,
    )
    val rowAccountSyncHistory = isSignedIn && shouldShowSettingsRow(
        searchQuery,
        secAccountTitleMatch,
        listOf(
            stringResource(R.string.settings_sync_ytm_history),
            stringResource(R.string.settings_sync_ytm_history_desc),
            "history riwayat sync sinkron privacy privasi youtube",
        ),
        secAccountKeys,
    )
    val showAccount = rowAccountSession || rowAccountSyncHistory

    // 2. Playback & Audio search matching
    val secPlaybackKeys = listOf(secPlaybackTitle, "playback pemutaran audio quality kualitas bitrate kbps streaming")
    val secPlaybackTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secPlaybackKeys)
    val rowCrossfade = shouldShowSettingsRow(
        searchQuery,
        secPlaybackTitleMatch,
        listOf(stringResource(R.string.settings_crossfade), "crossfade fade transisi"),
        secPlaybackKeys,
    )
    val rowSkipSilence = shouldShowSettingsRow(
        searchQuery,
        secPlaybackTitleMatch,
        listOf(
            stringResource(R.string.settings_skip_silence),
            stringResource(R.string.settings_skip_silence_desc),
            "skip silence lewati hening",
        ),
        secPlaybackKeys,
    )
    val rowAutoplay = shouldShowSettingsRow(
        searchQuery,
        secPlaybackTitleMatch,
        listOf(
            stringResource(R.string.settings_autoplay),
            stringResource(R.string.settings_autoplay_desc),
            "autoplay putar otomatis antrean queue",
        ),
        secPlaybackKeys,
    )
    val rowEqualizer = shouldShowSettingsRow(
        searchQuery,
        secPlaybackTitleMatch,
        listOf(stringResource(R.string.equalizer_title), "equalizer eq bass treble tone balance preset"),
        secPlaybackKeys,
    )
    val rowWifiQuality = shouldShowSettingsRow(
        searchQuery,
        secPlaybackTitleMatch,
        listOf(stringResource(R.string.settings_wifi_quality), "wifi wi-fi audio quality kualitas bitrate kbps"),
        secPlaybackKeys,
    )
    val rowCellularQuality = shouldShowSettingsRow(
        searchQuery,
        secPlaybackTitleMatch,
        listOf(stringResource(R.string.settings_cellular_quality), "mobile data cellular seluler audio quality kualitas bitrate kbps"),
        secPlaybackKeys,
    )
    val showPlayback = rowCrossfade || rowSkipSilence || rowAutoplay ||
        rowEqualizer || rowWifiQuality || rowCellularQuality

    // 3. Appearance search matching
    val secAppearanceKeys = listOf(secAppearanceTitle, "appearance tampilan")
    val secAppearanceTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secAppearanceKeys)
    val rowTheme = shouldShowSettingsRow(
        searchQuery,
        secAppearanceTitleMatch,
        listOf(
            stringResource(R.string.settings_theme),
            stringResource(R.string.theme_system),
            stringResource(R.string.theme_light),
            stringResource(R.string.theme_dark),
            "theme tema dark gelap light terang system sistem",
        ),
        secAppearanceKeys,
    )
    val rowGlassStyle = shouldShowSettingsRow(
        searchQuery,
        secAppearanceTitleMatch,
        listOf(
            stringResource(R.string.settings_glass_style),
            stringResource(R.string.settings_glass_mode_liquid),
            stringResource(R.string.settings_glass_mode_light),
            stringResource(R.string.settings_glass_mode_off),
            "frosted glass liquid kaca buram blur performance performa refraksi ringan",
        ),
        secAppearanceKeys,
    )
    val rowReduceAnimation = shouldShowSettingsRow(
        searchQuery,
        secAppearanceTitleMatch,
        listOf(
            stringResource(R.string.settings_reduce_animation),
            stringResource(R.string.settings_reduce_animation_desc),
            "reduce animation kurangi animasi motion mesh transisi",
        ),
        secAppearanceKeys,
    )
    val rowHideTopPicks = shouldShowSettingsRow(
        searchQuery,
        secAppearanceTitleMatch,
        listOf(
            stringResource(R.string.settings_hide_top_picks),
            stringResource(R.string.settings_hide_top_picks_desc),
            "hide top picks sembunyikan pilihan utama home beranda carousel",
        ),
        secAppearanceKeys,
    )
    val showAppearance = rowTheme || rowGlassStyle || rowReduceAnimation || rowHideTopPicks

    // 4. Now Playing search matching
    val secPlayerKeys = listOf(secPlayerTitle, "now playing pemutar player")
    val secPlayerTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secPlayerKeys)
    val rowPlayerTheme = shouldShowSettingsRow(
        searchQuery,
        secPlayerTitleMatch,
        listOf(
            stringResource(R.string.settings_player_theme),
            stringResource(R.string.player_theme_default),
            stringResource(R.string.player_theme_legacy),
            stringResource(R.string.player_theme_simple),
            "player backdrop latar mesh blur sampul",
        ),
        secPlayerKeys,
    )
    val rowFullBleedCover = shouldShowSettingsRow(
        searchQuery,
        secPlayerTitleMatch,
        listOf(
            stringResource(R.string.settings_full_bleed_cover),
            stringResource(R.string.settings_full_bleed_cover_desc),
            "full bleed cover sampul layar penuh",
        ),
        secPlayerKeys,
    )
    val rowShowVolume = shouldShowSettingsRow(
        searchQuery,
        secPlayerTitleMatch,
        listOf(
            stringResource(R.string.settings_show_volume),
            stringResource(R.string.settings_show_volume_desc),
            "volume slider bar pemutar",
        ),
        secPlayerKeys,
    )
    val rowShowRemaining = shouldShowSettingsRow(
        searchQuery,
        secPlayerTitleMatch,
        listOf(
            stringResource(R.string.settings_show_remaining),
            stringResource(R.string.settings_show_remaining_desc),
            "remaining time sisa waktu durasi countdown",
        ),
        secPlayerKeys,
    )
    val showPlayer = rowPlayerTheme || rowFullBleedCover || rowShowVolume || rowShowRemaining

    // 5. Lyrics search matching
    val secLyricsKeys = listOf(secLyricsTitle, "lyrics lirik")
    val secLyricsTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secLyricsKeys)
    val rowPreferWordLyrics = shouldShowSettingsRow(
        searchQuery,
        secLyricsTitleMatch,
        listOf(
            stringResource(R.string.settings_lyrics_prefer_word),
            stringResource(R.string.settings_lyrics_prefer_word_desc),
            "lyrics lirik word kata syllable suku kata",
        ),
        secLyricsKeys,
    )
    val rowBlurLyrics = shouldShowSettingsRow(
        searchQuery,
        secLyricsTitleMatch,
        listOf(
            stringResource(R.string.settings_blur_lyrics),
            stringResource(R.string.settings_blur_lyrics_desc),
            "blur unfocused lyrics lirik tidak aktif kedalaman",
        ),
        secLyricsKeys,
    )
    val rowLyricsPreview = shouldShowSettingsRow(
        searchQuery,
        secLyricsTitleMatch,
        listOf(
            stringResource(R.string.settings_lyrics_preview),
            stringResource(R.string.settings_lyrics_preview_desc),
            "lyrics preview pratinjau lirik scrubber pemutar",
        ),
        secLyricsKeys,
    )
    val rowTranslationLanguage = shouldShowSettingsRow(
        searchQuery,
        secLyricsTitleMatch,
        listOf(
            stringResource(R.string.settings_translation_language),
            "translate translation language bahasa terjemahan romanize",
        ),
        secLyricsKeys,
    )
    val rowLyricsSources = shouldShowSettingsRow(
        searchQuery,
        secLyricsTitleMatch,
        listOf(
            stringResource(R.string.settings_lyrics_sources),
            stringResource(R.string.settings_lyrics_sources_desc),
            "lyrics provider penyedia source sumber priority prioritas",
        ) + settings.lyricsSourceOrder.map { it.displayName },
        secLyricsKeys,
    )
    val showLyrics = rowPreferWordLyrics || rowBlurLyrics || rowLyricsPreview ||
        rowTranslationLanguage || rowLyricsSources

    // 6. Storage & Backup search matching
    val secStorageKeys = listOf(secStorageTitle, "storage penyimpanan data backup cadangan json")
    val secStorageTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secStorageKeys)
    val rowDownloads = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(stringResource(R.string.downloads_title), "download unduhan offline"),
        secStorageKeys,
    )
    val rowDownloadQuality = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(stringResource(R.string.settings_download_quality), "download quality kualitas unduhan bitrate"),
        secStorageKeys,
    )
    val rowWifiOnlyDownloads = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(
            stringResource(R.string.settings_wifi_only_downloads),
            stringResource(R.string.settings_wifi_only_downloads_desc),
            "wifi wi-fi only download unduh seluler",
        ),
        secStorageKeys,
    )
    val rowCacheLimit = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(stringResource(R.string.settings_cache_limit), "audio cache limit batas penyimpanan"),
        secStorageKeys,
    )
    val rowClearAudioCache = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(stringResource(R.string.settings_clear_audio_cache), "clear bersihkan hapus audio cache"),
        secStorageKeys,
    )
    val rowClearImageCache = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(stringResource(R.string.settings_clear_image_cache), "clear bersihkan hapus image gambar cache"),
        secStorageKeys,
    )
    val rowExportBackup = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(
            stringResource(R.string.settings_export_backup),
            stringResource(R.string.settings_export_backup_desc),
            "export ekspor backup cadangan json",
        ),
        secStorageKeys,
    )
    val rowImportBackup = shouldShowSettingsRow(
        searchQuery,
        secStorageTitleMatch,
        listOf(
            stringResource(R.string.settings_import_backup),
            stringResource(R.string.settings_import_backup_desc),
            "import impor restore pulihkan backup cadangan json",
        ),
        secStorageKeys,
    )
    val showStorage = rowDownloads || rowDownloadQuality || rowWifiOnlyDownloads ||
        rowCacheLimit || rowClearAudioCache || rowClearImageCache || rowExportBackup || rowImportBackup

    // 7. General & About search matching
    val secAboutKeys = listOf(secAboutTitle, "general umum about tentang musica language bahasa")
    val secAboutTitleMatch = searchQuery.isNotBlank() && matchesSettingsQuery(searchQuery, secAboutKeys)
    val rowLanguage = shouldShowSettingsRow(
        searchQuery,
        secAboutTitleMatch,
        listOf(
            stringResource(R.string.settings_app_language),
            stringResource(R.string.language_english),
            "app language bahasa aplikasi english inggris indonesia sistem system",
        ),
        secAboutKeys,
    )
    val rowUpdateCheck = shouldShowSettingsRow(
        searchQuery,
        secAboutTitleMatch,
        listOf(stringResource(R.string.update_check_title), "update pembaruan cek check github release version versi"),
        secAboutKeys,
    )
    val rowAboutInfo = shouldShowSettingsRow(
        searchQuery,
        secAboutTitleMatch,
        listOf(stringResource(R.string.app_name), "about tentang version versi musica"),
        secAboutKeys,
    )
    val showAbout = rowLanguage || rowUpdateCheck || rowAboutInfo

    val hasAnySection = showAccount || showPlayback || showAppearance || showPlayer ||
        showLyrics || showStorage || showAbout

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // Header with circular glass back button + display title
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FrostedCircleButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
                hazeState = hazeState,
                frostedGlassEnabled = frostedGlassEnabled,
                onClick = onBack,
            )
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        // Live Settings Capsule SearchField
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .height(44.dp)
                .lightweightGlass(RoundedCornerShape(percent = 50))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    state = searchState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (searchQuery.isNotEmpty()) {
                IconButton(onClick = { searchState.clearText() }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_clear),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = bottomPadding + 32.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                // 1. Account
                if (showAccount) {
                    item(key = "sec_account") {
                        SettingsGroup(title = secAccountTitle) {
                            var hasPrev = false
                            if (rowAccountSession) {
                                SettingsValueRow(
                                    icon = Icons.Rounded.Person,
                                    title = if (isSignedIn) {
                                        stringResource(R.string.auth_signed_in_as, profile?.name ?: "YouTube Music")
                                    } else {
                                        stringResource(R.string.auth_guest_mode)
                                    },
                                    value = stringResource(if (isSignedIn) R.string.auth_sign_out else R.string.auth_sign_in),
                                    destructive = isSignedIn,
                                    onClick = { if (isSignedIn) openModal(SettingsModalRequest.ConfirmSignOut) else onSignIn() },
                                )
                                hasPrev = true
                            }
                            if (rowAccountSyncHistory) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.History,
                                    title = stringResource(R.string.settings_sync_ytm_history),
                                    subtitle = stringResource(R.string.settings_sync_ytm_history_desc),
                                    checked = settings.syncPlaybackHistoryToYtm,
                                    onCheckedChange = onSetSyncYtmHistory,
                                )
                            }
                        }
                    }
                }

                // 2. Playback & Audio
                if (showPlayback) {
                    item(key = "sec_playback") {
                        SettingsGroup(title = secPlaybackTitle) {
                            var hasPrev = false
                            if (rowCrossfade) {
                                var draftCrossfade by remember(settings.crossfadeSeconds) {
                                    mutableIntStateOf(settings.crossfadeSeconds)
                                }
                                val crossfadeLabel = if (draftCrossfade == 0) {
                                    stringResource(R.string.settings_crossfade_off)
                                } else {
                                    stringResource(R.string.settings_crossfade_seconds, draftCrossfade)
                                }
                                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            SettingsLeadingIcon(icon = Icons.Rounded.GraphicEq)
                                            Spacer(Modifier.width(14.dp))
                                            Text(
                                                text = stringResource(R.string.settings_crossfade),
                                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = crossfadeLabel,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                        )
                                    }
                                    ThinSlider(
                                        value = draftCrossfade.toFloat(),
                                        onValueChange = { draftCrossfade = it.roundToInt().coerceIn(0, 12) },
                                        onValueChangeFinished = {
                                            if (draftCrossfade != settings.crossfadeSeconds) {
                                                onSetCrossfade(draftCrossfade)
                                            }
                                        },
                                        valueRange = 0f..12f,
                                        activeColor = MaterialTheme.colorScheme.primary,
                                        inactiveColor = MaterialTheme.colorScheme.outline,
                                        contentDescription = stringResource(R.string.settings_crossfade),
                                        stateDescription = crossfadeLabel,
                                        steps = 11,
                                    )
                                }
                                hasPrev = true
                            }
                            if (rowSkipSilence) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.FastForward,
                                    title = stringResource(R.string.settings_skip_silence),
                                    subtitle = stringResource(R.string.settings_skip_silence_desc),
                                    checked = settings.skipSilence,
                                    onCheckedChange = onSetSkipSilence,
                                )
                                hasPrev = true
                            }
                            if (rowAutoplay) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.AllInclusive,
                                    title = stringResource(R.string.settings_autoplay),
                                    subtitle = stringResource(R.string.settings_autoplay_desc),
                                    checked = settings.autoplayEnabled,
                                    onCheckedChange = onSetAutoplay,
                                )
                                hasPrev = true
                            }
                            if (rowEqualizer) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.Equalizer,
                                    title = stringResource(R.string.equalizer_title),
                                    subtitle = equalizerSummarySubtitle(settings),
                                    value = "",
                                    showChevron = true,
                                    onClick = onOpenEqualizer,
                                )
                                hasPrev = true
                            }
                            if (rowWifiQuality) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.Wifi,
                                    title = stringResource(R.string.settings_wifi_quality),
                                    subtitle = qualityLabel(settings.wifiQuality),
                                    badge = if (networkType == NetworkType.WIFI) stringResource(R.string.settings_in_use) else null,
                                    value = "",
                                    showChevron = true,
                                    onClick = { openModal(SettingsModalRequest.WifiQuality) },
                                )
                                hasPrev = true
                            }
                            if (rowCellularQuality) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.SignalCellularAlt,
                                    title = stringResource(R.string.settings_cellular_quality),
                                    subtitle = qualityLabel(settings.cellularQuality),
                                    badge = if (networkType == NetworkType.CELLULAR) stringResource(R.string.settings_in_use) else null,
                                    value = "",
                                    showChevron = true,
                                    onClick = { openModal(SettingsModalRequest.CellularQuality) },
                                )
                            }
                        }
                    }
                }

                // 3. Appearance
                if (showAppearance) {
                    item(key = "sec_appearance") {
                        SettingsGroup(title = secAppearanceTitle) {
                            var hasPrev = false
                            if (rowTheme) {
                                SettingsSegmentedRow(
                                    icon = Icons.Rounded.Palette,
                                    title = stringResource(R.string.settings_theme),
                                    options = listOf(
                                        stringResource(R.string.theme_system),
                                        stringResource(R.string.theme_light),
                                        stringResource(R.string.theme_dark),
                                    ),
                                    selectedIndex = ThemeMode.entries.indexOf(settings.themeMode),
                                    onSelect = { onSetTheme(ThemeMode.entries[it]) },
                                )
                                hasPrev = true
                            }
                            if (rowGlassStyle) {
                                if (hasPrev) GroupDivider()
                                if (isRenderEffectGlassSupported()) {
                                    val selectedGlassMode = when {
                                        !settings.frostedGlassEnabled -> 2
                                        settings.glassPerformanceMode -> 1
                                        else -> 0
                                    }
                                    val glassModeDesc = when (selectedGlassMode) {
                                        0 -> stringResource(R.string.settings_glass_mode_liquid_desc)
                                        1 -> stringResource(R.string.settings_glass_mode_light_desc)
                                        else -> stringResource(R.string.settings_glass_mode_off_desc)
                                    }
                                    SettingsSegmentedRow(
                                        icon = Icons.Rounded.AutoAwesome,
                                        title = stringResource(R.string.settings_glass_style),
                                        subtitle = glassModeDesc,
                                        options = listOf(
                                            stringResource(R.string.settings_glass_mode_liquid),
                                            stringResource(R.string.settings_glass_mode_light),
                                            stringResource(R.string.settings_glass_mode_off),
                                        ),
                                        selectedIndex = selectedGlassMode,
                                        onSelect = { index ->
                                            when (index) {
                                                0 -> {
                                                    onSetFrostedGlass(true)
                                                    onSetGlassPerformanceMode(false)
                                                }
                                                1 -> {
                                                    onSetFrostedGlass(true)
                                                    onSetGlassPerformanceMode(true)
                                                }
                                                else -> {
                                                    onSetFrostedGlass(false)
                                                    onSetGlassPerformanceMode(false)
                                                }
                                            }
                                        },
                                    )
                                } else {
                                    SettingsSwitchRow(
                                        icon = Icons.Rounded.AutoAwesome,
                                        title = stringResource(R.string.settings_glass_style),
                                        subtitle = if (settings.frostedGlassEnabled) {
                                            stringResource(R.string.settings_glass_mode_light_desc)
                                        } else {
                                            stringResource(R.string.settings_glass_mode_off_desc)
                                        },
                                        checked = settings.frostedGlassEnabled,
                                        onCheckedChange = onSetFrostedGlass,
                                    )
                                }
                                hasPrev = true
                            }
                            if (rowReduceAnimation) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Animation,
                                    title = stringResource(R.string.settings_reduce_animation),
                                    subtitle = stringResource(R.string.settings_reduce_animation_desc),
                                    checked = settings.reduceAnimation,
                                    onCheckedChange = onSetReduceAnimation,
                                )
                                hasPrev = true
                            }
                            if (rowHideTopPicks) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.VisibilityOff,
                                    title = stringResource(R.string.settings_hide_top_picks),
                                    subtitle = stringResource(R.string.settings_hide_top_picks_desc),
                                    checked = settings.hideTopPicks,
                                    onCheckedChange = onSetHideTopPicks,
                                )
                            }
                        }
                    }
                }

                // 4. Now Playing
                if (showPlayer) {
                    item(key = "sec_player") {
                        SettingsGroup(title = secPlayerTitle) {
                            var hasPrev = false
                            if (rowPlayerTheme) {
                                SettingsSegmentedRow(
                                    icon = Icons.Rounded.BlurOn,
                                    title = stringResource(R.string.settings_player_theme),
                                    options = listOf(
                                        stringResource(R.string.player_theme_default),
                                        stringResource(R.string.player_theme_legacy),
                                        stringResource(R.string.player_theme_simple),
                                    ),
                                    selectedIndex = PlayerTheme.entries.indexOf(settings.playerTheme),
                                    onSelect = { onSetPlayerTheme(PlayerTheme.entries[it]) },
                                )
                                hasPrev = true
                            }
                            if (rowFullBleedCover) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Fullscreen,
                                    title = stringResource(R.string.settings_full_bleed_cover),
                                    subtitle = stringResource(R.string.settings_full_bleed_cover_desc),
                                    checked = settings.fullBleedCoverArt,
                                    onCheckedChange = onSetFullBleedCover,
                                )
                                hasPrev = true
                            }
                            if (rowShowVolume) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                                    title = stringResource(R.string.settings_show_volume),
                                    subtitle = stringResource(R.string.settings_show_volume_desc),
                                    checked = settings.showVolumeSlider,
                                    onCheckedChange = onSetShowVolumeSlider,
                                )
                                hasPrev = true
                            }
                            if (rowShowRemaining) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Timer,
                                    title = stringResource(R.string.settings_show_remaining),
                                    subtitle = stringResource(R.string.settings_show_remaining_desc),
                                    checked = settings.showRemainingTime,
                                    onCheckedChange = onSetShowRemainingTime,
                                )
                            }
                        }
                    }
                }

                // 5. Lyrics (9 inline providers collapsed into clean LiquidGlassSheet row!)
                if (showLyrics) {
                    item(key = "sec_lyrics") {
                        SettingsGroup(title = secLyricsTitle) {
                            var hasPrev = false
                            if (rowPreferWordLyrics) {
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Lyrics,
                                    title = stringResource(R.string.settings_lyrics_prefer_word),
                                    subtitle = stringResource(R.string.settings_lyrics_prefer_word_desc),
                                    checked = settings.preferWordSyncedLyrics,
                                    onCheckedChange = onSetPreferWordLyrics,
                                )
                                hasPrev = true
                            }
                            if (rowBlurLyrics) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.BlurOn,
                                    title = stringResource(R.string.settings_blur_lyrics),
                                    subtitle = stringResource(R.string.settings_blur_lyrics_desc),
                                    checked = settings.blurUnfocusedLyrics,
                                    onCheckedChange = onSetBlurUnfocusedLyrics,
                                )
                                hasPrev = true
                            }
                            if (rowLyricsPreview) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Subtitles,
                                    title = stringResource(R.string.settings_lyrics_preview),
                                    subtitle = stringResource(R.string.settings_lyrics_preview_desc),
                                    checked = settings.showLyricsPreviewStrip,
                                    onCheckedChange = onSetShowLyricsPreview,
                                )
                                hasPrev = true
                            }
                            if (rowTranslationLanguage) {
                                if (hasPrev) GroupDivider()
                                val selectedTranslationLabel = remember(settings.translationLanguage) {
                                    if (settings.translationLanguage.isBlank()) {
                                        null
                                    } else {
                                        LyricsTranslationEngine.LANGUAGES
                                            .firstOrNull { it.code.equals(settings.translationLanguage, ignoreCase = true) }
                                            ?.displayName()
                                            ?: settings.translationLanguage
                                    }
                                } ?: stringResource(R.string.settings_translation_auto)
                                SettingsValueRow(
                                    icon = Icons.Rounded.Translate,
                                    title = stringResource(R.string.settings_translation_language),
                                    subtitle = selectedTranslationLabel,
                                    value = "",
                                    showChevron = true,
                                    onClick = { openModal(SettingsModalRequest.TranslationLanguage) },
                                )
                                hasPrev = true
                            }
                            if (rowLyricsSources) {
                                if (hasPrev) GroupDivider()
                                val activeCount = settings.lyricsSourceOrder.count { it in settings.enabledLyricsSources }
                                SettingsValueRow(
                                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                    title = stringResource(R.string.settings_lyrics_sources),
                                    subtitle = stringResource(
                                        R.string.settings_lyrics_sources_summary,
                                        activeCount,
                                        settings.lyricsSourceOrder.size,
                                    ),
                                    value = "",
                                    showChevron = true,
                                    onClick = { openModal(SettingsModalRequest.LyricsSources) },
                                )
                            }
                        }
                    }
                }

                // 6. Storage & Backup
                if (showStorage) {
                    item(key = "sec_storage") {
                        val showBackupFooter = (rowExportBackup || rowImportBackup) &&
                            (searchQuery.isBlank() || secStorageTitleMatch)
                        SettingsGroup(
                            title = secStorageTitle,
                            footer = if (showBackupFooter) stringResource(R.string.settings_backup_scope_note) else null,
                        ) {
                            var hasPrev = false
                            if (rowDownloads) {
                                val downloadsSizeLabel = when {
                                    downloadCacheBytes >= 1024L * 1024L * 1024L ->
                                        "%.2f GB".format(downloadCacheBytes / (1024.0 * 1024.0 * 1024.0))
                                    downloadCacheBytes > 0L ->
                                        "%.1f MB".format(downloadCacheBytes / (1024.0 * 1024.0))
                                    else -> ""
                                }
                                SettingsValueRow(
                                    icon = Icons.Rounded.DownloadDone,
                                    title = stringResource(R.string.downloads_title),
                                    value = downloadsSizeLabel,
                                    showChevron = true,
                                    onClick = onOpenDownloads,
                                )
                                hasPrev = true
                            }
                            if (rowDownloadQuality) {
                                if (hasPrev) GroupDivider()
                                SettingsSegmentedRow(
                                    icon = Icons.Rounded.HighQuality,
                                    title = stringResource(R.string.settings_download_quality),
                                    options = listOf(
                                        stringResource(R.string.quality_short_low),
                                        stringResource(R.string.quality_short_medium),
                                        stringResource(R.string.quality_short_high),
                                        stringResource(R.string.quality_short_max),
                                    ),
                                    selectedIndex = AudioQuality.entries.indexOf(settings.downloadQuality),
                                    onSelect = { onSetDownloadQuality(AudioQuality.entries[it]) },
                                )
                                hasPrev = true
                            }
                            if (rowWifiOnlyDownloads) {
                                if (hasPrev) GroupDivider()
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Wifi,
                                    title = stringResource(R.string.settings_wifi_only_downloads),
                                    subtitle = stringResource(R.string.settings_wifi_only_downloads_desc),
                                    checked = settings.wifiOnlyDownloads,
                                    onCheckedChange = onSetWifiOnlyDownloads,
                                )
                                hasPrev = true
                            }
                            if (rowCacheLimit) {
                                if (hasPrev) GroupDivider()
                                var draftCacheLimitMb by remember(settings.audioCacheLimitMb) {
                                    mutableIntStateOf(settings.audioCacheLimitMb)
                                }
                                val cacheLimitLabel = if (draftCacheLimitMb >= 1024) {
                                    "%.1f GB".format(draftCacheLimitMb / 1024f)
                                } else {
                                    "$draftCacheLimitMb MB"
                                }
                                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            SettingsLeadingIcon(icon = Icons.Rounded.Storage)
                                            Spacer(Modifier.width(14.dp))
                                            Text(
                                                text = stringResource(R.string.settings_cache_limit),
                                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = cacheLimitLabel,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                        )
                                    }
                                    ThinSlider(
                                        value = draftCacheLimitMb.toFloat(),
                                        onValueChange = { raw ->
                                            draftCacheLimitMb = ((raw / 128f).roundToInt() * 128).coerceIn(128, 4096)
                                        },
                                        onValueChangeFinished = {
                                            if (draftCacheLimitMb != settings.audioCacheLimitMb) {
                                                onSetAudioCacheLimitMb(draftCacheLimitMb)
                                            }
                                        },
                                        valueRange = 128f..4096f,
                                        activeColor = MaterialTheme.colorScheme.primary,
                                        inactiveColor = MaterialTheme.colorScheme.outline,
                                        contentDescription = stringResource(R.string.settings_cache_limit),
                                        stateDescription = cacheLimitLabel,
                                        steps = 30,
                                    )
                                }
                                hasPrev = true
                            }
                            if (rowClearAudioCache) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.DeleteSweep,
                                    title = stringResource(R.string.settings_clear_audio_cache),
                                    value = "%.1f MB".format(audioCacheBytes / (1024.0 * 1024.0)),
                                    onClick = onClearAudioCache,
                                )
                                hasPrev = true
                            }
                            if (rowClearImageCache) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.Image,
                                    title = stringResource(R.string.settings_clear_image_cache),
                                    value = stringResource(R.string.action_clear),
                                    onClick = onClearImageCache,
                                )
                                hasPrev = true
                            }
                            if (rowExportBackup) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.FileUpload,
                                    title = stringResource(R.string.settings_export_backup),
                                    subtitle = stringResource(R.string.settings_export_backup_desc),
                                    value = "",
                                    showChevron = true,
                                    onClick = onExportBackup,
                                )
                                hasPrev = true
                            }
                            if (rowImportBackup) {
                                if (hasPrev) GroupDivider()
                                SettingsValueRow(
                                    icon = Icons.Rounded.FileDownload,
                                    title = stringResource(R.string.settings_import_backup),
                                    subtitle = stringResource(R.string.settings_import_backup_desc),
                                    value = "",
                                    showChevron = true,
                                    onClick = onImportBackup,
                                )
                            }
                        }
                    }
                }

                // 7. General & About
                if (showAbout) {
                    item(key = "sec_about") {
                        SettingsGroup(
                            title = secAboutTitle,
                            footer = if (rowAboutInfo) stringResource(R.string.settings_about_disclaimer) else null,
                        ) {
                            var hasPrev = false
                            if (rowLanguage) {
                                SettingsSegmentedRow(
                                    icon = Icons.Rounded.Language,
                                    title = stringResource(R.string.settings_app_language),
                                    options = listOf(
                                        stringResource(R.string.theme_system),
                                        stringResource(R.string.language_english),
                                        "Indonesia",
                                    ),
                                    selectedIndex = AppLanguage.entries.indexOf(settings.appLanguage),
                                    onSelect = { onSetLanguage(AppLanguage.entries[it]) },
                                )
                                hasPrev = true
                            }
                            if (rowUpdateCheck) {
                                if (hasPrev) GroupDivider()
                                val updateTrailing = when {
                                    checkingUpdate -> stringResource(R.string.update_checking)
                                    !availableUpdateVersion.isNullOrBlank() -> "v$availableUpdateVersion"
                                    else -> "v${BuildConfig.VERSION_NAME}"
                                }
                                SettingsValueRow(
                                    icon = Icons.Rounded.SystemUpdateAlt,
                                    title = stringResource(R.string.update_check_title),
                                    value = updateTrailing,
                                    showChevron = !checkingUpdate,
                                    onClick = onCheckUpdates,
                                )
                                hasPrev = true
                            }
                            if (rowAboutInfo) {
                                if (hasPrev) GroupDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SettingsLeadingIcon(icon = Icons.Rounded.Info)
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                if (!hasAnySection) {
                    item(key = "sec_search_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_search_empty),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.background,
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
        }
    }
}

internal fun matchesSettingsQuery(query: String, searchableTexts: List<String>): Boolean {
    val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return true
    val haystack = searchableTexts.joinToString(" ").lowercase()
    return tokens.all { token -> haystack.contains(token) }
}

internal fun shouldShowSettingsRow(
    query: String,
    sectionTitleMatches: Boolean,
    rowSearchableTexts: List<String>,
    sectionSearchableTexts: List<String> = emptyList(),
): Boolean = query.isBlank() ||
    sectionTitleMatches ||
    matchesSettingsQuery(query, rowSearchableTexts + sectionSearchableTexts)

@Composable
internal fun SettingsModalOverlay(
    request: SettingsModalRequest,
    settings: UserSettings,
    hazeState: HazeState?,
    onSignOut: () -> Unit,
    onSetWifiQuality: (AudioQuality) -> Unit,
    onSetCellularQuality: (AudioQuality) -> Unit,
    onSetTranslationLanguage: (String) -> Unit,
    onToggleLyricsSource: (LyricsSourceId, Boolean) -> Unit = { _, _ -> },
    onMoveLyricsSourceUp: (LyricsSourceId) -> Unit = {},
    onDismiss: () -> Unit,
) {
    when (request) {
        SettingsModalRequest.ConfirmSignOut -> {
            LiquidGlassDialog(
                hazeState = hazeState,
                onDismiss = onDismiss,
                title = stringResource(R.string.auth_sign_out),
                actions = {
                    GlassDialogButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = onDismiss,
                    )
                    GlassDialogButton(
                        text = stringResource(R.string.auth_sign_out),
                        destructive = true,
                        onClick = { onDismiss(); onSignOut() },
                    )
                },
            ) {
                Text(
                    text = stringResource(R.string.auth_sign_out_confirm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = glassContentColor().copy(alpha = 0.80f),
                )
            }
        }
        SettingsModalRequest.WifiQuality -> {
            ChoiceDialog(
                title = stringResource(R.string.settings_wifi_quality),
                hazeState = hazeState,
                items = AudioQuality.entries.map { it to qualityLabel(it) },
                selected = settings.wifiQuality,
                onSelect = { onDismiss(); onSetWifiQuality(it) },
                onDismiss = onDismiss,
            )
        }
        SettingsModalRequest.CellularQuality -> {
            ChoiceDialog(
                title = stringResource(R.string.settings_cellular_quality),
                hazeState = hazeState,
                items = AudioQuality.entries.map { it to qualityLabel(it) },
                selected = settings.cellularQuality,
                onSelect = { onDismiss(); onSetCellularQuality(it) },
                onDismiss = onDismiss,
            )
        }
        SettingsModalRequest.TranslationLanguage -> {
            TranslationLanguagePickerSheet(
                selectedCode = settings.translationLanguage,
                hazeState = hazeState,
                onSelect = { code ->
                    onDismiss()
                    onSetTranslationLanguage(code)
                },
                onDismiss = onDismiss,
            )
        }
        SettingsModalRequest.LyricsSources -> {
            LyricsSourcesPickerSheet(
                sourceOrder = settings.lyricsSourceOrder,
                enabledSources = settings.enabledLyricsSources,
                hazeState = hazeState,
                onToggleSource = onToggleLyricsSource,
                onMoveSourceUp = onMoveLyricsSourceUp,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun LyricsSourcesPickerSheet(
    sourceOrder: List<LyricsSourceId>,
    enabledSources: Set<LyricsSourceId>,
    hazeState: HazeState?,
    onToggleSource: (LyricsSourceId, Boolean) -> Unit,
    onMoveSourceUp: (LyricsSourceId) -> Unit,
    onDismiss: () -> Unit,
) {
    val fg = glassContentColor()
    LiquidGlassSheet(
        hazeState = hazeState,
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_lyrics_sources),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = fg,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_lyrics_sources_desc),
                style = MaterialTheme.typography.bodySmall,
                color = fg.copy(alpha = 0.68f),
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 420.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                items(sourceOrder, key = { it.name }) { source ->
                    val idx = sourceOrder.indexOf(source)
                    val isEnabled = source in enabledSources
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = fg.copy(alpha = 0.10f),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleSource(source, !isEnabled) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${idx + 1}.",
                            style = MaterialTheme.typography.labelMedium,
                            color = fg.copy(alpha = 0.50f),
                            modifier = Modifier.width(26.dp),
                        )
                        Text(
                            text = source.displayName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = if (isEnabled) fg else fg.copy(alpha = 0.52f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (idx > 0) {
                            IconButton(
                                onClick = { onMoveSourceUp(source) },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = stringResource(R.string.a11y_move_up),
                                    tint = fg.copy(alpha = 0.78f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        IosSwitch(
                            checked = isEnabled,
                            onCheckedChange = { onToggleSource(source, it) },
                            contentDescription = source.displayName,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationLanguagePickerSheet(
    selectedCode: String,
    hazeState: HazeState?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val searchState = rememberTextFieldState()
    val query = searchState.text.toString().trim()
    val autoLabel = stringResource(R.string.settings_translation_auto)
    val allEntries = remember(autoLabel) {
        listOf("" to autoLabel) + LyricsTranslationEngine.LANGUAGES.map { it.code to it.displayName() }
            .sortedBy { it.second }
    }
    val filtered = remember(query, allEntries) {
        if (query.isBlank()) allEntries
        else allEntries.filter { (code, name) ->
            name.contains(query, ignoreCase = true) || code.contains(query, ignoreCase = true)
        }
    }
    val fg = glassContentColor()

    LiquidGlassSheet(
        hazeState = hazeState,
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_translation_language),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = fg,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(fg.copy(alpha = 0.08f))
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = fg.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_translation_search_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = fg.copy(alpha = 0.50f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        state = searchState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = fg),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searchState.text.isNotEmpty()) {
                    IconButton(
                        onClick = { searchState.clearText() },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_clear),
                            tint = fg.copy(alpha = 0.65f),
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 360.dp),
                contentPadding = PaddingValues(bottom = 10.dp),
            ) {
                items(filtered, key = { it.first.ifBlank { "_auto" } }) { (code, label) ->
                    LiquidGlassMenuRow(
                        label = label,
                        selected = code.equals(selectedCode, ignoreCase = true),
                        onClick = { onSelect(code) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cardShape = remember { ContinuousCornerShape(20.dp) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = 14.dp, bottom = 7.dp)
                .semantics { heading() },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glassCard(cardShape),
            content = content,
        )
        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f),
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 7.dp),
            )
        }
    }
}

@Composable
private fun SettingsLeadingIcon(
    icon: ImageVector,
) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(21.dp),
    )
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 51.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.42f),
    )
}

@Composable
private fun SettingsSegmentedRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsLeadingIcon(icon = icon)
            Spacer(Modifier.width(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            )
        }
        Spacer(Modifier.height(10.dp))
        PillSegmentedControl(
            options = options,
            selectedIndex = selectedIndex.coerceAtLeast(0),
            onSelect = onSelect,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = { next ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsLeadingIcon(icon = icon)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        IosSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            interactive = false,
        )
    }
}

@Composable
private fun SettingsValueRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    value: String,
    destructive: Boolean = false,
    showChevron: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsLeadingIcon(icon = icon)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!badge.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (value.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = if (destructive) MusicaAccentRed else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (destructive) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        if (showChevron) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    hazeState: HazeState?,
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    LiquidGlassDialog(
        hazeState = hazeState,
        onDismiss = onDismiss,
        title = title,
        actions = {
            GlassDialogButton(
                text = stringResource(R.string.action_close),
                primary = true,
                onClick = onDismiss,
            )
        },
    ) {
        Column {
            items.forEach { (item, label) ->
                LiquidGlassMenuRow(
                    label = label,
                    selected = item == selected,
                    onClick = { onSelect(item) },
                )
            }
        }
    }
}

@Composable
private fun qualityLabel(quality: AudioQuality): String = when (quality) {
    AudioQuality.LOW -> stringResource(R.string.quality_low)
    AudioQuality.MEDIUM -> stringResource(R.string.quality_medium)
    AudioQuality.HIGH -> stringResource(R.string.quality_high)
    AudioQuality.MAX -> stringResource(R.string.quality_max)
}

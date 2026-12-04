package com.music.musica

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.playback.PlayerDeepLink
import com.music.musica.ui.MainViewModel
import com.music.musica.ui.MusicaAppRoot
import com.music.musica.ui.motion.applySmoothRefreshRate
import com.music.musica.ui.theme.MusicaTheme
import com.music.musica.ui.theme.rememberSystemReduceAnimation

class MainActivity : AppCompatActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* optional notification permission on Android 13+ */ }

    private val systemEqualizerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { /* Android MusicFX requires startActivityForResult so getCallingPackage() is non-null */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlayerDeepLink.consume(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        setContent {
            val vm: MainViewModel = viewModel(factory = MainViewModel.factory(application))
            val loadedSettings by vm.loadedSettings.collectAsStateWithLifecycle()
            val composeView = LocalView.current
            var refreshTick by remember { mutableIntStateOf(0) }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                refreshTick++
                (application as? MusicaApplication)?.container?.resumeTimedOutDownloadsIfNeeded()
            }
            val systemReduceAnim = rememberSystemReduceAnimation(refreshKey = refreshTick)
            val smoothRateEnabled = !(loadedSettings?.reduceAnimation ?: false) && !systemReduceAnim
            LaunchedEffect(smoothRateEnabled, refreshTick) {
                applySmoothRefreshRate(composeView = composeView, enabled = smoothRateEnabled)
            }

            MusicaTheme(themeMode = loadedSettings?.themeMode ?: ThemeMode.SYSTEM) {
                val resolvedSettings = loadedSettings
                if (resolvedSettings == null) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                } else {
                    MusicaAppRoot(
                        vm = vm,
                        initialSettings = resolvedSettings,
                        onOpenEqualizer = ::openSystemEqualizer,
                        onApplyLanguage = ::applyAppLanguage,
                        onShareSong = ::shareSong,
                        onRequestNotificationPermission = ::requestNotificationsIfNeeded,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        PlayerDeepLink.consume(intent)
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openSystemEqualizer(audioSessionId: Int) {
        if (audioSessionId <= 0) {
            Toast.makeText(this, getString(R.string.player_equalizer_play_first), Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        }
        runCatching { systemEqualizerLauncher.launch(intent) }.onFailure {
            Toast.makeText(this, getString(R.string.player_equalizer_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyAppLanguage(language: AppLanguage) {
        val locales = if (language.tag.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language.tag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    private fun shareSong(song: Song) {
        val url = "https://music.youtube.com/watch?v=${song.videoId}"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, song.title)
            putExtra(Intent.EXTRA_TEXT, "${song.title} — ${song.artistText}\n$url")
        }
        startActivity(Intent.createChooser(sendIntent, getString(R.string.menu_share)))
    }
}

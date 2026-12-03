package com.music.musica.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.data.update.UpdateInfo
import com.music.musica.ui.theme.MusicaAccentRed
import dev.chrisbanes.haze.HazeState
import java.util.Locale

@Composable
fun UpdateAvailableDialog(
    info: UpdateInfo,
    downloadState: UpdateDownloadState,
    hazeState: HazeState?,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenReleasePage: () -> Unit,
) {
    val fg = glassContentColor()
    val isBusy = downloadState is UpdateDownloadState.Downloading || downloadState is UpdateDownloadState.Verifying
    val cleanNotes = remember(info.notes) { formatReleaseNotes(info.notes) }

    LiquidGlassDialog(
        hazeState = hazeState,
        onDismiss = onDismiss,
        dismissible = !isBusy,
        title = stringResource(R.string.update_available_title),
        actions = {
            when (downloadState) {
                is UpdateDownloadState.Downloading,
                UpdateDownloadState.Verifying,
                -> {
                    GlassDialogButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = onCancelDownload,
                    )
                }
                is UpdateDownloadState.Ready -> {
                    GlassDialogButton(
                        text = stringResource(R.string.update_later),
                        onClick = onDismiss,
                    )
                    GlassDialogButton(
                        text = stringResource(R.string.update_install_now),
                        primary = true,
                        onClick = onInstall,
                    )
                }
                UpdateDownloadState.Idle,
                is UpdateDownloadState.Failed,
                -> {
                    GlassDialogButton(
                        text = stringResource(R.string.update_later),
                        onClick = onDismiss,
                    )
                    if (!info.apkUrl.isNullOrBlank()) {
                        GlassDialogButton(
                            text = stringResource(R.string.update_download_now),
                            primary = true,
                            onClick = onDownload,
                        )
                    } else {
                        GlassDialogButton(
                            text = stringResource(R.string.update_open_releases),
                            primary = true,
                            onClick = onOpenReleasePage,
                        )
                    }
                }
            }
        },
    ) {
        val statusText = when (downloadState) {
            UpdateDownloadState.Idle -> {
                val base = stringResource(R.string.update_available_body, info.version)
                val sizeText = info.apkSize?.takeIf { it > 0L }?.let { formatBytesMb(it) }
                if (sizeText != null) "$base ($sizeText)" else base
            }
            is UpdateDownloadState.Downloading -> stringResource(R.string.update_downloading, info.version)
            UpdateDownloadState.Verifying -> stringResource(R.string.update_verifying)
            is UpdateDownloadState.Ready -> stringResource(R.string.update_ready_body, info.version)
            is UpdateDownloadState.Failed -> downloadState.message
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = if (downloadState is UpdateDownloadState.Failed) {
                MaterialTheme.colorScheme.error
            } else {
                fg.copy(alpha = 0.85f)
            },
        )

        when (downloadState) {
            is UpdateDownloadState.Downloading -> {
                Spacer(Modifier.height(12.dp))
                if (downloadState.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { downloadState.fraction },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(percent = 50)),
                        color = MusicaAccentRed,
                        trackColor = fg.copy(alpha = 0.14f),
                        strokeCap = StrokeCap.Round,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${formatBytesMb(downloadState.downloadedBytes)} / ${formatBytesMb(downloadState.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = fg.copy(alpha = 0.65f),
                        )
                        Text(
                            text = "${(downloadState.fraction * 100f).toInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = fg.copy(alpha = 0.80f),
                        )
                    }
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(percent = 50)),
                        color = MusicaAccentRed,
                        trackColor = fg.copy(alpha = 0.14f),
                        strokeCap = StrokeCap.Round,
                    )
                }
            }
            UpdateDownloadState.Verifying -> {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(percent = 50)),
                    color = MusicaAccentRed,
                    trackColor = fg.copy(alpha = 0.14f),
                    strokeCap = StrokeCap.Round,
                )
            }
            else -> Unit
        }

        if (cleanNotes.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.update_whats_new),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = fg.copy(alpha = 0.68f),
            )
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(fg.copy(alpha = 0.06f))
                    .border(0.5.dp, fg.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = cleanNotes,
                    style = MaterialTheme.typography.bodySmall,
                    color = fg.copy(alpha = 0.84f),
                )
            }
        }
    }
}

internal fun formatReleaseNotes(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return raw.lineSequence()
        .map { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("#") -> trimmed.trimStart('#').trim()
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> "• " + trimmed.drop(2).trim()
                else -> trimmed
            }.replace("**", "").replace("`", "")
        }
        .filter { it.isNotBlank() }
        .joinToString("\n")
}

private fun formatBytesMb(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

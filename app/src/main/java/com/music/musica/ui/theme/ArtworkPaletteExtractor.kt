package com.music.musica.ui.theme

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.palette.graphics.Palette
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.music.musica.core.model.upsizeArtworkUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Immutable
data class ArtworkPalette(
    val background: Color,
    val wash: Color,
    val elevated: Color,
    val accent: Color,
    val onBackground: Color,
    val onBackgroundVariant: Color,
    val divider: Color,
    val meshColors: List<Color>,
)

object ArtworkPaletteMath {

    fun contrastRatio(foreground: Color, background: Color): Float {
        val l1 = foreground.luminance()
        val l2 = background.luminance()
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    fun derivePalette(seed: Color, dark: Boolean): ArtworkPalette {
        val (h, s, l) = rgbToHsl(seed)
        val isNeutral = s < NEUTRAL_SATURATION_THRESHOLD

        val bg: Color
        val wash: Color
        val elevated: Color
        val rawAccent: Color
        val mesh: List<Color>

        if (isNeutral) {
            // Preserve achromatic / B&W cover art without forcing a red/maroon hue tint.
            bg = if (dark) hslToColor(0f, 0f, 0.09f) else hslToColor(0f, 0f, 0.94f)
            wash = if (dark) hslToColor(0f, 0f, 0.16f) else hslToColor(0f, 0f, 0.87f)
            elevated = if (dark) hslToColor(0f, 0f, 0.19f) else hslToColor(0f, 0f, 0.99f)
            rawAccent = if (dark) hslToColor(0f, 0f, 0.86f) else hslToColor(0f, 0f, 0.24f)
            mesh = listOf(
                hslToColor(0f, 0f, 0.26f),
                hslToColor(0f, 0f, 0.20f),
                hslToColor(0f, 0f, 0.15f),
                hslToColor(0f, 0f, 0.10f),
            )
        } else {
            val usableSat = s.coerceIn(0.22f, 0.78f)
            bg = if (dark) {
                hslToColor(h, (usableSat * 0.65f).coerceIn(0.12f, 0.55f), 0.09f)
            } else {
                hslToColor(h, (usableSat * 0.45f).coerceIn(0.08f, 0.40f), 0.94f)
            }
            wash = if (dark) {
                hslToColor(h, (usableSat * 0.75f).coerceIn(0.16f, 0.62f), 0.16f)
            } else {
                hslToColor(h, (usableSat * 0.50f).coerceIn(0.10f, 0.45f), 0.87f)
            }
            elevated = if (dark) {
                hslToColor(h, (usableSat * 0.55f).coerceIn(0.10f, 0.45f), 0.19f)
            } else {
                hslToColor(h, (usableSat * 0.35f).coerceIn(0.08f, 0.32f), 0.99f)
            }
            rawAccent = if (dark) {
                hslToColor(h, usableSat.coerceIn(0.45f, 0.88f), max(l, 0.64f).coerceAtMost(0.76f))
            } else {
                hslToColor(h, usableSat.coerceIn(0.50f, 0.88f), min(l, 0.42f).coerceAtLeast(0.32f))
            }
            val meshSat = usableSat.coerceIn(0.35f, 0.82f)
            mesh = listOf(
                hslToColor(h, meshSat, 0.28f),
                hslToColor((h + 36f) % 360f, (meshSat * 0.9f).coerceAtMost(0.85f), 0.20f),
                hslToColor((h + 324f) % 360f, (meshSat * 0.85f).coerceAtMost(0.80f), 0.17f),
                hslToColor((h + 18f) % 360f, (meshSat * 0.6f).coerceAtMost(0.65f), 0.11f),
            )
        }

        val accent = ensureContrast(rawAccent, bg, target = 4.5f, lighten = dark)
        val onBg = if (dark) Color.White else Color(0xFF111113)
        val onBgVariant = if (dark) Color.White.copy(alpha = 0.72f) else Color(0xFF424246)
        val divider = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.10f)

        return ArtworkPalette(
            background = bg,
            wash = wash,
            elevated = elevated,
            accent = accent,
            onBackground = onBg,
            onBackgroundVariant = onBgVariant,
            divider = divider,
            meshColors = mesh,
        )
    }

    private const val NEUTRAL_SATURATION_THRESHOLD = 0.08f

    private fun ensureContrast(color: Color, bg: Color, target: Float, lighten: Boolean): Color {
        if (contrastRatio(color, bg) >= target) return color
        var (h, s, l) = rgbToHsl(color)
        repeat(14) {
            l = if (lighten) (l + 0.05f).coerceAtMost(0.96f) else (l - 0.05f).coerceAtLeast(0.08f)
            val candidate = hslToColor(h, s, l)
            if (contrastRatio(candidate, bg) >= target) return candidate
        }
        return if (lighten) Color.White else Color.Black
    }

    // Pure-Kotlin HSL math keeps ArtworkPaletteMath JVM-testable without android.graphics.Color stubs.
    private fun rgbToHsl(color: Color): Triple<Float, Float, Float> {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val l = (maxC + minC) / 2f
        val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))
        val h = when {
            delta == 0f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        return Triple(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    private fun hslToColor(h: Float, s: Float, l: Float): Color {
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (r1 + m).coerceIn(0f, 1f),
            green = (g1 + m).coerceIn(0f, 1f),
            blue = (b1 + m).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }
}

private const val ARTWORK_SEED_LRU_MAX = 160
private const val SHARED_BITMAP_LRU_MAX = 32
private const val SHARED_DECODE_SIZE_PX = 128

private fun <V> boundedLruMap(maxEntries: Int): MutableMap<String, V> = Collections.synchronizedMap(
    object : LinkedHashMap<String, V>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
            size > maxEntries
    },
)

/**
 * Unified single-flight Coil artwork decode + bounded LRU bitmap cache shared across
 * [rememberArtworkPalette], `rememberArtworkTopBandLuminance`, `ArtworkMeshBackdrop`, and
 * `FullArtworkBlurBackdrop` — collapsing 4 redundant decodes per track change into 1.
 */
internal object SharedArtworkBitmapCache {
    private val bitmaps = boundedLruMap<Bitmap>(SHARED_BITMAP_LRU_MAX)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

    fun peek(imageUrl: String?): Bitmap? {
        if (imageUrl.isNullOrBlank()) return null
        val key = canonicalKey(imageUrl)
        return bitmaps[key]?.takeUnless { it.isRecycled }
    }

    suspend fun getOrDecode(context: PlatformContext, imageUrl: String): Bitmap? {
        val key = canonicalKey(imageUrl)
        while (true) {
            bitmaps[key]?.takeUnless { it.isRecycled }?.let { return it }

            val mine = CompletableDeferred<Bitmap?>()
            val existing = inFlight.putIfAbsent(key, mine)
            if (existing != null) {
                try {
                    return existing.await()?.takeUnless { it.isRecycled }
                } catch (ce: CancellationException) {
                    if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != true) {
                        throw ce
                    }
                    inFlight.remove(key, existing)
                    // Winning caller was cancelled (e.g., tab switch); loop and start a fresh decode.
                    continue
                }
            }

            var decoded: Bitmap? = null
            var cancelledByCaller = false
            try {
                decoded = withContext(Dispatchers.IO) {
                    val request = ImageRequest.Builder(context)
                        .data(key)
                        .size(SHARED_DECODE_SIZE_PX)
                        .allowHardware(false)
                        .build()
                    val result = SingletonImageLoader.get(context).execute(request)
                    (result as? SuccessResult)?.image?.toBitmap()?.takeUnless { it.isRecycled }
                }
                if (decoded != null) {
                    bitmaps[key] = decoded
                }
                return decoded
            } catch (ce: CancellationException) {
                cancelledByCaller = true
                // Remove from inFlight BEFORE cancelling `mine` so immediate/unconfined waiters
                // waking inline cannot re-observe the cancelled Deferred and spin indefinitely.
                inFlight.remove(key, mine)
                mine.cancel(ce)
                throw ce
            } catch (_: Throwable) {
                return null
            } finally {
                inFlight.remove(key, mine)
                if (!cancelledByCaller) {
                    mine.complete(decoded)
                }
            }
        }
    }

    fun clear() {
        bitmaps.clear()
    }

    private fun canonicalKey(imageUrl: String): String =
        upsizeArtworkUrl(imageUrl, 544) ?: imageUrl
}

private val artworkSeedCache = boundedLruMap<Color>(ARTWORK_SEED_LRU_MAX)

internal fun clearArtworkPaletteCache() {
    artworkSeedCache.clear()
    SharedArtworkBitmapCache.clear()
}

@Composable
fun rememberArtworkPalette(
    imageUrl: String?,
    dark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    reduceAnimation: Boolean = false,
): ArtworkPalette {
    val context = LocalPlatformContext.current
    val fallbackSeed = if (dark) Color(0xFF3A1B33) else Color(0xFF4A3B6B)
    // Hold the previous track's seed until the new artwork decodes so transitions never flash purple.
    var seed by remember {
        mutableStateOf(imageUrl?.let { artworkSeedCache[it] } ?: fallbackSeed)
    }

    LaunchedEffect(imageUrl) {
        if (imageUrl.isNullOrBlank()) return@LaunchedEffect
        artworkSeedCache[imageUrl]?.let {
            seed = it
            return@LaunchedEffect
        }
        val bitmap = SharedArtworkBitmapCache.getOrDecode(context, imageUrl) ?: return@LaunchedEffect
        val extracted = withContext(Dispatchers.Default) {
            runCatching {
                val pal = Palette.from(bitmap).maximumColorCount(8).generate()
                val rgb = pal.vibrantSwatch?.rgb
                    ?: pal.dominantSwatch?.rgb
                    ?: pal.mutedSwatch?.rgb
                    ?: return@runCatching null
                Color(rgb)
            }.getOrNull()
        }
        if (extracted != null) {
            artworkSeedCache[imageUrl] = extracted
            seed = extracted
        }
    }

    val target = remember(seed, dark) { ArtworkPaletteMath.derivePalette(seed, dark) }
    val spec = if (reduceAnimation) snap<Color>() else tween<Color>(durationMillis = 550)

    val bg by animateColorAsState(target.background, spec, label = "art_bg")
    val wash by animateColorAsState(target.wash, spec, label = "art_wash")
    val elevated by animateColorAsState(target.elevated, spec, label = "art_elev")
    val accent by animateColorAsState(target.accent, spec, label = "art_accent")
    val m0 by animateColorAsState(target.meshColors[0], spec, label = "art_m0")
    val m1 by animateColorAsState(target.meshColors[1], spec, label = "art_m1")
    val m2 by animateColorAsState(target.meshColors[2], spec, label = "art_m2")
    val m3 by animateColorAsState(target.meshColors[3], spec, label = "art_m3")

    return target.copy(
        background = bg,
        wash = wash,
        elevated = elevated,
        accent = accent,
        meshColors = listOf(m0, m1, m2, m3),
    )
}

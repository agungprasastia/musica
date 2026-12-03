package com.music.musica.playback

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

enum class AudioOutputKind {
    PHONE,
    BUDS,
    HEADPHONES,
    SPEAKER,
    CAR,
    WIRED,
    USB,
    HDMI,
}

@Immutable
data class AudioOutputDevice(
    val id: Int,
    val name: String,
    val kind: AudioOutputKind,
    val deviceType: Int,
    val isBuiltIn: Boolean,
)

@Immutable
data class AudioOutputSnapshot(
    val devices: List<AudioOutputDevice>,
    val activeDevice: AudioOutputDevice?,
)

internal data class RawOutputDescriptor(
    val id: Int,
    val productName: String,
    val deviceType: Int,
    val address: String? = null,
)

object AudioOutputRouter {
    // Explicit integer mirrors of Android AudioDeviceInfo.TYPE_* constants for minSdk 26 compatibility
    // without triggering NewApi lint warnings when checking newer BLE/HDMI types.
    internal const val TYPE_BUILTIN_EARPIECE = 1
    internal const val TYPE_BUILTIN_SPEAKER = 2
    internal const val TYPE_WIRED_HEADSET = 3
    internal const val TYPE_WIRED_HEADPHONES = 4
    internal const val TYPE_LINE_ANALOG = 5
    internal const val TYPE_BLUETOOTH_SCO = 7
    internal const val TYPE_BLUETOOTH_A2DP = 8
    internal const val TYPE_HDMI = 9
    internal const val TYPE_HDMI_ARC = 10
    internal const val TYPE_USB_DEVICE = 11
    internal const val TYPE_USB_ACCESSORY = 12
    internal const val TYPE_DOCK = 13
    internal const val TYPE_AUX_LINE = 19
    internal const val TYPE_USB_HEADSET = 22
    internal const val TYPE_HEARING_AID = 23
    internal const val TYPE_BUILTIN_SPEAKER_SAFE = 24
    internal const val TYPE_BLE_HEADSET = 26
    internal const val TYPE_BLE_SPEAKER = 27
    internal const val TYPE_HDMI_EARC = 29
    internal const val TYPE_BLE_BROADCAST = 30

    // Over-ear / on-ear headphone names checked BEFORE BUDS_TOKENS so "AirPods Max" maps to HEADPHONES.
    private val HEADPHONES_TOKENS = listOf(
        "airpods max", "headphone", "wh-", "qc35", "qc45",
        "quietcomfort ultra headphones", "momentum 4", "studio pro", "solo", "major iv",
        "major v", "monitor ii",
    )
    private val BUDS_TOKENS = listOf(
        "buds", "airpods", "pods", "freebuds", "earbuds", "wf-", "tws", "ear (", "ear ",
        "pixel buds", "galaxy buds", "linkbuds", "soundcore liberty", "nothing ear",
        "jabra elite", "beats fit", "beats studio buds", "powerbeats", "tozo", "encobuds", "enco ",
    )
    private val CAR_WORD_TOKENS = setOf("car", "auto", "sync")
    private val CAR_SUBSTRING_TOKENS = listOf(
        "uconnect", "carplay", "mbux", "idrive", "mychevy",
        "toyota", "honda", "mazda", "hyundai", "kia", "ford", "subaru", "bmw", "audi", "tesla", "nissan",
    )
    private val SPEAKER_TOKENS = listOf(
        "speaker", "jbl", "flip", "charge", "xtreme", "boombox", "clip", "go ",
        "sonos", "soundbar", "marshall", "bose soundlink", "homepod", "nest", "echo",
        "megaboom", "wonderboom", "srs-", "pill", "harman", "soundcore motion",
    )

    internal fun requiresBluetoothConnectPermission(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.S

    fun isBluetoothConnectGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun queryOutputs(context: Context, phoneLabel: String): List<AudioOutputDevice> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return emptyList()
        val raw = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { info ->
                RawOutputDescriptor(
                    id = info.id,
                    productName = info.productName?.toString().orEmpty(),
                    deviceType = info.type,
                    address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.address else null,
                )
            }
        }.getOrDefault(emptyList())
        return classifyAndDeduplicate(raw, phoneLabel)
    }

    /**
     * Pure, deterministic device classifier & deduplicator:
     * - Filters out non-media sinks (SCO call audio, earpiece, telephony, submix, unknown)
     * - Infers earbuds / headphones / speaker / car / wired / USB / HDMI from type + product name
     * - Deduplicates Bluetooth endpoints by `(normalizedName, kind)` preferring `A2DP` over BLE
     * - Orders connected external devices first, followed by the built-in phone speaker
     */
    internal fun classifyAndDeduplicate(
        raw: List<RawOutputDescriptor>,
        phoneLabel: String,
    ): List<AudioOutputDevice> {
        val candidates = ArrayList<AudioOutputDevice>(raw.size)
        for (entry in raw) {
            val mapped = mapDescriptor(entry, phoneLabel) ?: continue
            candidates += mapped
        }

        val byKey = LinkedHashMap<String, AudioOutputDevice>()
        for (device in candidates) {
            val key = if (device.isBuiltIn) {
                "builtin_phone"
            } else {
                "${device.name.trim().lowercase()}|${device.kind.name}"
            }
            val existing = byKey[key]
            if (existing == null || transportPriority(device.deviceType) > transportPriority(existing.deviceType)) {
                byKey[key] = device
            }
        }

        val sorted = byKey.values.sortedWith(
            compareBy<AudioOutputDevice> { it.isBuiltIn }
                .thenByDescending { transportPriority(it.deviceType) }
                .thenBy { it.name.lowercase() },
        )
        return sorted
    }

    internal fun resolveActiveDevice(
        devices: List<AudioOutputDevice>,
        preferredDeviceId: Int?,
    ): AudioOutputDevice? {
        if (devices.isEmpty()) return null
        if (preferredDeviceId != null) {
            devices.firstOrNull { it.id == preferredDeviceId }?.let { return it }
        }
        // System default media routing prefers external outputs (Bluetooth / USB / Wired / HDMI)
        // over built-in phone speaker whenever an external route is connected.
        return devices.firstOrNull { !it.isBuiltIn } ?: devices.firstOrNull()
    }

    private fun mapDescriptor(
        entry: RawOutputDescriptor,
        phoneLabel: String,
    ): AudioOutputDevice? {
        val cleanName = entry.productName.trim()
        return when (entry.deviceType) {
            TYPE_BUILTIN_SPEAKER,
            TYPE_BUILTIN_SPEAKER_SAFE,
            -> AudioOutputDevice(
                id = entry.id,
                name = phoneLabel,
                kind = AudioOutputKind.PHONE,
                deviceType = entry.deviceType,
                isBuiltIn = true,
            )

            TYPE_WIRED_HEADSET,
            TYPE_WIRED_HEADPHONES,
            TYPE_LINE_ANALOG,
            TYPE_AUX_LINE,
            -> AudioOutputDevice(
                id = entry.id,
                name = cleanName.takeIf { it.isNotBlank() && !isGenericModelName(it) } ?: "Wired Headphones",
                kind = AudioOutputKind.WIRED,
                deviceType = entry.deviceType,
                isBuiltIn = false,
            )

            TYPE_USB_DEVICE,
            TYPE_USB_HEADSET,
            TYPE_USB_ACCESSORY,
            -> AudioOutputDevice(
                id = entry.id,
                name = cleanName.ifBlank { "USB Audio" },
                kind = AudioOutputKind.USB,
                deviceType = entry.deviceType,
                isBuiltIn = false,
            )

            TYPE_HDMI,
            TYPE_HDMI_ARC,
            TYPE_HDMI_EARC,
            -> AudioOutputDevice(
                id = entry.id,
                name = cleanName.ifBlank { "HDMI Audio" },
                kind = AudioOutputKind.HDMI,
                deviceType = entry.deviceType,
                isBuiltIn = false,
            )

            TYPE_BLUETOOTH_A2DP,
            TYPE_BLE_HEADSET,
            TYPE_BLE_SPEAKER,
            TYPE_BLE_BROADCAST,
            TYPE_HEARING_AID,
            -> {
                val inferred = when (entry.deviceType) {
                    TYPE_BLE_SPEAKER -> AudioOutputKind.SPEAKER
                    TYPE_HEARING_AID -> AudioOutputKind.BUDS
                    else -> inferBluetoothKindFromName(cleanName)
                        ?: inferBluetoothKindFromClass(entry.address)
                        ?: AudioOutputKind.HEADPHONES
                }
                AudioOutputDevice(
                    id = entry.id,
                    name = cleanName.ifBlank { "Bluetooth Audio" },
                    kind = inferred,
                    deviceType = entry.deviceType,
                    isBuiltIn = false,
                )
            }

            TYPE_DOCK -> AudioOutputDevice(
                id = entry.id,
                name = cleanName.ifBlank { "Audio Dock" },
                kind = AudioOutputKind.SPEAKER,
                deviceType = entry.deviceType,
                isBuiltIn = false,
            )

            // Explicitly ignore call-only SCO, earpiece, submix, telephony, FM, and mics
            TYPE_BLUETOOTH_SCO,
            TYPE_BUILTIN_EARPIECE,
            -> null

            else -> null
        }
    }

    private fun inferBluetoothKindFromName(name: String): AudioOutputKind? {
        val lower = name.lowercase()
        if (lower.isBlank()) return null
        if (HEADPHONES_TOKENS.any { lower.contains(it) }) return AudioOutputKind.HEADPHONES
        if (BUDS_TOKENS.any { lower.contains(it) }) return AudioOutputKind.BUDS
        val words = lower.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if (CAR_SUBSTRING_TOKENS.any { lower.contains(it) } || words.any { it in CAR_WORD_TOKENS }) {
            return AudioOutputKind.CAR
        }
        if (SPEAKER_TOKENS.any { lower.contains(it) }) return AudioOutputKind.SPEAKER
        return null
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun inferBluetoothKindFromClass(address: String?): AudioOutputKind? {
        // From Android 14 an app without BLUETOOTH_CONNECT receives an anonymised address,
        // which checkBluetoothAddress safely turns away without throwing.
        val validAddress = address?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) } ?: return null
        val deviceClass = runCatching {
            BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(validAddress)?.bluetoothClass?.deviceClass
        }.getOrNull() ?: return null
        return bluetoothKindFromDeviceClass(deviceClass)
    }

    internal fun bluetoothKindFromDeviceClass(deviceClass: Int): AudioOutputKind? = when (deviceClass) {
        BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
        BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
        -> AudioOutputKind.BUDS
        BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES -> AudioOutputKind.HEADPHONES
        BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
        BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
        BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
        BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER,
        -> AudioOutputKind.SPEAKER
        BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> AudioOutputKind.CAR
        else -> null
    }

    private fun isGenericModelName(name: String): Boolean {
        val model = runCatching { Build.MODEL.orEmpty() }.getOrDefault("")
        return model.isNotBlank() && name.equals(model, ignoreCase = true)
    }

    private fun transportPriority(deviceType: Int): Int = when (deviceType) {
        TYPE_BLUETOOTH_A2DP -> 100
        TYPE_USB_HEADSET, TYPE_USB_DEVICE, TYPE_USB_ACCESSORY -> 90
        TYPE_WIRED_HEADSET, TYPE_WIRED_HEADPHONES, TYPE_LINE_ANALOG, TYPE_AUX_LINE -> 85
        TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER -> 75
        TYPE_HDMI_EARC, TYPE_HDMI_ARC, TYPE_HDMI -> 70
        TYPE_HEARING_AID -> 65
        TYPE_BLE_BROADCAST, TYPE_DOCK -> 55
        TYPE_BUILTIN_SPEAKER -> 20
        TYPE_BUILTIN_SPEAKER_SAFE -> 10
        else -> 0
    }
}

private val OUTPUT_SETTLE_MS = longArrayOf(350L, 1_200L, 2_500L)

/**
 * Opens the audio output picker, gating on `BLUETOOTH_CONNECT` on API 31+ (just like BitChord).
 *
 * Asked only on tap rather than at startup so the user sees the request in context; without it
 * Android masks paired Bluetooth names behind generic "Bluetooth" labels, so a refusal keeps
 * the picker closed instead of showing an unhelpful list.
 */
@Composable
fun rememberAudioOutputPicker(
    onGranted: () -> Unit = {},
    onOpen: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onGranted()
            onOpen()
        }
    }
    return {
        if (AudioOutputRouter.isBluetoothConnectGranted(context)) {
            onOpen()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ask.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            onOpen()
        }
    }
}

@Composable
fun rememberAudioOutputSnapshot(
    preferredDeviceId: Int?,
    phoneLabel: String,
    refreshKey: Int = 0,
): AudioOutputSnapshot {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var devices by remember(context, phoneLabel, refreshKey) {
        mutableStateOf(AudioOutputRouter.queryOutputs(context, phoneLabel))
    }

    DisposableEffect(context, phoneLabel, refreshKey, lifecycle) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mainHandler = Handler(Looper.getMainLooper())
        fun refresh() {
            devices = AudioOutputRouter.queryOutputs(context, phoneLabel)
        }
        fun refreshSoon() {
            refresh()
            OUTPUT_SETTLE_MS.forEach { delayMs -> mainHandler.postDelayed(::refresh, delayMs) }
        }
        refresh()

        val resumeObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycle.addObserver(resumeObserver)

        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshSoon()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshSoon()
        }
        runCatching { am?.registerAudioDeviceCallback(callback, mainHandler) }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) = refreshSoon()
        }
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(AudioManager.ACTION_HDMI_AUDIO_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        onDispose {
            lifecycle.removeObserver(resumeObserver)
            runCatching { am?.unregisterAudioDeviceCallback(callback) }
            runCatching { context.unregisterReceiver(receiver) }
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    val active = remember(devices, preferredDeviceId) {
        AudioOutputRouter.resolveActiveDevice(devices, preferredDeviceId)
    }
    return AudioOutputSnapshot(devices = devices, activeDevice = active)
}

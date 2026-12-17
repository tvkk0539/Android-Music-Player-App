package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

enum class BitPerfectStatus(val label: String) {
    BIT_PERFECT_LOCKED("Bit-Perfect USB Lock"),
    USB_HAL_RESAMPLED("USB Audio (OS Mixer)"),
    SYSTEM_OUTPUT("System Audio Path"),
    DISABLED_BY_USER("Bit-Perfect Disabled")
}

data class AudioOutputDeviceInfo(
    val id: Int,
    val name: String,
    val typeLabel: String,
    val isUsbDac: Boolean,
    val supportedSampleRates: List<Int>,
    val supportsBitPerfectApi: Boolean
)

data class SignalPathState(
    val sourceFormatLabel: String = "Idle",
    val decoderFormatLabel: String = "Media3 Lossless PCM",
    val audioTrackFormatLabel: String = "Standby",
    val outputDeviceName: String = "Device Speaker",
    val outputDeviceType: String = "Built-in",
    val isUsbDacConnected: Boolean = false,
    val androidBitPerfectSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
    val bitPerfectStatus: BitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
    val negotiatedSampleRateHz: Int = 0,
    val negotiatedBitDepth: Int = 0,
    val availableUsbSampleRates: List<Int> = emptyList(),
    val diagnosticNote: String = "Connect a USB DAC on Android 14+ for native bit-perfect mixer negotiation.",
    val replayGainDecision: ReplayGainDecision = ReplayGainDecision()
)

class UsbDacAudioController(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private val _signalPath = MutableStateFlow(SignalPathState())
    val signalPath: StateFlow<SignalPathState> = _signalPath.asStateFlow()

    private var activeUsbDevice: AudioDeviceInfo? = null
    private var lastBitPerfectPref: Boolean = true

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshOutputDevices()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshOutputDevices()
        }
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        refreshOutputDevices()
    }

    fun release() {
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        clearPreferredMixerAttributesIfNeeded()
        callbackExecutor.shutdown()
    }

    fun refreshOutputDevices() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val usbDevice = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        activeUsbDevice = usbDevice

        val primaryDevice = usbDevice
            ?: outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
            }
            ?: outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: outputs.firstOrNull()

        val deviceName = primaryDevice?.productName?.toString()?.ifBlank { null }
            ?: deviceTypeLabel(primaryDevice?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val typeLabel = deviceTypeLabel(primaryDevice?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val rates = primaryDevice?.sampleRates?.toList()?.sorted() ?: emptyList()

        val api34Supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val bitPerfectSupportedByDac = if (api34Supported && usbDevice != null) {
            hasBitPerfectMixerSupportApi34(usbDevice)
        } else {
            false
        }

        val status = when {
            usbDevice == null -> BitPerfectStatus.SYSTEM_OUTPUT
            !lastBitPerfectPref -> BitPerfectStatus.DISABLED_BY_USER
            bitPerfectSupportedByDac -> BitPerfectStatus.BIT_PERFECT_LOCKED
            else -> BitPerfectStatus.USB_HAL_RESAMPLED
        }

        val note = when {
            usbDevice != null && bitPerfectSupportedByDac && lastBitPerfectPref ->
                "USB DAC exposes Android 14+ MIXER_BEHAVIOR_BIT_PERFECT profiles. Mixing and OS DSP bypassed when format matches."
            usbDevice != null && !api34Supported ->
                "USB DAC detected on Android ${Build.VERSION.RELEASE}. Native OS bit-perfect mixer requires Android 14+ (API 34+)."
            usbDevice != null && !bitPerfectSupportedByDac ->
                "USB DAC detected, but device HAL did not advertise BIT_PERFECT mixer attributes; routing clean high-precision PCM via OS mixer."
            else ->
                if (api34Supported) {
                    "Android 14+ Bit-Perfect USB API ready. Attach a USB-C DAC to negotiate direct hardware rates."
                } else {
                    "Playing via Android high-precision PCM AudioTrack. Android 14+ required for OS bit-perfect USB mixer."
                }
        }

        _signalPath.update { current ->
            current.copy(
                outputDeviceName = deviceName,
                outputDeviceType = typeLabel,
                isUsbDacConnected = usbDevice != null,
                androidBitPerfectSupported = api34Supported,
                bitPerfectStatus = status,
                availableUsbSampleRates = rates,
                diagnosticNote = note
            )
        }
    }

    fun updateSourceAndDecoderTelemetry(
        sourceLabel: String,
        sampleRateHz: Int,
        bitDepth: Int,
        channels: Int,
        pcmEncoding: Int,
        bitPerfectPreference: Boolean
    ) {
        lastBitPerfectPref = bitPerfectPreference
        val channelLabel = if (channels == 1) "Mono" else "${channels}ch Stereo"
        val decoderLabel = buildString {
            append(encodingLabel(pcmEncoding, bitDepth))
            if (sampleRateHz > 0) {
                append(" · ")
                append(formatKhz(sampleRateHz))
            }
            append(" · ")
            append(channelLabel)
        }

        val negotiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            bitPerfectPreference &&
            activeUsbDevice != null &&
            sampleRateHz > 0
        ) {
            negotiateBitPerfectApi34(activeUsbDevice!!, sampleRateHz, pcmEncoding, channels)
        } else {
            if (!bitPerfectPreference) clearPreferredMixerAttributesIfNeeded()
            false
        }

        val status = when {
            activeUsbDevice == null -> BitPerfectStatus.SYSTEM_OUTPUT
            !bitPerfectPreference -> BitPerfectStatus.DISABLED_BY_USER
            negotiated -> BitPerfectStatus.BIT_PERFECT_LOCKED
            else -> BitPerfectStatus.USB_HAL_RESAMPLED
        }

        val audioTrackLabel = if (negotiated) {
            "Direct USB HAL · ${encodingLabel(pcmEncoding, bitDepth)} · ${formatKhz(sampleRateHz)}"
        } else if (sampleRateHz > 0) {
            "AudioTrack PCM · ${encodingLabel(pcmEncoding, bitDepth)} · ${formatKhz(sampleRateHz)}"
        } else {
            "AudioTrack Ready"
        }

        _signalPath.update { current ->
            current.copy(
                sourceFormatLabel = sourceLabel,
                decoderFormatLabel = decoderLabel,
                audioTrackFormatLabel = audioTrackLabel,
                bitPerfectStatus = status,
                negotiatedSampleRateHz = sampleRateHz,
                negotiatedBitDepth = if (bitDepth > 0) bitDepth else bitDepthFromEncoding(pcmEncoding)
            )
        }
    }

    fun updateReplayGainTelemetry(decision: ReplayGainDecision) {
        _signalPath.update { current ->
            if (current.replayGainDecision == decision) current else current.copy(replayGainDecision = decision)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun hasBitPerfectMixerSupportApi34(device: AudioDeviceInfo): Boolean {
        return runCatching {
            val attrs = audioManager.getSupportedMixerAttributes(device)
            attrs.any { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun negotiateBitPerfectApi34(
        device: AudioDeviceInfo,
        sampleRateHz: Int,
        pcmEncoding: Int,
        channels: Int
    ): Boolean {
        return runCatching {
            val supported = audioManager.getSupportedMixerAttributes(device)
            val bitPerfectAttrs = supported.filter {
                it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
            }
            if (bitPerfectAttrs.isEmpty()) return false

            val desiredMask = if (channels == 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }

            // Try exact encoding + sample rate match first, then sample rate match with highest PCM bit depth
            val matched = bitPerfectAttrs.firstOrNull { attr ->
                attr.format.sampleRate == sampleRateHz &&
                    attr.format.encoding == pcmEncoding &&
                    attr.format.channelMask == desiredMask
            } ?: bitPerfectAttrs.firstOrNull { attr ->
                attr.format.sampleRate == sampleRateHz &&
                    attr.format.channelMask == desiredMask
            } ?: return false

            val mediaAttr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            audioManager.setPreferredMixerAttributes(mediaAttr, device, matched)
        }.onFailure {
            Log.w("UsbDacAudioController", "Bit-perfect mixer negotiation failed: ${it.message}")
        }.getOrDefault(false)
    }

    private fun clearPreferredMixerAttributesIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val device = activeUsbDevice ?: return
            runCatching {
                val mediaAttr = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                audioManager.clearPreferredMixerAttributes(mediaAttr, device)
            }
        }
    }

    private fun deviceTypeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB DAC"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C DAC Headset"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Audio"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "3.5mm Headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "LE Audio"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI Audio"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Internal Speaker"
        else -> "Audio Output"
    }

    private fun encodingLabel(pcmEncoding: Int, fallbackBitDepth: Int): String = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> "32-bit Float PCM"
        AudioFormat.ENCODING_PCM_32BIT -> "32-bit PCM"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit PCM"
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit PCM"
        else -> if (fallbackBitDepth > 0) "${fallbackBitDepth}-bit PCM" else "Lossless PCM"
    }

    private fun bitDepthFromEncoding(pcmEncoding: Int): Int = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 32
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_16BIT -> 16
        else -> 16
    }

    private fun formatKhz(sampleRateHz: Int): String {
        return if (sampleRateHz % 1000 == 0) {
            "${sampleRateHz / 1000} kHz"
        } else {
            String.format("%.1f kHz", sampleRateHz / 1000.0)
        }
    }
}

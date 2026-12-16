package app.tiviate.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build

/** Probe on stream configuration only, never on the per-buffer path. */
internal fun supportsPcm51(context: Context, rate: Int): Boolean {
    val audio = context.getSystemService(AudioManager::class.java) ?: return false
    return try {
        val targets = if (Build.VERSION.SDK_INT >= 33) {
            val movie = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
            audio.getAudioDevicesForAttributes(movie)
        } else {
            // Older versions expose connected devices only. Avoid guessing with headphones attached.
            val devices = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            if (devices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    (Build.VERSION.SDK_INT >= 26 && it.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
                    (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }) return false
            devices.filter { it.type == AudioDeviceInfo.TYPE_HDMI ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_HDMI_EARC) }
        }
        targets.isNotEmpty() && targets.all { it.advertisesPcm51(rate) } &&
            AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_5POINT1, AudioFormat.ENCODING_PCM_16BIT) > 0
    } catch (_: RuntimeException) {
        // Some TV firmwares fail to report audio profiles. Keep stereo usable.
        false
    }
}

private fun AudioDeviceInfo.advertisesPcm51(rate: Int): Boolean {
    if (Build.VERSION.SDK_INT >= 31) {
        return audioProfiles.any { profile ->
            profile.format == AudioFormat.ENCODING_PCM_16BIT &&
                AudioFormat.CHANNEL_OUT_5POINT1 in profile.channelMasks &&
                (profile.sampleRates.isEmpty() || rate in profile.sampleRates)
        }
    }
    return AudioFormat.ENCODING_PCM_16BIT in encodings &&
        AudioFormat.CHANNEL_OUT_5POINT1 in channelMasks && (sampleRates.isEmpty() || rate in sampleRates)
}

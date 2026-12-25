package app.tiviate.data

import app.tiviate.data.db.ChannelEntity
import java.security.MessageDigest

/** Parental control: a 4-digit PIN that locks chosen channels, groups and the settings. */
object Parental {
    const val PIN_LENGTH = 4

    /** What is stored instead of the PIN itself. */
    fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("tiviate-pin:$pin".toByteArray()).joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it) }

    fun matches(settings: AppSettings, pin: String): Boolean = settings.pinHash != null && settings.pinHash == hash(pin)

    /** The recovery word as stored; case and spaces around it don't matter. */
    fun recoveryHash(word: String): String =
        MessageDigest.getInstance("SHA-256").digest("tiviate-recovery:${word.trim().lowercase()}".toByteArray()).joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it) }

    /** "Forgot PIN?": the word set in Settings → Parental control. */
    fun recovers(settings: AppSettings, word: String): Boolean = settings.pinRecoveryHash != null && word.isNotBlank() && settings.pinRecoveryHash == recoveryHash(word)

    /** Wrong PINs in a row are counted for every PIN pad in the app. */
    val guard = PinGuard()

    fun channelKey(channel: ChannelEntity) = "${channel.playlistId}:${channel.stableKey}"
    fun groupKey(playlistId: Long, group: String) = "$playlistId|$group"

    /** A Movies & Series group (Reddit, WillingObscurity); "pid#…" never equals a channel group's "pid|…". */
    fun libraryGroupKey(playlistId: Long, series: Boolean, group: String?) = "$playlistId#${if (series) "series" else "movies"}|${group.orEmpty()}"

    /** A film or series of a locked group (and a PIN is set): its details and playing ask for the PIN. */
    /** D#177: a PIN is set, an age limit chosen, and [rating] (TMDB's) allows only that age or older. */
    fun ageLocked(settings: AppSettings, rating: String?): Boolean {
        if (settings.pinHash == null || settings.pinAgeLimit <= 0) return false
        val age = app.tiviate.core.meta.Certification.age(rating) ?: return false
        return age >= settings.pinAgeLimit
    }

    fun libraryLocked(settings: AppSettings, playlistId: Long, series: Boolean, group: String?): Boolean =
        settings.pinHash != null && (libraryGroupKey(playlistId, series, group) in settings.lockedGroups || playlistLocked(settings, playlistId))

    /** A user's wish: the whole playlist locked (Settings → Playlists), and a PIN set. */
    fun playlistLocked(settings: AppSettings, playlistId: Long): Boolean = settings.pinHash != null && playlistId.toString() in settings.lockedPlaylists

    /** The channel, its group or its playlist is locked (and a PIN is set). */
    fun locked(settings: AppSettings, channel: ChannelEntity): Boolean {
        if (settings.pinHash == null) return false
        return playlistLocked(settings, channel.playlistId) || channelKey(channel) in settings.lockedChannels ||
            (channel.groupName != null && groupKey(channel.playlistId, channel.groupName) in settings.lockedGroups)
    }
}

/** After [MAX_TRIES] wrong PINs in a row the PIN pad waits [PAUSE_MS] before it takes digits again. */
class PinGuard(private val clock: () -> Long = System::currentTimeMillis) {
    private var failures = 0
    private var blockedUntil = 0L

    /** How long the pad still has to wait; 0 = it takes digits. */
    fun waitMs(): Long = (blockedUntil - clock()).coerceAtLeast(0)

    fun onResult(ok: Boolean) {
        if (ok) { failures = 0; return }
        if (++failures >= MAX_TRIES) { failures = 0; blockedUntil = clock() + PAUSE_MS }
    }

    companion object {
        const val MAX_TRIES = 5
        const val PAUSE_MS = 60_000L
    }
}

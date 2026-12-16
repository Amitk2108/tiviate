# Stereo to 5.1 in the internal player

Turn on **Settings → Playback → Picture and sound → Upmix stereo to 5.1**.
In Dutch, use **Instellingen → Afspelen → Beeld en geluid → Stereo naar 5.1 upmixen**.
The switch defaults to off. Switching it rebuilds the player and may briefly interrupt playback.

Use an output that accepts 5.1 linear PCM, typically HDMI to a receiver or a compatible eARC chain. The feature does not encode Dolby Digital. Direct Dolby/DTS passthrough skips processing. For a Dolby stereo stream, try disabling audio passthrough so the player decodes it first. Tunneling resumes according to your saved preference when you turn upmix off.

The processor handles decoded two-channel PCM16. It derives centre and low-pass bass from the common signal. Rear left and rear right play copies of the left and right inputs respectively, both delayed by 15 ms at half gain. This cannot recover an original discrete surround mix. Mono and multichannel PCM skip processing. The stream badge describes the source.

Android 13 and later report the media route. Earlier releases use connected HDMI devices as a heuristic. Device reports can be incomplete. The player checks at audio configuration time. After changing outputs, retune or toggle the setting to recheck. If you hear silence or distortion, turn upmix off.

## Verification

With JDK 17 and Android SDK 36 run `./gradlew :app:testDebugUnitTest :app:assembleDebug`.
The debug package shares its application ID with upstream. Use a test device or emulator if you have a differently signed installation.

1. With receiver processing disabled, play a stereo AAC channel. Compare the receiver input before and after toggling the switch. Expect two channels then six PCM channels on supported outputs.
2. Check dialogue, stereo ambience, sync, channel changes, seeking and app restart. Verify the setting persists.
3. Switch to a native 5.1 channel. Confirm the original channels remain in place. Test Dolby passthrough separately.
4. Retune on a stereo-only output. Confirm sound remains audible. Disable upmix and verify the original playback behaviour returns.

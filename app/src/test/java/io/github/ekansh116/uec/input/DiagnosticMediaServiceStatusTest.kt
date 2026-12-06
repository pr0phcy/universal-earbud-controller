package io.github.ekansh116.uec.input

import android.media.session.PlaybackState
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticMediaServiceStatusTest {

    @Test
    fun `captureRunning is true only when service, session, activation, and callback are all true`() {
        val full = MediaProbeStatus(
            serviceRunning = true,
            sessionCreated = true,
            sessionActive = true,
            callbackRegistered = true,
        )
        assertTrue(full.captureRunning)

        assertFalse(full.copy(serviceRunning = false).captureRunning)
        assertFalse(full.copy(sessionCreated = false).captureRunning)
        assertFalse(full.copy(sessionActive = false).captureRunning)
        assertFalse(full.copy(callbackRegistered = false).captureRunning)
    }

    @Test
    fun `audio compatibility modes expose independent focus and silent track flags`() {
        assertFalse(AudioCompatibilityMode.OFF.usesAudioFocus)
        assertFalse(AudioCompatibilityMode.OFF.usesSilentTrack)

        assertTrue(AudioCompatibilityMode.AUDIO_FOCUS_ONLY.usesAudioFocus)
        assertFalse(AudioCompatibilityMode.AUDIO_FOCUS_ONLY.usesSilentTrack)

        assertFalse(AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY.usesAudioFocus)
        assertTrue(AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY.usesSilentTrack)

        assertTrue(AudioCompatibilityMode.COMBINED.usesAudioFocus)
        assertTrue(AudioCompatibilityMode.COMBINED.usesSilentTrack)
        assertEquals(4, AudioCompatibilityMode.entries.size)
    }

    @Test
    fun `parseServiceCommand accepts known actions and rejects null or unknown actions safely`() {
        assertEquals(
            DiagnosticMediaService.ServiceCommand.Start(AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY),
            DiagnosticMediaService.parseServiceCommand(
                action = DiagnosticMediaService.ACTION_START,
                compatibilityModeExtra = AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY.name,
                currentMode = AudioCompatibilityMode.OFF,
            ),
        )
        assertEquals(
            DiagnosticMediaService.ServiceCommand.Start(AudioCompatibilityMode.COMBINED),
            DiagnosticMediaService.parseServiceCommand(
                action = DiagnosticMediaService.ACTION_START,
                compatibilityModeExtra = "UNKNOWN_MODE",
                currentMode = AudioCompatibilityMode.COMBINED,
            ),
        )
        assertEquals(
            DiagnosticMediaService.ServiceCommand.Stop,
            DiagnosticMediaService.parseServiceCommand(
                action = DiagnosticMediaService.ACTION_STOP,
                compatibilityModeExtra = null,
                currentMode = AudioCompatibilityMode.OFF,
            ),
        )
        assertEquals(
            DiagnosticMediaService.ServiceCommand.SetCompatibilityMode(AudioCompatibilityMode.COMBINED),
            DiagnosticMediaService.parseServiceCommand(
                action = DiagnosticMediaService.ACTION_SET_COMPATIBILITY_MODE,
                compatibilityModeExtra = AudioCompatibilityMode.COMBINED.name,
                currentMode = AudioCompatibilityMode.OFF,
            ),
        )

        val invalidMode = DiagnosticMediaService.parseServiceCommand(
            action = DiagnosticMediaService.ACTION_SET_COMPATIBILITY_MODE,
            compatibilityModeExtra = "SPOOFED_MODE",
            currentMode = AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY,
        )
        assertTrue(invalidMode is DiagnosticMediaService.ServiceCommand.Reject)

        val nullAction = DiagnosticMediaService.parseServiceCommand(
            action = null,
            compatibilityModeExtra = null,
            currentMode = AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY,
        )
        assertTrue(nullAction is DiagnosticMediaService.ServiceCommand.Reject)

        val directMediaButton = DiagnosticMediaService.parseServiceCommand(
            action = "android.intent.action.MEDIA_BUTTON",
            compatibilityModeExtra = null,
            currentMode = AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY,
        )
        assertTrue(directMediaButton is DiagnosticMediaService.ServiceCommand.Reject)

        val arbitraryAction = DiagnosticMediaService.parseServiceCommand(
            action = "io.github.ekansh116.uec.UNKNOWN_ACTION",
            compatibilityModeExtra = null,
            currentMode = AudioCompatibilityMode.OFF,
        )
        assertTrue(arbitraryAction is DiagnosticMediaService.ServiceCommand.Reject)

        assertFalse(DiagnosticMediaButtonReceiver.ALLOWS_UNAUTHENTICATED_FORWARDING)
    }

    @Test
    fun `resolvePlaybackStateForMediaKey skips redundant Binder updates when already in target state`() {
        assertNull(
            DiagnosticMediaService.resolvePlaybackStateForMediaKey(
                currentState = PlaybackState.STATE_PLAYING,
                keyAction = KeyEvent.ACTION_UP,
                keyCode = KeyEvent.KEYCODE_MEDIA_PLAY,
                keepPlayingPinned = true,
            )
        )
        assertEquals(
            PlaybackState.STATE_PLAYING,
            DiagnosticMediaService.resolvePlaybackStateForMediaKey(
                currentState = PlaybackState.STATE_PAUSED,
                keyAction = KeyEvent.ACTION_UP,
                keyCode = KeyEvent.KEYCODE_MEDIA_PLAY,
                keepPlayingPinned = false,
            ),
        )
        assertNull(
            DiagnosticMediaService.resolvePlaybackStateForMediaKey(
                currentState = PlaybackState.STATE_PLAYING,
                keyAction = KeyEvent.ACTION_UP,
                keyCode = KeyEvent.KEYCODE_MEDIA_PAUSE,
                keepPlayingPinned = true,
            )
        )
        assertEquals(
            PlaybackState.STATE_PAUSED,
            DiagnosticMediaService.resolvePlaybackStateForMediaKey(
                currentState = PlaybackState.STATE_PLAYING,
                keyAction = KeyEvent.ACTION_UP,
                keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                keepPlayingPinned = false,
            ),
        )
    }
}

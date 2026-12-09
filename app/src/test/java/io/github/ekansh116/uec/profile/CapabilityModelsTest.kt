package io.github.ekansh116.uec.profile

import android.view.KeyEvent
import io.github.ekansh116.uec.action.AccessibilityActionExecutor
import io.github.ekansh116.uec.action.AccessibilityActionHost
import io.github.ekansh116.uec.action.ActionExecutionResult
import io.github.ekansh116.uec.action.Direction
import io.github.ekansh116.uec.action.ExecutionMethod
import io.github.ekansh116.uec.action.SwipeConfig
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.mapping.GestureMappingEngine
import io.github.ekansh116.uec.mapping.InputNormalizer
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.MappingConfiguration
import io.github.ekansh116.uec.mapping.MappingRepository
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityModelsTest {

    @Test
    fun `capability model distinguishes Detected, Configured, and Unknown independently of device metadata`() {
        val config = MappingConfiguration(
            isEnabled = true,
            mappings = mapOf(
                NormalizedTrigger.NEXT to MappedActionType.SCROLL_DOWN,
                NormalizedTrigger.PREVIOUS to MappedActionType.NONE,
                NormalizedTrigger.PLAY_PAUSE to MappedActionType.SWIPE_LEFT,
                NormalizedTrigger.PLAY_OR_PAUSE to MappedActionType.NONE,
            ),
        )
        // Only NEXT and PREVIOUS were actually observed from hardware input;
        // PLAY_PAUSE is configured by user but not yet verified; PLAY_OR_PAUSE is neither.
        val capabilities = DeviceCapabilities.empty()
            .withObservedInput(NormalizedTrigger.NEXT, KeyEvent.KEYCODE_MEDIA_NEXT, observedAtMs = 1_000L)
            .withObservedInput(NormalizedTrigger.PREVIOUS, KeyEvent.KEYCODE_MEDIA_PREVIOUS, observedAtMs = 2_000L)

        val statuses = capabilities.resolveStatuses(config).associateBy { it.trigger }

        val next = statuses.getValue(NormalizedTrigger.NEXT)
        assertTrue(next.isDetected)
        assertFalse(next.isUnknown)
        assertTrue(next.isConfigured)
        assertEquals(CapabilityClassification.DETECTED, next.classification)

        val previous = statuses.getValue(NormalizedTrigger.PREVIOUS)
        assertTrue(previous.isDetected)
        assertFalse(previous.isConfigured)
        assertEquals(CapabilityClassification.DETECTED, previous.classification)

        val playPause = statuses.getValue(NormalizedTrigger.PLAY_PAUSE)
        assertFalse(playPause.isDetected)
        assertTrue(playPause.isUnknown)
        assertTrue(playPause.isConfigured)
        assertEquals(CapabilityClassification.CONFIGURED, playPause.classification)

        val playOrPause = statuses.getValue(NormalizedTrigger.PLAY_OR_PAUSE)
        assertFalse(playOrPause.isDetected)
        assertTrue(playOrPause.isUnknown)
        assertFalse(playOrPause.isConfigured)
        assertEquals(CapabilityClassification.UNKNOWN, playOrPause.classification)
    }

    @Test
    fun `real accepted inputs record Detected capabilities on active profile while dropped events do not`() {
        var nowMs = 10_000L
        val logRepo = EventLogRepository(wallClock = { nowMs }, monotonicClock = { nowMs })
        val executor = AccessibilityActionExecutor(logRepository = logRepo, clock = { nowMs })
        executor.attachHost(object : AccessibilityActionHost {
            override fun performSemanticScroll(direction: Direction) =
                ActionExecutionResult.Completed(ExecutionMethod.SEMANTIC_NODE, direction.name)
            override fun dispatchSwipe(
                fingerDirection: Direction,
                config: SwipeConfig,
                onDone: (ActionExecutionResult) -> Unit,
            ) = onDone(ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, fingerDirection.name))
            override fun dispatchTap(
                xFraction: Float,
                yFraction: Float,
                durationMs: Long,
                onDone: (ActionExecutionResult) -> Unit,
            ) = Unit
            override fun performGlobalNavigation(globalActionId: Int, label: String) =
                ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        })

        val mappingRepo = MappingRepository()
        val profileRepo = DeviceProfileRepository(
            storage = InMemoryDeviceProfileStorage(),
            mappingRepository = mappingRepo,
            clockMs = { nowMs },
        )
        val profile = profileRepo.createProfile(
            displayName = "Test Earbuds",
            deviceIdentity = DeviceIdentityResolver.fromComponents("AA:BB:CC:DD:EE:FF", "Test Earbuds").toReference(),
            activateImmediately = true,
        )
        // New device profile starts with Unknown capabilities across all triggers.
        assertEquals(0, profileRepo.currentState().activeCapabilities.detectedCount())

        val engine = GestureMappingEngine(
            inputNormalizer = InputNormalizer(debounceWindowMs = 120L, monotonicClock = { nowMs }),
            mappingRepository = mappingRepo,
            actionExecutor = executor,
            logRepository = logRepo,
            activeMappingProvider = profileRepo::currentActiveMappingSnapshot,
            onTriggerObserved = { profileId, trigger, keyCode ->
                profileRepo.recordObservedInput(trigger = trigger, rawKeyCode = keyCode, profileId = profileId)
            },
        )

        // Ignored ACTION_UP / repeat / unmapped keycodes must NOT record Detected capabilities.
        engine.onMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_UP, repeatCount = 0)
        engine.onMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, repeatCount = 1)
        engine.onMediaKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, repeatCount = 0)
        assertEquals(0, profileRepo.currentState().activeCapabilities.detectedCount())

        // Even an unmapped trigger (PLAY_PAUSE -> NONE) becomes Detected when real hardware input arrives.
        assertFalse(engine.onMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN))
        nowMs += 200L
        assertTrue(engine.onMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN))

        val caps = profileRepo.currentState().capabilitiesFor(profile.id)
        assertEquals(ObservedSupportState.DETECTED, caps.recordFor(NormalizedTrigger.PLAY_PAUSE).supportState)
        assertEquals(setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), caps.recordFor(NormalizedTrigger.PLAY_PAUSE).observedKeyCodes)
        assertEquals(ObservedSupportState.DETECTED, caps.recordFor(NormalizedTrigger.NEXT).supportState)
        assertEquals(ObservedSupportState.UNKNOWN, caps.recordFor(NormalizedTrigger.PREVIOUS).supportState)
        assertEquals(ObservedSupportState.UNKNOWN, caps.recordFor(NormalizedTrigger.PLAY_OR_PAUSE).supportState)

        // Resetting or editing mappings does not clear observed capabilities.
        profileRepo.setProfileMapping(profile.id, NormalizedTrigger.NEXT, MappedActionType.NONE)
        assertEquals(
            ObservedSupportState.DETECTED,
            profileRepo.currentState().capabilitiesFor(profile.id).recordFor(NormalizedTrigger.NEXT).supportState,
        )
    }
}

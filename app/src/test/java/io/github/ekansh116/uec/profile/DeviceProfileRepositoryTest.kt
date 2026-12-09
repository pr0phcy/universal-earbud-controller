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
import io.github.ekansh116.uec.mapping.MappingPrefsSchema
import io.github.ekansh116.uec.mapping.MappingRepository
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DeviceProfileRepositoryTest {

    private class RecordingActionHost : AccessibilityActionHost {
        val swipes = mutableListOf<Direction>()
        val globals = mutableListOf<String>()

        override fun performSemanticScroll(direction: Direction) =
            ActionExecutionResult.Completed(ExecutionMethod.SEMANTIC_NODE, direction.name)

        override fun dispatchSwipe(
            fingerDirection: Direction,
            config: SwipeConfig,
            onDone: (ActionExecutionResult) -> Unit,
        ) {
            swipes += fingerDirection
            onDone(ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, fingerDirection.name))
        }

        override fun dispatchTap(
            xFraction: Float,
            yFraction: Float,
            durationMs: Long,
            onDone: (ActionExecutionResult) -> Unit,
        ) = Unit

        override fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult {
            globals += label
            return ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        }
    }

    @Test
    fun `profile creation and JSON persistence survive repository restart`() {
        var nowMs = 1_000L
        val profileStore = InMemoryKeyValueStore()
        val storage = PersistedDeviceProfileStorage(profileStore = profileStore)

        val repo1 = DeviceProfileRepository(storage = storage, clockMs = { nowMs })
        val identity = DeviceIdentityResolver.fromComponents(
            rawAddress = "AA:BB:CC:DD:EE:01",
            rawDisplayName = "Sony \"XM5\"\nBuds",
            transportType = DeviceTransportType.CLASSIC_A2DP,
        ).toReference()

        nowMs = 2_000L
        val created = repo1.createProfile(
            displayName = "Work XM5",
            deviceIdentity = identity,
            copyMappingsFromProfileId = DeviceProfile.DEFAULT_PROFILE_ID,
            notes = "Line1\nLine2",
            autoActivateOnConnect = true,
            activateImmediately = true,
        )
        assertEquals(ProfileOrigin.DEVICE_BOUND, created.metadata.origin)
        nowMs = 3_000L
        repo1.setProfileMapping(created.id, NormalizedTrigger.NEXT, MappedActionType.SWIPE_RIGHT)
        repo1.setProfileMapping(created.id, NormalizedTrigger.PLAY_PAUSE, MappedActionType.GLOBAL_BACK)
        repo1.recordObservedInput(NormalizedTrigger.NEXT, KeyEvent.KEYCODE_MEDIA_NEXT, created.id)

        // Recreate storage and repository from the persisted JSON string.
        val repo2 = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore = profileStore),
            clockMs = { 4_000L },
        )
        val restoredState = repo2.currentState()
        val restoredProfile = restoredState.profiles.first { it.id == created.id }

        assertEquals(created.id, restoredState.activeProfile.id)
        assertEquals("Work XM5", restoredProfile.displayName)
        assertEquals(identity.stableKey, restoredProfile.deviceIdentity?.stableKey)
        assertEquals("Sony \"XM5\"\nBuds", restoredProfile.deviceIdentity?.lastKnownDeviceName)
        assertEquals("Line1\nLine2", restoredProfile.metadata.notes)
        assertEquals(2_000L, restoredProfile.createdAtMs)
        assertEquals(3_000L, restoredProfile.updatedAtMs)
        assertEquals(MappedActionType.SWIPE_RIGHT, restoredProfile.mappingConfig.actionFor(NormalizedTrigger.NEXT))
        assertEquals(MappedActionType.GLOBAL_BACK, restoredProfile.mappingConfig.actionFor(NormalizedTrigger.PLAY_PAUSE))
        assertEquals(
            ObservedSupportState.DETECTED,
            restoredState.capabilitiesFor(created.id).recordFor(NormalizedTrigger.NEXT).supportState,
        )
    }

    @Test
    fun `profile updates, duplication, and deletion preserve unrelated profiles and protect default fallback`() {
        var nowMs = 10_000L
        val profileStore = InMemoryKeyValueStore()
        val repo = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore),
            clockMs = { nowMs },
        )

        val earbudsA = repo.createProfile(
            displayName = "Buds A",
            deviceIdentity = DeviceIdentityResolver.fromComponents("11:22:33:44:55:AA", "Buds A").toReference(),
            notes = "Original note",
        )
        repo.setProfileMapping(earbudsA.id, NormalizedTrigger.NEXT, MappedActionType.SWIPE_LEFT)
        repo.recordObservedInput(NormalizedTrigger.NEXT, KeyEvent.KEYCODE_MEDIA_NEXT, earbudsA.id)

        nowMs = 11_000L
        val updatedA = repo.updateProfile(
            profileId = earbudsA.id,
            displayName = "Buds A Pro",
            notes = "Updated note",
            autoActivateOnConnect = false,
        )!!
        assertEquals("Buds A Pro", updatedA.displayName)
        assertEquals("Updated note", updatedA.metadata.notes)
        assertFalse(updatedA.metadata.autoActivateOnConnect)
        assertEquals(10_000L, updatedA.createdAtMs)
        assertEquals(11_000L, updatedA.updatedAtMs)
        assertEquals(MappedActionType.SWIPE_LEFT, updatedA.mappingConfig.actionFor(NormalizedTrigger.NEXT))

        nowMs = 12_000L
        val duplicated = repo.duplicateProfile(
            sourceProfileId = earbudsA.id,
            newDisplayName = "Buds A Copy",
            activateImmediately = true,
        )!!
        assertNotEquals(earbudsA.id, duplicated.id)
        assertEquals("Buds A Copy", duplicated.displayName)
        assertNull(duplicated.deviceIdentity)
        assertEquals(MappedActionType.SWIPE_LEFT, duplicated.mappingConfig.actionFor(NormalizedTrigger.NEXT))
        // Duplicated profile must start with unverified capabilities rather than assuming hardware support.
        assertEquals(0, repo.currentState().capabilitiesFor(duplicated.id).detectedCount())

        // Default fallback profile cannot be deleted.
        assertFalse(repo.deleteProfile(DeviceProfile.DEFAULT_PROFILE_ID))

        // Deleting the currently active duplicated profile falls back to Default without altering Buds A.
        assertTrue(repo.deleteProfile(duplicated.id))
        val afterDelete = repo.currentState()
        assertEquals(DeviceProfile.DEFAULT_PROFILE_ID, afterDelete.activeProfile.id)
        assertFalse(afterDelete.profiles.any { it.id == duplicated.id })
        assertTrue(afterDelete.profiles.any { it.id == earbudsA.id })
        assertEquals(
            MappedActionType.SWIPE_LEFT,
            afterDelete.profiles.first { it.id == earbudsA.id }.mappingConfig.actionFor(NormalizedTrigger.NEXT),
        )
        assertEquals(
            ObservedSupportState.DETECTED,
            afterDelete.capabilitiesFor(earbudsA.id).recordFor(NormalizedTrigger.NEXT).supportState,
        )
    }

    @Test
    fun `device identity matching handles renames, distinguishes same-named devices, and falls back safely`() {
        val repo = DeviceProfileRepository(storage = InMemoryDeviceProfileStorage())

        val budsOne = repo.createProfile(
            displayName = "Personal Galaxy Buds",
            deviceIdentity = DeviceIdentityResolver.fromComponents("AA:00:00:00:00:01", "Galaxy Buds").toReference(),
        )
        val budsTwo = repo.createProfile(
            displayName = "Work Galaxy Buds",
            deviceIdentity = DeviceIdentityResolver.fromComponents("AA:00:00:00:00:02", "Galaxy Buds").toReference(),
        )

        // Renamed device with same hardware address still matches budsOne.
        val renamedConnectedOne = DeviceIdentityResolver.fromComponents(
            rawAddress = "AA:00:00:00:00:01",
            rawDisplayName = "Renamed Buds",
        )
        val matchOne = DeviceProfileMatcher.findBestMatch(repo.currentState().profiles, renamedConnectedOne)
        assertEquals(budsOne.id, matchOne.profile?.id)
        assertEquals(MatchKind.STABLE_HARDWARE_ID, matchOne.matchKind)

        // Distinct hardware address with identical name matches budsTwo, never budsOne.
        val connectedTwo = DeviceIdentityResolver.fromComponents(
            rawAddress = "AA:00:00:00:00:02",
            rawDisplayName = "Galaxy Buds",
        )
        val matchTwo = DeviceProfileMatcher.findBestMatch(repo.currentState().profiles, connectedTwo)
        assertEquals(budsTwo.id, matchTwo.profile?.id)

        // Unknown hardware address sharing the same display name must NOT collide with either profile.
        val unknownThirdSameName = DeviceIdentityResolver.fromComponents(
            rawAddress = "AA:00:00:00:00:99",
            rawDisplayName = "Galaxy Buds",
        )
        val matchThird = DeviceProfileMatcher.findBestMatch(repo.currentState().profiles, unknownThirdSameName)
        assertNull(matchThird.profile)

        // Degraded runtime identity (no address) with ambiguous name must report ambiguous & not guess.
        val degradedAmbiguous = DeviceIdentityResolver.fromComponents(
            rawAddress = null,
            rawDisplayName = "Galaxy Buds",
        )
        val ambiguousMatch = DeviceProfileMatcher.findBestMatch(repo.currentState().profiles, degradedAmbiguous)
        assertNull(ambiguousMatch.profile)
        assertTrue(ambiguousMatch.isAmbiguous)

        // Degraded runtime identity with unique name matches safely by fallback.
        val uniqueProfile = repo.createProfile(
            displayName = "Unique Buds",
            deviceIdentity = DeviceIdentityResolver.fromComponents("AA:00:00:00:00:03", "Pixel Buds A").toReference(),
        )
        val degradedUnique = DeviceIdentityResolver.fromComponents(rawAddress = null, rawDisplayName = "Pixel Buds A")
        val uniqueMatch = DeviceProfileMatcher.findBestMatch(repo.currentState().profiles, degradedUnique)
        assertEquals(uniqueProfile.id, uniqueMatch.profile?.id)
        assertEquals(MatchKind.NAME_FALLBACK, uniqueMatch.matchKind)
    }

    @Test
    fun `unknown device and unavailable identity fall back to default profile cleanly`() {
        val mappingRepo = MappingRepository()
        val repo = DeviceProfileRepository(
            storage = InMemoryDeviceProfileStorage(),
            mappingRepository = mappingRepo,
        )
        val known = repo.createProfile(
            displayName = "Known Buds",
            deviceIdentity = DeviceIdentityResolver.fromComponents("10:20:30:40:50:60", "Known Buds").toReference(),
        )
        repo.setProfileMapping(known.id, NormalizedTrigger.NEXT, MappedActionType.GLOBAL_BACK)

        // Unknown device connects -> switches to Default Fallback and exposes unmatched device.
        val unknownDevice = DeviceIdentityResolver.fromComponents("99:88:77:66:55:44", "Stranger Buds")
        repo.onConnectedDevicesChanged(listOf(unknownDevice))

        val unknownState = repo.currentState()
        assertEquals(DeviceProfile.DEFAULT_PROFILE_ID, unknownState.activeProfile.id)
        assertEquals(ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK, unknownState.selectionReason)
        assertEquals("Stranger Buds", unknownState.unmatchedConnectedDevice?.displayName)
        assertEquals(MappedActionType.SCROLL_DOWN, mappingRepo.currentSnapshot().actionFor(NormalizedTrigger.NEXT))

        // Unavailable identity (both name & address missing) -> still safely uses Default Fallback.
        repo.onConnectedDevicesChanged(listOf(DeviceIdentity.UNAVAILABLE))
        val unavailableState = repo.currentState()
        assertEquals(DeviceProfile.DEFAULT_PROFILE_ID, unavailableState.activeProfile.id)
        assertEquals(ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK, unavailableState.selectionReason)
        assertNotNull(unavailableState.unmatchedConnectedDevice)

        // Disconnecting resets reason to DEFAULT_FALLBACK with no unmatched device.
        repo.onConnectedDevicesChanged(emptyList())
        assertEquals(ProfileSelectionReason.DEFAULT_FALLBACK, repo.currentState().selectionReason)
        assertNull(repo.currentState().unmatchedConnectedDevice)
    }

    @Test
    fun `profile selection persists offline and isolates mapped actions per connected device`() {
        var nowMs = 1_000L
        val logRepo = EventLogRepository(wallClock = { nowMs }, monotonicClock = { nowMs })
        val executor = AccessibilityActionExecutor(logRepository = logRepo, clock = { nowMs })
        val host = RecordingActionHost()
        executor.attachHost(host)

        val profileStore = InMemoryKeyValueStore()
        val mappingRepo = MappingRepository()
        val repo = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore),
            mappingRepository = mappingRepo,
            clockMs = { nowMs },
        )

        val devA = DeviceIdentityResolver.fromComponents("AA:11:11:11:11:11", "Earbuds A")
        val devB = DeviceIdentityResolver.fromComponents("BB:22:22:22:22:22", "Earbuds B")

        val profileA = repo.createProfile("Profile A", devA.toReference())
        repo.setProfileMapping(profileA.id, NormalizedTrigger.NEXT, MappedActionType.SWIPE_LEFT)

        val profileB = repo.createProfile("Profile B", devB.toReference())
        repo.setProfileMapping(profileB.id, NormalizedTrigger.NEXT, MappedActionType.GLOBAL_BACK)

        // Manual offline selection survives empty initial monitor refresh and restart.
        assertTrue(repo.selectProfile(profileB.id))
        repo.onConnectedDevicesChanged(emptyList())
        assertEquals(profileB.id, repo.currentState().activeProfile.id)

        val restarted = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore),
            mappingRepository = mappingRepo,
            clockMs = { nowMs },
        )
        assertEquals(profileB.id, restarted.currentState().activeProfile.id)

        val engine = GestureMappingEngine(
            inputNormalizer = InputNormalizer(debounceWindowMs = 0L, monotonicClock = { nowMs }),
            mappingRepository = mappingRepo,
            actionExecutor = executor,
            logRepository = logRepo,
            activeMappingProvider = restarted::currentActiveMappingSnapshot,
        )
        // Also verify default GestureMappingEngine (reading MappingRepository directly) stays synced.
        val legacyEngine = GestureMappingEngine(
            inputNormalizer = InputNormalizer(debounceWindowMs = 0L, monotonicClock = { nowMs }),
            mappingRepository = mappingRepo,
            actionExecutor = executor,
            logRepository = logRepo,
        )

        // Connecting Device A routes NEXT to SWIPE_LEFT.
        restarted.onConnectedDevicesChanged(listOf(devA))
        assertEquals(profileA.id, restarted.currentState().activeProfile.id)
        assertTrue(engine.onMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN))
        assertEquals(listOf(Direction.LEFT), host.swipes)
        assertTrue(host.globals.isEmpty())

        // Connecting Device B routes NEXT to GLOBAL_BACK without mutating Profile A.
        restarted.onConnectedDevicesChanged(listOf(devB))
        assertEquals(profileB.id, restarted.currentState().activeProfile.id)
        assertTrue(legacyEngine.onMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN))
        assertEquals(listOf("Back"), host.globals)
        assertEquals(
            MappedActionType.SWIPE_LEFT,
            restarted.currentState().profiles.first { it.id == profileA.id }.mappingConfig.actionFor(NormalizedTrigger.NEXT),
        )
    }

    @Test
    fun `migrates legacy mapping preferences into default fallback profile and recovers from corrupt JSON`() {
        val legacyStore = InMemoryKeyValueStore(
            mapOf(
                MappingPrefsSchema.KEY_ENABLED to false,
                MappingPrefsSchema.keyForTrigger(NormalizedTrigger.NEXT) to MappedActionType.SWIPE_RIGHT.name,
                MappingPrefsSchema.keyForTrigger(NormalizedTrigger.PREVIOUS) to MappedActionType.GLOBAL_BACK.name,
                MappingPrefsSchema.keyForTrigger(NormalizedTrigger.PLAY_PAUSE) to MappedActionType.SCROLL_DOWN.name,
            )
        )
        val profileStore = InMemoryKeyValueStore()
        val mappingRepo = MappingRepository()

        val migratedRepo = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore, legacyStore),
            mappingRepository = mappingRepo,
            clockMs = { 5_000L },
        )

        val defaultProfile = migratedRepo.currentState().activeProfile
        assertTrue(defaultProfile.isDefaultFallback)
        assertEquals(ProfileOrigin.MIGRATED_LEGACY, defaultProfile.metadata.origin)
        assertFalse(defaultProfile.mappingConfig.isEnabled)
        assertEquals(MappedActionType.SWIPE_RIGHT, defaultProfile.mappingConfig.actionFor(NormalizedTrigger.NEXT))
        assertEquals(MappedActionType.GLOBAL_BACK, defaultProfile.mappingConfig.actionFor(NormalizedTrigger.PREVIOUS))
        assertEquals(MappedActionType.SCROLL_DOWN, defaultProfile.mappingConfig.actionFor(NormalizedTrigger.PLAY_PAUSE))
        assertEquals(MappedActionType.NONE, defaultProfile.mappingConfig.actionFor(NormalizedTrigger.PLAY_OR_PAUSE))
        assertEquals(defaultProfile.mappingConfig, mappingRepo.currentSnapshot())

        // Once migrated, future edits persist in profileStore and aren't overwritten by legacy prefs.
        migratedRepo.setActiveMappingEnabled(true)
        migratedRepo.setActiveMapping(NormalizedTrigger.NEXT, MappedActionType.SCROLL_UP)
        val reloaded = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore, legacyStore),
            clockMs = { 6_000L },
        )
        assertTrue(reloaded.currentState().activeProfile.mappingConfig.isEnabled)
        assertEquals(
            MappedActionType.SCROLL_UP,
            reloaded.currentState().activeProfile.mappingConfig.actionFor(NormalizedTrigger.NEXT),
        )

        // Corrupt JSON recovers safely to a valid default state without crashing.
        val corruptStore = InMemoryKeyValueStore(
            mapOf(PersistedDeviceProfileStorage.KEY_PROFILE_STORE_JSON to "{not-valid-json!!")
        )
        val recoveredRepo = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(corruptStore, null),
            clockMs = { 7_000L },
        )
        assertEquals(DeviceProfile.DEFAULT_PROFILE_ID, recoveredRepo.currentState().activeProfile.id)
        assertEquals(MappingConfiguration(), recoveredRepo.currentState().activeProfile.mappingConfig)
    }

    @Test
    fun `concurrent profile, mapping, capability, and connection updates remain consistent`() {
        val profileStore = InMemoryKeyValueStore()
        val mappingRepo = MappingRepository()
        val repo = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore),
            mappingRepository = mappingRepo,
        )

        val threadCount = 6
        val iterations = 40
        val pool = Executors.newFixedThreadPool(threadCount)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)
        val failures = AtomicInteger(0)

        val seededIds = (1..4).map { idx ->
            repo.createProfile(
                displayName = "Seed-$idx",
                deviceIdentity = DeviceIdentityResolver.fromComponents(
                    rawAddress = "AA:BB:CC:DD:EE:0$idx",
                    rawDisplayName = "Buds-$idx",
                ).toReference(),
            ).id
        }

        for (t in 0 until threadCount) {
            pool.execute {
                try {
                    startGate.await()
                    for (i in 0 until iterations) {
                        val targetId = seededIds[(t + i) % seededIds.size]
                        when ((t + i) % 5) {
                            0 -> repo.setProfileMapping(
                                targetId,
                                NormalizedTrigger.entries[i % NormalizedTrigger.entries.size],
                                MappedActionType.entries[i % MappedActionType.entries.size],
                            )
                            1 -> repo.recordObservedInput(
                                trigger = NormalizedTrigger.entries[i % NormalizedTrigger.entries.size],
                                rawKeyCode = KeyEvent.KEYCODE_MEDIA_NEXT,
                                profileId = targetId,
                            )
                            2 -> repo.updateProfile(
                                profileId = targetId,
                                notes = "note-$t-$i",
                            )
                            3 -> repo.selectProfile(targetId)
                            4 -> {
                                val temp = repo.createProfile("Temp-$t-$i")
                                repo.duplicateProfile(temp.id)
                                repo.deleteProfile(temp.id)
                            }
                        }
                        // Lock-free hot-path read must always return valid non-null snapshot.
                        val snap = repo.currentActiveMappingSnapshot()
                        assertNotNull(snap.configuration)
                    }
                } catch (_: Throwable) {
                    failures.incrementAndGet()
                } finally {
                    doneGate.countDown()
                }
            }
        }

        startGate.countDown()
        assertTrue(doneGate.await(15, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertEquals(0, failures.get())

        // Final persisted state must deserialize cleanly and preserve all seeded + default profiles.
        val reloaded = DeviceProfileRepository(
            storage = PersistedDeviceProfileStorage(profileStore),
        )
        val state = reloaded.currentState()
        assertTrue(state.profiles.any { it.isDefaultFallback && it.id == DeviceProfile.DEFAULT_PROFILE_ID })
        seededIds.forEach { id ->
            assertTrue(state.profiles.any { it.id == id })
        }
        assertEquals(state.activeProfile.mappingConfig, reloaded.currentActiveMappingSnapshot().configuration)
    }
}

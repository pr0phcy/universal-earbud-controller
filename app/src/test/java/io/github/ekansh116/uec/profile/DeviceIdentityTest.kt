package io.github.ekansh116.uec.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityTest {

    @Test
    fun `validates and hashes Bluetooth addresses deterministically without retaining raw MAC`() {
        assertTrue(DeviceIdentityResolver.isValidBluetoothAddress("aa:bb:cc:dd:ee:ff"))
        assertFalse(DeviceIdentityResolver.isValidBluetoothAddress("02:00:00:00:00:00"))
        assertFalse(DeviceIdentityResolver.isValidBluetoothAddress("00:00:00:00:00:00"))
        assertFalse(DeviceIdentityResolver.isValidBluetoothAddress("FF:FF:FF:FF:FF:FF"))
        assertFalse(DeviceIdentityResolver.isValidBluetoothAddress("not-a-mac"))
        assertFalse(DeviceIdentityResolver.isValidBluetoothAddress(null))

        val idLower = DeviceIdentityResolver.fromComponents(
            rawAddress = "aa:bb:cc:dd:ee:ff",
            rawDisplayName = "Sony WF-1000XM5",
            transportType = DeviceTransportType.CLASSIC_A2DP,
        )
        val idUpper = DeviceIdentityResolver.fromComponents(
            rawAddress = " AA:BB:CC:DD:EE:FF ",
            rawDisplayName = "Renamed Sony Buds",
            transportType = DeviceTransportType.BLE_AUDIO,
        )
        val otherDevice = DeviceIdentityResolver.fromComponents(
            rawAddress = "11:22:33:44:55:66",
            rawDisplayName = "Sony WF-1000XM5",
            transportType = DeviceTransportType.CLASSIC_A2DP,
        )

        assertEquals(IdentifierSource.HARDWARE_ADDRESS_HASH, idLower.identifierSource)
        assertNotNull(idLower.stableKey)
        assertEquals(idLower.stableKey, idUpper.stableKey)
        assertNotEquals(idLower.stableKey, otherDevice.stableKey)
        assertFalse(idLower.stableKey!!.contains("AA:BB", ignoreCase = true))
        assertFalse(idLower.toReference().displaySummary().contains("AA:BB", ignoreCase = true))
    }

    @Test
    fun `handles missing or placeholder identifiers gracefully`() {
        val placeholderNameAndMac = DeviceIdentityResolver.fromComponents(
            rawAddress = "02:00:00:00:00:00",
            rawDisplayName = "Unnamed Bluetooth Audio",
            transportType = DeviceTransportType.CLASSIC_A2DP,
        )
        assertNull(placeholderNameAndMac.stableKey)
        assertNull(placeholderNameAndMac.displayName)
        assertEquals(IdentifierSource.UNAVAILABLE, placeholderNameAndMac.identifierSource)
        assertFalse(placeholderNameAndMac.isIdentifiable)

        val nameOnlyFallback = DeviceIdentityResolver.fromComponents(
            rawAddress = null,
            rawDisplayName = "Pixel Buds Pro",
            transportType = DeviceTransportType.CLASSIC_A2DP,
        )
        assertNull(nameOnlyFallback.stableKey)
        assertEquals("Pixel Buds Pro", nameOnlyFallback.displayName)
        assertEquals(IdentifierSource.NAME_FALLBACK, nameOnlyFallback.identifierSource)
        assertTrue(nameOnlyFallback.isIdentifiable)
    }

    @Test
    fun `resolves bonded device address only when name match is unambiguous`() {
        val bonded = listOf(
            BondedDeviceCandidate("Nothing Ear", "AA:11:22:33:44:55", DeviceTransportType.DUAL),
            BondedDeviceCandidate("Shared Name Buds", "BB:11:22:33:44:55", DeviceTransportType.CLASSIC_A2DP),
            BondedDeviceCandidate("Shared Name Buds", "CC:11:22:33:44:55", DeviceTransportType.CLASSIC_A2DP),
        )

        val uniqueResolved = DeviceIdentityResolver.resolveFromAudioRoute(
            productName = "Nothing Ear",
            routeAddress = null,
            transportType = DeviceTransportType.CLASSIC_A2DP,
            routeId = 7,
            bondedCandidates = bonded,
        )
        assertEquals(IdentifierSource.HARDWARE_ADDRESS_HASH, uniqueResolved.identifierSource)
        assertEquals(
            DeviceIdentityResolver.hashBluetoothAddress("AA:11:22:33:44:55"),
            uniqueResolved.stableKey,
        )

        val ambiguousFallback = DeviceIdentityResolver.resolveFromAudioRoute(
            productName = "Shared Name Buds",
            routeAddress = null,
            transportType = DeviceTransportType.CLASSIC_A2DP,
            routeId = 8,
            bondedCandidates = bonded,
        )
        assertEquals(IdentifierSource.NAME_FALLBACK, ambiguousFallback.identifierSource)
        assertNull(ambiguousFallback.stableKey)
    }

    @Test
    fun `deduplicates simultaneous routes for the same physical device preferring A2DP or BLE over HFP`() {
        val sco = DeviceIdentityResolver.fromComponents(
            rawAddress = "AA:BB:CC:DD:EE:FF",
            rawDisplayName = "Earbuds",
            transportType = DeviceTransportType.CLASSIC_HFP,
            ephemeralRouteId = 1,
        )
        val a2dp = DeviceIdentityResolver.fromComponents(
            rawAddress = "AA:BB:CC:DD:EE:FF",
            rawDisplayName = "Earbuds",
            transportType = DeviceTransportType.CLASSIC_A2DP,
            ephemeralRouteId = 2,
        )
        val bleOther = DeviceIdentityResolver.fromComponents(
            rawAddress = "11:22:33:44:55:66",
            rawDisplayName = "Other Buds",
            transportType = DeviceTransportType.BLE_AUDIO,
            ephemeralRouteId = 3,
        )

        val deduped = DeviceIdentityResolver.deduplicateConnectedDevices(listOf(sco, a2dp, bleOther))
        assertEquals(2, deduped.size)
        assertEquals(DeviceTransportType.CLASSIC_A2DP, deduped[0].transportType)
        assertEquals(DeviceTransportType.BLE_AUDIO, deduped[1].transportType)
    }
}

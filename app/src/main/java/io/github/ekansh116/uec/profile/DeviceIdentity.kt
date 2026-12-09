package io.github.ekansh116.uec.profile

import java.security.MessageDigest
import java.util.Locale

/**
 * High-level Bluetooth transport family associated with an audio endpoint or bonded device.
 * Used for display and multi-route prioritization only — never to infer button support.
 */
enum class DeviceTransportType(val label: String) {
    CLASSIC_A2DP("A2DP"),
    CLASSIC_HFP("SCO/HFP"),
    BLE_AUDIO("LE Audio"),
    DUAL("Dual (Classic+LE)"),
    UNKNOWN("Unknown"),
    ;

    val routePriority: Int
        get() = when (this) {
            BLE_AUDIO -> 4
            CLASSIC_A2DP -> 3
            DUAL -> 2
            CLASSIC_HFP -> 1
            UNKNOWN -> 0
        }
}

/**
 * Indicates how a [DeviceIdentity] or [DeviceIdentityReference] was derived.
 */
enum class IdentifierSource(val label: String) {
    /** Derived from a validated, non-placeholder Bluetooth address via one-way SHA-256 digest. */
    HARDWARE_ADDRESS_HASH("Stable Hardware ID"),
    /** Derived solely from a sanitized Bluetooth product/display name when hardware ID is unavailable. */
    NAME_FALLBACK("Name Fallback"),
    /** Neither a valid hardware address nor a usable display name was available. */
    UNAVAILABLE("Unavailable"),
}

/**
 * Runtime identity representation for a connected or bonded Bluetooth audio device.
 *
 * Raw Bluetooth MAC addresses are hashed immediately into [stableKey] so persistent profiles
 * and diagnostics do not retain unnecessary sensitive hardware identifiers.
 */
data class DeviceIdentity(
    val stableKey: String? = null,
    val displayName: String? = null,
    val transportType: DeviceTransportType = DeviceTransportType.UNKNOWN,
    val identifierSource: IdentifierSource = if (!stableKey.isNullOrBlank()) {
        IdentifierSource.HARDWARE_ADDRESS_HASH
    } else if (!displayName.isNullOrBlank()) {
        IdentifierSource.NAME_FALLBACK
    } else {
        IdentifierSource.UNAVAILABLE
    },
    val ephemeralRouteId: Int? = null,
) {
    val normalizedName: String?
        get() = displayName?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    val hasStableKey: Boolean
        get() = !stableKey.isNullOrBlank()

    val isIdentifiable: Boolean
        get() = hasStableKey || normalizedName != null

    fun labelOrFallback(): String = displayName ?: "Unknown Bluetooth Device"

    fun shortFingerprint(): String? = stableKey?.removePrefix(KEY_PREFIX)?.take(8)

    fun toReference(): DeviceIdentityReference = DeviceIdentityReference(
        stableKey = stableKey,
        lastKnownDeviceName = displayName,
        transportHint = transportType,
        identifierSource = identifierSource,
    )

    companion object {
        internal const val KEY_PREFIX = "bt:"

        val UNAVAILABLE = DeviceIdentity(
            stableKey = null,
            displayName = null,
            transportType = DeviceTransportType.UNKNOWN,
            identifierSource = IdentifierSource.UNAVAILABLE,
        )
    }
}

/**
 * Persisted device identity reference attached to a [DeviceProfile].
 * Kept separate from [DeviceCapabilities] and [io.github.ekansh116.uec.mapping.MappingConfiguration].
 */
data class DeviceIdentityReference(
    val stableKey: String? = null,
    val lastKnownDeviceName: String? = null,
    val transportHint: DeviceTransportType = DeviceTransportType.UNKNOWN,
    val identifierSource: IdentifierSource = if (!stableKey.isNullOrBlank()) {
        IdentifierSource.HARDWARE_ADDRESS_HASH
    } else if (!lastKnownDeviceName.isNullOrBlank()) {
        IdentifierSource.NAME_FALLBACK
    } else {
        IdentifierSource.UNAVAILABLE
    },
) {
    val normalizedLastKnownName: String?
        get() = lastKnownDeviceName?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    val hasStableKey: Boolean
        get() = !stableKey.isNullOrBlank()

    fun shortFingerprint(): String? = stableKey?.removePrefix(DeviceIdentity.KEY_PREFIX)?.take(8)

    fun displaySummary(): String {
        val namePart = lastKnownDeviceName ?: "Unnamed Device"
        val fp = shortFingerprint()
        return if (fp != null) "$namePart • ID #$fp" else "$namePart • ${identifierSource.label}"
    }
}

/**
 * Lightweight descriptor of a bonded device passed into [DeviceIdentityResolver] without
 * coupling pure profile resolution logic to Android framework `BluetoothDevice`.
 */
data class BondedDeviceCandidate(
    val rawName: String?,
    val rawAddress: String?,
    val transportType: DeviceTransportType = DeviceTransportType.UNKNOWN,
)

/**
 * Builds privacy-preserving, deterministic [DeviceIdentity] values from Android audio routes
 * and bonded Bluetooth devices while handling missing permissions or unavailable identifiers.
 */
object DeviceIdentityResolver {

    private const val HASH_DOMAIN_PREFIX = "uec:bt-addr:v1:"
    private const val DIGEST_HEX_CHARS = 32 // 128-bit digest prefix

    private val MAC_PATTERN = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    private val PLACEHOLDER_ADDRESSES = setOf(
        "00:00:00:00:00:00",
        "02:00:00:00:00:00",
        "FF:FF:FF:FF:FF:FF",
    )
    private val PLACEHOLDER_NAMES = setOf(
        "unnamed bluetooth audio",
        "unnamed device",
        "unknown",
        "unknown device",
        "bluetooth",
    )

    fun isValidBluetoothAddress(address: String?): Boolean {
        val normalized = address?.trim()?.uppercase(Locale.ROOT) ?: return false
        if (!MAC_PATTERN.matches(normalized)) return false
        return normalized !in PLACEHOLDER_ADDRESSES
    }

    fun hashBluetoothAddress(address: String): String {
        val normalized = address.trim().uppercase(Locale.ROOT)
        require(isValidBluetoothAddress(normalized)) {
            "Cannot hash invalid or placeholder Bluetooth address"
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((HASH_DOMAIN_PREFIX + normalized).toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { byte -> "%02x".format(byte) }
        return DeviceIdentity.KEY_PREFIX + hex.take(DIGEST_HEX_CHARS)
    }

    fun sanitizeDisplayName(name: String?): String? {
        val trimmed = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.lowercase(Locale.ROOT) in PLACEHOLDER_NAMES) return null
        return trimmed
    }

    fun transportFromAudioTypeLabel(typeLabel: String): DeviceTransportType = when {
        typeLabel.equals("A2DP", ignoreCase = true) -> DeviceTransportType.CLASSIC_A2DP
        typeLabel.contains("SCO", ignoreCase = true) || typeLabel.contains("HFP", ignoreCase = true) ->
            DeviceTransportType.CLASSIC_HFP
        typeLabel.contains("BLE", ignoreCase = true) || typeLabel.contains("LE ", ignoreCase = true) ->
            DeviceTransportType.BLE_AUDIO
        else -> DeviceTransportType.UNKNOWN
    }

    fun transportFromBluetoothDeviceTypeLabel(typeLabel: String): DeviceTransportType = when {
        typeLabel.contains("Dual", ignoreCase = true) -> DeviceTransportType.DUAL
        typeLabel.equals("BLE", ignoreCase = true) -> DeviceTransportType.BLE_AUDIO
        typeLabel.equals("Classic", ignoreCase = true) -> DeviceTransportType.CLASSIC_A2DP
        else -> DeviceTransportType.UNKNOWN
    }

    fun fromComponents(
        rawAddress: String?,
        rawDisplayName: String?,
        transportType: DeviceTransportType = DeviceTransportType.UNKNOWN,
        ephemeralRouteId: Int? = null,
    ): DeviceIdentity {
        val sanitizedName = sanitizeDisplayName(rawDisplayName)
        val stableKey = if (isValidBluetoothAddress(rawAddress)) {
            hashBluetoothAddress(rawAddress!!)
        } else {
            null
        }
        val source = when {
            stableKey != null -> IdentifierSource.HARDWARE_ADDRESS_HASH
            sanitizedName != null -> IdentifierSource.NAME_FALLBACK
            else -> IdentifierSource.UNAVAILABLE
        }
        return DeviceIdentity(
            stableKey = stableKey,
            displayName = sanitizedName,
            transportType = transportType,
            identifierSource = source,
            ephemeralRouteId = ephemeralRouteId,
        )
    }

    fun resolveFromAudioRoute(
        productName: String?,
        routeAddress: String?,
        transportType: DeviceTransportType,
        routeId: Int? = null,
        bondedCandidates: List<BondedDeviceCandidate> = emptyList(),
    ): DeviceIdentity {
        val sanitizedRouteName = sanitizeDisplayName(productName)

        if (isValidBluetoothAddress(routeAddress)) {
            val matchingBondedName = bondedCandidates
                .firstOrNull { isValidBluetoothAddress(it.rawAddress) && it.rawAddress.equals(routeAddress, ignoreCase = true) }
                ?.let { sanitizeDisplayName(it.rawName) }
            return fromComponents(
                rawAddress = routeAddress,
                rawDisplayName = sanitizedRouteName ?: matchingBondedName,
                transportType = transportType,
                ephemeralRouteId = routeId,
            )
        }

        // On API < 28 or when AudioDeviceInfo.address is restricted, resolve from bonded devices
        // ONLY when exactly one bonded device unambiguously shares the route's display name.
        if (sanitizedRouteName != null) {
            val matchingBonded = bondedCandidates.filter { candidate ->
                sanitizeDisplayName(candidate.rawName)?.equals(sanitizedRouteName, ignoreCase = true) == true &&
                    isValidBluetoothAddress(candidate.rawAddress)
            }
            if (matchingBonded.size == 1) {
                val matched = matchingBonded.single()
                return fromComponents(
                    rawAddress = matched.rawAddress,
                    rawDisplayName = sanitizedRouteName,
                    transportType = transportType,
                    ephemeralRouteId = routeId,
                )
            }
        }

        return fromComponents(
            rawAddress = null,
            rawDisplayName = sanitizedRouteName,
            transportType = transportType,
            ephemeralRouteId = routeId,
        )
    }

    /**
     * Collapses duplicate audio endpoints belonging to the same physical device (for example,
     * simultaneous A2DP and SCO/HFP routes on one headset), retaining the highest-priority route.
     */
    fun deduplicateConnectedDevices(devices: List<DeviceIdentity>): List<DeviceIdentity> {
        if (devices.size <= 1) return devices
        val byBucket = linkedMapOf<String, DeviceIdentity>()
        devices.forEachIndexed { index, identity ->
            val bucketKey = when {
                identity.hasStableKey -> "k:${identity.stableKey}"
                identity.normalizedName != null -> "n:${identity.normalizedName}"
                else -> "u:$index"
            }
            val existing = byBucket[bucketKey]
            if (existing == null || identity.transportType.routePriority > existing.transportType.routePriority) {
                byBucket[bucketKey] = identity
            }
        }
        return byBucket.values.toList()
    }
}

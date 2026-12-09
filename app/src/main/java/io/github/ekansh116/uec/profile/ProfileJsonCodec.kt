package io.github.ekansh116.uec.profile

import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.MappingConfiguration
import io.github.ekansh116.uec.mapping.NormalizedTrigger

/**
 * Dependency-free JSON encoder and recursive-descent parser for [DeviceProfileStoreSnapshot].
 *
 * Avoids `org.json` so serialization and migration execute identically on Android and in pure
 * JVM unit tests without framework stubs or third-party serialization dependencies.
 */
internal object ProfileJsonCodec {

    fun encodeSnapshot(snapshot: DeviceProfileStoreSnapshot): String {
        val root = linkedMapOf<String, Any?>(
            "schemaVersion" to snapshot.schemaVersion,
            "activeProfileId" to snapshot.activeProfileId,
            "selectionReason" to snapshot.selectionReason.name,
            "legacyMigrated" to snapshot.legacyMigrated,
            "profiles" to snapshot.profiles.map(::encodeProfile),
            "capabilitiesByProfileId" to snapshot.capabilitiesByProfileId.mapValues { (_, caps) ->
                encodeCapabilities(caps)
            },
        )
        return encodeValue(root)
    }

    fun decodeSnapshot(json: String?): DeviceProfileStoreSnapshot? {
        if (json.isNullOrBlank()) return null
        val root = runCatching { JsonParser(json).parseRoot() }.getOrNull() as? Map<*, *> ?: return null

        val schemaVersion = root["schemaVersion"].asIntOrNull()
            ?: DeviceProfileStoreSnapshot.CURRENT_SCHEMA_VERSION
        val activeProfileId = root["activeProfileId"].asStringOrNull()
            ?: DeviceProfile.DEFAULT_PROFILE_ID
        val selectionReason = root["selectionReason"].asStringOrNull()?.let { raw ->
            ProfileSelectionReason.entries.firstOrNull { it.name == raw }
        } ?: ProfileSelectionReason.DEFAULT_FALLBACK
        val legacyMigrated = root["legacyMigrated"].asBooleanOrNull() ?: true

        val rawProfiles = root["profiles"] as? List<*> ?: return null
        val profiles = rawProfiles.mapNotNull { item ->
            (item as? Map<*, *>)?.let(::decodeProfile)
        }
        if (profiles.isEmpty()) return null

        val rawCaps = root["capabilitiesByProfileId"] as? Map<*, *>
        val capabilities = linkedMapOf<String, DeviceCapabilities>()
        rawCaps?.forEach { (k, v) ->
            val profileId = k as? String ?: return@forEach
            val capsMap = v as? Map<*, *> ?: return@forEach
            capabilities[profileId] = decodeCapabilities(capsMap)
        }

        return DeviceProfileStoreSnapshot(
            schemaVersion = schemaVersion,
            profiles = profiles,
            capabilitiesByProfileId = capabilities,
            activeProfileId = activeProfileId,
            selectionReason = selectionReason,
            legacyMigrated = legacyMigrated,
        )
    }

    private fun encodeProfile(profile: DeviceProfile): Map<String, Any?> = linkedMapOf(
        "id" to profile.id,
        "displayName" to profile.displayName,
        "isDefaultFallback" to profile.isDefaultFallback,
        "createdAtMs" to profile.createdAtMs,
        "updatedAtMs" to profile.updatedAtMs,
        "deviceIdentity" to profile.deviceIdentity?.let { identity ->
            linkedMapOf(
                "stableKey" to identity.stableKey,
                "lastKnownDeviceName" to identity.lastKnownDeviceName,
                "transportHint" to identity.transportHint.name,
                "identifierSource" to identity.identifierSource.name,
            )
        },
        "mappingConfig" to linkedMapOf(
            "isEnabled" to profile.mappingConfig.isEnabled,
            "mappings" to NormalizedTrigger.entries.associate { trigger ->
                trigger.name to profile.mappingConfig.actionFor(trigger).name
            },
        ),
        "metadata" to linkedMapOf(
            "schemaVersion" to profile.metadata.schemaVersion,
            "notes" to profile.metadata.notes,
            "autoActivateOnConnect" to profile.metadata.autoActivateOnConnect,
            "origin" to profile.metadata.origin.name,
        ),
    )

    private fun decodeProfile(obj: Map<*, *>): DeviceProfile? {
        val id = obj["id"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val displayName = obj["displayName"].asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: DeviceProfile.DEFAULT_PROFILE_NAME
        val isDefault = obj["isDefaultFallback"].asBooleanOrNull() ?: (id == DeviceProfile.DEFAULT_PROFILE_ID)
        val createdAtMs = obj["createdAtMs"].asLongOrNull() ?: 0L
        val updatedAtMs = obj["updatedAtMs"].asLongOrNull() ?: createdAtMs

        val identityObj = obj["deviceIdentity"] as? Map<*, *>
        val identity = if (identityObj != null && !isDefault) {
            val rawStableKey = identityObj["stableKey"].asStringOrNull()?.takeIf { it.isNotBlank() }
            val lastKnownName = identityObj["lastKnownDeviceName"].asStringOrNull()?.takeIf { it.isNotBlank() }
            val transport = identityObj["transportHint"].asStringOrNull()?.let { raw ->
                DeviceTransportType.entries.firstOrNull { it.name == raw }
            } ?: DeviceTransportType.UNKNOWN
            val source = identityObj["identifierSource"].asStringOrNull()?.let { raw ->
                IdentifierSource.entries.firstOrNull { it.name == raw }
            } ?: when {
                rawStableKey != null -> IdentifierSource.HARDWARE_ADDRESS_HASH
                lastKnownName != null -> IdentifierSource.NAME_FALLBACK
                else -> IdentifierSource.UNAVAILABLE
            }
            DeviceIdentityReference(
                stableKey = rawStableKey,
                lastKnownDeviceName = lastKnownName,
                transportHint = transport,
                identifierSource = source,
            )
        } else {
            null
        }

        val mappingObj = obj["mappingConfig"] as? Map<*, *>
        val mappingConfig = decodeMappingConfiguration(mappingObj)

        val metaObj = obj["metadata"] as? Map<*, *>
        val metadata = ProfileMetadata(
            schemaVersion = metaObj?.get("schemaVersion").asIntOrNull()
                ?: ProfileMetadata.CURRENT_SCHEMA_VERSION,
            notes = metaObj?.get("notes").asStringOrNull().orEmpty(),
            autoActivateOnConnect = metaObj?.get("autoActivateOnConnect").asBooleanOrNull() ?: !isDefault,
            origin = metaObj?.get("origin").asStringOrNull()?.let { raw ->
                ProfileOrigin.entries.firstOrNull { it.name == raw }
            } ?: if (isDefault) ProfileOrigin.BUILTIN_DEFAULT else ProfileOrigin.USER_CREATED,
        )

        return DeviceProfile(
            id = id,
            displayName = displayName,
            deviceIdentity = identity,
            mappingConfig = mappingConfig,
            metadata = metadata,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            isDefaultFallback = isDefault,
        )
    }

    private fun decodeMappingConfiguration(obj: Map<*, *>?): MappingConfiguration {
        if (obj == null) return MappingConfiguration()
        val enabled = obj["isEnabled"].asBooleanOrNull() ?: true
        val defaults = MappingConfiguration.defaultMappings()
        val rawMappings = obj["mappings"] as? Map<*, *>
        val resolved = NormalizedTrigger.entries.associateWith { trigger ->
            val rawAction = rawMappings?.get(trigger.name).asStringOrNull()
            val parsed = rawAction?.let { name ->
                MappedActionType.entries.firstOrNull { it.name == name }
            }
            parsed ?: defaults.getValue(trigger)
        }
        return MappingConfiguration(isEnabled = enabled, mappings = resolved)
    }

    private fun encodeCapabilities(caps: DeviceCapabilities): Map<String, Any?> =
        caps.triggers.entries.associate { (trigger, rec) ->
            trigger.name to linkedMapOf(
                "supportState" to rec.supportState.name,
                "firstObservedAtMs" to rec.firstObservedAtMs,
                "lastObservedAtMs" to rec.lastObservedAtMs,
                "observationCount" to rec.observationCount,
                "observedKeyCodes" to rec.observedKeyCodes.sorted(),
            )
        }

    private fun decodeCapabilities(obj: Map<*, *>): DeviceCapabilities {
        val triggers = linkedMapOf<NormalizedTrigger, TriggerCapabilityRecord>()
        obj.forEach { (rawTrigger, rawRec) ->
            val trigger = (rawTrigger as? String)?.let { name ->
                NormalizedTrigger.entries.firstOrNull { it.name == name }
            } ?: return@forEach
            val recObj = rawRec as? Map<*, *> ?: return@forEach
            val support = recObj["supportState"].asStringOrNull()?.let { name ->
                ObservedSupportState.entries.firstOrNull { it.name == name }
            } ?: ObservedSupportState.UNKNOWN
            val firstMs = recObj["firstObservedAtMs"].asLongOrNull()
            val lastMs = recObj["lastObservedAtMs"].asLongOrNull()
            val count = (recObj["observationCount"].asLongOrNull() ?: 0L).coerceAtLeast(0L)
            val keyCodes = (recObj["observedKeyCodes"] as? List<*>)
                ?.mapNotNull { it.asIntOrNull() }
                ?.toSet()
                ?: emptySet()

            triggers[trigger] = TriggerCapabilityRecord(
                supportState = support,
                firstObservedAtMs = firstMs,
                lastObservedAtMs = lastMs,
                observationCount = count,
                observedKeyCodes = keyCodes,
            )
        }
        return DeviceCapabilities(triggers)
    }

    private fun encodeValue(value: Any?): String = buildString {
        appendValue(value)
    }

    private fun StringBuilder.appendValue(value: Any?) {
        when (value) {
            null -> append("null")
            is Boolean -> append(if (value) "true" else "false")
            is Number -> append(value.toString())
            is String -> appendJsonString(value)
            is Map<*, *> -> {
                append('{')
                var first = true
                value.forEach { (k, v) ->
                    if (!first) append(',')
                    first = false
                    appendJsonString(k.toString())
                    append(':')
                    appendValue(v)
                }
                append('}')
            }
            is Iterable<*> -> {
                append('[')
                var first = true
                value.forEach { item ->
                    if (!first) append(',')
                    first = false
                    appendValue(item)
                }
                append(']')
            }
            else -> appendJsonString(value.toString())
        }
    }

    private fun StringBuilder.appendJsonString(s: String) {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun Any?.asStringOrNull(): String? = this as? String

    private fun Any?.asBooleanOrNull(): Boolean? = this as? Boolean

    private fun Any?.asLongOrNull(): Long? = when (this) {
        is Long -> this
        is Int -> this.toLong()
        is Number -> this.toLong()
        else -> null
    }

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Int -> this
        is Long -> this.toInt()
        is Number -> this.toInt()
        else -> null
    }

    private class JsonParser(private val input: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            val value = parseValue()
            skipWhitespace()
            if (pos != input.length) {
                throw IllegalArgumentException("Unexpected trailing JSON content at index $pos")
            }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = input[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected token '$ch' at index $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = linkedMapOf<String, Any?>()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (val next = nextChar()) {
                    ',' -> continue
                    '}' -> return map
                    else -> throw IllegalArgumentException("Expected ',' or '}' in object, found '$next'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = mutableListOf<Any?>()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (val next = nextChar()) {
                    ',' -> continue
                    ']' -> return list
                    else -> throw IllegalArgumentException("Expected ',' or ']' in array, found '$next'")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= input.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > input.length) {
                                    throw IllegalArgumentException("Invalid unicode escape")
                                }
                                val code = input.substring(pos, pos + 4).toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseBoolean(): Boolean {
            return if (input.startsWith("true", pos)) {
                pos += 4
                true
            } else if (input.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                throw IllegalArgumentException("Invalid boolean at index $pos")
            }
        }

        private fun parseNull(): Any? {
            if (input.startsWith("null", pos)) {
                pos += 4
                return null
            }
            throw IllegalArgumentException("Invalid null literal at index $pos")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (input[pos] == '-') pos++
            var isFloating = false
            while (pos < input.length) {
                val ch = input[pos]
                if (ch in '0'..'9') {
                    pos++
                } else if (ch == '.' || ch == 'e' || ch == 'E' || ch == '+' || ch == '-') {
                    if (ch == '-' || ch == '+') {
                        val prev = input.getOrNull(pos - 1)
                        if (prev != 'e' && prev != 'E') break
                    }
                    isFloating = true
                    pos++
                } else {
                    break
                }
            }
            val token = input.substring(start, pos)
            return if (isFloating) token.toDouble() else token.toLong()
        }

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) {
                pos++
            }
        }

        private fun peek(): Char? = input.getOrNull(pos)

        private fun nextChar(): Char {
            if (pos >= input.length) throw IllegalArgumentException("Unexpected end of JSON")
            return input[pos++]
        }

        private fun expect(expected: Char) {
            if (pos >= input.length || input[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' at index $pos")
            }
            pos++
        }
    }
}

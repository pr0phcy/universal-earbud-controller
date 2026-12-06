package io.github.ekansh116.uec.input

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.EventSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class GattCharacteristicInfo(
    val serviceUuid: String,
    val characteristicUuid: String,
    val propertiesLabel: String,
    val isReadable: Boolean,
    val isNotifiable: Boolean,
    val lastReadHex: String? = null,
    val isSubscribed: Boolean = false,
)

data class GattServiceInfo(
    val uuid: String,
    val isPrimary: Boolean,
    val characteristics: List<GattCharacteristicInfo>,
)

data class GattDiscoveryState(
    val targetDeviceName: String? = null,
    val targetDeviceAddress: String? = null,
    val connectionState: String = "Idle",
    val services: List<GattServiceInfo> = emptyList(),
    val lastError: String? = null,
)

/**
 * Performs read-only BLE GATT service and characteristic discovery against a user-selected
 * bonded Bluetooth device. Never writes arbitrary command payloads to vendor characteristics;
 * the only optional descriptor write is enabling standard CCCD notifications (0x2902) when
 * explicitly requested by the user to observe incoming telemetry.
 */
class BleGattDiscoveryManager(
    private val context: Context,
    private val logRepository: EventLogRepository = EventLogRepository.shared,
) {
    private var activeGatt: BluetoothGatt? = null
    private val characteristicLookup = mutableMapOf<Pair<String, String>, BluetoothGattCharacteristic>()

    private val _state = MutableStateFlow(GattDiscoveryState())
    val state: StateFlow<GattDiscoveryState> = _state.asStateFlow()

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val stateLabel = when (newState) {
                BluetoothProfile.STATE_CONNECTED -> "Connected (status=$status)"
                BluetoothProfile.STATE_CONNECTING -> "Connecting"
                BluetoothProfile.STATE_DISCONNECTING -> "Disconnecting"
                BluetoothProfile.STATE_DISCONNECTED -> "Disconnected (status=$status)"
                else -> "State=$newState (status=$status)"
            }
            _state.value = _state.value.copy(
                connectionState = stateLabel,
                lastError = if (status != BluetoothGatt.GATT_SUCCESS) "GATT status=$status" else null,
            )
            logRepository.record(
                source = EventSource.BLE_GATT,
                summary = "GATT ${gatt.device.address}: $stateLabel",
            )

            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                try {
                    val started = gatt.discoverServices()
                    if (!started) {
                        _state.value = _state.value.copy(lastError = "discoverServices() returned false")
                    }
                } catch (se: SecurityException) {
                    handleSecurityException("discoverServices", se)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                closeInternal()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = _state.value.copy(lastError = "Service discovery failed (status=$status)")
                logRepository.record(
                    source = EventSource.BLE_GATT,
                    summary = "Service discovery failed (status=$status)",
                )
                return
            }

            characteristicLookup.clear()
            val mappedServices = gatt.services.map { service ->
                val serviceUuid = service.uuid.toString()
                val chars = service.characteristics.map { ch ->
                    val charUuid = ch.uuid.toString()
                    characteristicLookup[serviceUuid to charUuid] = ch
                    GattCharacteristicInfo(
                        serviceUuid = serviceUuid,
                        characteristicUuid = charUuid,
                        propertiesLabel = formatProperties(ch.properties),
                        isReadable = (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0,
                        isNotifiable = (ch.properties and (
                            BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                                BluetoothGattCharacteristic.PROPERTY_INDICATE
                            )) != 0,
                    )
                }
                GattServiceInfo(
                    uuid = serviceUuid,
                    isPrimary = service.type == android.bluetooth.BluetoothGattService.SERVICE_TYPE_PRIMARY,
                    characteristics = chars,
                )
            }

            _state.value = _state.value.copy(
                services = mappedServices,
                lastError = null,
            )
            logRepository.record(
                source = EventSource.BLE_GATT,
                summary = "Discovered ${mappedServices.size} GATT service(s)",
                details = mappedServices.joinToString(", ") { it.uuid },
            )
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            handleCharacteristicRead(characteristic, characteristic.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            handleCharacteristicRead(characteristic, value, status)
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            handleCharacteristicChanged(characteristic, characteristic.value ?: ByteArray(0))
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleCharacteristicChanged(characteristic, value)
        }
    }

    @SuppressLint("MissingPermission")
    fun inspectDevice(deviceInfo: BondedBluetoothDeviceInfo) {
        if (!BluetoothPermissions.hasBluetoothConnect(context)) {
            _state.value = _state.value.copy(lastError = "BLUETOOTH_CONNECT permission is required")
            return
        }
        disconnect()

        _state.value = GattDiscoveryState(
            targetDeviceName = deviceInfo.name,
            targetDeviceAddress = deviceInfo.address,
            connectionState = "Connecting...",
        )
        logRepository.record(
            source = EventSource.BLE_GATT,
            summary = "Starting read-only GATT inspection: ${deviceInfo.name}",
            details = "address=${deviceInfo.address}, type=${deviceInfo.deviceTypeLabel}",
        )

        try {
            activeGatt = deviceInfo.device.connectGatt(
                context,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE,
            )
        } catch (se: SecurityException) {
            handleSecurityException("connectGatt", se)
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                connectionState = "Failed",
                lastError = e.message ?: "connectGatt failed",
            )
            logRepository.record(
                source = EventSource.BLE_GATT,
                summary = "connectGatt failed: ${e.javaClass.simpleName}",
                details = e.message.orEmpty(),
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun readCharacteristic(serviceUuid: String, characteristicUuid: String) {
        val gatt = activeGatt ?: return
        val ch = characteristicLookup[serviceUuid to characteristicUuid] ?: return
        if (!BluetoothPermissions.hasBluetoothConnect(context)) return

        try {
            val initiated = gatt.readCharacteristic(ch)
            if (!initiated) {
                logRepository.record(
                    source = EventSource.BLE_GATT,
                    summary = "readCharacteristic rejected for $characteristicUuid",
                )
            }
        } catch (se: SecurityException) {
            handleSecurityException("readCharacteristic", se)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun toggleNotification(serviceUuid: String, characteristicUuid: String, enable: Boolean) {
        val gatt = activeGatt ?: return
        val ch = characteristicLookup[serviceUuid to characteristicUuid] ?: return
        if (!BluetoothPermissions.hasBluetoothConnect(context)) return

        try {
            val localOk = gatt.setCharacteristicNotification(ch, enable)
            val cccd = ch.getDescriptor(CCCD_UUID)
            if (cccd != null) {
                val value = when {
                    !enable -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ->
                        BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    else -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, value)
                } else {
                    cccd.value = value
                    gatt.writeDescriptor(cccd)
                }
            }

            if (localOk) {
                updateCharacteristicState(serviceUuid, characteristicUuid) {
                    it.copy(isSubscribed = enable)
                }
                logRepository.record(
                    source = EventSource.BLE_GATT,
                    summary = "${if (enable) "Subscribed to" else "Unsubscribed from"} $characteristicUuid",
                    details = "cccdPresent=${cccd != null}",
                )
            }
        } catch (se: SecurityException) {
            handleSecurityException("toggleNotification", se)
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        val gatt = activeGatt ?: return
        try {
            gatt.disconnect()
        } catch (se: SecurityException) {
            handleSecurityException("disconnect", se)
        } finally {
            closeInternal()
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeInternal() {
        try {
            activeGatt?.close()
        } catch (se: SecurityException) {
            handleSecurityException("close", se)
        } finally {
            activeGatt = null
            characteristicLookup.clear()
        }
    }

    private fun handleCharacteristicRead(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int,
    ) {
        val svcUuid = characteristic.service?.uuid?.toString().orEmpty()
        val charUuid = characteristic.uuid.toString()
        val hex = value.toHexString()

        if (status == BluetoothGatt.GATT_SUCCESS) {
            updateCharacteristicState(svcUuid, charUuid) { it.copy(lastReadHex = hex) }
        }
        logRepository.record(
            source = EventSource.BLE_GATT,
            summary = "Read $charUuid (status=$status)",
            details = "bytes=${value.size}, hex=$hex",
        )
    }

    private fun handleCharacteristicChanged(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        val charUuid = characteristic.uuid.toString()
        val hex = value.toHexString()
        logRepository.record(
            source = EventSource.BLE_GATT,
            summary = "Notify $charUuid (${value.size}B)",
            details = "hex=$hex",
        )
    }

    private fun updateCharacteristicState(
        serviceUuid: String,
        characteristicUuid: String,
        transform: (GattCharacteristicInfo) -> GattCharacteristicInfo,
    ) {
        _state.update { prev ->
            prev.copy(
                services = prev.services.map { svc ->
                    if (svc.uuid != serviceUuid) svc
                    else svc.copy(
                        characteristics = svc.characteristics.map { ch ->
                            if (ch.characteristicUuid == characteristicUuid) transform(ch) else ch
                        }
                    )
                }
            )
        }
    }

    private fun handleSecurityException(operation: String, se: SecurityException) {
        _state.value = _state.value.copy(lastError = "$operation: ${se.message}")
        logRepository.record(
            source = EventSource.SYSTEM_INFO,
            summary = "SecurityException during GATT $operation",
            details = se.message.orEmpty(),
        )
    }

    private fun formatProperties(props: Int): String = buildList {
        if ((props and BluetoothGattCharacteristic.PROPERTY_READ) != 0) add("READ")
        if ((props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) add("NOTIFY")
        if ((props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) add("INDICATE")
        if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) add("WRITE")
        if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) add("WRITE_NR")
    }.joinToString(" | ").ifBlank { "NONE" }

    private fun ByteArray.toHexString(): String =
        if (isEmpty()) "<empty>" else joinToString(" ") { "%02X".format(it) }

    companion object {
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

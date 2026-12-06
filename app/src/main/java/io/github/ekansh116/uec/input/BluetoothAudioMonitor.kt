package io.github.ekansh116.uec.input

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.ekansh116.uec.diagnostics.DiagnosticExecutors
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.EventSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioRouteInfo(
    val id: Int,
    val productName: String,
    val typeLabel: String,
    val isSink: Boolean,
)

data class BondedBluetoothDeviceInfo(
    val name: String,
    val address: String,
    val deviceTypeLabel: String,
    val bondStateLabel: String,
    internal val device: BluetoothDevice,
)

data class BluetoothEnvironmentSnapshot(
    val hasBluetoothConnectPermission: Boolean = false,
    val activeAudioRoutes: List<AudioRouteInfo> = emptyList(),
    val bondedDevices: List<BondedBluetoothDeviceInfo> = emptyList(),
) {
    fun conciseAudioSummary(): String {
        if (activeAudioRoutes.isEmpty()) return "No Bluetooth audio route active"
        return activeAudioRoutes.joinToString("; ") { "${it.productName} (${it.typeLabel})" }
    }
}

/**
 * Observes active Bluetooth audio routes via [AudioManager.AudioDeviceCallback] and lists
 * bonded Bluetooth devices using standard runtime permissions.
 */
class BluetoothAudioMonitor(
    private val context: Context,
    private val logRepository: EventLogRepository = EventLogRepository.shared,
    private val backgroundRunner: (() -> Unit) -> Unit = DiagnosticExecutors::runBackground,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var started = false

    private val _snapshot = MutableStateFlow(BluetoothEnvironmentSnapshot())
    val snapshot: StateFlow<BluetoothEnvironmentSnapshot> = _snapshot.asStateFlow()

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            val btAdded = addedDevices.filter(::isBluetoothAudioDevice)
            if (btAdded.isNotEmpty()) {
                val entries = btAdded.map { dev ->
                    "Connected: ${dev.productName} (${deviceTypeLabel(dev.type)})" to
                        "id=${dev.id}, sink=${dev.isSink}, source=${dev.isSource}"
                }
                DiagnosticExecutors.background.invoke {
                    entries.forEach { (summary, details) ->
                        logRepository.record(
                            source = EventSource.BT_AUDIO_DEVICE,
                            summary = summary,
                            details = details,
                        )
                    }
                }
            }
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val btRemoved = removedDevices.filter(::isBluetoothAudioDevice)
            if (btRemoved.isNotEmpty()) {
                val entries = btRemoved.map { dev ->
                    "Disconnected: ${dev.productName} (${deviceTypeLabel(dev.type)})" to "id=${dev.id}"
                }
                DiagnosticExecutors.background.invoke {
                    entries.forEach { (summary, details) ->
                        logRepository.record(
                            source = EventSource.BT_AUDIO_DEVICE,
                            summary = summary,
                            details = details,
                        )
                    }
                }
            }
            refresh()
        }
    }

    fun start() {
        if (started) return
        started = true
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
    }

    fun refresh() {
        backgroundRunner {
            val hasPermission = BluetoothPermissions.hasBluetoothConnect(context)
            val routes = queryActiveBluetoothAudioRoutes()
            val bonded = if (hasPermission) queryBondedDevicesSafe() else emptyList()
            if (!started) return@backgroundRunner
            val updated = BluetoothEnvironmentSnapshot(
                hasBluetoothConnectPermission = hasPermission,
                activeAudioRoutes = routes,
                bondedDevices = bonded,
            )
            if (_snapshot.value != updated) {
                _snapshot.value = updated
            }
        }
    }

    private fun queryActiveBluetoothAudioRoutes(): List<AudioRouteInfo> {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs
            .filter(::isBluetoothAudioDevice)
            .map { info ->
                AudioRouteInfo(
                    id = info.id,
                    productName = info.productName?.toString()?.ifBlank { "Unnamed Bluetooth Audio" }
                        ?: "Unnamed Bluetooth Audio",
                    typeLabel = deviceTypeLabel(info.type),
                    isSink = info.isSink,
                )
            }
    }

    @SuppressLint("MissingPermission")
    private fun queryBondedDevicesSafe(): List<BondedBluetoothDeviceInfo> {
        val adapter = bluetoothManager?.adapter ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty()
                .map { device ->
                    BondedBluetoothDeviceInfo(
                        name = device.name ?: "Unnamed Device",
                        address = device.address ?: "Unknown",
                        deviceTypeLabel = bluetoothDeviceTypeLabel(device.type),
                        bondStateLabel = bondStateLabel(device.bondState),
                        device = device,
                    )
                }
                .sortedBy { it.name.lowercase() }
        } catch (se: SecurityException) {
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = "SecurityException reading bonded Bluetooth devices",
                details = se.message ?: "BLUETOOTH_CONNECT denied",
            )
            emptyList()
        }
    }

    private fun isBluetoothAudioDevice(info: AudioDeviceInfo): Boolean {
        return when (info.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        info.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
            } else {
                false
            }
        }
    }

    private fun deviceTypeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "SCO/HFP"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Headset"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE Speaker"
        else -> "Type($type)"
    }

    private fun bluetoothDeviceTypeLabel(type: Int): String = when (type) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "Classic"
        BluetoothDevice.DEVICE_TYPE_LE -> "BLE"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "Dual (Classic+LE)"
        else -> "Unknown($type)"
    }

    private fun bondStateLabel(state: Int): String = when (state) {
        BluetoothDevice.BOND_BONDED -> "Bonded"
        BluetoothDevice.BOND_BONDING -> "Bonding"
        BluetoothDevice.BOND_NONE -> "Not Bonded"
        else -> "State($state)"
    }
}

package com.speedcam.gps

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import java.util.UUID

/**
 * BLE-anslutning till GoPro via Open GoPro (v10.43).
 *
 * Ärlig gräns: en GoPro kan aldrig bli en CameraX-lins i appen.
 * Det här ger upptäckt (annonserad service 0xFEA6), anslutning och
 * synkad start/stopp av GoPro-inspelningen med appens inspelning.
 * Förhandsvisning/nedladdning går via GoPros Wi-Fi och är inte
 * implementerat ännu – filmen importeras i efterhand och får HUD
 * inbränd då. Allt är defensivt skrivet och OVERIFIERAT mot fysisk
 * kamera; fel rapporteras som status, aldrig som krasch.
 *
 * Behörigheter (BLUETOOTH_SCAN/CONNECT på Android 12+) begärs av
 * MainActivity innan scan/anslutning; anroparen ansvarar för det.
 */
@SuppressLint("MissingPermission")
class GoProBle(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onDevices: (List<BluetoothDevice>) -> Unit,
) {
    @Volatile
    var state: GoProLogic.GoProState = GoProLogic.GoProState.OFF
        private set

    private var gatt: BluetoothGatt? = null
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private val found = LinkedHashMap<String, BluetoothDevice>()
    private var scanning = false

    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val uuids = result.scanRecord?.serviceUuids?.map { it.uuid.toString() }
            if (!GoProLogic.isGoProAdvertisement(device.name, uuids)) return
            if (found.put(device.address, device) == null) {
                onDevices(found.values.toList())
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            state = GoProLogic.nextState(state, GoProLogic.GoProEvent.ERROR_OCCURRED)
            onStatus("scan_failed:$errorCode")
        }
    }

    /** Startar BLE-skanning filtrerad på GoPros FEA6-service. */
    fun startScan(): Boolean {
        val scanner = adapter?.bluetoothLeScanner ?: run {
            onStatus("bluetooth_off")
            return false
        }
        if (adapter?.isEnabled != true) {
            onStatus("bluetooth_off")
            return false
        }
        found.clear()
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(UUID.fromString(GoProLogic.SERVICE_UUID)))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        return runCatching {
            scanner.startScan(listOf(filter), settings, scanCallback)
            scanning = true
            state = GoProLogic.nextState(state, GoProLogic.GoProEvent.ENABLE)
            true
        }.getOrElse {
            onStatus("scan_failed:${it.message}")
            false
        }
    }

    fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    /** Ansluter till vald GoPro och letar upp kommandokarakteristiken. */
    fun connect(device: BluetoothDevice) {
        stopScan()
        disconnect()
        state = GoProLogic.nextState(state, GoProLogic.GoProEvent.DEVICE_FOUND)
        onStatus("connecting")
        gatt = runCatching {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.getOrElse {
            state = GoProLogic.nextState(state, GoProLogic.GoProEvent.ERROR_OCCURRED)
            onStatus("connect_failed")
            null
        }
    }

    fun disconnect() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        commandCharacteristic = null
        if (state == GoProLogic.GoProState.CONNECTED ||
            state == GoProLogic.GoProState.RECORDING ||
            state == GoProLogic.GoProState.CONNECTING
        ) {
            state = GoProLogic.nextState(state, GoProLogic.GoProEvent.DISCONNECTED)
        }
    }

    val isConnected: Boolean
        get() = state == GoProLogic.GoProState.CONNECTED ||
            state == GoProLogic.GoProState.RECORDING

    /** Synkad start: videoläge + shutter på. Sant om kommandot skickades. */
    fun startRecording(): Boolean {
        if (!isConnected) return false
        val sent = writeCommand(GoProLogic.videoModeCommand()) &&
            writeCommand(GoProLogic.shutterStartCommand())
        if (sent) {
            state = GoProLogic.nextState(state, GoProLogic.GoProEvent.RECORDING_STARTED)
            onStatus("recording")
        }
        return sent
    }

    /** Synkad stopp: shutter av. */
    fun stopRecording(): Boolean {
        if (!isConnected) return false
        val sent = writeCommand(GoProLogic.shutterStopCommand())
        if (sent) {
            state = GoProLogic.nextState(state, GoProLogic.GoProEvent.RECORDING_STOPPED)
            onStatus("connected")
        }
        return sent
    }

    private fun writeCommand(bytes: ByteArray): Boolean {
        val characteristic = commandCharacteristic ?: return false
        val currentGatt = gatt ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                currentGatt.writeCharacteristic(
                    characteristic, bytes,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                currentGatt.writeCharacteristic(characteristic)
            }
        }.getOrDefault(false)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    runCatching { gatt.discoverServices() }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    commandCharacteristic = null
                    state = GoProLogic.nextState(state, GoProLogic.GoProEvent.DISCONNECTED)
                    onStatus("disconnected")
                    runCatching { gatt.close() }
                    if (this@GoProBle.gatt === gatt) this@GoProBle.gatt = null
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val service = gatt.getService(UUID.fromString(GoProLogic.SERVICE_UUID))
            commandCharacteristic = service?.getCharacteristic(
                UUID.fromString(GoProLogic.COMMAND_CHARACTERISTIC_UUID))
            if (commandCharacteristic != null) {
                state = GoProLogic.nextState(state, GoProLogic.GoProEvent.CONNECTED)
                onStatus("connected")
            } else {
                state = GoProLogic.nextState(state, GoProLogic.GoProEvent.ERROR_OCCURRED)
                onStatus("connect_failed")
            }
        }
    }
}

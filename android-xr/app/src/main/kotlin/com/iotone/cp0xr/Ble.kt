package com.iotone.cp0xr

import android.Manifest
import android.annotation.SuppressLint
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
import android.content.pm.PackageManager
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import kotlin.coroutines.resume

const val TAG = "CP0XR"

class Sighting(val device: BluetoothDevice, val name: String, val rssi: Int)

/** Finds the Cardputer's CP0XR BLE service and reads the join URL from it. */
@SuppressLint("MissingPermission") // every entry point checks hasPermission()
class Ble(private val context: Context) {
    private val adapter get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun hasPermission() = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    fun isOn() = adapter?.isEnabled == true

    /** Every advertisement of the CP0XR service, until the collector stops. */
    fun scan(): Flow<Sighting> = callbackFlow {
        val scanner = if (hasPermission()) adapter?.bluetoothLeScanner else null
        if (scanner == null) {
            Log.i(TAG, "[ble] SCAN_UNAVAILABLE permission=${hasPermission()} on=${isOn()}")
            close(); return@callbackFlow
        }
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                trySend(Sighting(r.device, r.scanRecord?.deviceName ?: r.device.name ?: "Cardputer", r.rssi))
            }
            override fun onScanFailed(code: Int) { Log.i(TAG, "[ble] SCAN_FAILED $code"); close() }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        Log.i(TAG, "[ble] SCAN_STARTED")
        awaitClose { runCatching { scanner.stopScan(cb) }; Log.i(TAG, "[ble] SCAN_STOPPED") }
    }

    /** Connects, reads the URL characteristic and disconnects. Null on any failure. */
    suspend fun readUrl(device: BluetoothDevice): String? = suspendCancellableCoroutine { cont ->
        var gatt: BluetoothGatt? = null
        fun done(v: String?, why: String) {
            Log.i(TAG, "[ble] READ_DONE $why")
            runCatching { gatt?.disconnect(); gatt?.close() }
            if (cont.isActive) cont.resume(v)
        }
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                when {
                    state == BluetoothProfile.STATE_CONNECTED -> g.discoverServices()
                    state == BluetoothProfile.STATE_DISCONNECTED -> done(null, "disconnected status=$status")
                }
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val c = g.getService(SERVICE)?.getCharacteristic(URL_CHAR)
                if (c == null || !g.readCharacteristic(c)) done(null, "no URL characteristic (status=$status)")
            }
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) done(String(value, Charsets.UTF_8).trim(), "ok ${value.size} bytes")
                else done(null, "read status=$status")
            }
        }
        Log.i(TAG, "[ble] CONNECTING ${device.address}")
        gatt = device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
        cont.invokeOnCancellation { runCatching { gatt?.disconnect(); gatt?.close() } }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("c87fa74c-c680-4aca-823b-6c09809b292b")
        val URL_CHAR: UUID = UUID.fromString("c06d56af-5130-494e-ab50-9659be173b64")
        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    }
}

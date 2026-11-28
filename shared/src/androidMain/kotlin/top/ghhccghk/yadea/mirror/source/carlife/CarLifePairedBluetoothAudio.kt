package top.ghhccghk.yadea.mirror.source.carlife

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import top.ghhccghk.yadea.mirror.NavigationMirrorPairedBluetoothAudio
import top.ghhccghk.yadea.mirror.NavigationMirrorPairedBluetoothAudioDevice

internal class CarLifePairedBluetoothAudio(
    private val context: Context,
    scope: CoroutineScope,
) : AutoCloseable {
    data class Device(val address: String, val name: String)

    sealed interface Snapshot {
        data class Status(val value: NavigationMirrorPairedBluetoothAudio) : Snapshot
        data class Devices(val items: List<Device>) : Snapshot

        fun forMediaRoutes(mediaAddresses: Set<String>?): NavigationMirrorPairedBluetoothAudio = when (this) {
            is Status -> value
            is Devices -> NavigationMirrorPairedBluetoothAudio.Devices(items.map { device ->
                NavigationMirrorPairedBluetoothAudioDevice(device.name, mediaAddresses?.contains(device.address))
            })
        }
    }

    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)
    private val snapshots = MutableStateFlow<Snapshot>(Snapshot.Status(NavigationMirrorPairedBluetoothAudio.Loading))
    val state = snapshots.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }
    private val receiverRegistered = runCatching {
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Bluetooth broadcasts can come from the privileged Bluetooth app.
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
    }.onFailure { Log.w(TAG, "无法监听蓝牙设备变化", it) }.isSuccess

    private val reader = scope.launch {
        for (request in refreshRequests) snapshots.value = readSnapshot()
    }

    init {
        refresh()
    }

    fun refresh() {
        refreshRequests.trySend(Unit)
    }

    override fun close() {
        if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
        refreshRequests.close()
        reader.cancel()
    }

    @SuppressLint("MissingPermission")
    private fun readSnapshot(): Snapshot {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return Snapshot.Status(NavigationMirrorPairedBluetoothAudio.PermissionRequired)
        }
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: return Snapshot.Status(NavigationMirrorPairedBluetoothAudio.Unavailable)
            if (adapter.state != BluetoothAdapter.STATE_ON) {
                return Snapshot.Status(NavigationMirrorPairedBluetoothAudio.BluetoothOff)
            }
            Snapshot.Devices(adapter.bondedDevices
                .filter { it.isAudioDevice() }
                .map { device ->
                    val name = device.name?.trim().orEmpty().ifEmpty { "蓝牙音频设备" }
                    Device(device.address.uppercase(), name)
                }
                .sortedWith(compareBy<Device> { it.name.lowercase() }.thenBy { it.address }))
        } catch (_: SecurityException) {
            Snapshot.Status(NavigationMirrorPairedBluetoothAudio.PermissionRequired)
        } catch (error: RuntimeException) {
            Log.w(TAG, "读取已配对蓝牙音频设备失败", error)
            Snapshot.Status(NavigationMirrorPairedBluetoothAudio.Unavailable)
        }
    }

    @SuppressLint("MissingPermission")
    private fun BluetoothDevice.isAudioDevice(): Boolean {
        // Use cached service UUIDs and device class. Reading these does not discover or connect devices.
        if (uuids.orEmpty().any { it in AUDIO_SERVICE_UUIDS }) return true
        return when (bluetoothClass?.deviceClass) {
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER -> true
            else -> false
        }
    }

    private companion object {
        const val TAG = "CarLifeAudio"
        val AUDIO_SERVICE_UUIDS = setOf(
            ParcelUuid.fromString("0000110b-0000-1000-8000-00805f9b34fb"), // A2DP Audio Sink
            ParcelUuid.fromString("0000fdf0-0000-1000-8000-00805f9b34fb"), // Audio Streaming for Hearing Aids
            ParcelUuid.fromString("0000184e-0000-1000-8000-00805f9b34fb"), // LE Audio Stream Control Service
            ParcelUuid.fromString("00001854-0000-1000-8000-00805f9b34fb"), // Hearing Access Service
        )
    }
}

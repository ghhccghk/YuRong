package top.ghhccghk.yadea.wifi

import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.NetworkRequest
import android.net.ConnectivityManager
import android.net.wifi.WifiInfo
import android.net.Network
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Android WiFi 连接管理实现
 *
 * 基于 WifiManager / ConnectivityManager / WifiNetworkSpecifier
 */
class AndroidWifiConnectionManager(private val context: Context) : WifiConnectionManager {

    override val supportsScanAndConnect: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    override val supportsNetworkBoundSockets: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _connectionState = MutableStateFlow(WifiConnectionState.Disconnected)
    override val connectionState: StateFlow<WifiConnectionState> = _connectionState.asStateFlow()

    private val _currentNetwork = MutableStateFlow<WifiNetworkInfo?>(null)
    override val currentNetwork: StateFlow<WifiNetworkInfo?> = _currentNetwork.asStateFlow()

    private val _scanResults = MutableStateFlow<List<WifiNetworkInfo>>(emptyList())
    override val scanResults: StateFlow<List<WifiNetworkInfo>> = _scanResults.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _networkEvents = MutableSharedFlow<WifiNetworkEvent>(extraBufferCapacity = 16)
    override val networkEvents: Flow<WifiNetworkEvent> = _networkEvents.asSharedFlow()

    override val isAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && wifiManager.isWifiEnabled
    override val isEnabled: Boolean get() = wifiManager.isWifiEnabled
    @Volatile private var activeNetwork: Network? = null
    @Volatile private var activeNetworkCallback: ConnectivityManager.NetworkCallback? = null
    override val activeNetworkHandle: Any? get() = activeNetwork

    override suspend fun scan(timeoutMs: Long) {
        if (!isEnabled) {
            _networkEvents.tryEmit(WifiNetworkEvent.Error("请先开启手机 Wi-Fi"))
            return
        }
        _isScanning.value = true
        _connectionState.value = WifiConnectionState.Scanning
        _scanResults.value = emptyList()
        try {
            withContext(Dispatchers.IO) { wifiManager.startScan() }
            kotlinx.coroutines.delay(timeoutMs.coerceAtMost(4_000L))
            @Suppress("DEPRECATION")
            val results = withContext(Dispatchers.IO) { wifiManager.scanResults.map {
                WifiNetworkInfo(
                    ssid = it.SSID?.removeSurrounding("\"") ?: "",
                    bssid = it.BSSID ?: "",
                    rssi = it.level,
                    frequency = it.frequency,
                    security = parseSecurity(it.capabilities),
                )
            } }
            _scanResults.value = results
            _networkEvents.tryEmit(WifiNetworkEvent.ScanResults(results))
        } catch (error: SecurityException) {
            _networkEvents.tryEmit(WifiNetworkEvent.Error("缺少 Wi-Fi 扫描权限"))
        } finally {
            _isScanning.value = false
            if (_connectionState.value == WifiConnectionState.Scanning) {
                _connectionState.value = WifiConnectionState.Disconnected
            }
        }
    }

    override suspend fun connect(ssid: String, password: String?, bssid: String?): Boolean {
        return connect(WifiProfile(ssid, password, bssid))
    }

    override suspend fun connect(profile: WifiProfile): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _connectionState.value = WifiConnectionState.Failed
            _networkEvents.tryEmit(WifiNetworkEvent.Error("当前 Android 版本不支持应用内 AP 网络连接"))
            return false
        }
        if (profile.password.isNullOrBlank()) {
            _connectionState.value = WifiConnectionState.Failed
            _networkEvents.tryEmit(WifiNetworkEvent.Error("AP 密码不可用"))
            return false
        }
        activeNetwork = null
        activeNetworkCallback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        activeNetworkCallback = null
        _connectionState.value = WifiConnectionState.Connecting
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(profile.ssid)
            .apply {
                if (profile.bssid != null) setBssid(android.net.MacAddress.fromString(profile.bssid))
                profile.password?.let { setWpa2Passphrase(it) }
            }
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        return try {
            withTimeoutOrNull(30_000L) {
                suspendCancellableCoroutine { continuation ->
                    val resumed = AtomicBoolean(false)
                    val networkCallback = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            activeNetwork = network
                            _connectionState.value = WifiConnectionState.Connected
                            val connected = WifiNetworkInfo(profile.ssid, profile.bssid.orEmpty())
                            _currentNetwork.value = connected
                            _networkEvents.tryEmit(WifiNetworkEvent.Connected(connected))
                            if (resumed.compareAndSet(false, true) && continuation.isActive) {
                                continuation.resume(true)
                            }
                        }
                        override fun onUnavailable() {
                            activeNetwork = null
                            _connectionState.value = WifiConnectionState.Failed
                            _networkEvents.tryEmit(WifiNetworkEvent.Error("系统未能连接到车辆 AP"))
                            if (resumed.compareAndSet(false, true) && continuation.isActive) {
                                continuation.resume(false)
                            }
                            runCatching { connectivityManager.unregisterNetworkCallback(this) }
                            if (activeNetworkCallback === this) activeNetworkCallback = null
                        }
                        override fun onLost(network: Network) {
                            if (activeNetwork == network) {
                                activeNetwork = null
                                _connectionState.value = WifiConnectionState.Disconnected
                                _currentNetwork.value = null
                                _networkEvents.tryEmit(WifiNetworkEvent.Disconnected)
                            }
                        }
                    }
                    activeNetworkCallback = networkCallback
                    continuation.invokeOnCancellation {
                        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
                        if (activeNetworkCallback === networkCallback) activeNetworkCallback = null
                    }
                    connectivityManager.requestNetwork(request, networkCallback, 30_000)
                }
            } ?: run {
                activeNetwork = null
                _connectionState.value = WifiConnectionState.Failed
                _networkEvents.tryEmit(WifiNetworkEvent.Error("连接车辆 AP 超时"))
                false
            }
        } catch (e: Exception) {
            activeNetwork = null
            _connectionState.value = WifiConnectionState.Failed
            _networkEvents.tryEmit(WifiNetworkEvent.Error(e.message ?: "连接失败"))
            false
        }
    }

    override suspend fun disconnect() {
        _connectionState.value = WifiConnectionState.Disconnecting
        activeNetworkCallback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        activeNetworkCallback = null
        activeNetwork = null
        _connectionState.value = WifiConnectionState.Disconnected
        _currentNetwork.value = null
    }

    override suspend fun getLocalIpAddress(): String? {
        @Suppress("DEPRECATION")
        return if (wifiManager.connectionInfo != null) {
            val ip = wifiManager.connectionInfo.ipAddress
            String.format("%d.%d.%d.%d", ip and 0xFF, ip shr 8 and 0xFF, ip shr 16 and 0xFF, ip shr 24 and 0xFF)
        } else null
    }

    override fun close() {
        activeNetworkCallback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        activeNetworkCallback = null
        activeNetwork = null
    }

    private fun parseSecurity(capabilities: String?): WifiSecurity {
        return when {
            capabilities == null -> WifiSecurity.Open
            capabilities.contains("WPA3") -> WifiSecurity.WPA3_PSK
            capabilities.contains("WPA2") -> WifiSecurity.WPA2_PSK
            capabilities.contains("WPA") -> WifiSecurity.WPA_PSK
            capabilities.contains("WEP") -> WifiSecurity.WEP
            else -> WifiSecurity.Open
        }
    }
}

actual fun createWifiConnectionManager(): WifiConnectionManager {
    throw UnsupportedOperationException("AndroidWifiConnectionManager requires Context; instantiate directly")
}

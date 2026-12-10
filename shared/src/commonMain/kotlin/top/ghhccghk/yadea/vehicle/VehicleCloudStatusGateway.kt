package top.ghhccghk.yadea.vehicle

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import top.ghhccghk.yadea.auth.Crypto
import top.ghhccghk.yadea.auth.GatewaySigner
import top.ghhccghk.yadea.network.GatewayClientInfo
import top.ghhccghk.yadea.network.GatewayRequestHeaders
import top.ghhccghk.yadea.network.HttpRequest
import top.ghhccghk.yadea.network.HttpTransport
import top.ghhccghk.yadea.network.JsonSupport
import top.ghhccghk.yadea.network.NetworkLog
import kotlin.math.round

/**
 * 部分车型的 `remainingMileage` 以 10 米为单位，原实现按 0.1 km 放大后
 * 会出现 2867.4 km 这种明显不可能的值。按电动自行车合理上限做归一化。
 */
internal fun normalizeRangeKm(value: Float): Float =
    if (value > 500f) value / 100f else value

internal fun normalizeRangeText(raw: String): String {
    val value = raw.trim().toFloatOrNull() ?: return raw
    val normalized = normalizeRangeKm(value)
    if (normalized == value) return raw
    val rounded = round(normalized * 10f) / 10f
    return if (rounded == rounded.toInt().toFloat()) {
        rounded.toInt().toString()
    } else {
        rounded.toString()
    }
}

/**
 * `bikeRealStatus/getVehRealStatus` 的界面子集。
 *
 * 原 App 用 `VehicleStatusBean.totalMileage/remMileage/currentOdoValue`
 * 在未连接 BLE 时展示最近一次云端状态。
 */
data class VehicleCloudStatus(
    val remainingMileage: String = "",
    val totalMileage: String = "",
    val currentOdoValue: Float? = null,
    val soc: Int? = null,
    val soc1: String = "",
    val soc2: String = "",
    val leftFrontPressure: String = "",
    val leftRearPressure: String = "",
    val leftFrontTireTemp: Int? = null,
    val leftRearTireTemp: Int? = null,
    val leftFrontPressureWarning: Int? = null,
    val leftRearPressureWarning: Int? = null,
    val lowBatTelWarning: Int? = null,
    val lowBatWarningStartTime: String = "",
    val lowBatWarningEndTime: String = "",
    val positioningFunc: Int? = null,
    val lossState: Int? = null,
    val gpsLocationTime: Long? = null,
    val onlineState: Boolean? = null,
    val powerState: Int? = null,
    val rideStatus: Int? = null,
    val lockStatus: Int? = null,
    val chargingStatus: Int? = null,
    val powerDown: Int? = null,
    val bmsFault: Int? = null,
    val sleepMode: Int? = null,
    val totalVoltage: String = "",
    val totalCurrent: String = "",
    val ambientTemperature: String = "",
    val maxBatteryTemperature: String = "",
    val minBatteryTemperature: String = "",
    val mosTemperature: String = "",
    val remainChargeMinutes: String = "",
    val gsmSignal: String = "",
    val gpsSignal: String = "",
    val collectTime: Long? = null,
    val gpsLongitude: String = "",
    val gpsLatitude: String = "",
    val tireStatus: Int? = null,
    val realtimeChargeWatt: Int? = null,
    val innerSoc: Int? = null,
    val iotBatteryVoltage: String = "",
    val iotBatteryCapacity: Int? = null,
    val mapImei: String = "",
    val mapMcc: String = "",
    val mapMnc: String = "",
    val baseStationCount: Int = 0,
    val batteryTotalCount: Int? = null,
    val doorLockStatus: Int? = null,
)

interface VehicleCloudStatusGateway {
    suspend fun load(vin: String): VehicleCloudStatus?
}

class YadeaVehicleCloudStatusGateway(
    private val transport: HttpTransport,
    private val tokenProvider: () -> String,
    private val loginIdProvider: () -> String = { "" },
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val clientInfoProvider: () -> GatewayClientInfo = { GatewayClientInfo() },
    private val timestampProvider: () -> Long = { 0L },
) : VehicleCloudStatusGateway {

    override suspend fun load(vin: String): VehicleCloudStatus? {
        val token = tokenProvider().trim()
        val normalizedVin = vin.trim()
        if (token.isBlank() || normalizedVin.isBlank()) return null
        val businessJson = """{"_gateway":"True","vin":"${escape(normalizedVin)}"}"""
        val signedQuery = GatewaySigner.formBody(businessJson, timestampProvider())
        val url = baseUrl + PATH + "?" + signedQuery
        val headers = GatewayRequestHeaders.build(
            clientInfo = clientInfoProvider(),
            deviceId = loginIdProvider(),
            token = token,
        )
        NetworkLog.write("CLOUD_STATUS -> GET $url")
        val response = transport.execute(
            HttpRequest(method = "GET", url = url, headers = headers),
        ) ?: run {
            NetworkLog.write("CLOUD_STATUS !! no response")
            return null
        }
        if (response.status !in 200..299) {
            NetworkLog.write("CLOUD_STATUS !! http ${response.status}")
            return null
        }
        val decoded = Crypto.urlDecode(response.body.trim())
        val plain = Crypto.aesEcbPkcs5Decrypt(GatewaySigner.AES_KEY, decoded) ?: decoded
        NetworkLog.write("CLOUD_STATUS plain ${NetworkLog.maskSensitive(plain)}")
        if (JsonSupport.boolean(plain, "success") == false) {
            NetworkLog.write("CLOUD_STATUS !! business failure")
            return null
        }
        val data = JsonSupport.objectField(plain, "data") ?: return null
        val rawRange = text(data, "remMileage")
        val rawRangeValue = rawRange.toFloatOrNull()
        val mapLocation = JsonSupport.objectField(data, "mapLocation")
        val status = VehicleCloudStatus(
            // 超大的 remMileage 不能当公里数展示；估算接口失败时宁可显示空。
            remainingMileage = if (rawRangeValue != null && rawRangeValue > 500f) {
                ""
            } else {
                normalizeRangeText(rawRange)
            },
            totalMileage = text(data, "totalMileage"),
            currentOdoValue = text(data, "currentOdoValue").toFloatOrNull(),
            soc = intValue(data, "totalSoc")
                ?: intValue(data, "soc1"),
            soc1 = JsonSupport.string(data, "soc1").orEmpty(),
            soc2 = JsonSupport.string(data, "soc2").orEmpty(),
            leftFrontPressure = text(data, "leftFrontPressure"),
            leftRearPressure = text(data, "leftRearPressure"),
            leftFrontTireTemp = JsonSupport.int(data, "leftFrontTireTemp")
                ?: text(data, "leftFrontTireTemp").toIntOrNull(),
            leftRearTireTemp = JsonSupport.int(data, "leftRearTireTemp")
                ?: text(data, "leftRearTireTemp").toIntOrNull(),
            leftFrontPressureWarning = JsonSupport.int(data, "leftFrontPressureWarning")
                ?: text(data, "leftFrontPressureWarning").toIntOrNull(),
            leftRearPressureWarning = JsonSupport.int(data, "leftRearPressureWarning")
                ?: text(data, "leftRearPressureWarning").toIntOrNull(),
            lowBatTelWarning = JsonSupport.int(data, "lowBatTelWarning")
                ?: text(data, "lowBatTelWarning").toIntOrNull(),
            lowBatWarningStartTime = text(data, "lowBatWarningStartTime"),
            lowBatWarningEndTime = text(data, "lowBatWarningEndTime"),
            positioningFunc = JsonSupport.int(data, "positioningFunc")
                ?: text(data, "positioningFunc").toIntOrNull(),
            lossState = JsonSupport.int(data, "lossState")
                ?: text(data, "lossState").toIntOrNull(),
            gpsLocationTime = JsonSupport.numberText(data, "gpsLocationTime")?.toLongOrNull(),
            onlineState = JsonSupport.boolean(data, "onlineState"),
            powerState = intValue(data, "powerState"),
            rideStatus = intValue(data, "rideStatus"),
            lockStatus = intValue(data, "lockStatus"),
            chargingStatus = intValue(data, "chgStatus"),
            powerDown = intValue(data, "powerDown"),
            bmsFault = intValue(data, "bmsFault"),
            sleepMode = intValue(data, "sleepMode"),
            totalVoltage = text(data, "volt"),
            totalCurrent = text(data, "cur"),
            ambientTemperature = text(data, "ambientTemp"),
            maxBatteryTemperature = text(data, "maxTemp1"),
            minBatteryTemperature = text(data, "minTemp1"),
            mosTemperature = text(data, "mosTemp1"),
            remainChargeMinutes = text(data, "remainChgTime1"),
            gsmSignal = text(data, "gsmSignal"),
            gpsSignal = text(data, "gpsSignal"),
            collectTime = JsonSupport.numberText(data, "collectTime")?.toLongOrNull(),
            gpsLongitude = text(data, "gpsLon"),
            gpsLatitude = text(data, "gpsLat"),
            tireStatus = intValue(data, "tireStatus"),
            realtimeChargeWatt = intValue(data, "realTimeChargeWatt"),
            innerSoc = intValue(data, "innerSoc"),
            iotBatteryVoltage = text(data, "iotInnerLittleBatteryVolt"),
            iotBatteryCapacity = intValue(data, "iotInnerLittleBatteryCapacity"),
            mapImei = mapLocation?.let { text(it, "imei") }.orEmpty(),
            mapMcc = mapLocation?.let { text(it, "mcc") }.orEmpty(),
            mapMnc = mapLocation?.let { text(it, "mnc") }.orEmpty(),
            baseStationCount = mapLocation
                ?.let { JsonSupport.arrayObjects(it, "baseStations").size }
                ?: 0,
            batteryTotalCount = intValue(data, "batteryTotalCount"),
            doorLockStatus = intValue(data, "doorLockStatus"),
        )
        // 云端状态常常只给 totalSoc，soc1/soc2 为空；估算接口仍可用总 SOC 计算。
        val estimateSoc1 = status.soc1.ifBlank { status.soc?.toString().orEmpty() }
        val estimateSoc2 = status.soc2.ifBlank { "0" }
        val estimated = loadEstimatedMileage(normalizedVin, estimateSoc1, estimateSoc2)
        NetworkLog.write(
            "CLOUD_STATUS values rem=${status.remainingMileage} " +
                "estimate=${estimated.orEmpty()} total=${status.totalMileage} " +
                "odo=${status.currentOdoValue} soc=${status.soc} " +
                "soc1=${estimateSoc1} soc2=${estimateSoc2} " +
                "front=${status.leftFrontPressure} rear=${status.leftRearPressure} " +
                "frontWarn=${status.leftFrontPressureWarning} " +
                "rearWarn=${status.leftRearPressureWarning}",
        )
        return status.copy(remainingMileage = estimated ?: status.remainingMileage)
    }

    /**
     * 原 App 首页的剩余续航来自 `estimateMileage/cal2`：
     * `RemainingMileageData.estimateMileage`，而不是 `remMileage`。
     */
    private suspend fun loadEstimatedMileage(
        vin: String,
        soc1: String,
        soc2: String,
    ): String? {
        if (soc1.isBlank()) return null
        val businessJson = sortedJson(
            mapOf(
                "_gateway" to "True",
                "soc1" to soc1,
                "soc2" to soc2.ifBlank { "0" },
                "vin" to vin,
            ),
        )
        val url = baseUrl + ESTIMATE_PATH + "?" +
            GatewaySigner.formBody(businessJson, timestampProvider())
        val headers = GatewayRequestHeaders.build(
            clientInfo = clientInfoProvider(),
            deviceId = loginIdProvider(),
            token = tokenProvider().trim(),
        )
        val response = transport.execute(
            HttpRequest(method = "GET", url = url, headers = headers),
        ) ?: return null
        if (response.status !in 200..299) return null
        val decoded = Crypto.urlDecode(response.body.trim())
        val plain = Crypto.aesEcbPkcs5Decrypt(GatewaySigner.AES_KEY, decoded) ?: decoded
        if (JsonSupport.boolean(plain, "success") == false) return null
        val data = JsonSupport.objectField(plain, "data") ?: plain
        val estimate = JsonSupport.numberText(data, "estimateMileage")
            ?.toDoubleOrNull()
            ?: JsonSupport.string(data, "estimateMileage")?.toDoubleOrNull()
            ?: return null
        val rounded = round(estimate.toFloat() * 10f) / 10f
        return if (rounded == rounded.toInt().toFloat()) {
            rounded.toInt().toString()
        } else {
            rounded.toString()
        }
    }

    private fun sortedJson(fields: Map<String, String>): String = buildString {
        append('{')
        fields.keys.sorted().forEachIndexed { index, key ->
            if (index > 0) append(',')
            append('"').append(key).append("\":\"")
                .append(fields.getValue(key).replace("\\", "\\\\").replace("\"", "\\\""))
                .append('"')
        }
        append('}')
    }

    private fun text(json: String, key: String): String =
        JsonSupport.string(json, key)
            ?: JsonSupport.numberText(json, key)
            ?: ""

    /**
     * 云端 DTO 的 Integer 字段经 Gson 反序列化时可接受 `"73"`、`"73.0"`。
     * 本地解析器不能只接受 JSON number，否则有云端 SOC 时仍会被当成空值。
     */
    private fun intValue(json: String, key: String): Int? =
        parseLooseInt(JsonSupport.numberText(json, key))
            ?: parseLooseInt(JsonSupport.string(json, key))

    private fun parseLooseInt(raw: String?): Int? {
        val normalized = raw
            ?.trim()
            ?.removeSuffix("%")
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: return null
        return normalized.toIntOrNull()
            ?: normalized.toDoubleOrNull()
                ?.takeIf { it.isFinite() }
                ?.toInt()
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        const val PATH = "bikeRealStatus/getVehRealStatus"
        const val ESTIMATE_PATH = "vehiclebase/estimateMileage/cal2"
        const val DEFAULT_BASE_URL = "https://gw.yadeaiot.com.cn/api/app/"
    }
}

class VehicleCloudStatusController(
    private val gateway: VehicleCloudStatusGateway,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<VehicleCloudStatus?>(null)
    val state: StateFlow<VehicleCloudStatus?> = _state.asStateFlow()
    private var job: Job? = null
    private var activeVin: String? = null
    private var pendingVin: String? = null
    private var stateVin: String? = null

    /** 刷新失败时保留上一次云端状态，避免未连接 BLE 时页面闪回空值。 */
    fun refresh(vin: String) {
        val normalizedVin = vin.trim()
        if (normalizedVin.isBlank()) return
        if (activeVin == normalizedVin && pendingVin == null && job?.isActive == true) return
        if (job?.isActive == true) {
            pendingVin = normalizedVin
            if (stateVin != normalizedVin) {
                stateVin = normalizedVin
                _state.value = null
            }
            return
        }
        if (stateVin != normalizedVin) {
            stateVin = normalizedVin
            _state.value = null
        }
        activeVin = normalizedVin
        job = scope.launch {
            var vinToLoad: String? = normalizedVin
            while (true) {
                val requestedVin = vinToLoad ?: break
                activeVin = requestedVin
                val result = runCatching { gateway.load(requestedVin) }.getOrNull()
                if (pendingVin == null && stateVin == requestedVin && result != null) {
                    _state.value = result
                }
                vinToLoad = pendingVin
                pendingVin = null
            }
            activeVin = null
        }
    }
}

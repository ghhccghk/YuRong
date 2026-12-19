package top.ghhccghk.yadea.ota

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.ghhccghk.yadea.ble.BleAdapter
import top.ghhccghk.yadea.ble.BleConnectionState
import top.ghhccghk.yadea.vehicle.Ttp
import top.ghhccghk.yadea.vehicle.TtpInfo
import top.ghhccghk.yadea.vehicle.VehicleBleConstants
import top.ghhccghk.yadea.vehicle.VehicleBleProtocolVersion
import top.ghhccghk.yadea.vehicle.VehicleDeviceInfo
import top.ghhccghk.yadea.vehicle.VehicleFrame
import top.ghhccghk.yadea.vehicle.VehicleProfile
import top.ghhccghk.yadea.vehicle.VehicleStatusOrigin
import top.ghhccghk.yadea.vehicle.VehicleStatusSource
import top.ghhccghk.yadea.vehicle.hexToBytes

enum class OtaComponent(val label: String) {
    Controller("控制器"), Battery("电池"), Instrument("仪表"),
    Vehicle("整车"), Bluetooth("蓝牙模块"), Iot("车联网模块"),
    Alarm("防盗器"), Nfc("NFC 模块"),
}

data class OtaComponentReading(
    val component: OtaComponent,
    val version: String?,
    val firmwareCode: String? = null,
    val hardwareVersion: String? = null,
    val firmwareAddress: String? = null,
    val hardwarePartNumber: String? = null,
    val vendorCode: String? = null,
    val batchCode: String? = null,
    val serialNumber: String? = null,
) {
    internal fun canUploadVersion(usesStaticInfo: Boolean): Boolean =
        !firmwareCode.isNullOrBlank() && when (component) {
            OtaComponent.Vehicle, OtaComponent.Bluetooth -> true
            OtaComponent.Nfc -> usesStaticInfo
            else -> false
        }
}

data class OtaPrecheckSnapshot(
    val vin: String,
    val modelNo: String,
    val recordedAt: String,
    val protocolVersion: String?,
    val readings: List<OtaComponentReading>,
    val staticInfoStatus: String,
    val usesStaticInfo: Boolean,
) {
    internal fun toJson(): String = otaJson(
        "vin" to vin,
        "modelNo" to modelNo,
        "recordedAt" to recordedAt,
        "protocolVersion" to protocolVersion,
        "staticInfoStatus" to staticInfoStatus,
        "components" to readings.map { reading ->
            otaJson(
                "component" to reading.component.name,
                "version" to reading.version,
                "firmwareCode" to reading.firmwareCode,
                "hardwareVersion" to reading.hardwareVersion,
                "firmwareAddress" to reading.firmwareAddress,
                "hardwarePartNumber" to reading.hardwarePartNumber,
                "vendorCode" to reading.vendorCode,
                "batchCode" to reading.batchCode,
                "serialNumber" to reading.serialNumber,
            )
        },
    ).text

    internal fun uploadBody(): String? = otaFirmwareUploadBody(vin, modelNo, readings, usesStaticInfo)
}

private fun otaFirmwareUploadBody(
    vin: String,
    modelNo: String,
    readings: List<OtaComponentReading>,
    usesStaticInfo: Boolean,
): String? {
    val firmware = readings.mapNotNull { reading ->
        if (!reading.canUploadVersion(usesStaticInfo)) return@mapNotNull null
        val version = reading.version?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val code = reading.firmwareCode.orEmpty()
        val isBluetooth = reading.component == OtaComponent.Bluetooth
        otaJson(
            "vin" to vin,
            "modelNo" to modelNo,
            "source" to 3,
            "supplierCode" to if (isBluetooth) code else "",
            "firmwareCode" to if (isBluetooth) "" else code,
            "firmwareVersion" to version,
            "firmwareAddress" to if (usesStaticInfo) reading.firmwareAddress.orEmpty() else null,
            "moduleCode" to if (usesStaticInfo) "" else null,
        )
    }
    if (firmware.isEmpty()) return null
    val material = readings.filter { it.component == OtaComponent.Nfc }.mapNotNull { reading ->
        val fields = listOf(
            "firmwareAddress" to reading.firmwareAddress,
            "vendorCode" to reading.vendorCode,
            "hardwarePartNumber" to reading.hardwarePartNumber,
            "batchCode" to reading.batchCode,
            "pipeliningCode" to reading.serialNumber,
            "hardwareVersion" to reading.hardwareVersion,
        )
        if (fields.any { it.second.isNullOrBlank() }) return@mapNotNull null
        otaJson("vin" to vin, "type" to "3", "chargerFlag" to "1", *fields.toTypedArray())
    }
    return otaJson(
        "_gateway" to "True",
        "bikeFirmwareUploadDTOSet" to otaJsonValue(firmware),
        "materielList" to if (usesStaticInfo) otaJsonValue(material) else null,
    ).text
}

data class OtaPrecheckTaskResult(
    val hasTask: Boolean,
    val packages: List<OtaPackage>,
    val firmwareVersions: List<OtaFirmwareVersion> = emptyList(),
)

internal fun OtaComponentReading.matchCloudFirmware(versions: List<OtaFirmwareVersion>): OtaFirmwareVersion? {
    val code = firmwareCode?.takeIf(String::isNotBlank) ?: return null
    val address = firmwareAddress?.takeIf(String::isNotBlank)
    return versions.distinct().singleOrNull { cloud ->
        val cloudCode = if (component == OtaComponent.Bluetooth) cloud.supplierCode else cloud.firmwareCode
        cloudCode == code && (address == null || cloud.firmwareAddress.equals(address, ignoreCase = true))
    }
}

enum class OtaPrecheckUploadResult(val label: String) {
    Accepted("已上报"), Failed("上报失败"), Skipped("没有可上报的实测版本"),
}

fun interface OtaArchiveStore {
    suspend fun write(vin: String, extension: String, content: ByteArray): String
}

class OtaVersionOverrides {
    private val byVin = mutableMapOf<String, Map<OtaComponent, String>>()

    internal fun read(vin: String): Map<OtaComponent, String> = byVin[vin].orEmpty()

    internal fun update(vin: String, component: OtaComponent, version: String): Map<OtaComponent, String> {
        val current = read(vin)
        val updated = if (version.isBlank()) current - component else current + (component to version)
        if (updated.isEmpty()) byVin.remove(vin) else byVin[vin] = updated
        return updated
    }
}

class OtaBlePrecheck(
    private val adapter: BleAdapter,
    private val source: VehicleStatusSource,
    private val deviceInfo: () -> VehicleDeviceInfo,
    private val vehicleReady: () -> Boolean,
) {
    val connectionState get() = adapter.connectionState

    fun isReady(vin: String): Boolean = liveTtp(vin) != null

    suspend fun read(profile: VehicleProfile, recordedAt: String): OtaPrecheckSnapshot {
        val ttp = checkNotNull(liveTtp(profile.vin)) { "请连接当前车辆并等待实时状态" }
        val info = deviceInfo()
        val supportsStaticInfo = ttp.protocolPrimaryVersionCode >= 2 &&
            ttp.protocolSecondaryVersionCode >= 0x1B
        val parts = if (supportsStaticInfo) readParts(profile) else emptyList()
        val status = when {
            !supportsStaticInfo -> "当前协议使用整车状态与设备信息"
            parts.any { it.component == OtaComponent.Nfc } -> "已收到静态部件回执"
            else -> "静态部件查询超时，保留已读数据"
        }
        return OtaPrecheckSnapshot(
            vin = profile.vin,
            modelNo = profile.modelNo,
            recordedAt = recordedAt,
            protocolVersion = versionOf(ttp.protocolPrimaryVersionCode, ttp.protocolSecondaryVersionCode),
            readings = listOf(
                OtaComponentReading(
                    component = OtaComponent.Vehicle,
                    version = versionOf(ttp.softwarePrimaryVersionCode, ttp.softwareSecondaryVersionCode),
                    firmwareCode = ttp.extended.otaCode.takeIf { it >= 0 }?.toString(),
                ),
                OtaComponentReading(
                    component = OtaComponent.Bluetooth,
                    version = info.firmwareVersion,
                    firmwareCode = info.manufacturer,
                    hardwareVersion = info.hardwareVersion,
                ),
            ) + parts,
            staticInfoStatus = status,
            usesStaticInfo = supportsStaticInfo,
        )
    }

    private fun liveTtp(vin: String): TtpInfo? {
        if (vin.isBlank() || !vehicleReady() || adapter.connectionState.value != BleConnectionState.Ready) {
            return null
        }
        return source.observation.value
            ?.takeIf { it.vin == vin && it.origin == VehicleStatusOrigin.LIVE_TTP }
            ?.info
    }

    private suspend fun readParts(profile: VehicleProfile): List<OtaComponentReading> = coroutineScope {
        // Command 0xDE in BleBicycleCommandManager, sent by wi.M over the V1 status channel.
        val frame = checkNotNull(VehicleFrame.build(
            VehicleFrame.ORDER_ID,
            VehicleBleProtocolVersion.ORIGINAL_APP_PREFIX + profile.bikeBondTypeHex + "FFFF0E" + "FF".repeat(22),
        )?.hexToBytes())
        val parts = mutableMapOf<OtaComponent, OtaComponentReading>()
        val nfcResponse = Channel<Unit>(Channel.CONFLATED)
        var queryStarted = false
        val receiver = launch(start = CoroutineStart.UNDISPATCHED) {
            adapter.notifications.collect { notification ->
                if (queryStarted &&
                    notification.serviceUuid.equals(VehicleBleConstants.SERVICE_NOTIFY_V1, ignoreCase = true) &&
                    notification.characteristicUuid.equals(VehicleBleConstants.CHAR_NOTIFY_ENABLE_V1, ignoreCase = true)
                ) {
                    parseOtaComponent(notification.data)?.let {
                        parts[it.component] = it
                        if (it.component == OtaComponent.Nfc) nfcResponse.trySend(Unit)
                    }
                }
            }
        }
        try {
            repeat(3) {
                check(isReady(profile.vin)) { "蓝牙会话已结束" }
                withTimeoutOrNull(2_000) {
                    queryStarted = true
                    val sent = adapter.writeCharacteristic(
                        VehicleBleConstants.SERVICE_NOTIFY_V1,
                        VehicleBleConstants.CHAR_STATUS_QUERY_V1,
                        frame,
                        withResponse = false,
                    )
                    if (sent) nfcResponse.receive()
                }
                if (OtaComponent.Nfc in parts) return@coroutineScope parts.values.toList()
            }
            parts.values.toList()
        } finally {
            receiver.cancel()
            nfcResponse.close()
        }
    }
}

/** Notification dispatch in wi$d and field offsets in TtpParseUtils.x. */
internal fun parseOtaComponent(data: ByteArray): OtaComponentReading? {
    if (data.size < 0x14) return null
    val component = when (Ttp.m(data, 2)) {
        0xB0 -> OtaComponent.Iot
        0xB1 -> OtaComponent.Battery
        0xB2 -> OtaComponent.Controller
        0xB3 -> OtaComponent.Alarm
        0xB4 -> OtaComponent.Instrument
        0xB8 -> OtaComponent.Nfc
        else -> return null
    }
    val version = versionOf(Ttp.m(data, 0x09), Ttp.m(data, 0x08)) ?: return null
    fun ascii(offsets: Iterable<Int>) = buildString {
        for (offset in offsets) {
            val code = Ttp.m(data, offset)
            if (code in 0x20..0x7E) append(code.toChar())
        }
    }.takeIf { it.isNotBlank() }

    return OtaComponentReading(
        component = component,
        version = version,
        firmwareCode = Ttp.H(data, 0x12, 0x13).takeIf { it >= 0 }?.toString(),
        hardwareVersion = Ttp.m(data, 4).takeIf { it >= 0 }?.toString(),
        firmwareAddress = "0xE7".takeIf { component == OtaComponent.Nfc },
        hardwarePartNumber = ascii(0x25 downTo 0x17),
        vendorCode = ascii(0x2C downTo 0x28),
        batchCode = ascii(0x36 downTo 0x2F),
        serialNumber = ascii(0x3C downTo 0x37),
    )
}

private fun versionOf(major: Int, minor: Int): String? =
    "$major.$minor".takeIf { major >= 0 && minor >= 0 }

internal class OtaJsonObject(val text: String)

internal fun otaJson(vararg fields: Pair<String, Any?>): OtaJsonObject = OtaJsonObject(
    fields.filter { it.second != null }.joinToString(prefix = "{", postfix = "}") { (key, value) ->
        otaJsonValue(key) + ":" + otaJsonValue(value)
    },
)

internal fun otaJsonValue(value: Any?): String = when (value) {
    is OtaJsonObject -> value.text
    is List<*> -> value.joinToString(prefix = "[", postfix = "]", transform = ::otaJsonValue)
    is Number, is Boolean -> value.toString()
    null -> "null"
    else -> buildString {
        append('"')
        for (character in value.toString()) {
            when (character) {
                '"', '\\' -> append('\\').append(character)
                in '\u0000'..'\u001F' -> append("\\u").append(character.code.toString(16).padStart(4, '0'))
                else -> append(character)
            }
        }
        append('"')
    }
}

internal suspend fun <T> otaAttempt(block: suspend () -> T): T? = try {
    block().also { kotlin.coroutines.coroutineContext.ensureActive() }
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}

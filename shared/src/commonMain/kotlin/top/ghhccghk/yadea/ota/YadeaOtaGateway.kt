package top.ghhccghk.yadea.ota

import top.ghhccghk.yadea.auth.GatewaySigner
import top.ghhccghk.yadea.auth.Crypto
import top.ghhccghk.yadea.network.HttpRequest
import top.ghhccghk.yadea.network.HttpTransport
import top.ghhccghk.yadea.network.JsonSupport
import top.ghhccghk.yadea.network.GatewayClientInfo
import top.ghhccghk.yadea.network.GatewayRequestHeaders
import top.ghhccghk.yadea.network.NetworkLog
import top.ghhccghk.yadea.vehicle.VehicleProfile
import top.ghhccghk.yadea.ble.BleAdapter

internal fun otaTaskListBody(profile: VehicleProfile, izSkip: Boolean): String = otaJson(
    "_gateway" to "True",
    "experimental" to profile.experimental,
    "izSkip" to izSkip,
    "modelNo" to profile.modelNo,
    "vin" to profile.vin,
).text

/**
 * OTA 网络层。
 *
 * 检查更新来自 `firmwareVersion/latestVersion`；任务列表来自
 * `upgradeTask/queryTaskList/V4`。真正的固件下载/写入仍由平台安装器完成，
 * 因为不同车型会走 BLE 或 Wi-Fi/P2P 通道。
 */
class YadeaOtaGateway(
    private val transport: HttpTransport,
    private val profileProvider: () -> VehicleProfile?,
    private val tokenProvider: () -> String,
    private val loginIdProvider: () -> String = { "" },
    private val timestampProvider: () -> Long,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val clientInfoProvider: () -> GatewayClientInfo = { GatewayClientInfo() },
    private val bleAdapter: BleAdapter? = null,
    private val downloader: FirmwareDownloader = createFirmwareDownloader(),
    private val wifiOtaInstaller: WifiOtaInstaller? = null,
) : OtaGateway {

    override suspend fun checkForUpdate(currentVersion: String): OtaPackage? =
        checkForUpdates(currentVersion).firstOrNull()

    override suspend fun checkForUpdates(currentVersion: String): List<OtaPackage> {
        val profile = profileProvider() ?: return emptyList()
        if (profile.modelName.isBlank()) return emptyList()
        val latest = loadLatestPackages(profile)
        val tasks = loadTaskPackages(profile)
        return (tasks + latest)
            .distinctBy { "${it.method}:${it.firmwareType}:${it.typeName}:${it.version}" }
            .sortedWith(
                compareBy<OtaPackage>(
                    { it.method.ordinal },
                    { it.firmwareType },
                    { it.typeName },
                    { it.version },
                ),
            )
    }

    private suspend fun loadLatestPackages(profile: VehicleProfile): List<OtaPackage> {
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                // 原 X1 页面查询控制器、电池、仪表三类最新版本。
                "firmwareTypes" to "[1,2,3]",
                "scooterModelName" to profile.modelName,
            ),
        )
        val plain = post("firmwareVersion/latestVersion", json) ?: return emptyList()
        val listObjects = JsonSupport.arrayObjects(plain, "data")
        val objects = if (listObjects.isNotEmpty()) {
            listObjects
        } else {
            listOfNotNull(JsonSupport.objectField(plain, "data"))
        }
        return objects.flatMap { typeObject ->
            val firmwareType = intField(typeObject, "firmwareType") ?: 0
            val versions = JsonSupport.arrayObjects(typeObject, "firmwareVersionVOList")
            versions.mapNotNull { versionObject ->
                val version = textOrNumber(versionObject, "firmwareVersion") ?: return@mapNotNull null
                OtaPackage(
                    version = version,
                    releaseNotes = stringField(versionObject, "upgradeContent").orEmpty(),
                    downloadUrl = stringField(versionObject, "url").orEmpty(),
                    downloadHash = stringField(versionObject, "downloadHash"),
                    fromLatestVersion = true,
                    method = OtaMethod.Wifi,
                    firmwareType = firmwareType,
                    typeName = firmwareTypeLabel(firmwareType),
                    channelLabel = "WI-FI",
                    forceUpgrade = intField(versionObject, "forceUpgrade") == 1,
                )
            }
        }
    }

    private suspend fun loadTaskPackages(profile: VehicleProfile): List<OtaPackage> {
        return loadTasks(profile, izSkip = true)?.packages.orEmpty()
    }

    override suspend fun queryPrecheckTasks(vin: String): OtaPrecheckTaskResult? {
        val profile = profileProvider()?.takeIf { it.vin == vin } ?: return null
        return loadTasks(profile, izSkip = false)
    }

    private suspend fun loadTasks(profile: VehicleProfile, izSkip: Boolean): OtaPrecheckTaskResult? {
        val plain = post("upgradeTask/queryTaskList/V4", otaTaskListBody(profile, izSkip)) ?: return null
        val dataArray = JsonSupport.topLevelArray(plain, "data")
        val dataObjects = dataArray?.filter { it.startsWith('{') }
            ?: listOfNotNull(JsonSupport.topLevelObject(plain, "data"))
        if (dataArray?.isEmpty() == true) return OtaPrecheckTaskResult(false, emptyList())
        if (dataObjects.isEmpty()) return null
        val taskObjects = dataObjects.flatMap {
            JsonSupport.topLevelArray(it, "taskList").orEmpty().filter { value -> value.startsWith('{') }
        }
        val taskContainer = dataObjects.first()
        val dataStatus = stringField(taskContainer, "status").orEmpty()
        val confirmUpgradeType = intField(taskContainer, "confirmUpgradeType")
        val rootFirmwareTypeCodes = JsonSupport.arrayObjects(taskContainer, "firmwareList")
            .mapNotNull { stringField(it, "typeCode") }
            .toSet()
        val fallbackMethod = when {
            confirmUpgradeType == 1 -> OtaMethod.Iot
            "15" in rootFirmwareTypeCodes -> OtaMethod.WifiDvr
            confirmUpgradeType == 2 -> OtaMethod.Wifi
            else -> OtaMethod.Ble
        }
        val packages = taskObjects.flatMap { task ->
            val taskName = stringField(task, "taskName").orEmpty()
            val taskStatus = stringField(task, "status").orEmpty().ifBlank { dataStatus }
            val taskNotes = stringField(task, "upgradeContent").orEmpty()
            val taskId = textOrNumber(task, "taskId").orEmpty()
            val behaviorId = textOrNumber(task, "behaviorId").orEmpty()
            val firmwareObjects = JsonSupport.topLevelArray(task, "firmwareInfoList").orEmpty()
                .filter { it.startsWith('{') }
            firmwareObjects.mapNotNull { firmware ->
                val version = textOrNumber(firmware, "firmwareVersion") ?: return@mapNotNull null
                // 实际任务可能只带 `channelList`，缺 `channel` 时不能直接判成蓝牙。
                val channel = textOrNumber(firmware, "channel").orEmpty()
                    .ifBlank {
                        intList(firmware, "channelList").firstOrNull()?.toString().orEmpty()
                    }
                OtaPackage(
                    version = version,
                    releaseNotes = stringField(firmware, "versionDesc")
                        .orEmpty()
                        .ifBlank { taskNotes },
                    downloadUrl = stringField(firmware, "downloadUrl").orEmpty(),
                    downloadHash = stringField(firmware, "downloadHash"),
                    method = if (channel.isBlank()) {
                        fallbackMethod
                    } else {
                        methodOfChannel(channel)
                    },
                    typeName = stringField(firmware, "firmwareName")
                        .orEmpty()
                        .ifBlank { stringField(firmware, "typeName").orEmpty() }
                        .ifBlank { taskName }
                        .ifBlank { "车辆固件" },
                    channelLabel = channelLabel(channel),
                    status = stringField(firmware, "firmwareUpgrdeStatus")
                        .orEmpty()
                        .ifBlank { taskStatus },
                    taskId = taskId,
                    firmwareModuleCode = textOrNumber(firmware, "firmwareModuleCode")
                        .orEmpty()
                        .ifBlank { textOrNumber(firmware, "firmwareCode").orEmpty() },
                    firmwareCode = textOrNumber(firmware, "firmwareCode").orEmpty(),
                    strategyId = textOrNumber(firmware, "strategyId")
                        .orEmpty()
                        .ifBlank { textOrNumber(task, "strategyId").orEmpty() },
                    behaviorId = behaviorId,
                )
            }
        }
        val hasTask = taskObjects.isNotEmpty() || dataObjects.any { data ->
            val value = JsonSupport.topLevelScalarText(data, "hasTask")
            value == "1" || value.equals("true", ignoreCase = true)
        }
        return OtaPrecheckTaskResult(hasTask, packages, parseInstalledFirmware(dataObjects, profile.vin))
    }

    override suspend fun uploadPrecheck(snapshot: OtaPrecheckSnapshot): OtaPrecheckUploadResult {
        val profile = profileProvider()
        if (profile?.vin != snapshot.vin || profile.modelNo != snapshot.modelNo) return OtaPrecheckUploadResult.Failed
        val body = snapshot.uploadBody() ?: return OtaPrecheckUploadResult.Skipped
        val reply = post("vehicle/bikeFirmwareUpload", body) ?: return OtaPrecheckUploadResult.Failed
        val code = JsonSupport.topLevelScalarText(reply, "code")
        val success = JsonSupport.topLevelScalarText(reply, "success")
        val accepted = if (code == null) success == "true" else code == "000000" && success != "false"
        return if (accepted) OtaPrecheckUploadResult.Accepted else OtaPrecheckUploadResult.Failed
    }

    override suspend fun downloadForArchive(packageInfo: OtaPackage): ByteArray? =
        downloader.download(packageInfo.downloadUrl)

    /**
     * 查询 OTA 任务列表。
     *
     * 返回原始解密 JSON；调用方可用 `taskId/status` 继续轮询。
     */
    suspend fun queryTaskList(): String? {
        val profile = profileProvider() ?: return null
        return post("upgradeTask/queryTaskList/V4", otaTaskListBody(profile, izSkip = true))
    }

    override suspend fun confirmIotUpgrade(packageInfo: OtaPackage): Boolean =
        confirmUpgrade(packageInfo, upgradeType = "1")

    /**
     * 原 App 在固件下载完成后、真正写入车辆前调用 `userConfirm/V4`。
     * BLE/Wi-Fi/记录仪都属于非 IoT 通道，确认类型固定为 `2`。
     */
    private suspend fun confirmLocalUpgrade(packageInfo: OtaPackage): Boolean =
        confirmUpgrade(packageInfo, upgradeType = "2")

    private suspend fun confirmUpgrade(
        packageInfo: OtaPackage,
        upgradeType: String,
    ): Boolean {
        val profile = profileProvider() ?: return false
        if (packageInfo.firmwareModuleCode.isBlank()) return false
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                "vin" to profile.vin,
                "os" to "1",
                "modelNo" to profile.modelNo,
                "modelName" to profile.modelName,
                "experimental" to profile.experimental,
                "confirmUpgradeType" to upgradeType,
                "firmwareModuleCode" to packageInfo.firmwareModuleCode,
            ),
        )
        val plain = post("upgradeTask/userConfirm/V4", json) ?: return false
        return JsonSupport.boolean(plain, "success") != false
    }

    override suspend fun queryUpgradingTask(): String? {
        val profile = profileProvider() ?: return null
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                "experimental" to profile.experimental,
                "vin" to profile.vin,
            ),
        )
        return post("upgradeTask/queryUpgradingTask", json)
    }

    override suspend fun queryFirmwareVersions(): List<OtaFirmwareVersion> {
        val profile = profileProvider() ?: return emptyList()
        if (profile.vin.isBlank()) return emptyList()
        // 原请求把 VIN 放进 `vinList` 数组，普通 sortedJson 只接受标量字段。
        val json = """{"_gateway":"True","vinList":["${escape(profile.vin)}"]}"""
        val plain = post("ota/upgrade/version", json).orEmpty()
        val objects = JsonSupport.arrayObjects(plain, "data")
            .ifEmpty { listOfNotNull(JsonSupport.objectField(plain, "data")) }
        val versions = objects.mapNotNull { item ->
            val firmwareType = intField(item, "firmwareType") ?: 0
            val current = stringField(item, "currentVersion")
                ?: textOrNumber(item, "currentVersion")
                ?: ""
            val latest = textOrNumber(item, "versionNum")
                ?: textOrNumber(item, "firmwareVersion")
                ?: textOrNumber(item, "latestVersion")
                ?: ""
            if (current.isBlank() && latest.isBlank()) return@mapNotNull null
            OtaFirmwareVersion(
                firmwareType = firmwareType,
                typeName = stringField(item, "typeName").orEmpty(),
                firmwareName = stringField(item, "firmwareName").orEmpty(),
                currentVersion = current,
                latestVersion = latest,
                statusCode = intField(item, "statusCode"),
                channelList = intList(item, "channelList"),
                firmwareCode = textOrNumber(item, "firmwareCode").orEmpty(),
                firmwareModuleCode = textOrNumber(item, "firmwareModuleCode").orEmpty(),
                moduleCode = textOrNumber(item, "moduleCode").orEmpty(),
                firmwareAddress = textOrNumber(item, "firmwareAddress").orEmpty(),
                supplierCode = textOrNumber(item, "supplierCode").orEmpty(),
            )
        }
        if (versions.isNotEmpty()) return versions
        return loadFirmwareVersionsFromTaskList(profile)
    }

    /**
     * `queryTaskList/V4` 即使 `hasTask=0` 也会返回 `firmwareList`，其中是
     * 车辆当前安装的各部件版本。它不能当作升级任务，但可作为版本展示来源。
     */
    private suspend fun loadFirmwareVersionsFromTaskList(
        profile: VehicleProfile,
    ): List<OtaFirmwareVersion> {
        val json = otaTaskListBody(profile, izSkip = true)
        val plain = post("upgradeTask/queryTaskList/V4", json) ?: return emptyList()
        val data = JsonSupport.topLevelArray(plain, "data")
            ?: listOfNotNull(JsonSupport.topLevelObject(plain, "data"))
        return parseInstalledFirmware(data, profile.vin)
    }

    private fun parseInstalledFirmware(data: List<String>, vin: String): List<OtaFirmwareVersion> =
        data.flatMap { JsonSupport.topLevelArray(it, "firmwareList").orEmpty() }.mapNotNull { item ->
            val itemVin = JsonSupport.topLevelScalarText(item, "vin")
            if (!itemVin.isNullOrBlank() && itemVin != vin) return@mapNotNull null
            val version = textOrNumber(item, "firmwareVersion").orEmpty()
            val firmwareCode = textOrNumber(item, "firmwareCode").orEmpty()
            val supplierCode = textOrNumber(item, "supplierCode").orEmpty()
            if (version.isBlank() && firmwareCode.isBlank() && supplierCode.isBlank()) return@mapNotNull null
            OtaFirmwareVersion(
                firmwareType = intField(item, "firmwareType") ?: 0,
                typeName = stringField(item, "typeName").orEmpty(),
                firmwareName = stringField(item, "firmwareName")
                    .orEmpty()
                    .ifBlank { stringField(item, "typeShowName").orEmpty() },
                currentVersion = version,
                latestVersion = version,
                statusCode = intField(item, "firmwareStatus"),
                channelList = intList(item, "channelList")
                    .ifEmpty { intField(item, "channel")?.let(::listOf).orEmpty() },
                firmwareCode = firmwareCode,
                installedOnly = true,
                firmwareModuleCode = textOrNumber(item, "firmwareModuleCode").orEmpty(),
                moduleCode = textOrNumber(item, "moduleCode").orEmpty(),
                firmwareAddress = textOrNumber(item, "firmwareAddress").orEmpty(),
                supplierCode = supplierCode,
            )
        }

    override suspend fun queryCloudUpgradeStatus(): OtaCloudUpgradeStatus? {
        val profile = profileProvider() ?: return null
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                "experimental" to profile.experimental,
                "vin" to profile.vin,
            ),
        )
        val plain = post("upgradeTask/queryUpgradingTask", json) ?: return null
        val data = JsonSupport.objectField(plain, "data") ?: return null
        val status = textOrNumber(data, "status")
            ?: stringField(data, "status")
            ?: ""
        val behaviorId = textOrNumber(data, "behaviorId")
            ?: stringField(data, "behaviorId")
            ?: ""
        val task = JsonSupport.arrayObjects(data, "taskList").firstOrNull()
        val firmware = task
            ?.let { JsonSupport.arrayObjects(it, "firmwareInfoList").firstOrNull() }
        if (status.isBlank() && behaviorId.isBlank() && task == null) return null
        return OtaCloudUpgradeStatus(
            status = status,
            behaviorId = behaviorId,
            taskId = task?.let {
                textOrNumber(it, "id") ?: stringField(it, "id")
            }.orEmpty(),
            taskName = task?.let { stringField(it, "taskName") }.orEmpty(),
            firmwareName = firmware?.let {
                stringField(it, "firmwareName")
                    ?: stringField(it, "typeName")
            }.orEmpty(),
            firmwareVersion = firmware?.let {
                textOrNumber(it, "firmwareVersion")
            }.orEmpty(),
            alertCode = intField(data, "alertCode")
                ?: firmware?.let { intField(it, "alertCode") },
            completedParts = intField(data, "hasNum"),
            totalParts = intField(data, "canNum"),
            message = firmware?.let {
                stringField(it, "firmwareUpgrdeErrorCodeName")
                    ?: stringField(it, "upgradeErrorMsg")
            }.orEmpty(),
        )
    }

    override suspend fun acknowledgeCloudUpgrade(behaviorId: String): Boolean {
        if (behaviorId.isBlank()) return false
        val profile = profileProvider() ?: return false
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                "behaviorId" to behaviorId,
                "experimental" to profile.experimental,
            ),
        )
        return post("upgradeTask/userCheckFlag", json) != null
    }

    override suspend fun uploadFirmwareInfo(
        packageInfo: OtaPackage,
        success: Boolean,
    ): Boolean {
        // 原实现只在升级成功后上报当前固件信息。
        if (!success) return false
        val profile = profileProvider() ?: return false
        val firmwareCode = packageInfo.firmwareCode
            .ifBlank { packageInfo.firmwareModuleCode }
        if (firmwareCode.isBlank() || packageInfo.version.isBlank()) return false
        val dto = buildString {
            append("[{\"vin\":\"").append(escape(profile.vin)).append("\",")
            append("\"modelNo\":\"").append(escape(profile.modelNo)).append("\",")
            append("\"supplierCode\":\"\",")
            append("\"firmwareCode\":\"").append(escape(firmwareCode)).append("\",")
            append("\"firmwareVersion\":\"")
                .append(escape(packageInfo.version))
                .append("\",")
            append("\"source\":0,")
            append("\"firmwareAddress\":\"\",")
            append("\"moduleCode\":\"")
                .append(escape(packageInfo.firmwareModuleCode))
                .append("\"}]")
        }
        val json = buildString {
            append("{\"_gateway\":\"True\",\"bikeFirmwareUploadDTOSet\":")
            append(dto)
            append('}')
        }
        return post("vehicle/bikeFirmwareUpload", json) != null
    }

    override suspend fun addUpgradeLog(entry: OtaUpgradeLogEntry): Boolean {
        val profile = profileProvider() ?: return false
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                "afterVersion" to entry.afterVersion,
                "beforeVersion" to entry.beforeVersion,
                "endTime" to entry.endTime,
                "failureReason" to entry.failureReason,
                "firmwareCode" to entry.firmwareCode,
                "firmwareName" to entry.firmwareName,
                "modelName" to profile.modelName,
                "modelNo" to profile.modelNo,
                "startTime" to entry.startTime,
                "strategyId" to entry.strategyId,
                "taskId" to entry.taskId,
                "upgradeResult" to entry.upgradeResult.toString(),
                "vin" to profile.vin,
            ),
        )
        return post("ota/upgradeLog/addUpgradeLog", json) != null
    }

    override suspend fun queryUpgradeRecords(current: Int, size: Int): OtaRecordPage {
        val profile = profileProvider() ?: return OtaRecordPage()
        if (profile.vin.isBlank()) return OtaRecordPage()
        val json = sortedJson(
            mapOf(
                "_gateway" to "True",
                "vin" to profile.vin,
                "current" to current.coerceAtLeast(1),
                "size" to size.coerceIn(1, 100),
            ),
        )
        val plain = post("upgradeLog/queryUpgradeLogByVin/V3", json)
            ?: return OtaRecordPage()
        val data = JsonSupport.objectField(plain, "data") ?: return OtaRecordPage()
        val records = JsonSupport.arrayObjects(data, "records").map { record ->
            OtaRecord(
                typeName = stringField(record, "typeName").orEmpty(),
                firmwareVersion = textOrNumber(record, "firmwareVersion").orEmpty(),
                versionDesc = stringField(record, "versionDesc").orEmpty(),
                startTime = textOrNumber(record, "startTime").orEmpty(),
            )
        }
        return OtaRecordPage(
            records = records,
            hasNext = JsonSupport.boolean(data, "hasNext") == true,
        )
    }

    override suspend fun install(
        packageInfo: OtaPackage,
        onProgress: suspend (Float, OtaStage) -> Unit,
    ): Boolean {
        if (packageInfo.downloadUrl.isBlank()) return false
        return when (packageInfo.method) {
            OtaMethod.Ble -> {
                val adapter = bleAdapter ?: return false
                onProgress(0.02f, OtaStage.Downloading)
                val firmware = downloader.download(packageInfo.downloadUrl) ?: return false
                onProgress(0.12f, OtaStage.Verifying)
                if (!confirmLocalUpgrade(packageInfo)) return false
                BleOtaInstaller(adapter).install(firmware, onProgress)
            }
            OtaMethod.Wifi, OtaMethod.WifiDvr -> {
                val installer = wifiOtaInstaller ?: return false
                onProgress(0.02f, OtaStage.Downloading)
                val firmware = downloader.download(packageInfo.downloadUrl) ?: return false
                onProgress(0.14f, OtaStage.Verifying)
                if (!confirmLocalUpgrade(packageInfo)) return false
                installer.install(
                    firmware = firmware,
                    fileName = downloadFileName(packageInfo),
                    isDvr = packageInfo.method == OtaMethod.WifiDvr,
                    onProgress = onProgress,
                )
            }
            OtaMethod.Iot -> false
        }
    }

    private fun downloadFileName(packageInfo: OtaPackage): String {
        val path = packageInfo.downloadUrl.substringBefore('?').substringAfterLast('/')
        return path.ifBlank {
            "yadea-${packageInfo.firmwareModuleCode.ifBlank { packageInfo.version }}.bin"
        }
    }

    private suspend fun post(path: String, businessJson: String): String? {
        val token = tokenProvider().trim()
        if (token.isBlank()) return null
        val body = GatewaySigner.formBody(businessJson, timestampProvider())
        val url = baseUrl + path
        val headers = GatewayRequestHeaders.build(
            clientInfo = clientInfoProvider(),
            deviceId = loginIdProvider(),
            token = token,
        )
        NetworkLog.write(
            "OTA -> POST $url headers=${NetworkLog.headers(headers)} " +
                NetworkLog.formSummary(body),
        )
        val response = transport.execute(
            HttpRequest(
                method = "POST",
                url = url,
                headers = headers,
                body = body,
                contentType = "application/x-www-form-urlencoded; charset=utf-8",
            ),
        ) ?: run {
            NetworkLog.write("OTA !! no response path=$path")
            return null
        }
        NetworkLog.write("OTA <- ${response.status} raw=${NetworkLog.body(response.body)}")
        if (response.status !in 200..299) return null
        val decoded = Crypto.urlDecode(response.body.trim())
        val plain = Crypto.aesEcbPkcs5Decrypt(
            GatewaySigner.AES_KEY,
            decoded,
        ) ?: decoded
        NetworkLog.write("OTA plain path=$path ${NetworkLog.maskSensitive(plain)}")
        if (JsonSupport.boolean(plain, "success") == false) return null
        return plain
    }

    private fun sortedJson(fields: Map<String, Any>): String = buildString {
        append('{')
        fields.keys.sorted().forEachIndexed { index, key ->
            val value = fields.getValue(key)
            if (index > 0) append(',')
            append('"').append(key).append("\":")
            when (value) {
                is String -> append('"')
                    .append(value.replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"')
                is Boolean -> append(value)
                is Number -> append(value)
                else -> append('"').append(value.toString()).append('"')
            }
        }
        append('}')
    }

    private fun textOrNumber(json: String, key: String): String? =
        stringField(json, key) ?: JsonSupport.numberText(json, key)

    private fun stringField(json: String, key: String): String? =
        JsonSupport.string(json, key)

    private fun intField(json: String, key: String): Int? =
        JsonSupport.int(json, key) ?: stringField(json, key)?.toIntOrNull()

    private fun intList(json: String, key: String): List<Int> {
        val raw = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\[([^]]*)]")
            .find(json)
            ?.groupValues
            ?.get(1)
            ?: return emptyList()
        return raw.split(',')
            .mapNotNull { it.trim().trim('"').toIntOrNull() }
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun methodOfChannel(channel: String): OtaMethod = when (channel) {
        "2" -> OtaMethod.Iot
        "4" -> OtaMethod.Wifi
        "15" -> OtaMethod.WifiDvr
        else -> OtaMethod.Ble
    }

    private fun channelLabel(channel: String): String = when (channel) {
        "1" -> "蓝牙"
        "2" -> "网络"
        "3" -> "蓝牙/网络"
        "4" -> "WI-FI"
        "15" -> "WI-FI 记录仪"
        else -> channel.ifBlank { "未知通道" }
    }

    private fun firmwareTypeLabel(type: Int): String = when (type) {
        1 -> "控制器"
        2 -> "电池"
        3 -> "仪表"
        else -> "固件类型 $type"
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://gw.yadeaiot.com.cn/api/app/"
    }
}

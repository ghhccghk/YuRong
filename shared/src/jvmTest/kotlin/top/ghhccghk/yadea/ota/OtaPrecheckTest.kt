package top.ghhccghk.yadea.ota

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.ghhccghk.yadea.auth.Crypto
import top.ghhccghk.yadea.auth.GatewaySigner
import top.ghhccghk.yadea.ble.BleConnectionState
import top.ghhccghk.yadea.ble.BleNotification
import top.ghhccghk.yadea.ble.UnsupportedBleAdapter
import top.ghhccghk.yadea.network.HttpRequest
import top.ghhccghk.yadea.network.HttpResponse
import top.ghhccghk.yadea.network.HttpTransport
import top.ghhccghk.yadea.network.JsonSupport
import top.ghhccghk.yadea.vehicle.TtpInfoParser
import top.ghhccghk.yadea.vehicle.VehicleBleConstants
import top.ghhccghk.yadea.vehicle.VehicleDeviceInfo
import top.ghhccghk.yadea.vehicle.VehicleProfile
import top.ghhccghk.yadea.vehicle.VehicleStatusObservation
import top.ghhccghk.yadea.vehicle.VehicleStatusOrigin
import top.ghhccghk.yadea.vehicle.VehicleStatusSource

class OtaPrecheckTest {
    private val profile = VehicleProfile(vin = "VIN-A", modelNo = "X1", modelName = "X1")

    @Test
    fun archivesMeasuredSnapshotWithoutDownloadUrlAfterUploadFailure() = runBlocking {
        val adapter = TestAdapter {
            notifyPart(0xB2)
            notifyPart(0xB8)
        }
        val gateway = TestGateway(OtaPrecheckTaskResult(true, listOf(OtaPackage("2.0"))))
        val writes = mutableMapOf<String, ByteArray>()
        val controller = OtaController(
            gateway, "", this, vin = profile.vin, profileProvider = { profile },
            precheck = reader(adapter),
            archiveStore = OtaArchiveStore { _, extension, bytes ->
                writes[extension] = bytes
                "saved." + extension
            },
        )
        try {
            controller.editComponentVersion(OtaComponent.Controller, "9.9")
            controller.runPrecheck()
            val result = withTimeout(1_500) { controller.state.first { !it.precheckRunning } }
            assertEquals(1, adapter.writes)
            assertEquals("上报失败", result.precheckUploadStatus)
            assertEquals("有云端任务，但没有可用下载地址", result.precheckTaskStatus)
            assertEquals(listOf("upload", "query"), gateway.calls)
            val controllerReading = result.precheckSnapshot?.readings?.first { it.component == OtaComponent.Controller }
            assertEquals("3.4", controllerReading?.version)
            assertEquals("9.9", result.versionOverrides[OtaComponent.Controller])

            controller.saveCurrentFirmware()
            val saved = withTimeout(1_500) { controller.state.first { !it.archiveRunning } }
            assertEquals(setOf("json"), writes.keys)
            assertFalse(writes.getValue("json").decodeToString().contains("9.9"))
            assertEquals("当前固件没有可用下载地址", saved.firmwareArchiveStatus)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun disconnectedSessionDiscardsLateReply() = runBlocking {
        val sending = CompletableDeferred<Unit>()
        val adapter = TestAdapter { sending.complete(Unit) }
        val gateway = TestGateway(OtaPrecheckTaskResult(false, emptyList()))
        val controller = OtaController(
            gateway, "", this, vin = profile.vin, profileProvider = { profile }, precheck = reader(adapter),
        )
        try {
            controller.runPrecheck()
            withTimeout(1_500) { sending.await() }
            adapter.connectionState.value = BleConnectionState.Disconnected
            withTimeout(1_500) { controller.state.first { !it.precheckRunning } }
            adapter.notifyPart(0xB8)
            assertTrue(gateway.calls.isEmpty())
            assertNull(controller.state.value.precheckSnapshot)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun staticQueryStopsAfterThreeTimeoutsAndKeepsMeasuredVersion() = runBlocking {
        val adapter = TestAdapter { notifyPart(0xB1) }
        val snapshot = withTimeout(10_000) { reader(adapter).read(profile, "") }
        assertEquals(3, adapter.writes)
        assertTrue(snapshot.staticInfoStatus.contains("超时"))
        assertEquals("3.4", snapshot.readings.single { it.component == OtaComponent.Battery }.version)
    }

    @Test
    fun switchingVehicleDuringPrecheckDiscardsReadings() = runBlocking {
        var selected = profile
        val adapter = TestAdapter {
            selected = profile.copy(vin = "VIN-B")
            notifyPart(0xB8)
        }
        val gateway = TestGateway(OtaPrecheckTaskResult(false, emptyList()))
        val controller = OtaController(
            gateway, "", this, vin = profile.vin, profileProvider = { selected }, precheck = reader(adapter),
        )
        try {
            controller.runPrecheck()
            val result = withTimeout(1_500) { controller.state.first { !it.precheckRunning } }
            assertNull(result.precheckSnapshot)
            assertTrue(gateway.calls.isEmpty())
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun verifiesFirmwareAndSurfacesPartialArchiveFailure() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3)
        val writes = mutableListOf<String>()
        val gateway = TestGateway(OtaPrecheckTaskResult(false, emptyList()), bytes)
        val controller = OtaController(
            gateway, "", this, vin = profile.vin, profileProvider = { profile },
            precheck = reader(TestAdapter { error("Unexpected static query") }, protocolMinor = 20),
            archiveStore = OtaArchiveStore { _, extension, _ ->
                if (extension == "json") error("Fake disk failure")
                writes += extension
                "saved.bin"
            },
        )
        val pkg = OtaPackage("2.0", downloadUrl = "https://firmware.invalid/file.bin")
        try {
            controller.runPrecheck()
            val result = withTimeout(1_500) { controller.state.first { !it.precheckRunning } }
            assertEquals("当前没有云端升级任务", result.precheckTaskStatus)
            controller.selectPackage(pkg.copy(downloadHash = "0".repeat(32)))
            controller.saveCurrentFirmware()
            val mismatch = withTimeout(1_500) { controller.state.first { !it.archiveRunning } }
            assertEquals("固件 MD5 校验失败", mismatch.firmwareArchiveStatus)
            assertTrue(writes.isEmpty())

            controller.selectPackage(pkg.copy(downloadHash = Crypto.md5Hex(bytes)))
            controller.saveCurrentFirmware()
            val saved = withTimeout(1_500) { controller.state.first { !it.archiveRunning } }
            assertEquals("快照写入失败", saved.snapshotArchiveStatus)
            assertTrue(saved.firmwareArchiveStatus.orEmpty().contains("MD5 已校验"))
            assertEquals(listOf("bin"), writes)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun gatewayDistinguishesQueryModesAndRetainsHash() = runBlocking {
        val taskRequests = mutableListOf<String>()
        val gateway = YadeaOtaGateway(
            transport = object : HttpTransport {
                override suspend fun execute(request: HttpRequest): HttpResponse {
                    if (request.url.endsWith("latestVersion")) {
                        return HttpResponse(200, """{"success":true,"data":[{"firmwareType":1}]}""")
                    }
                    val sign = request.body!!.substringAfter("gatewaySign=").substringBefore('&')
                    val plain = checkNotNull(Crypto.aesEcbPkcs5Decrypt(GatewaySigner.AES_KEY, Crypto.urlDecode(sign)))
                    taskRequests += plain.substringAfter("&json=")
                    return HttpResponse(200, """
                        {"success":true,"data":{"hasTask":1,"firmwareList":[
                          {"vin":"VIN-A","firmwareCode":"1783","firmwareModuleCode":"1783-0x10",
                           "moduleCode":"0x10","firmwareAddress":"0x714","firmwareVersion":"1.22"},
                          {"vin":"VIN-B","firmwareCode":"1784","firmwareVersion":"1.23"}
                        ],"taskList":[{"firmwareInfoList":[
                          {"firmwareVersion":"2.0","downloadHash":"00112233445566778899aabbccddeeff"}
                        ]}]}}
                    """.trimIndent())
                }
            },
            profileProvider = { profile }, tokenProvider = { "local-test" },
            timestampProvider = { 1L }, baseUrl = "https://gateway.invalid/",
        )
        gateway.checkForUpdates("")
        val tasks = checkNotNull(gateway.queryPrecheckTasks(profile.vin))
        assertEquals(listOf("true", "false"), taskRequests.map { JsonSupport.topLevelScalarText(it, "izSkip") })
        assertTrue(tasks.hasTask)
        assertEquals("00112233445566778899aabbccddeeff", tasks.packages.single().downloadHash)
        assertFalse(tasks.packages.single().hasDownloadUrl)
        val installed = tasks.firmwareVersions.single()
        assertEquals("1783-0x10", installed.firmwareModuleCode)
        assertEquals("0x10", installed.moduleCode)
        assertEquals("0x714", installed.firmwareAddress)
        assertEquals("1.22", installed.currentVersion)
        assertNull(gateway.queryPrecheckTasks("VIN-B"))
    }

    @Test
    fun cloudPrefillRequiresUniqueFirmwareAndMatchingAddress() {
        val reading = OtaComponentReading(OtaComponent.Instrument, null, "1783", firmwareAddress = "0x714")
        val system = OtaFirmwareVersion(firmwareCode = "1783", moduleCode = "0x10", firmwareAddress = "0X714")
        val bundle = system.copy(moduleCode = "0x83")
        assertEquals(system, reading.matchCloudFirmware(listOf(system, system)))
        assertNull(reading.matchCloudFirmware(listOf(system, bundle)))
        assertNull(reading.matchCloudFirmware(listOf(system.copy(firmwareAddress = "0x712"))))
    }

    @Test
    fun manualVersionClearsAndStaysScopedToVin() {
        val overrides = OtaVersionOverrides()
        overrides.update("VIN-A", OtaComponent.Battery, "8.1")
        assertEquals("8.1", overrides.read("VIN-A")[OtaComponent.Battery])
        assertTrue(overrides.read("VIN-B").isEmpty())
        assertTrue(OtaVersionOverrides().read("VIN-A").isEmpty())
        assertTrue(overrides.update("VIN-A", OtaComponent.Battery, "").isEmpty())
    }

    private fun reader(adapter: TestAdapter, protocolMinor: Int = 27): OtaBlePrecheck {
        val ttp = TtpInfoParser.parse(ByteArray(170).apply {
            this[4] = protocolMinor.toByte()
            this[5] = 2
        })
        val source = object : VehicleStatusSource {
            override val status = MutableStateFlow(ttp)
            override val observation = MutableStateFlow(
                VehicleStatusObservation(profile.vin, ttp, VehicleStatusOrigin.LIVE_TTP, 1),
            )
            override val connected = MutableStateFlow(true)
        }
        return OtaBlePrecheck(adapter, source, { VehicleDeviceInfo("TEST", "1.0") }, { true })
    }

    private class TestAdapter(private val onWrite: suspend TestAdapter.() -> Unit) : UnsupportedBleAdapter("test") {
        override val connectionState = MutableStateFlow(BleConnectionState.Ready)
        override val notifications = MutableSharedFlow<BleNotification>()
        var writes = 0

        override suspend fun writeCharacteristic(
            serviceUuid: String, characteristicUuid: String, data: ByteArray, withResponse: Boolean,
        ): Boolean {
            writes++
            assertEquals(VehicleBleConstants.CHAR_STATUS_QUERY_V1, characteristicUuid)
            assertEquals(0x0E, data[11].toInt())
            onWrite()
            return true
        }

        suspend fun notifyPart(code: Int) {
            val data = ByteArray(0x3D).apply {
                this[2] = code.toByte()
                this[8] = 4
                this[9] = 3
            }
            notifications.emit(BleNotification(
                VehicleBleConstants.SERVICE_NOTIFY_V1, VehicleBleConstants.CHAR_NOTIFY_ENABLE_V1, data,
            ))
        }
    }

    private class TestGateway(private val tasks: OtaPrecheckTaskResult, private val bytes: ByteArray? = null) : OtaGateway {
        val calls = mutableListOf<String>()
        override suspend fun checkForUpdate(currentVersion: String): OtaPackage? = null
        override suspend fun install(packageInfo: OtaPackage, onProgress: suspend (Float, OtaStage) -> Unit) = false
        override suspend fun uploadPrecheck(snapshot: OtaPrecheckSnapshot): OtaPrecheckUploadResult {
            calls += "upload"
            return OtaPrecheckUploadResult.Failed
        }
        override suspend fun queryPrecheckTasks(vin: String): OtaPrecheckTaskResult {
            calls += "query"
            return tasks
        }
        override suspend fun downloadForArchive(packageInfo: OtaPackage): ByteArray? = bytes
    }
}

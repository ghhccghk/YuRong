package top.ghhccghk.yadea.vehicle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VehicleHomeStatusPolicyTest {
    private val liveInfo = TtpInfoParser.parse(ByteArray(0xC0))
    private val liveObservation = VehicleStatusObservation(
        vin = "VIN-1",
        info = liveInfo,
        origin = VehicleStatusOrigin.LIVE_TTP,
        sequence = 1,
    )
    private val cachedObservation = liveObservation.copy(origin = VehicleStatusOrigin.CACHED_TTP)

    @Test
    fun connectedVehicleUsesLiveStatusAndAllowsCloudFieldFallback() {
        val result = VehicleHomeStatusPolicy.resolve(
            liveObservation,
            selectedVin = "VIN-1",
            connected = true,
            iotServiceExpired = true,
        )

        assertSame(liveInfo, result.info)
        assertEquals(VehicleStatusOrigin.LIVE_TTP, result.origin)
        assertTrue(result.mayUseCloudFallback)
    }

    @Test
    fun disconnectedExpiredVehicleUsesItsCachedStatusWithoutCloudFallback() {
        val result = VehicleHomeStatusPolicy.resolve(
            cachedObservation,
            selectedVin = "VIN-1",
            connected = false,
            iotServiceExpired = true,
        )

        assertSame(liveInfo, result.info)
        assertEquals(VehicleStatusOrigin.CACHED_TTP, result.origin)
        assertFalse(result.mayUseCloudFallback)
    }

    @Test
    fun disconnectedActiveServiceUsesCloudAndRejectsCachedSnapshot() {
        val result = VehicleHomeStatusPolicy.resolve(
            cachedObservation,
            selectedVin = "VIN-1",
            connected = false,
            iotServiceExpired = false,
        )

        assertEquals(null, result.info)
        assertEquals(null, result.origin)
        assertTrue(result.mayUseCloudFallback)
    }

    @Test
    fun statusFromPreviousVehicleIsNeverSelected() {
        val result = VehicleHomeStatusPolicy.resolve(
            liveObservation,
            selectedVin = "VIN-2",
            connected = true,
            iotServiceExpired = false,
        )

        assertEquals(null, result.info)
        assertEquals(null, result.origin)
        assertTrue(result.mayUseCloudFallback)
    }
}

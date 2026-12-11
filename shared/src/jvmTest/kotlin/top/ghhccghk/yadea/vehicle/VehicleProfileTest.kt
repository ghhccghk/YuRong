package top.ghhccghk.yadea.vehicle

import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleProfileTest {
    @Test
    fun iotRenewalUrl_usesConfirmedH5RouteAndQueryFields() {
        val profile = VehicleProfile(
            vin = "YD 1234",
            bikeNickName = "小雅 & 车主",
            iotService = VehicleIotServiceInfo(expireDays = -10),
        )
        assertEquals(
            "https://tspapph5.yadeaiot.com.cn/#/flow-recharge-iot-new-index" +
                "?vin=YD%201234&bikeNickName=%E5%B0%8F%E9%9B%85%20%26%20%E8%BD%A6%E4%B8%BB",
            IotRenewalLinks.build(profile),
        )
    }

    @Test
    fun iotExpiryLabels_followNinetyDayRule() {
        assertTrue(VehicleIotServiceInfo(expireDays = -1).isExpired)
        assertTrue(VehicleIotServiceInfo(expireDays = -91).isPermanentlyExpired)
        assertFalse(VehicleIotServiceInfo(expireDays = -90).isPermanentlyExpired)
        assertEquals("查看服务", IotRenewalLinks.actionLabel(VehicleIotServiceInfo(expireDays = -91)))
        assertEquals("立即续费", IotRenewalLinks.actionLabel(VehicleIotServiceInfo(expireDays = -10)))
    }

    @Test
    fun iotValidityTreatsDateOnlyExpiryAsInclusiveAndChecksPastDateAgainstOldDayCount() {
        val service = VehicleIotServiceInfo(expireDays = 1, cardExpireTime = "2026-12-11")

        assertEquals(VehicleIotServiceValidity.Active, service.validityAt(Instant.parse("2026-12-11T15:59:59Z")))
        assertEquals(VehicleIotServiceValidity.Expired, service.validityAt(Instant.parse("2026-12-11T16:00:00Z")))
    }

    @Test
    fun iotValidityUsesExactExpiryTimeWhenAvailable() {
        val before = Instant.parse("2026-12-11T04:59:59Z")
        val boundary = Instant.parse("2026-12-11T05:00:00Z")
        for (value in listOf("2026-12-11 13:00:00", "2026-12-11T05:00:00Z")) {
            val service = VehicleIotServiceInfo(cardExpireTime = value)
            assertEquals(VehicleIotServiceValidity.Active, service.validityAt(before))
            assertEquals(VehicleIotServiceValidity.Expired, service.validityAt(boundary))
        }
    }

    @Test
    fun iotValidityKeepsMissingOrInvalidFieldsUnknownAndHonorsServerDayCount() {
        val now = Instant.parse("2026-12-11T00:00:00Z")
        val unknown = VehicleIotServiceInfo(cardExpireTime = "2026-02-30", cardStatus = 2)

        assertEquals(VehicleIotServiceValidity.Unknown, unknown.validityAt(now))
        assertEquals(VehicleIotServiceValidity.Active, unknown.copy(expireDays = 0).validityAt(now))
        assertEquals(
            VehicleIotServiceValidity.Expired,
            VehicleIotServiceInfo(expireDays = -1, cardExpireTime = "2027-01-01").validityAt(now),
        )
    }

    @Test
    fun linkedModelIsSelectedFromDLinkTag() {
        assertTrue(VehicleProfile(dLinkTag = "1").isLinkedModel)
        assertFalse(VehicleProfile().isLinkedModel)
    }

    @Test
    fun garageSelectionKeepsChosenVehicle() {
        val source = MutableVehicleProfileSource()
        source.updateAll(
            listOf(
                VehicleProfile(vin = "V1", modelName = "X1"),
                VehicleProfile(vin = "V2", modelName = "X2"),
            ),
        )
        assertEquals("V1", source.profile.value?.vin)
        source.select("V2")
        assertEquals("V2", source.profile.value?.vin)
        assertEquals(2, source.profiles.value.size)
    }
}

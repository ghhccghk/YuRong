package top.ghhccghk.yadea.wifi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YadeaWifiMatchingTest {
    @Test
    fun matchesYadeaIcmCaseInsensitively() {
        assertTrue(isYadeaIcmName("yd02030405icm"))
        assertFalse(isYadeaIcmName("YD02030405"))
        assertFalse(isYadeaIcmName("OTHERICM"))
    }

    @Test
    fun prioritizesBleNameAndFallsBackToDerivedMac() {
        val byName = P2pDevice("CarICM", "00:00:00:00:00:01")
        val byMac = P2pDevice("Unknown", "AA:83:02:03:04:05")
        assertEquals(byName, selectYadeaP2pCandidate(listOf(byMac, byName), "Car", "AA:01:02:03:04:05"))
        assertEquals(byMac, selectYadeaP2pCandidate(listOf(byMac), "Car", "AA:01:02:03:04:05"))
    }

    @Test
    fun buildsApProfileFromBleAndScannedCredentials() {
        assertEquals("YD02030405ICM", bleMacApSsid("AA:01:02:03:04:05"))
        assertEquals("Yadea@AA:83:02:03:04:05", bleMacApProfile("AA:01:02:03:04:05")?.password)
        assertEquals("C1:83:02:03:04:05", scannedApPasswordMac("YD02030405ICM", "AA:83:02:03:04:05"))
        val profile = selectYadeaApCandidate(
            listOf(WifiNetworkInfo("yd02030405icm", "AA:83:02:03:04:05")),
            bleName = "",
            bleMac = "AA:01:02:03:04:05",
        )
        assertNotNull(profile)
        assertEquals("Yadea@AA:83:02:03:04:05", profile?.password)
        assertEquals("", profile?.bssid)
        assertEquals(
            "YD02030405ICM",
            selectYadeaApCandidate(emptyList(), "", "AA:01:02:03:04:05")?.ssid,
        )
    }

    @Test
    fun prioritizesApNameAndUsesMacFallbackWhenNameIsNotFound() {
        val nameMatch = WifiNetworkInfo("YD01020304ICM", "AA:83:02:03:04:05")
        val macMatch = WifiNetworkInfo("YD02030405ICM", "AA:83:02:03:04:05")
        assertEquals(
            "YD01020304ICM",
            selectYadeaApCandidate(listOf(macMatch, nameMatch), "YD01020304", "AA:01:02:03:04:05")?.ssid,
        )
        assertEquals(
            "YD02030405ICM",
            selectYadeaApCandidate(
                listOf(WifiNetworkInfo("YD02030405", "AA:83:02:03:04:05")),
                "",
                "AA:01:02:03:04:05",
            )?.ssid,
        )
        assertNull(selectYadeaApCandidate(emptyList(), "", "invalid"))
    }
}

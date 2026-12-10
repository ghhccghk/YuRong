package top.ghhccghk.yadea.wifi

import top.ghhccghk.yadea.mirror.toP2pMacAddress

data class YadeaApProfile(
    val ssid: String,
    val password: String,
    val bssid: String,
)

fun isYadeaIcmName(name: String): Boolean {
    val normalized = name.trim().trim('"')
    return normalized.length >= 5 && normalized.startsWith("YD", ignoreCase = true) &&
        normalized.endsWith("ICM", ignoreCase = true)
}

fun selectYadeaP2pCandidate(
    candidates: List<P2pDevice>,
    bleName: String,
    bleMac: String,
): P2pDevice? {
    val expectedName = bleName.trim().takeIf(String::isNotBlank)?.plus("ICM")
    if (expectedName != null) {
        candidates.firstOrNull { it.name.equals(expectedName, ignoreCase = true) }?.let { return it }
    }
    val expectedMac = toP2pMacAddress(bleMac)
    if (expectedMac != null) {
        candidates.firstOrNull { it.address.equals(expectedMac, ignoreCase = true) }?.let { return it }
    }
    return null
}

fun selectYadeaApCandidate(
    candidates: List<WifiNetworkInfo>,
    bleName: String,
    bleMac: String,
): YadeaApProfile? {
    val yadeaCandidates = candidates.filter { isYadeaIcmName(it.ssid) }
    val expectedName = bleName.trim().takeIf(String::isNotBlank)?.plus("ICM")
    val named = expectedName?.let { name ->
        yadeaCandidates.firstOrNull { it.ssid.equals(name, ignoreCase = true) }
    }
    if (named != null) {
        val bssid = named.bssid.uppercase()
        val passwordMac = scannedApPasswordMac(named.ssid, bssid)
        if (passwordMac != null) return YadeaApProfile(named.ssid, "Yadea@$passwordMac", bssid)
    }
    return bleMacApProfile(bleMac)
}

fun bleMacApSsid(bleMac: String): String? {
    val bytes = parseMac(bleMac) ?: return null
    return "YD" + bytes.drop(2).joinToString("") { it.toString(16).padStart(2, '0').uppercase() } + "ICM"
}

fun bleMacApProfile(bleMac: String): YadeaApProfile? {
    val bytes = parseMac(bleMac) ?: return null
    val ssid = bleMacApSsid(bleMac) ?: return null
    val wifiBytes = bytes.toMutableList().also { it[1] = (it[1] + 0x82) and 0xFF }
    val wifiMac = wifiBytes.joinToString(":") { it.toString(16).padStart(2, '0').uppercase() }
    return YadeaApProfile(
        ssid = ssid,
        password = "Yadea@$wifiMac",
        bssid = "",
    )
}

fun scannedApPasswordMac(ssid: String, bssid: String): String? {
    if (!isYadeaIcmName(ssid)) return null
    val bssidParts = parseMac(bssid) ?: return null
    val suffix = ssid.dropLast(3).takeLast(2).uppercase()
    if (suffix.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
    return (listOf(0xC1) + bssidParts.subList(1, 5) + suffix.toInt(16))
        .joinToString(":") { it.toString(16).padStart(2, '0').uppercase() }
}

private fun parseMac(value: String): List<Int>? {
    val parts = value.trim().split(':')
    if (parts.size != 6) return null
    return parts.map { part ->
        if (part.length != 2) return null
        part.toIntOrNull(16)?.takeIf { it in 0..255 } ?: return null
    }
}

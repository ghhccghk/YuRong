package top.ghhccghk.yadea.vehicle

/** Selects the TTP snapshot that may be presented as the vehicle's current status. */
data class VehicleHomeStatus(
    val info: TtpInfo?,
    val origin: VehicleStatusOrigin?,
    val mayUseCloudFallback: Boolean,
)

object VehicleHomeStatusPolicy {
    fun resolve(
        observation: VehicleStatusObservation?,
        selectedVin: String,
        connected: Boolean,
        iotServiceExpired: Boolean,
    ): VehicleHomeStatus {
        val current = observation?.takeIf { selectedVin.isNotBlank() && it.vin == selectedVin }
        val live = current?.takeIf { connected && it.origin == VehicleStatusOrigin.LIVE_TTP && it.info != null }
        if (live != null) return VehicleHomeStatus(live.info, live.origin, mayUseCloudFallback = true)

        val cached = current?.takeIf {
            !connected && iotServiceExpired && it.origin == VehicleStatusOrigin.CACHED_TTP && it.info != null
        }
        if (cached != null) return VehicleHomeStatus(cached.info, cached.origin, mayUseCloudFallback = false)

        return VehicleHomeStatus(
            info = null,
            origin = current?.origin,
            mayUseCloudFallback = connected || !iotServiceExpired,
        )
    }
}

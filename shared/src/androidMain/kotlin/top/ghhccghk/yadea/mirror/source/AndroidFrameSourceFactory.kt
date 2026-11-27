package top.ghhccghk.yadea.mirror.source

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.media.projection.MediaProjectionManager
import android.net.Uri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableSharedFlow
import top.ghhccghk.yadea.mirror.FrameSource
import top.ghhccghk.yadea.mirror.FrameSourceCapability
import top.ghhccghk.yadea.mirror.FrameSourceFactory
import top.ghhccghk.yadea.mirror.FrameSourceRequest
import top.ghhccghk.yadea.mirror.FrameSourceType
import top.ghhccghk.yadea.mirror.NavigationMirrorFrameSource
import top.ghhccghk.yadea.mirror.NavigationMirrorSource
import top.ghhccghk.yadea.mirror.PlatformBitmap
import top.ghhccghk.yadea.mirror.source.carlife.CarLifeFrameSource

class AndroidFrameSourceFactory(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val startNavigationForeground: (NavigationMirrorSource, (String) -> Unit) -> NavigationForegroundLease,
) : FrameSourceFactory {

    interface NavigationForegroundLease : AutoCloseable {
        suspend fun awaitReady()
    }

    private val appContext = context.applicationContext
    private val activity = context as? Activity
    private val availabilityChanges = MutableSharedFlow<Unit>(replay = 1)
    override val navigationAvailabilityChanges = availabilityChanges
    private val avcDecoderAvailable by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
                !codec.isEncoder && codec.supportedTypes.any { it.equals("video/avc", ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    init {
        lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                availabilityChanges.tryEmit(Unit)
            }
        })
    }

    override val capabilities: List<FrameSourceCapability>
        get() = FrameSourceType.entries.map { type ->
            val reason = when (type) {
                FrameSourceType.CarWith -> unavailableReason(NavigationMirrorSource.CarWith)
                FrameSourceType.CarLifePlus -> unavailableReason(NavigationMirrorSource.CarLifePlus)
                else -> null
            }
            val detail = reason ?: if (type == FrameSourceType.CarLifePlus && CARLIFE_PACKAGES.none(::packageEnabled)) {
                "如果系统提供 CarLife+，请手动打开无线连接页"
            } else null
            FrameSourceCapability(type, supported = reason == null, reason = detail)
        }

    override fun createSource(request: FrameSourceRequest): FrameSource {
        if (request !is FrameSourceRequest.ConnectedNavigation) return super.createSource(request)
        require(request.source != NavigationMirrorSource.Address)
        unavailableReason(request.source)?.let { error(it) }
        lateinit var frameSource: CarLifeFrameSource
        val reconnect = activity?.takeIf { request.source == NavigationMirrorSource.CarWith }?.let { owner ->
            {
                owner.runOnUiThread {
                    if (frameSource.isRunning && !owner.isFinishing && !owner.isDestroyed &&
                        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    ) {
                        openNavigationSource(request.source)
                    }
                }
            }
        }
        frameSource = CarLifeFrameSource(
            system = request.source == NavigationMirrorSource.CarLifePlus,
            context = appContext,
            onDisplayReconnect = reconnect,
        ).apply {
            updateCropConfig(request.cropConfig)
        }
        return try {
            ForegroundNavigationFrameSource(frameSource) { lost -> startNavigationForeground(request.source, lost) }
        } catch (error: Exception) {
            frameSource.release()
            throw error
        }
    }

    override fun openNavigationSource(source: NavigationMirrorSource): String? {
        val owner = activity ?: return "请在手机投屏页面打开车联来源"
        unavailableReason(source)?.let { return it }
        when (source) {
            NavigationMirrorSource.Address -> return "地址导航无需打开系统车联"
            NavigationMirrorSource.CarWith -> {
                val intent = Intent().setComponent(ComponentName(CARWITH_PACKAGE, CARWITH_ACTIVITY))
                return if (startSystemPage(owner, intent)) null else "无法打开 CarWith，请检查系统车联开关"
            }
            NavigationMirrorSource.CarLifePlus -> {
                if (packageEnabled(SAMSUNG_LINK_PACKAGE)) {
                    val intent = Intent().setComponent(ComponentName(SAMSUNG_LINK_PACKAGE, SAMSUNG_LIFE_ACTIVITY))
                    if (startSystemPage(owner, intent)) return null
                }
                for (name in CARLIFE_PACKAGES) {
                    if (!packageEnabled(name)) continue
                    val intent = appContext.packageManager.getLaunchIntentForPackage(name) ?: continue
                    if (startSystemPage(owner, intent)) return null
                }
                return "请从系统设置打开 CarLife+，进入无线连接并保持等待"
            }
        }
    }

    private fun unavailableReason(source: NavigationMirrorSource): String? = when {
        source == NavigationMirrorSource.Address -> null
        !avcDecoderAvailable -> "当前设备没有可用的 H.264 解码器"
        source == NavigationMirrorSource.CarWith && !packageEnabled(CARWITH_PACKAGE) ->
            "请安装并启用系统 CarWith"
        else -> null
    }

    @Suppress("DEPRECATION")
    private fun packageEnabled(name: String): Boolean = try {
        appContext.packageManager.getApplicationInfo(name, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun startSystemPage(owner: Activity, intent: Intent): Boolean = runCatching {
        owner.startActivity(intent)
    }.isSuccess

    override fun createCameraSource(): FrameSource =
        CameraFrameSource(appContext, lifecycleOwner)

    override fun createScreenSource(): FrameSource =
        throw IllegalStateException(
            "Android 屏幕录制必须先通过 Activity Result 授权，并将 resultCode/resultData 传给 createScreenSource"
        )

    override fun createScreenSource(resultCode: Int, resultData: Any): FrameSource {
        if (resultCode != Activity.RESULT_OK) {
            throw IllegalStateException(
                "屏幕录制授权失败：resultCode=$resultCode，必须为 Activity.RESULT_OK"
            )
        }
        val data = resultData as? Intent
            ?: throw IllegalArgumentException("resultData 必须是 Intent")

        // 调用前必须已有 mediaProjection 类型的前台服务调用过 startForeground。
        // 授权返回的 Intent 在 Android 14+ 只能使用一次，只能在这里交给 getMediaProjection，不能缓存后复用。
        val manager = appContext.getSystemService(MediaProjectionManager::class.java)
            ?: throw IllegalStateException("系统未提供 MediaProjectionManager")
        val projection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("无法获取 MediaProjection，请确认录屏授权成功且 mediaProjection 前台服务正在运行")

        return ScreenCaptureFrameSource(appContext, projection)
    }

    override fun createVideoSource(uri: String): FrameSource =
        VideoFrameSource(appContext, Uri.parse(uri))

    private companion object {
        const val CARWITH_PACKAGE = "com.miui.carlink"
        const val CARWITH_ACTIVITY = "com.miui.carlink.castfwk.usb.CarlifeAdbActivity"
        const val SAMSUNG_LINK_PACKAGE = "com.samsung.android.carlink"
        const val SAMSUNG_LIFE_ACTIVITY = "com.samsung.android.carlink.setting.activity.carlife.CarLifeConnectCarActivity"
        val CARLIFE_PACKAGES = listOf(
            SAMSUNG_LINK_PACKAGE,
            "com.samsung.android.smartcarlink",
            "com.baidu.carlife.samsung",
            "com.baidu.carlife.honor",
            "com.baidu.carlife",
        )
    }
}

private class ForegroundNavigationFrameSource(
    private val delegate: NavigationMirrorFrameSource,
    startForeground: ((String) -> Unit) -> AndroidFrameSourceFactory.NavigationForegroundLease,
) : NavigationMirrorFrameSource by delegate {
    private val closed = AtomicBoolean()
    @Volatile private var failureHandler: ((String) -> Unit)? = null

    // Request while the initiating Activity is visible, before opening the system car-link page.
    private val foreground = startForeground(::fail)

    init {
        delegate.onFailure(::fail)
    }

    override suspend fun start(onFrame: (PlatformBitmap) -> Unit) {
        try {
            foreground.awaitReady()
            delegate.start(onFrame)
        } catch (error: Exception) {
            release()
            throw error
        }
    }

    override fun onFailure(handler: (String) -> Unit) {
        failureHandler = handler
    }

    override fun stop() = release()

    override fun release() {
        if (closed.compareAndSet(false, true)) closeResources()
    }

    private fun fail(detail: String) {
        if (!closed.compareAndSet(false, true)) return
        try {
            closeResources()
        } finally {
            failureHandler?.invoke(detail)
        }
    }

    private fun closeResources() {
        try {
            delegate.release()
        } finally {
            foreground.close()
        }
    }
}

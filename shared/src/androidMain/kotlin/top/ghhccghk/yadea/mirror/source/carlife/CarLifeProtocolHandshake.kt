package top.ghhccghk.yadea.mirror.source.carlife

import android.os.Build
import android.os.SystemClock
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal enum class CarLifeVersion(val major: Int, val minor: Int) {
    Encrypted(4, 1),
    Plain30(3, 0),
    Plain32(3, 2);

    val label get() = "$major.$minor"
    val encrypted get() = this == Encrypted
}

internal class CarLifeHandshake(
    private val version: CarLifeVersion,
    private val display: () -> CarLifeCanvas,
    private val fps: Int,
    private val receiverAddress: String,
    private val send: (Int, ByteArray) -> Unit,
) {
    private data class PhoneIdentity(val brand: String, val model: String, val sdk: String)

    private val challenge = "2.0;" + UUID.randomUUID().toString().replace("-", "")
    private var info: PhoneIdentity? = null
    private var admitted = false
    private var proofVerified = false
    private var featuresRequested = false
    private var featuresSent = false
    private var featuresAck = false
    private var featureDeadlineMs = Long.MAX_VALUE
    private var rsaKey: PrivateKey? = null
    private var rsaExchanged = false
    @Volatile private var aesKey: ByteArray? = null
    private var encryptionReady = false
    private var initSent = false
    private var startSent = false
    var requestedCanvas: CarLifeCanvas? = null
        private set

    @Volatile var authenticatedExchangeSeen = false
        private set
    @Volatile var versionMatched = false
        private set
    @Volatile var versionRejected = false
        private set

    fun sendVersion() = write(CarLifeWire.VERSION, carLifeProto {
        int(1, version.major)
        int(2, version.minor)
    })

    fun observe(kind: Int) {
        if (isCryptoHandshake(kind)) authenticatedExchangeSeen = true
    }

    private fun isCryptoHandshake(kind: Int): Boolean = when (kind) {
        CarLifeWire.AUTH_RESPONSE -> version != CarLifeVersion.Plain32
        CarLifeWire.RSA_REQUEST, CarLifeWire.AES_SEED, CarLifeWire.ENCRYPT_READY -> true
        else -> false
    }

    /**
     * Called by the sole CMD writer. Returns the peer canvas after START is written.
     */
    fun receive(kind: Int, wire: ByteArray, rsa: KeyPair? = null): CarLifeCanvas? {
        observe(kind)
        carLifeRequire(version.encrypted || !isCryptoHandshake(kind), "手机要求加密握手")
        val body = decrypt(wire)
        when (kind) {
            CarLifeWire.VERSION_STATUS -> acceptVersion(firstInt(body, 1))
            CarLifeWire.MD_INFO -> acceptPhone(body)
            CarLifeWire.AUTH_RESPONSE -> if (version.encrypted) verifyProof(body)
            CarLifeWire.ADMISSION -> acceptAdmission(firstInt(body, 1))
            CarLifeWire.FEATURE_REQUEST -> {
                carLifeRequire(!version.encrypted || info != null, "特性请求早于设备信息")
                featuresRequested = true
            }
            CarLifeWire.RSA_REQUEST -> sendPublicKey(rsa)
            CarLifeWire.AES_SEED -> installSeed(firstText(body, 1))
            CarLifeWire.ENCRYPT_READY -> {
                carLifeRequire(body.isEmpty() && aesKey != null && !encryptionReady, "加密准备消息无效")
                encryptionReady = true
            }
            CarLifeWire.FEATURE_ACK_30 -> if (version == CarLifeVersion.Plain30 && featuresSent) {
                featuresAck = true
            }
            CarLifeWire.MODULE_STATUS -> if (!version.encrypted) {
                moduleResponse(body)?.let { write(CarLifeWire.MODULE_CONTROL, it) }
            }
            CarLifeWire.FOREGROUND, CarLifeWire.SCREEN_ON -> if (versionMatched) {
                write(CarLifeWire.REQUEST_FOREGROUND)
            }
            CarLifeWire.VIDEO_INIT_DONE -> return startVideo(body)
            CarLifeWire.EXIT -> throw CarLifeProtocolException("手机已结束 CarLife 会话")
        }
        advanceVideoNegotiation()
        return null
    }

    fun onClock() {
        if (!initSent && SystemClock.elapsedRealtime() >= featureDeadlineMs) advanceVideoNegotiation()
    }

    fun reconfigureVideo() {
        if (version.encrypted || !initSent) return
        featuresSent = false
        featuresAck = false
        featureDeadlineMs = Long.MAX_VALUE
        initSent = false
        startSent = false
        requestedCanvas = null
        advanceVideoNegotiation()
    }

    fun requestKeyFrame() = write(CarLifeWire.VIDEO_RESET)

    fun encrypt(bytes: ByteArray) = crypt(bytes, Cipher.ENCRYPT_MODE)

    fun decrypt(bytes: ByteArray) = crypt(bytes, Cipher.DECRYPT_MODE)

    val encryptedAudioReady: Boolean
        get() = version.encrypted && proofVerified && admitted && encryptionReady

    fun destroy() {
        aesKey?.fill(0)
        aesKey = null
        rsaKey = null
    }

    private fun acceptVersion(match: Long?) {
        if (match == 0L || match == 2L) versionRejected = true
        carLifeRequire(match == 1L && (!version.encrypted || !versionMatched), "协议版本被拒绝或响应重复")
        if (versionMatched) return
        versionMatched = true
        write(CarLifeWire.STATISTICS, carLifeProto {
            string(1, "touping")
            string(2, "4.0.0")
            int(3, 16)
            string(4, "20352101")
            for (field in 5..7) int(field, 0)
        })
        if (version == CarLifeVersion.Plain32) {
            write(CarLifeWire.AUTH_REQUEST, carLifeProto { string(1, "CarLife_1.0.0") })
        }
    }

    private fun acceptPhone(body: ByteArray) {
        if (!version.encrypted && info != null) return
        if (version.encrypted) {
            carLifeRequire(versionMatched && info == null, "手机设备信息顺序错误")
            val fields = CarLifeProto.fields(body)
            fun identity(number: Int): String {
                val bytes = fields.firstOrNull { it.number == number }?.bytes
                carLifeRequire(bytes != null && bytes.size <= 1024, "手机设备信息缺少字段 $number")
                val value = bytes!!.decodeToString()
                carLifeRequire(value.isNotBlank(), "手机设备信息字段 $number 为空")
                return value
            }
            info = PhoneIdentity(identity(4), identity(14), identity(20))
        } else {
            info = PhoneIdentity("", "", "")
        }

        write(CarLifeWire.HU_INFO, carLifeProto {
            string(1, "Android")
            if (!version.encrypted) {
                string(2, "unknown")
                string(3, "unknown")
                string(4, RECEIVER_NAME)
                val abis = Build.SUPPORTED_ABIS
                string(5, abis.firstOrNull().orEmpty())
                string(6, abis.getOrNull(1) ?: abis.firstOrNull().orEmpty())
                string(7, RECEIVER_NAME)
                val canvas = display()
                string(8, "${canvas.width}x${canvas.height}")
            }
            string(13, RECEIVER_NAME)
            string(14, RECEIVER_NAME)
            string(19, Build.VERSION.RELEASE)
            string(23, receiverAddress)
            string(24, RECEIVER_NAME)
        })
        if (version.encrypted) {
            write(CarLifeWire.AUTH_REQUEST, carLifeProto { string(1, challenge) })
        }
    }

    private fun verifyProof(body: ByteArray) {
        val identity = info ?: throw CarLifeProtocolException("认证响应早于设备信息")
        carLifeRequire(!proofVerified, "认证响应重复")
        val proof = firstText(body, 1).orEmpty().encodeToByteArray()
        val material = "CARLIFE${identity.brand}${identity.model}${identity.sdk}${challenge.substring(4)}"
        val digest = MessageDigest.getInstance("MD5").digest(material.encodeToByteArray())
        val hex = "0123456789abcdef"
        val expected = ByteArray(32)
        digest.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xff
            expected[index * 2] = hex[value ushr 4].code.toByte()
            expected[index * 2 + 1] = hex[value and 15].code.toByte()
        }
        carLifeRequire(MessageDigest.isEqual(expected, proof), "手机挑战应答验证失败")
        proofVerified = true
        write(CarLifeWire.AUTH_PROOF_ACCEPTED, carLifeProto { int(1, 1) })
    }

    private fun acceptAdmission(result: Long?) {
        val ordered = when (version) {
            CarLifeVersion.Encrypted -> info != null && !admitted
            CarLifeVersion.Plain30 -> versionMatched && info != null
            CarLifeVersion.Plain32 -> versionMatched
        }
        carLifeRequire(ordered && result == 1L, "手机拒绝会话准入或准入消息顺序错误")
        admitted = true
        write(CarLifeWire.ADMISSION_ACK)
    }

    fun validateRsaRequest() {
        carLifeRequire(featuresSent && !rsaExchanged, "RSA 请求顺序错误")
    }

    private fun sendPublicKey(prepared: KeyPair?) {
        validateRsaRequest()
        val pair = prepared ?: throw CarLifeProtocolException("RSA 密钥生成失败")
        rsaExchanged = true
        rsaKey = pair.private
        val publicKey = Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)
        write(CarLifeWire.RSA_PUBLIC_KEY, carLifeProto { string(1, publicKey) })
    }

    private fun installSeed(encoded: String?) {
        val privateKey = rsaKey ?: throw CarLifeProtocolException("密钥材料早于 RSA 交换")
        carLifeRequire(aesKey == null && encoded != null, "密钥材料缺失或重复")
        val seed = try {
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.DECRYPT_MODE, privateKey)
            cipher.doFinal(Base64.decode(encoded, Base64.DEFAULT))
        } catch (_: GeneralSecurityException) {
            throw CarLifeProtocolException("无法解密会话密钥")
        } catch (_: IllegalArgumentException) {
            throw CarLifeProtocolException("会话密钥编码无效")
        }
        if (seed.size !in AES_KEY_SIZES) {
            seed.fill(0)
            throw CarLifeProtocolException("会话密钥长度无效")
        }
        rsaKey = null
        aesKey = seed
        write(CarLifeWire.AES_ACK)
    }

    private fun crypt(bytes: ByteArray, direction: Int): ByteArray {
        val key = aesKey ?: return bytes
        if (bytes.isEmpty()) return bytes
        return try {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(direction, SecretKeySpec(key, "AES"))
            cipher.doFinal(bytes)
        } catch (_: GeneralSecurityException) {
            throw CarLifeProtocolException("CarLife 密文无法处理")
        }
    }

    private fun advanceVideoNegotiation() {
        val canSendFeatures = when (version) {
            CarLifeVersion.Encrypted -> proofVerified && featuresRequested
            CarLifeVersion.Plain30 -> versionMatched && info != null
            CarLifeVersion.Plain32 -> versionMatched && info != null && featuresRequested
        }
        if (canSendFeatures && !featuresSent) {
            val features = when (version) {
                CarLifeVersion.Encrypted -> listOf(
                    "CONTENT_ENCRYPTION" to 1, "VOICE_MIC" to 1, "DISABLE_RESOLUTION_OPTION" to 1,
                )
                CarLifeVersion.Plain30 -> listOf(
                    "CONTENT_ENCRYPTION" to 0, "VOICE_MIC" to 1, "CONNECT_TYPE" to 5,
                    "I_FRAME_INTERVAL" to 20, "DISABLE_RESOLUTION_OPTION" to 1,
                )
                CarLifeVersion.Plain32 -> listOf(
                    "FOCUS_UI" to 0, "VOICE_MIC" to 1, "AUDIO_TRANSMISSION_MODE" to 0,
                )
            }
            write(CarLifeWire.FEATURE_RESPONSE, carLifeProto {
                int(1, features.size)
                for ((key, value) in features) bytes(2, carLifeProto {
                    string(1, key)
                    int(2, value)
                })
                if (version == CarLifeVersion.Plain30) {
                    int(3, 0)
                    string(4, RECEIVER_NAME)
                    string(5, receiverAddress)
                }
            })
            featuresSent = true
            if (version == CarLifeVersion.Plain30) featureDeadlineMs = SystemClock.elapsedRealtime() + 2_000
        }

        val canInit = when (version) {
            CarLifeVersion.Encrypted -> proofVerified && admitted && encryptionReady
            CarLifeVersion.Plain30 -> featuresSent &&
                (featuresAck || SystemClock.elapsedRealtime() >= featureDeadlineMs)
            CarLifeVersion.Plain32 -> featuresSent && admitted
        }
        if (canInit && !initSent) {
            val canvas = display()
            write(CarLifeWire.VIDEO_INIT, carLifeProto {
                int(1, canvas.width)
                int(2, canvas.height)
                int(3, fps)
            })
            requestedCanvas = canvas
            initSent = true
        }
    }

    private fun startVideo(body: ByteArray): CarLifeCanvas {
        carLifeRequire(initSent && !startSent, "视频编码器响应顺序错误")
        val fields = CarLifeProto.fields(body)
        val result = CarLifeCanvas.fromPeer(
            fields.firstOrNull { it.number == 1 }?.int,
            fields.firstOrNull { it.number == 2 }?.int,
        ) ?: throw CarLifeProtocolException("手机报告的视频尺寸无效")
        startSent = true
        write(CarLifeWire.VIDEO_START)
        return result
    }

    private fun write(kind: Int, payload: ByteArray = CarLifeWire.empty) = send(kind, encrypt(payload))

    private fun firstInt(body: ByteArray, number: Int) =
        CarLifeProto.fields(body).firstOrNull { it.number == number }?.int

    private fun firstText(body: ByteArray, number: Int) =
        CarLifeProto.fields(body).firstOrNull { it.number == number }?.bytes?.decodeToString()

    private fun moduleResponse(body: ByteArray): ByteArray? {
        if (body.size > 4096) return null
        val fields = try {
            CarLifeProto.fields(body)
        } catch (_: CarLifeProtocolException) {
            return null
        }
        val modules = fields.filter { it.number == 2 }
        val counts = fields.filter { it.number == 1 }
        if (modules.size > 32 || counts.size > 1 ||
            (counts.isNotEmpty() && counts.single().int != modules.size.toLong())
        ) return null
        val enabled = linkedSetOf<Int>()
        for (module in modules) {
            val entry = try {
                CarLifeProto.fields(module.bytes ?: return null)
            } catch (_: CarLifeProtocolException) {
                return null
            }
            val id = entry.filter { it.number == 1 }.singleOrNull()?.int ?: return null
            val status = entry.filter { it.number == 2 }.singleOrNull()?.int ?: return null
            if (id in 1L..9L && ((id != 4L && id != 6L) || status != 0L)) enabled.add(id.toInt())
        }
        if (enabled.isEmpty()) return null
        return carLifeProto {
            int(1, enabled.size)
            for (id in enabled) bytes(2, carLifeProto {
                int(1, id)
                int(2, 1)
            })
        }
    }

    private companion object {
        const val RECEIVER_NAME = "touping"
        val AES_KEY_SIZES = setOf(16, 24, 32)
    }
}

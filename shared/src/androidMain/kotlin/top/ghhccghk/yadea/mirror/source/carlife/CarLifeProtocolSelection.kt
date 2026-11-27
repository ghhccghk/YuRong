package top.ghhccghk.yadea.mirror.source.carlife

import android.os.SystemClock

internal enum class CarLifeRoundEnd { Command, SecondaryChannel, FirstPicture }

internal data class CarLifeRoundEvidence(
    val handshakeSeen: Boolean,
    val versionMatched: Boolean,
    val versionRejected: Boolean,
    val pictureReceived: Boolean,
)

internal class CarLifeProtocolSelection(private val automatic: Boolean) {
    private sealed interface Stage {
        data object Initial : Stage
        data object Confirmed : Stage
        data object EncryptedOnly : Stage
        data object Exhausted : Stage
        data object RestartProbe : Stage
        data class CheckEncrypted(val retry: CarLifeVersion, val recover: CarLifeVersion) : Stage
        data class CheckPlain(val recover: CarLifeVersion) : Stage
        data class Backoff(val retry: CarLifeVersion?, val until: Long) : Stage
        data class SlowRetry(val until: Long) : Stage
    }

    var version = CarLifeVersion.Encrypted
        private set
    private var stage: Stage = Stage.Initial
    private var failures30 = 0
    private var failures32 = 0
    private var matched30 = false
    private var usedDelayedRetry = false
    private var usedRestartRejection = false

    fun delayMs(): Long = when (val current = stage) {
        is Stage.Backoff -> (current.until - SystemClock.elapsedRealtime()).coerceAtLeast(1_000)
        is Stage.SlowRetry -> RECOVERY_DELAY_MS
        else -> 1_000
    }

    fun commandRefused() {
        val current = stage
        if (current is Stage.CheckEncrypted || current is Stage.CheckPlain ||
            current is Stage.SlowRetry || current == Stage.RestartProbe ||
            (current is Stage.Backoff && current.retry != null)
        ) {
            usedDelayedRetry = false
            usedRestartRejection = false
            backoff(null)
        }
    }

    fun roundEnded(evidence: CarLifeRoundEvidence, reason: CarLifeRoundEnd) {
        if (!automatic) return
        if (evidence.handshakeSeen) {
            switch(CarLifeVersion.Encrypted, Stage.EncryptedOnly)
            return
        }
        if (version.encrypted) {
            if (reason == CarLifeRoundEnd.Command || evidence.versionRejected) afterEncrypted(evidence)
            return
        }

        if (evidence.pictureReceived) {
            stage = Stage.Confirmed
            failures32 = 0
            usedDelayedRetry = false
            usedRestartRejection = false
        }
        if (evidence.versionRejected) {
            afterPlainRejection()
            return
        }
        if (version == CarLifeVersion.Plain30) matched30 = matched30 || evidence.versionMatched
        if (reason == CarLifeRoundEnd.SecondaryChannel || evidence.pictureReceived || stage is Stage.SlowRetry) return

        when (version) {
            CarLifeVersion.Plain30 -> {
                failures30++
                if (failures30 >= STARTUP_LIMIT) {
                    if (stage == Stage.RestartProbe || (stage == Stage.Initial && matched30)) {
                        switch(CarLifeVersion.Plain32, stage)
                    } else {
                        afterPlain30Exhausted(false)
                    }
                }
            }
            CarLifeVersion.Plain32 -> when (stage) {
                Stage.Confirmed -> {
                    failures32++
                    if (failures32 >= STARTUP_LIMIT) checkEncrypted(CarLifeVersion.Plain30, CarLifeVersion.Plain32)
                }
                Stage.RestartProbe, is Stage.CheckPlain -> afterPlain32Exhausted(CarLifeVersion.Plain32, false)
                else -> checkEncrypted(CarLifeVersion.Plain32, CarLifeVersion.Plain32)
            }
            CarLifeVersion.Encrypted -> Unit
        }
    }

    private fun afterEncrypted(evidence: CarLifeRoundEvidence) {
        val now = SystemClock.elapsedRealtime()
        when (val current = stage) {
            Stage.Initial -> switch(CarLifeVersion.Plain30, Stage.Initial)
            is Stage.CheckEncrypted -> checkPlain(current.retry, current.recover)
            is Stage.Backoff -> if (now >= current.until) {
                val retry = current.retry
                if (retry == null) {
                    beginRestartProbe()
                } else {
                    usedDelayedRetry = true
                    checkPlain(retry, retry)
                }
            }
            is Stage.SlowRetry -> if (evidence.versionRejected && now >= current.until && !usedRestartRejection) {
                usedRestartRejection = true
                beginRestartProbe()
            }
            else -> Unit
        }
    }

    private fun afterPlainRejection() {
        if (stage == Stage.RestartProbe) {
            if (version == CarLifeVersion.Plain30) {
                switch(CarLifeVersion.Plain32, Stage.RestartProbe)
            } else {
                afterPlain32Exhausted(CarLifeVersion.Plain32, true)
            }
        } else if (version == CarLifeVersion.Plain32) {
            checkEncrypted(CarLifeVersion.Plain30, CarLifeVersion.Plain30)
        } else if (stage == Stage.Initial) {
            switch(CarLifeVersion.Plain32, Stage.Initial)
        } else {
            afterPlain30Exhausted(true)
        }
    }

    private fun afterPlain30Exhausted(rejected: Boolean) = when (val current = stage) {
        is Stage.CheckPlain -> afterPlain32Exhausted(current.recover, rejected)
        is Stage.SlowRetry -> afterPlain32Exhausted(CarLifeVersion.Plain30, rejected)
        else -> switch(CarLifeVersion.Encrypted, Stage.Exhausted)
    }

    private fun afterPlain32Exhausted(retry: CarLifeVersion, rejected: Boolean) {
        if (usedDelayedRetry) {
            val next = if (rejected) CarLifeVersion.Encrypted else version
            switch(next, Stage.SlowRetry(SystemClock.elapsedRealtime() + RECOVERY_DELAY_MS))
        } else {
            backoff(retry)
        }
    }

    private fun backoff(retry: CarLifeVersion?) =
        switch(CarLifeVersion.Encrypted, Stage.Backoff(retry, SystemClock.elapsedRealtime() + RECOVERY_DELAY_MS))

    private fun checkPlain(retry: CarLifeVersion, recover: CarLifeVersion) {
        reset30()
        switch(retry, Stage.CheckPlain(recover))
    }

    private fun checkEncrypted(retry: CarLifeVersion, recover: CarLifeVersion) =
        switch(CarLifeVersion.Encrypted, Stage.CheckEncrypted(retry, recover))

    private fun beginRestartProbe() {
        reset30()
        usedDelayedRetry = true
        switch(CarLifeVersion.Plain30, Stage.RestartProbe)
    }

    private fun reset30() {
        failures30 = 0
        matched30 = false
    }

    private fun switch(next: CarLifeVersion, nextStage: Stage) {
        version = next
        stage = nextStage
    }

    private companion object {
        const val STARTUP_LIMIT = 3
        const val RECOVERY_DELAY_MS = 15_000L
    }
}

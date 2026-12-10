package com.paydock.core.telemetry

import com.paydock.telemetry.Telemetry
import com.paydock.telemetry.TelemetryEvent

internal class PaymentStepTrail(
    private val telemetry: Telemetry,
    private val widget: String,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var paymentId: String? = null
    private var startedAt = 0L
    private var seq = 0
    private var terminals = 0
    private val counts = mutableMapOf<String, Int>()

    @Volatile
    var ended = false
        private set

    @Synchronized
    fun begin(paymentId: String?) {
        this.paymentId = paymentId
        startedAt = nanoTime()
        seq = 0
        terminals = 0
        counts.clear()
        ended = false
    }

    @Synchronized
    fun markEnded() {
        ended = true
    }

    @Synchronized
    fun step(
        name: String,
        terminal: Boolean = false,
        active: Boolean = true,
        limit: Int? = null,
        fill: (TelemetryEvent.PaymentStep, Int) -> TelemetryEvent.PaymentStep = { event, _ -> event },
    ) {
        runCatching {
            val id = paymentId
            if (!telemetry.isActive || id == null || !active) return
            if (terminal) ended = true
            val count = (counts[name] ?: 0) + 1
            if (seq >= MAX_STEPS || (limit != null && count > limit)) return
            val event = TelemetryEvent.PaymentStep(
                widget = widget,
                paymentId = id,
                name = name,
                seq = seq + 1,
                elapsedMs = maxOf(0L, (nanoTime() - startedAt) / NANOS_PER_MILLI),
                terminalIndex = if (terminal) terminals + 1 else null,
            )
            telemetry.report(fill(event, count))
            seq += 1
            counts[name] = count
            if (terminal) terminals += 1
        }
    }

    private companion object {
        const val MAX_STEPS = 40
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

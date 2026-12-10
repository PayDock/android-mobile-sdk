package com.paydock.core.telemetry

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

internal class PaymentLifecycleSteps(
    private val trail: PaymentStepTrail,
    private val nanoTime: () -> Long = System::nanoTime,
) : DefaultLifecycleObserver {
    private var stoppedAt: Long? = null

    override fun onStop(owner: LifecycleOwner) {
        runCatching {
            stoppedAt = nanoTime()
            trail.step(APP_BACKGROUNDED, active = !trail.ended)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        runCatching {
            val stopped = stoppedAt ?: return
            stoppedAt = null
            val away = maxOf(0L, (nanoTime() - stopped) / NANOS_PER_MILLI)
            trail.step(APP_FOREGROUNDED, active = !trail.ended) { event, _ -> event.copy(durationMs = away) }
        }
    }

    fun removed() {
        runCatching { trail.step(WIDGET_REMOVED) }
    }

    private companion object {
        const val APP_BACKGROUNDED = "app_backgrounded"
        const val APP_FOREGROUNDED = "app_foregrounded"
        const val WIDGET_REMOVED = "widget_removed"
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

@Composable
internal fun ReportPaymentLifecycle(trail: PaymentStepTrail) {
    val active = remember { telemetryOrNull()?.isActive == true }
    DisposableEffect(trail) {
        val steps = PaymentLifecycleSteps(trail)
        val lifecycle = runCatching { ProcessLifecycleOwner.get().lifecycle.takeIf { active } }.getOrNull()
        runCatching { lifecycle?.addObserver(steps) }
        onDispose {
            runCatching { lifecycle?.removeObserver(steps) }
            steps.removed()
        }
    }
}

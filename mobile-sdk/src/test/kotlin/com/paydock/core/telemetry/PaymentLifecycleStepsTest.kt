package com.paydock.core.telemetry

import androidx.lifecycle.LifecycleOwner
import com.paydock.telemetry.Telemetry
import com.paydock.telemetry.TelemetryEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class PaymentLifecycleStepsTest {

    private val telemetry = RecordingTelemetry()
    private val owner = mockk<LifecycleOwner>()
    private var nanos = 0L

    private fun trail(telemetry: Telemetry = this.telemetry) =
        PaymentStepTrail(telemetry, WIDGET, nanoTime = { nanos }).apply { begin(PAYMENT_ID) }

    private fun steps(trail: PaymentStepTrail) = PaymentLifecycleSteps(trail, nanoTime = { nanos })

    @Test
    fun aStartWithNoStop_reportsNothing() {
        val steps = steps(trail())

        steps.onStart(owner)
        steps.onStart(owner)

        assertEquals(emptyList<TelemetryEvent>(), telemetry.events)
    }

    @Test
    fun aStopThenAStart_reportBackgroundedThenForegroundedWithTheTimeAway_once() {
        val steps = steps(trail())
        nanos = 2_000_000_000L
        steps.onStop(owner)
        nanos += 3_450_900_000L
        steps.onStart(owner)
        steps.onStart(owner)

        assertEquals(
            listOf(
                TelemetryEvent.PaymentStep(WIDGET, PAYMENT_ID, "app_backgrounded", 1, 2_000),
                TelemetryEvent.PaymentStep(WIDGET, PAYMENT_ID, "app_foregrounded", 2, 5_450, durationMs = 3_450)
            ),
            telemetry.events
        )
    }

    @Test
    fun aClockThatGoesBack_givesZeroTimeAway() {
        val steps = steps(trail())
        nanos = 2_000_000_000L
        steps.onStop(owner)
        nanos = 1_000_000_000L
        steps.onStart(owner)

        assertEquals(0L, telemetry.paymentSteps.last().durationMs)
    }

    @Test
    fun afterATerminalStep_stopAndStartReportNothing_andRemovedStillReports() {
        val trail = trail()
        val steps = steps(trail)
        trail.step("auth_success", terminal = true)

        steps.onStop(owner)
        steps.onStart(owner)
        steps.removed()

        assertEquals(listOf("auth_success", "widget_removed"), telemetry.paymentSteps.map { it.name })
        assertEquals(listOf(1, 2), telemetry.paymentSteps.map { it.seq })
    }

    @Test
    fun afterMarkEnded_stopAndStartReportNothing_andRemovedStillReports() {
        val trail = trail()
        val steps = steps(trail)
        trail.markEnded()

        steps.onStop(owner)
        steps.onStart(owner)
        steps.removed()

        assertEquals(
            listOf(TelemetryEvent.PaymentStep(WIDGET, PAYMENT_ID, "widget_removed", 1, 0)),
            telemetry.events
        )
    }

    @Test
    fun anAttemptThatEndsWhileAway_reportsBackgroundedOnly_andANewAttemptReportsAgain() {
        val trail = trail()
        val steps = steps(trail)

        steps.onStop(owner)
        trail.markEnded()
        steps.onStart(owner)
        trail.begin(OTHER_PAYMENT_ID)
        steps.onStart(owner)
        steps.onStop(owner)

        assertEquals(
            listOf(PAYMENT_ID to "app_backgrounded", OTHER_PAYMENT_ID to "app_backgrounded"),
            telemetry.paymentSteps.map { it.paymentId to it.name }
        )
    }

    @Test
    fun aTrailThatWasNeverBegun_reportsNothing() {
        val steps = steps(PaymentStepTrail(telemetry, WIDGET))

        steps.onStop(owner)
        steps.onStart(owner)
        steps.removed()

        assertEquals(emptyList<TelemetryEvent>(), telemetry.events)
    }

    @Test
    fun aThrowingTrail_andAThrowingClock_doNotThrowOutOfAnyCallback() {
        val throwing = mockk<PaymentStepTrail>()
        every { throwing.ended } returns false
        every { throwing.step(any(), any(), any(), any(), any()) } throws IllegalStateException("step")
        val steps = steps(throwing)

        steps.onStop(owner)
        steps.onStart(owner)
        steps.removed()

        verify(exactly = 3) { throwing.step(any(), any(), any(), any(), any()) }

        every { throwing.ended } throws IllegalStateException("ended")
        steps.onStop(owner)
        steps.onStart(owner)

        val noClock = PaymentLifecycleSteps(trail(), nanoTime = { error("clock") })
        noClock.onStop(owner)
        noClock.onStart(owner)
        assertEquals(emptyList<TelemetryEvent>(), telemetry.events)
    }

    @Test
    fun inactiveTelemetry_reportsNothing() {
        val inactive = RecordingTelemetry(isActive = false)
        val steps = steps(trail(inactive))

        steps.onStop(owner)
        steps.onStart(owner)
        steps.removed()

        assertEquals(emptyList<TelemetryEvent>(), inactive.events)
    }

    @Test
    fun noCallback_finishesTheAttempt() {
        val steps = steps(trail())

        steps.onStop(owner)
        steps.onStart(owner)
        steps.removed()

        assertEquals(3, telemetry.paymentSteps.size)
        assertEquals(emptyList<TelemetryEvent.PaymentFinished>(), telemetry.paymentsFinished)
        assertTrue(telemetry.paymentSteps.all { it.terminalIndex == null })
    }

    @Test
    fun theHelper_addsItsObserverOnlyWhenTelemetryIsActive_andRemovesItOnDispose() {
        val helper = WidgetSourceScan.function(
            WidgetSourceScan.read("core/telemetry/ReportPaymentLifecycle.kt"),
            "ReportPaymentLifecycle"
        )
        val dispose = helper.substringAfter("onDispose {", missingDelimiterValue = "")

        assertEquals(1, WidgetSourceScan.count(helper, "remember { telemetryOrNull()?.isActive == true }"))
        assertEquals(1, WidgetSourceScan.count(helper, "ProcessLifecycleOwner.get().lifecycle.takeIf { active }"))
        assertEquals(1, WidgetSourceScan.count(helper, "lifecycle?.addObserver(steps)"))
        assertEquals(1, WidgetSourceScan.count(helper, "removeObserver("))
        assertEquals(1, WidgetSourceScan.count(dispose, "lifecycle?.removeObserver(steps)"))
        assertEquals(1, WidgetSourceScan.count(dispose, "steps.removed()"))
    }

    @Test
    fun theStandalone3dsWidget_reportsItsLifecycleOnce_afterItsLaunchEffect() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val afterLaunch = source.substringAfter("viewModel.eventFlow.collect", missingDelimiterValue = "")

        assertEquals(1, WidgetSourceScan.count(source, "ReportPaymentLifecycle("))
        assertEquals(1, WidgetSourceScan.count(afterLaunch, "ReportPaymentLifecycle(viewModel.steps)"))
    }

    private companion object {
        const val WIDGET = "standalone_3ds"
        const val PAYMENT_ID = "payment-1"
        const val OTHER_PAYMENT_ID = "payment-2"
    }
}

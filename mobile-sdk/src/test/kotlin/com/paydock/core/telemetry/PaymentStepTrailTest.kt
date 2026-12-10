package com.paydock.core.telemetry

import com.paydock.telemetry.Telemetry
import com.paydock.telemetry.TelemetryEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class PaymentStepTrailTest {

    private val telemetry = RecordingTelemetry()
    private var nanos = 0L

    private fun trail(telemetry: Telemetry = this.telemetry) =
        PaymentStepTrail(telemetry, WIDGET, nanoTime = { nanos })

    @Test
    fun aClosedTrail_andInactiveTelemetry_reportNothing_andNeverRunFill() {
        var filled = 0
        val fill = { event: TelemetryEvent.PaymentStep, _: Int -> event.also { filled += 1 } }
        val inactive = RecordingTelemetry(isActive = false)

        trail().step("page_finished", fill = fill)
        trail().apply { begin(null) }.step("page_finished", fill = fill)
        trail(inactive).apply { begin(PAYMENT_ID) }.step("page_finished", terminal = true, fill = fill)

        assertEquals(emptyList<TelemetryEvent>(), telemetry.events)
        assertEquals(emptyList<TelemetryEvent>(), inactive.events)
        assertEquals(0, filled)
    }

    @Test
    fun steps_carryTheWidgetTheIdTheSequenceAndTheElapsedTime_andASecondBeginRestartsThem() {
        val trail = trail()
        nanos = 5_000_000_000L
        trail.begin(PAYMENT_ID)
        trail.step("page_load_started")
        nanos += 1_240_900_000L
        trail.step("page_finished")
        nanos += 400_000_000L
        trail.step("auth_info")

        assertEquals(
            listOf(
                TelemetryEvent.PaymentStep(WIDGET, PAYMENT_ID, "page_load_started", 1, 0),
                TelemetryEvent.PaymentStep(WIDGET, PAYMENT_ID, "page_finished", 2, 1_240),
                TelemetryEvent.PaymentStep(WIDGET, PAYMENT_ID, "auth_info", 3, 1_640)
            ),
            telemetry.paymentSteps
        )

        nanos += 60_000_000_000L
        trail.begin(OTHER_PAYMENT_ID)
        nanos += 7_000_000L
        trail.step("page_load_started")

        assertEquals(
            TelemetryEvent.PaymentStep(WIDGET, OTHER_PAYMENT_ID, "page_load_started", 1, 7),
            telemetry.paymentSteps.last()
        )
    }

    @Test
    fun elapsedMs_isNeverNegative_whenTheClockGoesBack() {
        val trail = trail()
        nanos = 9_000_000L
        trail.begin(PAYMENT_ID)
        nanos = 1_000_000L
        trail.step("page_finished")

        assertEquals(0L, telemetry.paymentSteps.single().elapsedMs)
    }

    @Test
    fun terminalSteps_getTerminalIndex1Then2_andOtherStepsNone() {
        val trail = trail().apply { begin(PAYMENT_ID) }

        trail.step("auth_info")
        trail.step("auth_success", terminal = true)
        trail.step("challenge_started")
        trail.step("charge_error", terminal = true)

        assertEquals(listOf(null, 1, null, 2), telemetry.paymentSteps.map { it.terminalIndex })
        assertEquals(listOf(1, 2, 3, 4), telemetry.paymentSteps.map { it.seq })
    }

    @Test
    fun the41stStep_reportsNothing_alsoWhenTerminal_andANewAttemptReportsAgain() {
        val trail = trail().apply { begin(PAYMENT_ID) }

        repeat(39) { trail.step("resource_load_failed") }
        trail.step("auth_success", terminal = true)
        trail.begin(PAYMENT_ID)
        repeat(40) { trail.step("resource_load_failed") }
        trail.step("charge_error", terminal = true)
        trail.step("page_finished")

        assertEquals((1..40).toList() + (1..40).toList(), telemetry.paymentSteps.map { it.seq })
        assertEquals(listOf("auth_success"), telemetry.paymentSteps.map { it.name }.distinct() - "resource_load_failed")
        assertTrue(trail.ended)

        trail.begin(OTHER_PAYMENT_ID)
        trail.step("page_load_started")

        assertEquals(81, telemetry.paymentSteps.size)
        assertEquals(1, telemetry.paymentSteps.last().seq)
    }

    @Test
    fun aStepOverItsLimit_reportsNothing_andOtherNamesStillReport() {
        val trail = trail().apply { begin(PAYMENT_ID) }

        repeat(7) { trail.step("resource_load_failed", limit = 5) }
        trail.step("page_finished")

        assertEquals(
            List(5) { "resource_load_failed" } + "page_finished",
            telemetry.paymentSteps.map { it.name }
        )
        assertEquals((1..6).toList(), telemetry.paymentSteps.map { it.seq })
    }

    @Test
    fun fill_getsTheEventAndThePerNameCount_andItsResultIsReported() {
        val trail = trail().apply { begin(PAYMENT_ID) }
        val fill = { event: TelemetryEvent.PaymentStep, count: Int -> event.copy(count = count) }

        trail.step("page_load_started", fill = fill)
        trail.step("page_finished", fill = fill)
        trail.step("page_load_started", fill = fill)
        trail.begin(OTHER_PAYMENT_ID)
        trail.step("page_load_started", fill = fill)

        assertEquals(listOf(1, 1, 2, 1), telemetry.paymentSteps.map { it.count })
    }

    @Test
    fun ended_isSetByMarkEndedAndByATerminalStep_andClearedByBegin() {
        val trail = trail()
        assertFalse(trail.ended)

        trail.begin(PAYMENT_ID)
        trail.step("auth_info")
        assertFalse(trail.ended)

        trail.markEnded()
        assertTrue(trail.ended)
        assertEquals(listOf("auth_info"), telemetry.paymentSteps.map { it.name })

        trail.begin(OTHER_PAYMENT_ID)
        assertFalse(trail.ended)

        trail.step("charge_error", terminal = true)
        assertTrue(trail.ended)
    }

    @Test
    fun aThrowingFill_andAThrowingReport_doNotThrowOutOfStep_andTheNextStepReports() {
        val trail = trail().apply { begin(PAYMENT_ID) }

        trail.step("page_finished") { _, _ -> error("fill") }
        trail.step("auth_info")

        assertEquals(listOf("auth_info"), telemetry.paymentSteps.map { it.name })

        var failing = true
        val reported = mutableListOf<TelemetryEvent>()
        val flaky = object : Telemetry {
            override val isActive = true
            override fun report(event: TelemetryEvent) {
                check(!failing)
                reported += event
            }
        }
        val other = trail(flaky).apply { begin(PAYMENT_ID) }

        other.step("page_finished")
        failing = false
        other.step("auth_info")

        assertEquals(listOf("auth_info"), reported.map { (it as TelemetryEvent.PaymentStep).name })
    }

    @Test
    fun anInactiveStep_reportsNothing_andUsesNoSequenceNumber() {
        val trail = trail().apply { begin(PAYMENT_ID) }

        trail.step("page_load_started")
        trail.step("app_backgrounded", terminal = true, active = false)
        trail.step("page_finished")

        assertEquals(listOf("page_load_started", "page_finished"), telemetry.paymentSteps.map { it.name })
        assertEquals(listOf(1, 2), telemetry.paymentSteps.map { it.seq })
        assertFalse(trail.ended)
    }

    @Test
    fun eightThreadsCallingStep_getDistinctSequenceNumbers() {
        val trail = trail().apply { begin(PAYMENT_ID) }
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)

        repeat(8) {
            pool.execute {
                start.await()
                repeat(5) { trail.step("resource_load_failed") }
            }
        }
        start.countDown()
        pool.shutdown()

        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals((1..40).toList(), telemetry.paymentSteps.map { it.seq }.sorted())
    }

    private companion object {
        const val WIDGET = "Standalone3DSWidget"
        const val PAYMENT_ID = "e7a3c915-4d2b-4f80-b6c1-0a9d5e72f348"
        const val OTHER_PAYMENT_ID = "3c8f1a6e-9d42-4b75-a0e3-7f5b2c9d1e64"
    }
}

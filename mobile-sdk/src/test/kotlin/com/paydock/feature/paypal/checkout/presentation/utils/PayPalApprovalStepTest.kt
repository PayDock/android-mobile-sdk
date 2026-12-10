package com.paydock.feature.paypal.checkout.presentation.utils

import android.app.Activity
import android.content.Intent
import com.paydock.core.telemetry.PaymentStepTrail
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.telemetry.SdkWidget
import com.paydock.telemetry.TelemetryEvent
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class PayPalApprovalStepTest {

    private val telemetry = RecordingTelemetry()
    private val trail = PaymentStepTrail(telemetry, SdkWidget.PAYPAL).apply { begin("payment-1") }

    private fun data(
        paymentMethodId: String? = null,
        payerId: String? = null,
        cancellation: String? = null,
        status: Int? = null,
    ) = mockk<Intent> {
        every { getStringExtra(any()) } returns null
        every { getStringExtra("PAYPAL_PAYMENT_METHOD_ID") } returns paymentMethodId
        every { getStringExtra("PAYPAL_PAYER_ID") } returns payerId
        every { getStringExtra("PAYPAL_CANCELLATION_STATUS") } returns cancellation
        every { getIntExtra(any(), any()) } answers { status ?: secondArg() }
    }

    private val failed = "approval_failed"

    @Test
    fun `OK with both IDs is approval_finished`() {
        assertEquals(
            PayPalApprovalStep("approval_finished"),
            payPalApprovalStep(Activity.RESULT_OK, data(paymentMethodId = "method", payerId = "payer"))
        )
    }

    @Test
    fun `OK with an ID missing is approval_failed with missing_ids`() {
        val expected = PayPalApprovalStep(failed, "missing_ids")

        assertEquals(expected, payPalApprovalStep(Activity.RESULT_OK, data(paymentMethodId = "method")))
        assertEquals(expected, payPalApprovalStep(Activity.RESULT_OK, data(payerId = "payer")))
        assertEquals(expected, payPalApprovalStep(Activity.RESULT_OK, data()))
    }

    @Test
    fun `a shopper cancel is no step`() {
        assertNull(payPalApprovalStep(Activity.RESULT_CANCELED, data(cancellation = "USER_INITIATED", status = 7)))
    }

    @Test
    fun `cancelled with a status is approval_failed with sdk_error and the status as the code`() {
        assertEquals(
            PayPalApprovalStep(failed, "sdk_error", 7),
            payPalApprovalStep(Activity.RESULT_CANCELED, data(status = 7))
        )
    }

    @Test
    fun `cancelled with no status or an unknown cancellation status is sdk_error with the handler's default code`() {
        val expected = PayPalApprovalStep(failed, "sdk_error", -1)

        assertEquals(expected, payPalApprovalStep(Activity.RESULT_CANCELED, data()))
        assertEquals(expected, payPalApprovalStep(Activity.RESULT_CANCELED, data(cancellation = "OTHER")))
    }

    @Test
    fun `another result code is approval_failed with unknown_result`() {
        assertEquals(
            PayPalApprovalStep(failed, "unknown_result"),
            payPalApprovalStep(Activity.RESULT_FIRST_USER, data(paymentMethodId = "method", payerId = "payer"))
        )
    }

    @Test
    fun `no data is approval_failed with no_data whatever the result code`() {
        val expected = PayPalApprovalStep(failed, "no_data")

        assertEquals(expected, payPalApprovalStep(Activity.RESULT_OK, null))
        assertEquals(expected, payPalApprovalStep(Activity.RESULT_CANCELED, null))
    }

    @Test
    fun `approvalResult sends the classified step with its reason and code only`() {
        trail.approvalResult(Activity.RESULT_OK, data(paymentMethodId = "method", payerId = "payer"))
        trail.approvalResult(Activity.RESULT_CANCELED, data(status = 7))
        trail.approvalResult(Activity.RESULT_OK, null)

        fun step(seq: Int, name: String) = TelemetryEvent.PaymentStep(SdkWidget.PAYPAL, "payment-1", name, seq, 0)
        assertEquals(
            listOf(
                step(1, "approval_finished"),
                step(2, failed).copy(reason = "sdk_error", payPalErrorCode = 7),
                step(3, failed).copy(reason = "no_data"),
            ),
            telemetry.paymentSteps.map { it.copy(elapsedMs = 0) }
        )
    }

    @Test
    fun `approvalResult sends nothing for a shopper cancel`() {
        trail.approvalResult(Activity.RESULT_CANCELED, data(cancellation = "USER_INITIATED"))

        assertTrue(telemetry.events.isEmpty())
    }

    @Test
    fun `approvalResult with a throwing classifier does not throw and sends nothing`() {
        val throwing = mockk<Intent> {
            every { getStringExtra(any()) } throws IllegalStateException()
            every { getIntExtra(any(), any()) } throws IllegalStateException()
        }

        trail.approvalResult(Activity.RESULT_OK, throwing)
        trail.approvalResult(Activity.RESULT_CANCELED, throwing)

        assertTrue(telemetry.events.isEmpty())
    }

    @Test
    fun `approvalStarted counts the launches of the attempt and starts again with the next attempt`() {
        trail.approvalStarted()
        trail.approvalStarted()
        trail.begin("payment-2")
        trail.approvalStarted()

        val steps = telemetry.paymentSteps
        assertTrue(steps.all { it.name == "approval_started" })
        assertEquals(listOf(1, 2, 1), steps.map { it.count })
        assertEquals(listOf("payment-1", "payment-1", "payment-2"), steps.map { it.paymentId })
    }

    @Test
    fun `with no open attempt or inactive telemetry nothing is sent`() {
        val inactive = RecordingTelemetry(isActive = false)
        val closed = PaymentStepTrail(telemetry, SdkWidget.PAYPAL)
        val quiet = PaymentStepTrail(inactive, SdkWidget.PAYPAL).apply { begin("payment-1") }

        listOf(closed, quiet).forEach {
            it.approvalStarted()
            it.approvalResult(Activity.RESULT_OK, null)
        }

        assertTrue(telemetry.events.isEmpty())
        assertTrue(inactive.events.isEmpty())
    }
}

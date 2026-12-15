package com.paydock.feature.paypal.checkout.presentation.utils

import com.paydock.telemetry.TelemetryEvent.ChargeStatus
import com.paydock.telemetry.TelemetryEvent.PaymentOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

internal class PayPalChargeFinishTest {

    @Test
    fun `complete is success with the status`() {
        assertEquals(PayPalChargeFinish(PaymentOutcome.SUCCESS, ChargeStatus.COMPLETE), payPalChargeFinish("complete"))
    }

    @Test
    fun `pending is success with the status`() {
        assertEquals(PayPalChargeFinish(PaymentOutcome.SUCCESS, ChargeStatus.PENDING), payPalChargeFinish("pending"))
    }

    @Test
    fun `inreview is unconfirmed with the status`() {
        assertEquals(
            PayPalChargeFinish(PaymentOutcome.UNCONFIRMED, ChargeStatus.IN_REVIEW),
            payPalChargeFinish("inreview")
        )
    }

    @Test
    fun `wallet_initialized is unconfirmed with the status`() {
        assertEquals(
            PayPalChargeFinish(PaymentOutcome.UNCONFIRMED, ChargeStatus.WALLET_INITIALIZED),
            payPalChargeFinish("wallet_initialized")
        )
    }

    @Test
    fun `any other status is success with no status`() {
        listOf("failed", "refunded", "COMPLETE", "in_review", "").forEach { raw ->
            assertEquals(raw, PayPalChargeFinish(PaymentOutcome.SUCCESS, chargeStatus = null), payPalChargeFinish(raw))
        }
    }

    @Test
    fun `a missing status is success with no status`() {
        assertEquals(PayPalChargeFinish(PaymentOutcome.SUCCESS, chargeStatus = null), payPalChargeFinish(null))
    }
}

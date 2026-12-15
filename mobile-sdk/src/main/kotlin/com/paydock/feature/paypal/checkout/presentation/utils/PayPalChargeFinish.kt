package com.paydock.feature.paypal.checkout.presentation.utils

import com.paydock.telemetry.TelemetryEvent

internal data class PayPalChargeFinish(
    val outcome: TelemetryEvent.PaymentOutcome,
    val chargeStatus: TelemetryEvent.ChargeStatus? = null,
)

/** How a PayPal attempt ends in telemetry for the charge status of a 2xx capture response (§ 5.9). */
internal fun payPalChargeFinish(rawStatus: String?): PayPalChargeFinish =
    when (val status = TelemetryEvent.ChargeStatus.from(rawStatus)) {
        TelemetryEvent.ChargeStatus.COMPLETE,
        TelemetryEvent.ChargeStatus.PENDING -> PayPalChargeFinish(TelemetryEvent.PaymentOutcome.SUCCESS, status)
        TelemetryEvent.ChargeStatus.IN_REVIEW,
        TelemetryEvent.ChargeStatus.WALLET_INITIALIZED ->
            PayPalChargeFinish(TelemetryEvent.PaymentOutcome.UNCONFIRMED, status)
        null -> PayPalChargeFinish(TelemetryEvent.PaymentOutcome.SUCCESS)
    }

package com.paydock.feature.paypal.checkout.presentation.utils

import android.app.Activity
import android.content.Intent
import com.paydock.core.presentation.extensions.getStatusExtra
import com.paydock.core.telemetry.PaymentStepTrail

internal data class PayPalApprovalStep(val name: String, val reason: String? = null, val payPalErrorCode: Int? = null)

internal fun payPalApprovalStep(resultCode: Int, data: Intent?): PayPalApprovalStep? = when {
    data == null -> PayPalApprovalStep(APPROVAL_FAILED, "no_data")
    resultCode == Activity.RESULT_OK ->
        if (data.getPaymentMethodIdExtra() != null && data.getPayerIdExtra() != null) {
            PayPalApprovalStep("approval_finished")
        } else {
            PayPalApprovalStep(APPROVAL_FAILED, "missing_ids")
        }
    resultCode == Activity.RESULT_CANCELED ->
        if (data.getCancellationStatusExtra() == CancellationStatus.USER_INITIATED) {
            null
        } else {
            PayPalApprovalStep(APPROVAL_FAILED, "sdk_error", data.getStatusExtra())
        }
    else -> PayPalApprovalStep(APPROVAL_FAILED, "unknown_result")
}

internal fun PaymentStepTrail.approvalStarted() {
    step("approval_started") { event, count -> event.copy(count = count) }
}

internal fun PaymentStepTrail.approvalResult(resultCode: Int, data: Intent?) {
    val result = runCatching { payPalApprovalStep(resultCode, data) }.getOrNull() ?: return
    step(result.name) { event, _ -> event.copy(reason = result.reason, payPalErrorCode = result.payPalErrorCode) }
}

private const val APPROVAL_FAILED = "approval_failed"

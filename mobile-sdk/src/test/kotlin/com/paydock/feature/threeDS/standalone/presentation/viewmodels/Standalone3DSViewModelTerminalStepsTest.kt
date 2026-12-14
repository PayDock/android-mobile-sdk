package com.paydock.feature.threeDS.standalone.presentation.viewmodels

import android.webkit.WebViewClient
import com.paydock.core.BaseKoinUnitTest
import com.paydock.core.MobileSDKTestConstants
import com.paydock.core.data.util.DispatchersProvider
import com.paydock.core.domain.error.exceptions.Standalone3DSException
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.utils.MainDispatcherRule
import com.paydock.feature.threeDS.standalone.domain.model.ui.ChargeError
import com.paydock.feature.threeDS.standalone.domain.model.ui.ChargeErrorEventData
import com.paydock.feature.threeDS.standalone.domain.model.ui.Standalone3DSEvent
import com.paydock.feature.threeDS.standalone.domain.model.ui.StandaloneChargeEventData
import com.paydock.feature.threeDS.standalone.domain.model.ui.enums.StandaloneStatus
import com.paydock.telemetry.TelemetryEvent
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.test.inject
import org.mockito.junit.MockitoJUnitRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(MockitoJUnitRunner::class)
internal class Standalone3DSViewModelTerminalStepsTest : BaseKoinUnitTest() {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dispatchersProvider: DispatchersProvider by inject()

    private lateinit var viewModel: Standalone3DSViewModel
    private lateinit var telemetry: RecordingTelemetry

    private val chargeId = MobileSDKTestConstants.ThreeDS.MOCK_CHARGE_ID

    private val challengeEvent = Standalone3DSEvent.ChargeAuthChallengeEvent(
        data = StandaloneChargeEventData(charge3dsId = chargeId, status = StandaloneStatus.PENDING)
    )
    private val successEvent = Standalone3DSEvent.ChargeAuthSuccessEvent(
        data = StandaloneChargeEventData(charge3dsId = chargeId, status = StandaloneStatus.SUCCESS)
    )
    private val rejectEvent = Standalone3DSEvent.ChargeAuthRejectEvent(
        data = StandaloneChargeEventData(charge3dsId = chargeId, status = StandaloneStatus.ERROR)
    )
    private val errorEvent = Standalone3DSEvent.ChargeErrorEvent(
        data = ChargeErrorEventData(error = ChargeError("error"), charge3dsId = null)
    )

    @Before
    fun setup() {
        telemetry = RecordingTelemetry()
        viewModel = Standalone3DSViewModel(dispatchersProvider, telemetry)
    }

    @Test
    fun `success, reject and error each give one terminal step with index 1, and a status on success and reject`() {
        val expected = listOf(
            successEvent to ("auth_success" to "success"),
            rejectEvent to ("auth_reject" to "error"),
            errorEvent to ("charge_error" to null),
        )
        expected.forEach { (event, step) ->
            val reporting = RecordingTelemetry()
            val model = Standalone3DSViewModel(dispatchersProvider, reporting)
            model.startAttempt(TOKEN)
            model.handleEventResult(Result.success(event))

            val reported = reporting.paymentSteps.single()
            assertEquals(step.first, reported.name)
            assertEquals(step.second, reported.threeDSStatus)
            assertEquals(1, reported.terminalIndex)
            assertEquals(1, reported.seq)
            assertEquals(reporting.paymentsStarted.single().paymentId, reported.paymentId)
            assertTrue(model.steps.ended)
        }
    }

    @Test
    fun `a status the SDK cannot parse gives no status, and a progress step never carries one`() {
        val unparsed = Standalone3DSEvent.ChargeAuthRejectEvent(
            data = StandaloneChargeEventData(charge3dsId = chargeId, status = null, rawStatus = "AuthTimedOut")
        )
        viewModel.startAttempt(TOKEN)
        listOf(challengeEvent, unparsed).forEach { viewModel.handleEventResult(Result.success(it)) }

        assertEquals(listOf("challenge_started", "auth_reject"), telemetry.paymentSteps.map { it.name })
        assertEquals(listOf(null, null), telemetry.paymentSteps.map { it.threeDSStatus })
    }

    @Test
    fun `a reject step carries rejected and a success step carries success from the raw status`() {
        val expected = listOf(
            Standalone3DSEvent.ChargeAuthRejectEvent(
                data = StandaloneChargeEventData(charge3dsId = chargeId, status = null, rawStatus = "rejected")
            ) to ("auth_reject" to "rejected"),
            Standalone3DSEvent.ChargeAuthSuccessEvent(
                data = StandaloneChargeEventData(
                    charge3dsId = chargeId,
                    status = StandaloneStatus.SUCCESS,
                    rawStatus = "success",
                )
            ) to ("auth_success" to "success"),
            Standalone3DSEvent.ChargeAuthRejectEvent(
                data = StandaloneChargeEventData(charge3dsId = chargeId, status = null, rawStatus = "Rejected")
            ) to ("auth_reject" to "rejected"),
        )
        expected.forEach { (event, step) ->
            val reporting = RecordingTelemetry()
            val model = Standalone3DSViewModel(dispatchersProvider, reporting)
            model.startAttempt(TOKEN)
            model.handleEventResult(Result.success(event))

            val reported = reporting.paymentSteps.single()
            assertEquals(step.first, reported.name)
            assertEquals(step.second, reported.threeDSStatus)
        }
    }

    @Test
    fun `an unlisted raw status gives no status, even with a parsed status or a step value shape`() {
        val unlisted = listOf(
            StandaloneChargeEventData(charge3dsId = chargeId, status = null, rawStatus = "authenticated"),
            StandaloneChargeEventData(charge3dsId = chargeId, status = StandaloneStatus.SUCCESS, rawStatus = "done"),
            StandaloneChargeEventData(charge3dsId = chargeId, status = null, rawStatus = ""),
            StandaloneChargeEventData(charge3dsId = chargeId, status = null, rawStatus = null),
        )
        unlisted.forEach { data ->
            val reporting = RecordingTelemetry()
            val model = Standalone3DSViewModel(dispatchersProvider, reporting)
            model.startAttempt(TOKEN)
            model.handleEventResult(Result.success(Standalone3DSEvent.ChargeAuthRejectEvent(data = data)))

            assertNull(reporting.paymentSteps.single().threeDSStatus)
        }
    }

    @Test
    fun `success then a web view failure gives widget_failed with index 2, the host and the type, and one finish`() {
        viewModel.startAttempt(TOKEN)
        viewModel.handleEventResult(Result.success(successEvent))
        viewModel.failAttempt(
            Standalone3DSException.WebViewException(
                code = WebViewClient.ERROR_TIMEOUT,
                displayableMessage = "web view",
                host = "widget.example.com",
                inBackground = true,
            )
        )

        val failed = telemetry.paymentSteps.last()
        assertEquals(listOf("auth_success", "widget_failed"), telemetry.paymentSteps.map { it.name })
        assertEquals(listOf(1, 2), telemetry.paymentSteps.map { it.terminalIndex })
        assertEquals("WebViewException", failed.errorCode)
        assertEquals("widget.example.com", failed.serverAddress)
        assertEquals(TelemetryEvent.TransportKind.TIMEOUT, failed.errorType)
        assertNull(failed.httpStatus)
        assertEquals(true, failed.inBackground)
        assertNull(failed.didCrash)
        assertEquals(chargeId, failed.charge3dsId)
        assertEquals(TelemetryEvent.PaymentOutcome.SUCCESS, telemetry.paymentsFinished.single().outcome)
        assertTrue(telemetry.sdkErrors.isEmpty())
    }

    @Test
    fun `a web view failure with a positive code gives the status and no type`() {
        viewModel.startAttempt(TOKEN)
        viewModel.failAttempt(
            Standalone3DSException.WebViewException(code = 503, displayableMessage = "web view", host = "example.com")
        )

        val failed = telemetry.paymentSteps.single()
        assertEquals(503, failed.httpStatus)
        assertNull(failed.errorType)
        assertEquals(1, failed.terminalIndex)
        assertEquals("WebViewException", telemetry.paymentsFinished.single().errorCode)
    }

    @Test
    fun `error then success gives terminal indexes 1 and 2`() {
        viewModel.startAttempt(TOKEN)
        listOf(errorEvent, successEvent).forEach { viewModel.handleEventResult(Result.success(it)) }

        assertEquals(listOf("charge_error", "auth_success"), telemetry.paymentSteps.map { it.name })
        assertEquals(listOf(1, 2), telemetry.paymentSteps.map { it.terminalIndex })
        assertEquals(TelemetryEvent.PaymentOutcome.ERROR, telemetry.paymentsFinished.single().outcome)
    }

    @Test
    fun `renderer gone gives did_crash and in_background, and a mapping failure gives the code only`() {
        viewModel.startAttempt(TOKEN)
        viewModel.failAttempt(
            Standalone3DSException.RenderProcessGoneException(
                didCrash = true,
                displayableMessage = "gone",
                inBackground = false,
            )
        )
        viewModel.handleEventResult(Result.failure(Standalone3DSException.EventMappingException("synthetic")))
        viewModel.handleEventResult(Result.failure(IllegalStateException("synthetic")))

        val (gone, mapping, other) = telemetry.paymentSteps
        assertEquals(List(3) { "widget_failed" }, telemetry.paymentSteps.map { it.name })
        assertEquals(listOf(1, 2, 3), telemetry.paymentSteps.map { it.terminalIndex })
        assertEquals(
            gone.copy(errorCode = "RenderProcessGoneException", didCrash = true, inBackground = false),
            gone
        )
        assertEquals(
            mapping.copy(
                errorCode = "EventMappingException",
                serverAddress = null,
                httpStatus = null,
                errorType = null,
                inBackground = null,
                didCrash = null,
            ),
            mapping
        )
        assertNull(other.errorCode)
        assertNull(gone.serverAddress)
        assertNull(gone.errorType)
        assertEquals(1, telemetry.paymentsFinished.size)
        assertEquals(2, telemetry.sdkErrors.size)
    }

    @Test
    fun `failAttempt without a started attempt gives no step`() {
        viewModel.failAttempt(Standalone3DSException.WebViewException(code = -1, displayableMessage = "web view"))

        assertTrue(telemetry.events.isEmpty())
    }

    private companion object {
        const val TOKEN = "3ds-token-1"
    }
}

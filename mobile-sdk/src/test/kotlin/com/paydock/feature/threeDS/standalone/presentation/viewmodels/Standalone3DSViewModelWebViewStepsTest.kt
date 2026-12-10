package com.paydock.feature.threeDS.standalone.presentation.viewmodels

import android.webkit.WebViewClient
import com.paydock.core.BaseKoinUnitTest
import com.paydock.core.data.util.DispatchersProvider
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.utils.MainDispatcherRule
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
internal class Standalone3DSViewModelWebViewStepsTest : BaseKoinUnitTest() {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dispatchersProvider: DispatchersProvider by inject()

    private lateinit var viewModel: Standalone3DSViewModel
    private lateinit var telemetry: RecordingTelemetry

    @Before
    fun setup() {
        telemetry = RecordingTelemetry()
        viewModel = Standalone3DSViewModel(dispatchersProvider, telemetry)
    }

    @Test
    fun `page_load_started counts 1 then 2 and restarts with a new attempt`() {
        viewModel.startAttempt(TOKEN, CHARGE_ID)
        viewModel.pageLoadStartedStep()
        viewModel.pageLoadStartedStep()
        viewModel.startAttempt("second-token")
        viewModel.pageLoadStartedStep()

        val steps = telemetry.paymentSteps
        assertEquals(listOf("page_load_started"), steps.map { it.name }.distinct())
        assertEquals(listOf(1, 2, 1), steps.map { it.count })
        assertEquals(listOf(CHARGE_ID, CHARGE_ID, null), steps.map { it.charge3dsId })
        assertTrue(steps.all { it.terminalIndex == null && it.serverAddress == null })
    }

    @Test
    fun `resource_load_failed carries the host with the http status or the error type`() {
        viewModel.startAttempt(TOKEN, CHARGE_ID)
        viewModel.resourceLoadFailedStep("api.paydock.com", 503, null)
        viewModel.resourceLoadFailedStep("acs.issuer.example", null, WebViewClient.ERROR_TIMEOUT)
        viewModel.resourceLoadFailedStep("", null, WebViewClient.ERROR_UNKNOWN)
        viewModel.resourceLoadFailedStep(null, null, null)

        val steps = telemetry.paymentSteps
        assertEquals(listOf("resource_load_failed"), steps.map { it.name }.distinct())
        assertEquals(listOf("api.paydock.com", "acs.issuer.example", null, null), steps.map { it.serverAddress })
        assertEquals(listOf(503, null, null, null), steps.map { it.httpStatus })
        assertEquals(
            listOf(null, TelemetryEvent.TransportKind.TIMEOUT, TelemetryEvent.TransportKind.UNKNOWN, null),
            steps.map { it.errorType },
        )
        assertTrue(steps.all { it.charge3dsId == CHARGE_ID && it.terminalIndex == null && it.errorCode == null })
        assertNull(steps.first().count)
    }

    @Test
    fun `the sixth resource_load_failed of an attempt is not reported, and a new attempt reports again`() {
        viewModel.startAttempt(TOKEN)
        repeat(6) { viewModel.resourceLoadFailedStep("acs.issuer.example", 500, null) }
        viewModel.pageLoadStartedStep()

        assertEquals(5, telemetry.paymentSteps.count { it.name == "resource_load_failed" })
        assertEquals(listOf(1, 2, 3, 4, 5, 6), telemetry.paymentSteps.map { it.seq })

        viewModel.startAttempt("second-token")
        viewModel.resourceLoadFailedStep("acs.issuer.example", 500, null)

        assertEquals(6, telemetry.paymentSteps.count { it.name == "resource_load_failed" })
    }

    @Test
    fun `without an attempt or with inactive telemetry the web view steps report nothing`() {
        viewModel.pageLoadStartedStep()
        viewModel.resourceLoadFailedStep("acs.issuer.example", 500, null)
        val inactive = RecordingTelemetry(isActive = false)
        Standalone3DSViewModel(dispatchersProvider, inactive).run {
            startAttempt(TOKEN)
            pageLoadStartedStep()
            resourceLoadFailedStep("acs.issuer.example", 500, null)
        }

        assertTrue(telemetry.events.isEmpty())
        assertTrue(inactive.events.isEmpty())
    }

    private companion object {
        const val TOKEN = "token"
        const val CHARGE_ID = "charge-3ds-id"
    }
}

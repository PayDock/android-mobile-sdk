package com.paydock.feature.threeDS.standalone.presentation.viewmodels

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import com.paydock.core.BaseKoinUnitTest
import com.paydock.core.MobileSDKTestConstants
import com.paydock.core.data.util.DispatchersProvider
import com.paydock.core.domain.error.exceptions.Standalone3DSException
import com.paydock.core.presentation.util.WidgetLoadingDelegate
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.telemetry.SdkWidget
import com.paydock.core.telemetry.WidgetSourceScan
import com.paydock.core.utils.MainDispatcherRule
import com.paydock.feature.threeDS.standalone.domain.model.integration.Standalone3DSProgress
import com.paydock.feature.threeDS.standalone.domain.model.integration.Standalone3DSResult
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.ChallengeCompletedSource
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.ChallengeLoadedReason
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.Standalone3DSAuthenticationFlow
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.StandaloneEventType
import com.paydock.feature.threeDS.standalone.domain.model.ui.ChargeError
import com.paydock.feature.threeDS.standalone.domain.model.ui.ChargeErrorEventData
import com.paydock.feature.threeDS.standalone.domain.model.ui.ChargeResult
import com.paydock.feature.threeDS.standalone.domain.model.ui.Standalone3DSEvent
import com.paydock.feature.threeDS.standalone.domain.model.ui.StandaloneChargeEventData
import com.paydock.feature.threeDS.standalone.domain.model.ui.enums.StandaloneStatus
import com.paydock.feature.threeDS.standalone.domain.utils.UnknownStandalone3DSEventException
import com.paydock.feature.threeDS.standalone.presentation.state.Standalone3DSUIState
import com.paydock.feature.threeDS.standalone.presentation.utils.Standalone3DSJSBridge
import com.paydock.feature.threeDS.standalone.presentation.utils.Standalone3DSLoadingController
import com.paydock.telemetry.TelemetryEvent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.test.inject
import org.mockito.junit.MockitoJUnitRunner
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(MockitoJUnitRunner::class)
internal class Standalone3DSViewModelTest : BaseKoinUnitTest() {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dispatchersProvider: DispatchersProvider by inject()

    private lateinit var viewModel: Standalone3DSViewModel
    private lateinit var telemetry: RecordingTelemetry

    private val chargeId = MobileSDKTestConstants.ThreeDS.MOCK_CHARGE_ID

    private val challengeEvent = Standalone3DSEvent.ChargeAuthChallengeEvent(
        data = StandaloneChargeEventData(charge3dsId = chargeId, status = StandaloneStatus.PENDING)
    )
    private val challengeLoadedEvent = Standalone3DSEvent.ChargeAuthChallengeLoadedEvent(
        data = StandaloneChargeEventData(charge3dsId = chargeId, status = null, reason = "load")
    )
    private val challengeCompletedEvent = Standalone3DSEvent.ChargeAuthChallengeCompletedEvent(
        data = StandaloneChargeEventData(charge3dsId = chargeId, status = null, source = "poll")
    )
    private val decoupledEvent = Standalone3DSEvent.ChargeAuthDecoupledEvent(
        data = StandaloneChargeEventData(
            charge3dsId = chargeId,
            status = StandaloneStatus.PENDING,
            result = ChargeResult(description = "Approve in your banking app")
        )
    )
    private val infoEvent = Standalone3DSEvent.ChargeAuthInfoEvent(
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

    private suspend fun ReceiveTurbine<Standalone3DSUIState>.awaitSuccess(
        eventType: StandaloneEventType,
        charge3dsId: String? = chargeId,
        description: String? = null,
        authenticationFlow: Standalone3DSAuthenticationFlow? = null
    ) {
        awaitItem().let { state ->
            assertIs<Standalone3DSUIState.Success>(state)
            assertEquals(
                Standalone3DSResult(
                    eventType,
                    charge3dsId,
                    resultDescription = description,
                    authenticationFlow = authenticationFlow
                ),
                state.result
            )
        }
    }

    @Test
    fun `handleEventResult with chargeAuthSuccess event should finish loading then update event state`() = runTest {
        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.success(successEvent))

            assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
            awaitSuccess(
                StandaloneEventType.CHARGE_AUTH_SUCCESS,
                authenticationFlow = Standalone3DSAuthenticationFlow.FRICTIONLESS
            )
            expectNoEvents()
        }
    }

    @Test
    fun `handleEventResult with chargeAuthReject event should finish loading then update event state`() = runTest {
        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.success(rejectEvent))

            assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
            awaitSuccess(
                StandaloneEventType.CHARGE_AUTH_REJECT,
                authenticationFlow = Standalone3DSAuthenticationFlow.FRICTIONLESS
            )
            expectNoEvents()
        }
    }

    @Test
    fun `handleEventResult with error event should finish loading then update event state`() = runTest {
        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.success(errorEvent))

            assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
            awaitSuccess(StandaloneEventType.CHARGE_ERROR, charge3dsId = null)
            expectNoEvents()
        }
    }

    @Test
    fun `handleEventResult with chargeAuthChallenge event should keep loading, emit progress and update event state`() =
        runTest {
            viewModel.eventFlow.test {
                viewModel.handleEventResult(Result.success(challengeEvent))

                assertEquals(Standalone3DSUIState.Loading(true), awaitItem())
                assertEquals(
                    Standalone3DSUIState.Progress(Standalone3DSProgress.ChallengeStarted(chargeId)),
                    awaitItem()
                )
                awaitSuccess(StandaloneEventType.CHARGE_AUTH_CHALLENGE)
                expectNoEvents()
            }
        }

    @Test
    fun `handleEventResult with chargeAuthChallengeLoaded event should finish loading and only emit progress`() = runTest {
        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.success(challengeLoadedEvent))

            assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
            assertEquals(
                Standalone3DSUIState.Progress(
                    Standalone3DSProgress.ChallengeLoaded(chargeId, ChallengeLoadedReason.LOAD)
                ),
                awaitItem()
            )
            // Never reaches completion
            expectNoEvents()
        }
    }

    @Test
    fun `handleEventResult with chargeAuthChallengeCompleted event should start loading and only emit progress`() =
        runTest {
            viewModel.eventFlow.test {
                viewModel.handleEventResult(Result.success(challengeCompletedEvent))

                assertEquals(Standalone3DSUIState.Loading(true), awaitItem())
                assertEquals(
                    Standalone3DSUIState.Progress(
                        Standalone3DSProgress.ChallengeCompleted(chargeId, ChallengeCompletedSource.POLL)
                    ),
                    awaitItem()
                )
                // Never reaches completion
                expectNoEvents()
            }
        }

    @Test
    fun `handleEventResult with chargeAuthDecoupled event should finish loading, emit progress and update event state`() =
        runTest {
            viewModel.eventFlow.test {
                viewModel.handleEventResult(Result.success(decoupledEvent))

                assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
                assertEquals(
                    Standalone3DSUIState.Progress(
                        Standalone3DSProgress.Decoupled(chargeId, "Approve in your banking app")
                    ),
                    awaitItem()
                )
                awaitSuccess(StandaloneEventType.CHARGE_AUTH_DECOUPLED, description = "Approve in your banking app")
                expectNoEvents()
            }
        }

    @Test
    fun `handleEventResult with chargeAuthInfo event should not change loading and update event state`() = runTest {
        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.success(infoEvent))

            awaitSuccess(StandaloneEventType.CHARGE_AUTH_INFO)
            expectNoEvents()
        }
    }

    @Test
    fun `handleEventResult with failure should finish loading then update error state`() = runTest {
        viewModel.eventFlow.test {
            val message = "3DS Error has occurred!"
            viewModel.handleEventResult(
                Result.failure(Standalone3DSException.EventMappingException(message))
            )

            assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
            awaitItem().let { state ->
                assertIs<Standalone3DSUIState.Error>(state)
                assertIs<Standalone3DSException.EventMappingException>(state.exception)
                assertEquals(message, state.exception.message)
            }
            expectNoEvents()
        }
    }

    @Test
    fun `frictionless flow starts and finishes loading once`() = runTest {
        assertEquals(
            listOf(START, FINISH),
            runFlowThroughLoadingController(infoEvent, successEvent)
        )
    }

    @Test
    fun `challenge flow finishes loading when the challenge is visible and starts again while confirming`() = runTest {
        assertEquals(
            listOf(START, FINISH, START, FINISH),
            runFlowThroughLoadingController(challengeEvent, challengeLoadedEvent, challengeCompletedEvent, rejectEvent)
        )
    }

    @Test
    fun `decoupled flow finishes loading while waiting for approval and starts again while confirming`() = runTest {
        assertEquals(
            listOf(START, FINISH, START, FINISH),
            runFlowThroughLoadingController(decoupledEvent, challengeCompletedEvent, successEvent)
        )
    }

    @Test
    fun `challenge flow ending in error keeps delegate calls balanced`() = runTest {
        assertEquals(
            listOf(START, FINISH),
            runFlowThroughLoadingController(challengeEvent, errorEvent)
        )
    }

    @Test
    fun `progress-only events never reach completion`() = runTest {
        val states = collectStates(challengeEvent, challengeLoadedEvent, challengeCompletedEvent, successEvent)
        val completionEvents = states.filterIsInstance<Standalone3DSUIState.Success>().map { it.result.event }

        assertEquals(
            listOf(StandaloneEventType.CHARGE_AUTH_CHALLENGE, StandaloneEventType.CHARGE_AUTH_SUCCESS),
            completionEvents
        )
        assertEquals(
            listOf(
                Standalone3DSProgress.ChallengeStarted(chargeId),
                Standalone3DSProgress.ChallengeLoaded(chargeId, ChallengeLoadedReason.LOAD),
                Standalone3DSProgress.ChallengeCompleted(chargeId, ChallengeCompletedSource.POLL)
            ),
            states.filterIsInstance<Standalone3DSUIState.Progress>().map { it.progress }
        )
        // The completion for the final event is delivered after the loader was finished
        val lastLoading = states.indexOfLast { it is Standalone3DSUIState.Loading }
        assertTrue(lastLoading < states.indexOfLast { it is Standalone3DSUIState.Success })
    }

    // region Telemetry: one SdkError per failure path (SD1-SD5), merchant-visible results unchanged

    @Test
    fun `event SdkException failure reports it once and still finishes loading and sets the error (SD1)`() = runTest {
        val failure = Standalone3DSException.EventMappingException("3DS Error has occurred!")

        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.failure(failure))

            assertEquals(Standalone3DSUIState.Loading(false), awaitItem())
            awaitItem().let { state ->
                assertIs<Standalone3DSUIState.Error>(state)
                assertSame(failure, state.exception)
            }
            expectNoEvents()
        }
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.STANDALONE_3DS, reported.widget)
        assertEquals("EventMappingException", reported.errorCode)
        assertNull(reported.error.cause)
    }

    @Test
    fun `event failure that is no SdkException reports it once and is still dropped (SD1)`() = runTest {
        viewModel.eventFlow.test {
            viewModel.handleEventResult(Result.failure(IllegalStateException()))

            expectNoEvents()
        }
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.STANDALONE_3DS, reported.widget)
        assertNull(reported.errorCode)
        assertEquals(IllegalStateException::class.java.name, reported.error.type)
    }

    @Test
    fun `a successful event reports nothing`() = runTest {
        collectStates(successEvent)

        assertEquals(emptyList<Any>(), telemetry.events.toList())
    }

    @Test
    fun `an unknown bridge event reports one SdkError through the view model and emits no state (SD2)`() = runTest {
        val bridge = Standalone3DSJSBridge(
            eventCallback = { eventResult -> viewModel.handleEventResult(eventResult) },
            onUnknownEvent = { unknownEvent -> viewModel.reportWidgetError(unknownEvent) },
        )

        viewModel.eventFlow.test {
            bridge.postMessage("{\"event\":\"unknownEvent\",\"data\":{\"status\":\"pending\"}}")

            expectNoEvents()
        }
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.STANDALONE_3DS, reported.widget)
        assertNull(reported.errorCode)
        assertEquals(UnknownStandalone3DSEventException::class.java.name, reported.error.type)
    }

    @Test
    fun `reportWidgetError reports one Standalone 3DS SdkError and emits no state (SD4, SD5)`() = runTest {
        viewModel.eventFlow.test {
            viewModel.reportWidgetError(
                Standalone3DSException.RenderProcessGoneException(didCrash = true, displayableMessage = "gone")
            )

            expectNoEvents()
        }
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.STANDALONE_3DS, reported.widget)
        assertEquals("RenderProcessGoneException", reported.errorCode)
        assertNull(reported.error.cause)
    }

    @Test
    fun `the widget hands unknown bridge events to the view model's reportWidgetError (SD2)`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val bridge = WidgetSourceScan.between(source, "Standalone3DSJSBridge(", "Box(")

        val handOff = "onUnknownEvent = { unknownEvent -> viewModel.reportWidgetError(unknownEvent) }"

        assertEquals(1, WidgetSourceScan.count(bridge, handOff))
    }

    @Test
    fun `the invalid token returns report from an effect before the early return, once per failure type (SD3)`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val widget = WidgetSourceScan.function(source, "Standalone3DSContent")
        val invalidToken = WidgetSourceScan.between(widget, "if (parsedToken == null) {", "} else if")
        val invalidFormat = WidgetSourceScan.between(widget, "} else if", "koinViewModel()")
        val reporter = WidgetSourceScan.function(WidgetSourceScan.read("core/telemetry/ReportWidgetOpened.kt"), "ReportSdkErrorOnce")

        listOf(invalidToken, invalidFormat).forEach { branch ->
            assertEquals(1, WidgetSourceScan.count(branch, "Standalone3DSException.InvalidTokenException("))
            assertEquals(1, WidgetSourceScan.count(branch, "ReportSdkErrorOnce(failure, SdkWidget.STANDALONE_3DS)"))
            assertEquals(1, WidgetSourceScan.count(branch, "ReportPaymentFailedOnce(SdkWidget.STANDALONE_3DS, failure)"))
            assertEquals(1, WidgetSourceScan.count(branch, "completion(Result.failure(failure))"))
            assertTrue(
                branch.indexOf("ReportSdkErrorOnce(failure, SdkWidget.STANDALONE_3DS)") < branch.indexOf("return"),
                "the report precedes the early return"
            )
        }
        assertEquals(1, WidgetSourceScan.count(reporter, "remember { telemetryOrNull() }"))
        assertEquals(1, WidgetSourceScan.count(reporter, "LaunchedEffect(error::class)"))
        assertEquals(1, WidgetSourceScan.count(reporter, "telemetry?.reportSdkError(error, widget)"))
    }

    @Test
    fun `the render process gone and web view error handlers report what they hand on, once each (SD4, SD5)`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val rendererGone =
            WidgetSourceScan.between(source, "onRendererGone = { didCrash ->", "{ status, message, host ->")
        val webView = WidgetSourceScan.between(source, "{ status, message, host ->", "SdkOverlayLoader(")

        assertEquals(3, WidgetSourceScan.count(source, "viewModel.reportWidgetError("))
        assertEquals(1, WidgetSourceScan.count(rendererGone, "Standalone3DSException.RenderProcessGoneException("))
        assertEquals(1, WidgetSourceScan.count(rendererGone, "viewModel.reportWidgetError(failure)"))
        assertEquals(1, WidgetSourceScan.count(rendererGone, "viewModel.failAttempt(failure)"))
        assertEquals(1, WidgetSourceScan.count(rendererGone, "currentCompletion(Result.failure(failure))"))
        assertEquals(1, WidgetSourceScan.count(webView, "Standalone3DSException.WebViewException("))
        assertEquals(1, WidgetSourceScan.count(webView, "viewModel.reportWidgetError(failure)"))
        assertEquals(1, WidgetSourceScan.count(webView, "viewModel.failAttempt(failure)"))
        assertEquals(1, WidgetSourceScan.count(webView, "currentCompletion(Result.failure(failure))"))
    }

    // endregion

    // region Telemetry: one payment attempt per token (§ 5.9, R_06 to R_08)

    private fun finishOf(vararg events: Standalone3DSEvent, reporting: RecordingTelemetry = telemetry) =
        Standalone3DSViewModel(dispatchersProvider, reporting).run {
            startAttempt(TOKEN)
            events.forEach { handleEventResult(Result.success(it)) }
            reporting.paymentsFinished
        }

    @Test
    fun `startAttempt twice with the same token starts one attempt`() {
        viewModel.startAttempt(TOKEN)
        viewModel.startAttempt(TOKEN)

        assertEquals(SdkWidget.STANDALONE_3DS, telemetry.paymentsStarted.single().widget)
    }

    @Test
    fun `each terminal event finishes the attempt once with its outcome`() {
        val expected = listOf(
            successEvent to TelemetryEvent.PaymentOutcome.SUCCESS,
            rejectEvent to TelemetryEvent.PaymentOutcome.DECLINED,
            errorEvent to TelemetryEvent.PaymentOutcome.ERROR,
        )
        expected.forEach { (event, outcome) ->
            val reporting = RecordingTelemetry()

            val finished = finishOf(event, successEvent, reporting = reporting).single()

            assertEquals(reporting.paymentsStarted.single().paymentId, finished.paymentId)
            assertEquals(SdkWidget.STANDALONE_3DS, finished.widget)
            assertEquals(outcome, finished.outcome)
            assertEquals(if (event == errorEvent) "CHARGE_ERROR" else null, finished.errorCode)
        }
    }

    @Test
    fun `challenge, decoupled, info and challenge loaded or completed send no finish`() {
        val finished =
            finishOf(challengeEvent, challengeLoadedEvent, challengeCompletedEvent, decoupledEvent, infoEvent)

        assertTrue(finished.isEmpty())
        assertEquals(1, telemetry.paymentsStarted.size)
    }

    @Test
    fun `a mapping failure finishes as error with its code, or none when it is no SdkException`() {
        viewModel.startAttempt(TOKEN)
        viewModel.handleEventResult(Result.failure(Standalone3DSException.EventMappingException("synthetic")))
        val other = RecordingTelemetry()
        Standalone3DSViewModel(dispatchersProvider, other).run {
            startAttempt(TOKEN)
            handleEventResult(Result.failure(IllegalStateException()))
        }

        assertEquals("EventMappingException", telemetry.paymentsFinished.single().errorCode)
        assertEquals(TelemetryEvent.PaymentOutcome.ERROR, other.paymentsFinished.single().outcome)
        assertNull(other.paymentsFinished.single().errorCode)
    }

    @Test
    fun `render process gone and web view errors finish as error with their codes`() = runTest {
        viewModel.eventFlow.test {
            viewModel.startAttempt(TOKEN)
            viewModel.failAttempt(
                Standalone3DSException.RenderProcessGoneException(didCrash = true, displayableMessage = "gone")
            )
            viewModel.failAttempt(Standalone3DSException.WebViewException(code = -1, displayableMessage = "web view"))

            expectNoEvents()
        }
        val other = RecordingTelemetry()
        Standalone3DSViewModel(dispatchersProvider, other).run {
            startAttempt(TOKEN)
            failAttempt(Standalone3DSException.WebViewException(code = -1, displayableMessage = "web view"))
        }

        assertEquals("RenderProcessGoneException", telemetry.paymentsFinished.single().errorCode)
        assertEquals("WebViewException", other.paymentsFinished.single().errorCode)
    }

    @Test
    fun `with inactive telemetry the same states are emitted and nothing is reported`() = runTest {
        val inactive = RecordingTelemetry(isActive = false)
        val quiet = Standalone3DSViewModel(dispatchersProvider, inactive)
        val states = mutableListOf<Standalone3DSUIState>()
        quiet.eventFlow.test {
            quiet.startAttempt(TOKEN)
            listOf(challengeEvent, successEvent, errorEvent).forEach { quiet.handleEventResult(Result.success(it)) }
            quiet.handleEventResult(Result.failure(Standalone3DSException.EventMappingException("synthetic")))
            quiet.failAttempt(Standalone3DSException.WebViewException(code = -1, displayableMessage = "web view"))
            states += cancelAndConsumeRemainingEvents()
                .filterIsInstance<app.cash.turbine.Event.Item<Standalone3DSUIState>>()
                .map { it.value }
        }

        val expected = collectStates(challengeEvent, successEvent, errorEvent) +
            listOf(Standalone3DSUIState.Loading(false), states.last())
        assertEquals(expected, states)
        assertIs<Standalone3DSUIState.Error>(states.last())
        assertTrue(inactive.events.isEmpty())
    }

    @Test
    fun `challenge, challenge loaded, challenge completed, decoupled and info each give one step in order`() {
        viewModel.startAttempt(TOKEN)
        listOf(challengeEvent, challengeLoadedEvent, challengeCompletedEvent, decoupledEvent, infoEvent)
            .forEach { viewModel.handleEventResult(Result.success(it)) }

        val steps = telemetry.paymentSteps
        assertEquals(
            listOf("challenge_started", "challenge_loaded", "challenge_completed", "decoupled_started", "auth_info"),
            steps.map { it.name }
        )
        assertEquals(listOf(1, 2, 3, 4, 5), steps.map { it.seq })
        assertEquals(listOf(null, "load", null, null, null), steps.map { it.reason })
        assertEquals(listOf(null, null, "poll", null, null), steps.map { it.source })
        steps.forEach {
            assertEquals(telemetry.paymentsStarted.single().paymentId, it.paymentId)
            assertEquals(SdkWidget.STANDALONE_3DS, it.widget)
            assertEquals(chargeId, it.charge3dsId)
            assertNull(it.terminalIndex)
        }
    }

    @Test
    fun `a step's reason and source are the enum's value, unknown for a missing or unrecognised string`() {
        fun loaded(reason: String?) = Standalone3DSEvent.ChargeAuthChallengeLoadedEvent(
            data = StandaloneChargeEventData(charge3dsId = chargeId, reason = reason)
        )
        fun completed(source: String?) = Standalone3DSEvent.ChargeAuthChallengeCompletedEvent(
            data = StandaloneChargeEventData(charge3dsId = chargeId, source = source)
        )
        viewModel.startAttempt(TOKEN)
        listOf(
            loaded("load"), loaded("TIMEOUT"), loaded("<b>free text</b>"), loaded("unknown"), loaded(null),
            completed("poll"), completed("Callback"), completed("free text"), completed(null),
        ).forEach { viewModel.handleEventResult(Result.success(it)) }

        val steps = telemetry.paymentSteps
        assertEquals(
            listOf("load", "timeout", "unknown", "unknown", "unknown"),
            steps.filter { it.name == "challenge_loaded" }.map { it.reason }
        )
        assertEquals(
            listOf("poll", "callback", "unknown", "unknown"),
            steps.filter { it.name == "challenge_completed" }.map { it.source }
        )
    }

    @Test
    fun `the charge ID learned from the first event is on later steps`() {
        val later = Standalone3DSEvent.ChargeAuthChallengeLoadedEvent(data = StandaloneChargeEventData(reason = "load"))
        val other = Standalone3DSEvent.ChargeAuthInfoEvent(data = StandaloneChargeEventData(charge3dsId = "other-id"))
        viewModel.startAttempt(TOKEN)
        listOf(later, challengeEvent, later, other).forEach { viewModel.handleEventResult(Result.success(it)) }

        assertEquals(listOf(null, chargeId, chargeId, chargeId), telemetry.paymentSteps.map { it.charge3dsId })
    }

    @Test
    fun `the token's charge ID is on every step`() {
        viewModel.startAttempt(TOKEN, charge3dsId = "token-charge-id")
        listOf(challengeEvent, challengeLoadedEvent).forEach { viewModel.handleEventResult(Result.success(it)) }

        assertEquals(listOf("token-charge-id", "token-charge-id"), telemetry.paymentSteps.map { it.charge3dsId })
    }

    @Test
    fun `steps for a second token carry the second attempt's ID and restart at seq 1`() {
        viewModel.startAttempt(TOKEN)
        listOf(challengeEvent, challengeLoadedEvent).forEach { viewModel.handleEventResult(Result.success(it)) }
        viewModel.startAttempt("3ds-token-2")
        listOf(decoupledEvent, challengeCompletedEvent).forEach { viewModel.handleEventResult(Result.success(it)) }

        val (first, second) = telemetry.paymentsStarted.map { it.paymentId }
        assertEquals(listOf(first, first, second, second), telemetry.paymentSteps.map { it.paymentId })
        assertEquals(listOf(1, 2, 1, 2), telemetry.paymentSteps.map { it.seq })
    }

    @Test
    fun `no step without a started attempt, and the states are the same with or without one`() = runTest {
        val events = arrayOf(challengeEvent, challengeLoadedEvent, challengeCompletedEvent, successEvent)

        val withoutAttempt = collectStates(*events)
        assertTrue(telemetry.paymentSteps.isEmpty())
        viewModel.startAttempt(TOKEN)
        val withAttempt = collectStates(*events)

        assertEquals(withoutAttempt, withAttempt)
        assertEquals(4, telemetry.paymentSteps.size)
    }

    @Test
    fun `the widget rebuilds per token, starts its attempt from its launch effect, and the invalid token helper starts and fails one`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val launch = WidgetSourceScan.between(source, "LaunchedEffect(Unit) {", "viewModel.eventFlow.collect")
        val helper = WidgetSourceScan.function(
            WidgetSourceScan.read("core/telemetry/ReportWidgetOpened.kt"),
            "ReportPaymentFailedOnce"
        )

        val widget = WidgetSourceScan.function(source, "Standalone3DSWidget")

        assertEquals(1, WidgetSourceScan.count(widget, "key(config.token) {"))
        assertEquals(1, WidgetSourceScan.count(widget, "Standalone3DSContent("))
        assertEquals(1, WidgetSourceScan.count(source, "viewModel.startAttempt(config.token, charge3dsId)"))
        assertEquals(1, WidgetSourceScan.count(launch, "viewModel.startAttempt(config.token, charge3dsId)"))
        assertEquals(1, WidgetSourceScan.count(helper, "LaunchedEffect(error::class)"))
        assertEquals(1, WidgetSourceScan.count(helper, "it.failPayment(widget, it.startPayment(widget), error)"))
    }

    @Test
    fun `the page finish reads the Client SDK version before its step`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val pageFinished = WidgetSourceScan.between(source, "onPageFinished = { webView ->", "onClientSdkLoadFailed = {")

        assertEquals(1, WidgetSourceScan.count(pageFinished, "ClientSdkVersionReader.read(webView)"))
        val step = "viewModel.steps.step(\"page_finished\")"
        assertEquals(1, WidgetSourceScan.count(source, step))
        assertTrue(pageFinished.indexOf("ClientSdkVersionReader.read(") < pageFinished.indexOf(step))
    }

    @Test
    fun `the Client SDK load failure is handed to the web view client before its step, which carries the script's host only`() {
        val webView = WidgetSourceScan.read("feature/threeDS/standalone/presentation/ui/StandaloneThreeDSWebView.kt")
        val guard = WidgetSourceScan.between(webView, "ClientSdkLoadGuardBridge(", "JS_BRIDGE_NAME")
        val handOff = "webView.post { currentClient.reportClientSdkLoadFailed(currentClientSdkScriptUrl) }"
        val widget = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")
        val step = WidgetSourceScan.between(widget, "onClientSdkLoadFailed = {", "onRendererGone = { didCrash ->")

        assertEquals(1, WidgetSourceScan.count(guard, handOff))
        assertEquals(1, WidgetSourceScan.count(guard, "runCatching { onClientSdkLoadFailed() }"))
        assertTrue(guard.indexOf(handOff) < guard.indexOf("onClientSdkLoadFailed()"))
        assertEquals(1, WidgetSourceScan.count(widget, "viewModel.steps.step(\"client_sdk_load_failed\")"))
        assertEquals(1, WidgetSourceScan.count(step, "SdkWebViewClient.describeUrl(widgetConfig.jsLibraryUrl).takeIf { it != \"unknown\" }"))
    }

    @Test
    fun `the page script failure is handed to the web view client of standalone 3DS only`() {
        val webView = WidgetSourceScan.read("feature/threeDS/standalone/presentation/ui/StandaloneThreeDSWebView.kt")
        val guard = WidgetSourceScan.between(webView, "ClientSdkLoadGuardBridge(", "JS_BRIDGE_NAME")
        val shared = WidgetSourceScan.read("designsystems/components/web/SdkWebView.kt")

        assertEquals(1, WidgetSourceScan.count(guard, "webView.post { currentClient.reportPageScriptFailed() }"))
        assertEquals(0, WidgetSourceScan.count(shared, "reportPageScriptFailed"))
    }

    // endregion

    /**
     * Feeds the events through the view model and collects every emitted state, in order.
     */
    private suspend fun collectStates(vararg events: Standalone3DSEvent): List<Standalone3DSUIState> {
        val states = mutableListOf<Standalone3DSUIState>()
        viewModel.eventFlow.test {
            events.forEach { viewModel.handleEventResult(Result.success(it)) }
            states += cancelAndConsumeRemainingEvents()
                .filterIsInstance<app.cash.turbine.Event.Item<Standalone3DSUIState>>()
                .map { it.value }
        }
        return states
    }

    /**
     * Simulates the widget: starts loading at launch and applies every emitted loading change to a
     * [Standalone3DSLoadingController], recording the resulting delegate calls.
     */
    private suspend fun runFlowThroughLoadingController(vararg events: Standalone3DSEvent): List<String> {
        val calls = mutableListOf<String>()
        val delegate = object : WidgetLoadingDelegate {
            override fun widgetLoadingDidStart() {
                calls += START
            }

            override fun widgetLoadingDidFinish() {
                calls += FINISH
            }
        }
        val controller = Standalone3DSLoadingController()
        controller.start(delegate)
        collectStates(*events)
            .filterIsInstance<Standalone3DSUIState.Loading>()
            .forEach { controller.update(it.isLoading, delegate) }
        return calls
    }

    private companion object {
        const val TOKEN = "3ds-token-1"
        const val START = "start"
        const val FINISH = "finish"
    }
}

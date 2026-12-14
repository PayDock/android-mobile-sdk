package com.paydock.feature.threeDS.standalone.presentation.viewmodels

import com.paydock.core.data.util.DispatchersProvider
import com.paydock.core.domain.error.exceptions.SdkException
import com.paydock.core.domain.error.exceptions.Standalone3DSException
import com.paydock.core.extensions.safeCastAs
import com.paydock.core.presentation.viewmodels.BaseViewModel
import com.paydock.core.telemetry.PaymentStepTrail
import com.paydock.core.telemetry.SdkErrorFacts
import com.paydock.core.telemetry.SdkWidget
import com.paydock.core.telemetry.failPayment
import com.paydock.core.telemetry.finishPayment
import com.paydock.core.telemetry.reportSdkError
import com.paydock.core.telemetry.startPayment
import com.paydock.core.telemetry.webViewErrorType
import com.paydock.feature.threeDS.standalone.domain.mapper.asEntity
import com.paydock.feature.threeDS.standalone.domain.mapper.asProgress
import com.paydock.feature.threeDS.standalone.domain.mapper.chargeIdProvider
import com.paydock.feature.threeDS.standalone.domain.mapper.withAuthenticationFlow
import com.paydock.feature.threeDS.standalone.domain.model.integration.Standalone3DSResult
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.ChallengeCompletedSource
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.ChallengeLoadedReason
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.Standalone3DSAuthenticationFlow
import com.paydock.feature.threeDS.standalone.domain.model.integration.enums.StandaloneEventType
import com.paydock.feature.threeDS.standalone.domain.model.ui.Standalone3DSEvent
import com.paydock.feature.threeDS.standalone.domain.model.ui.StandaloneChargeEventData
import com.paydock.feature.threeDS.standalone.domain.model.ui.enums.StandaloneEvent
import com.paydock.feature.threeDS.standalone.presentation.state.Standalone3DSUIState
import com.paydock.telemetry.Telemetry
import com.paydock.telemetry.TelemetryEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * ViewModel for managing the UI state and logic related to Standalone 3DS (3-D Secure) authentication.
 *
 * This ViewModel handles the lifecycle of Standalone 3DS events, including processing authentication
 * results, updating the UI state, and managing errors. It exposes a [SharedFlow] to allow UI
 * components to observe and react to changes in the 3DS process.
 *
 * @param dispatchers A [DispatchersProvider] for managing coroutine dispatchers.
 * @param telemetry The telemetry facade the view model reports its handled errors to.
 *
 * @see BaseViewModel
 * @see Standalone3DSUIState
 * @see Standalone3DSEvent
 * @see DispatchersProvider
 */
internal class Standalone3DSViewModel(
    dispatchers: DispatchersProvider,
    private val telemetry: Telemetry,
) : BaseViewModel(dispatchers) {

    /**
     * A [MutableSharedFlow] used to emit events related to the 3DS UI state.
     *
     * This flow is used internally to communicate changes in the 3DS UI state to any
     * components that are observing it.  It's designed for one-way communication,
     * pushing updates outwards from the system managing the 3DS UI state.
     *
     * States are emitted synchronously (buffered) so collectors receive them in the exact order the
     * 3DS events arrived, e.g. a loading change always precedes the result it belongs to. The buffer is
     * unbounded so `tryEmit` never drops a state (a lost final result would leave the flow hanging).
     */
    private val _eventFlow = MutableSharedFlow<Standalone3DSUIState>(
        replay = 0,
        extraBufferCapacity = Channel.UNLIMITED
    )

    /**
     * A shared flow of [Standalone3DSUIState] events emitted by the 3DS UI.
     *
     * This flow allows multiple collectors to receive updates about the state changes of the 3DS UI.
     * It is typically used to observe events like the start of the challenge,
     * the completion of the challenge, or any errors that may occur during the process.
     *
     * The flow is "hot", meaning it starts emitting events as soon as they are produced,
     * regardless of whether any collectors are actively listening.
     * New collectors will receive only the events that occur after they start collecting.
     *
     * The underlying implementation is a [SharedFlow], ensuring that multiple collectors
     * receive the same sequence of events without the need for complex sharing logic.
     *
     * @see Standalone3DSUIState
     * @see SharedFlow
     */
    val eventFlow: SharedFlow<Standalone3DSUIState> = _eventFlow.asSharedFlow()

    /** The token of the last attempt started, so the same token starts nothing. Main thread only. */
    private var attemptToken: String? = null

    /**
     * The open payment attempt's ID, or null when none is open or telemetry is inactive. Set on the main thread and
     * read on the JS bridge's thread.
     */
    @Volatile
    private var paymentId: String? = null

    /** The attempt's 3DS charge ID once known (D25): the token's at start, else the first event's; reset per attempt. */
    @Volatile
    private var chargeId: String? = null

    /** The flow seen so far per charge ID, until its final result. Guarded by itself. */
    private val authenticationFlows = HashMap<String?, Standalone3DSAuthenticationFlow>()

    val steps = PaymentStepTrail(telemetry, SdkWidget.STANDALONE_3DS)

    /**
     * Starts a payment attempt (§ 5.9) for each new 3DS token: the widget calls it from its launch effect. The same
     * token starts nothing, so a rotation or recomposition sends no second start. A new token, such as a retry on the
     * same screen where Koin hands back this view model, starts a new attempt; one still open counts as abandoned.
     *
     * @param token The widget's 3DS token; the backend issues a new one for every 3DS charge.
     * @param charge3dsId The 3DS charge ID decoded from the widget's token, or null when it has none (D25).
     */
    fun startAttempt(token: String, charge3dsId: String? = null) {
        if (token == attemptToken) return
        attemptToken = token
        chargeId = null
        rememberChargeId(charge3dsId)
        paymentId = telemetry.startPayment(SdkWidget.STANDALONE_3DS, chargeId)
        steps.begin(paymentId)
    }

    /** Keeps [id] as the attempt's charge ID when none is known yet and [id] is not empty. */
    private fun rememberChargeId(id: String?) {
        if (chargeId == null && !id.isNullOrEmpty()) chargeId = id
    }

    /**
     * Ends the open payment attempt as an error with the code of [error], the failure the widget hands the merchant
     * itself (render process gone, web view error).
     *
     * @param error The error the merchant gets.
     */
    fun failAttempt(error: Throwable) {
        widgetFailedStep(error)
        if (paymentId == null) return
        finishAttempt(TelemetryEvent.PaymentOutcome.ERROR, error = error)
    }

    private fun widgetFailedStep(error: Throwable) {
        steps.step("widget_failed", terminal = true) { step, _ ->
            val webView = error as? Standalone3DSException.WebViewException
            val gone = error as? Standalone3DSException.RenderProcessGoneException
            step.copy(
                charge3dsId = chargeId,
                errorCode = SdkErrorFacts.code(error),
                serverAddress = webView?.host,
                httpStatus = webView?.code?.takeIf { it > 0 },
                errorType = webViewErrorType(webView?.code),
                inBackground = webView?.inBackground ?: gone?.inBackground,
                didCrash = gone?.didCrash,
            )
        }
    }

    /**
     * Resets the current state to idle.
     *
     * This method is used to clear the current UI state, preparing the ViewModel
     * for a fresh flow or to indicate that no action is currently taking place.
     */
    fun resetResultState() {
        updateState(Standalone3DSUIState.Idle)
    }

    /**
     * Updates the internal UI state to the given value.
     *
     * @param newState The new state to set in the ViewModel.
     */
    private fun updateState(newState: Standalone3DSUIState) {
        _eventFlow.tryEmit(newState)
    }

    /**
     * Processes an Standalone 3DS event and updates the UI state accordingly.
     *
     * Each event may emit, in this order:
     * 1. a [Standalone3DSUIState.Loading] change (see [loadingChange]),
     * 2. a [Standalone3DSUIState.Progress] for progress events (challenge, challenge loaded,
     *    challenge completed, decoupled),
     * 3. a [Standalone3DSUIState.Success] for every event reported to the widget's completion
     *    (all events except challenge loaded/completed, which are progress-only).
     *
     * @param event The Standalone 3DS event to be processed.
     */
    private fun updateThreeDSEvent(event: Standalone3DSEvent) {
        rememberChargeId(event.chargeIdProvider()?.charge3dsId)
        event.loadingChange()?.let { updateState(Standalone3DSUIState.Loading(it)) }
        event.asProgress()?.let { updateState(Standalone3DSUIState.Progress(it)) }
        val result = event.asEntity()?.withTrackedFlow()
        result?.let { updateState(Standalone3DSUIState.Success(it)) }
        finishPaymentOn(event, result?.authenticationFlow)
        progressStepOn(event)
    }

    private fun progressStepOn(event: Standalone3DSEvent) {
        val name = when (event) {
            is Standalone3DSEvent.ChargeAuthInfoEvent -> "auth_info"
            is Standalone3DSEvent.ChargeAuthChallengeEvent -> "challenge_started"
            is Standalone3DSEvent.ChargeAuthChallengeLoadedEvent -> "challenge_loaded"
            is Standalone3DSEvent.ChargeAuthChallengeCompletedEvent -> "challenge_completed"
            is Standalone3DSEvent.ChargeAuthDecoupledEvent -> "decoupled_started"
            is Standalone3DSEvent.ChargeAuthSuccessEvent -> "auth_success"
            is Standalone3DSEvent.ChargeAuthRejectEvent -> "auth_reject"
            is Standalone3DSEvent.ChargeErrorEvent -> "charge_error"
        }
        val authResult = event is Standalone3DSEvent.ChargeAuthSuccessEvent ||
            event is Standalone3DSEvent.ChargeAuthRejectEvent
        steps.step(name, terminal = authResult || event is Standalone3DSEvent.ChargeErrorEvent) { step, _ ->
            step.copy(
                charge3dsId = chargeId,
                threeDSStatus = (event.data as? StandaloneChargeEventData)?.takeIf { authResult }
                    ?.let { it.rawStatus ?: it.status?.name }?.lowercase()?.takeIf { it in STEP_STATUSES },
                reason = (event as? Standalone3DSEvent.ChargeAuthChallengeLoadedEvent)
                    ?.let { ChallengeLoadedReason.fromValue(it.data.reason).name.lowercase() },
                source = (event as? Standalone3DSEvent.ChargeAuthChallengeCompletedEvent)
                    ?.let { ChallengeCompletedSource.fromValue(it.data.source).name.lowercase() },
            )
        }
    }

    /**
     * Tracks the authentication flow per charge ID and sets it on a final result: a challenge or decoupled result
     * records its flow (the latest wins), a success or reject takes the recorded flow (see [withAuthenticationFlow])
     * and ends the tracking for its ID, as a charge error does. A null charge ID is tracked under the null key.
     */
    private fun Standalone3DSResult.withTrackedFlow(): Standalone3DSResult = synchronized(authenticationFlows) {
        when (event) {
            StandaloneEventType.CHARGE_AUTH_CHALLENGE ->
                authenticationFlows[charge3dsId] = Standalone3DSAuthenticationFlow.CHALLENGE
            StandaloneEventType.CHARGE_AUTH_DECOUPLED ->
                authenticationFlows[charge3dsId] = Standalone3DSAuthenticationFlow.DECOUPLED
            StandaloneEventType.CHARGE_ERROR -> authenticationFlows.remove(charge3dsId)
            StandaloneEventType.CHARGE_AUTH_SUCCESS,
            StandaloneEventType.CHARGE_AUTH_REJECT ->
                return@synchronized withAuthenticationFlow(authenticationFlows.remove(charge3dsId))
            StandaloneEventType.CHARGE_AUTH_INFO -> Unit
        }
        this
    }

    /**
     * Ends the open payment attempt on a final event: success, a reject as declined, a charge error as an error
     * with the `CHARGE_ERROR` code. Challenge, decoupled, info and the challenge loaded/completed events end nothing.
     * A success or reject carries [flow], the authentication flow of the merchant's result for that event.
     */
    private fun finishPaymentOn(event: Standalone3DSEvent, flow: Standalone3DSAuthenticationFlow?) {
        if (paymentId == null) return
        when (event) {
            is Standalone3DSEvent.ChargeAuthSuccessEvent ->
                finishAttempt(TelemetryEvent.PaymentOutcome.SUCCESS, flow = flow)
            is Standalone3DSEvent.ChargeAuthRejectEvent ->
                finishAttempt(TelemetryEvent.PaymentOutcome.DECLINED, flow = flow)
            is Standalone3DSEvent.ChargeErrorEvent ->
                finishAttempt(TelemetryEvent.PaymentOutcome.ERROR, errorCode = StandaloneEvent.CHARGE_ERROR.name)
            else -> Unit
        }
    }

    /**
     * Ends the open payment attempt with [outcome]: an error with [error] carries the code of the exception the
     * merchant receives (none when it is not an SdkException), else [errorCode]. Every finish carries the attempt's
     * charge ID when known, and [flow] as the telemetry flow. Then no attempt is open.
     */
    private fun finishAttempt(
        outcome: TelemetryEvent.PaymentOutcome,
        error: Throwable? = null,
        errorCode: String? = null,
        flow: Standalone3DSAuthenticationFlow? = null,
    ) {
        if (error != null) {
            telemetry.failPayment(SdkWidget.STANDALONE_3DS, paymentId, error, charge3dsId = chargeId)
        } else {
            telemetry.finishPayment(
                SdkWidget.STANDALONE_3DS,
                paymentId,
                outcome,
                errorCode,
                charge3dsId = chargeId,
                flow = flow?.asTelemetryFlow(),
            )
        }
        paymentId = null
    }

    /** The telemetry flow of an authentication flow (paydock.3ds.flow, D25). */
    private fun Standalone3DSAuthenticationFlow.asTelemetryFlow(): TelemetryEvent.ThreeDSFlow = when (this) {
        Standalone3DSAuthenticationFlow.FRICTIONLESS -> TelemetryEvent.ThreeDSFlow.FRICTIONLESS
        Standalone3DSAuthenticationFlow.CHALLENGE -> TelemetryEvent.ThreeDSFlow.CHALLENGE
        Standalone3DSAuthenticationFlow.DECOUPLED -> TelemetryEvent.ThreeDSFlow.DECOUPLED
    }

    /**
     * Determines how an event affects the loading indicator.
     *
     * The loader stays up from launch through fingerprinting and the challenge start (the challenge
     * page is not visible yet), is hidden once the challenge page has loaded, is shown again while the
     * challenge result is confirmed and is hidden on the final result. Decoupled authentications hide
     * it (the shopper approves outside the widget); informational events leave it unchanged.
     *
     * @return `true` to show the loader, `false` to hide it, or `null` to leave it unchanged.
     */
    private fun Standalone3DSEvent.loadingChange(): Boolean? = when (this) {
        is Standalone3DSEvent.ChargeAuthChallengeEvent,
        is Standalone3DSEvent.ChargeAuthChallengeCompletedEvent -> true

        is Standalone3DSEvent.ChargeAuthChallengeLoadedEvent,
        is Standalone3DSEvent.ChargeAuthDecoupledEvent,
        is Standalone3DSEvent.ChargeAuthSuccessEvent,
        is Standalone3DSEvent.ChargeAuthRejectEvent,
        is Standalone3DSEvent.ChargeErrorEvent -> false

        is Standalone3DSEvent.ChargeAuthInfoEvent -> null
    }

    /**
     * Handles the result of a 3DS event operation.
     *
     * This function processes the result of an operation that produces a `ThreeDSEvent.Standalone3DSEvent`.
     * It uses the `Result` type to handle both success and failure scenarios.
     *
     * In case of success, it calls [updateThreeDSEvent] with the received [Standalone3DSEvent].
     * In case of failure, it attempts to cast the `Throwable` to an [SdkException]. If the cast is successful,
     * it hides the loader and updates the UI state to `ThreeDSUIState.Error` with the `SdkException`.
     * If the cast is not successful, nothing happens.
     *
     * @param eventResult The `Result` containing either a successful `ThreeDSEvent.Standalone3DSEvent` or a `Throwable` in case of failure.
     *
     * @see Result
     * @see Standalone3DSEvent
     * @see SdkException
     * @see Standalone3DSUIState
     * @see updateThreeDSEvent
     * @see updateState
     * @see safeCastAs
     */
    fun handleEventResult(eventResult: Result<Standalone3DSEvent>) {
        eventResult.fold(
            onSuccess = { event ->
                updateThreeDSEvent(event)
            },
            onFailure = { throwable ->
                telemetry.reportSdkError(throwable, SdkWidget.STANDALONE_3DS)
                throwable.safeCastAs<SdkException>()
                    ?.let {
                        updateState(Standalone3DSUIState.Loading(false))
                        updateState(Standalone3DSUIState.Error(it))
                    }
                failAttempt(throwable)
            }
        )
    }

    /**
     * Reports a failure the widget or its bridge holds outside this view model's state: the unknown bridge event
     * that is otherwise only logged (SD2), the render process gone and web view errors handed to the merchant (SD4,
     * SD5).
     *
     * @param error The error the merchant gets, or the one the bridge drops.
     * @param cause The original throwable [error] was built from, if any.
     */
    fun reportWidgetError(error: Throwable, cause: Throwable? = null) {
        telemetry.reportSdkError(error, SdkWidget.STANDALONE_3DS, cause = cause)
    }

    fun pageLoadStartedStep() {
        steps.step("page_load_started") { step, count -> step.copy(charge3dsId = chargeId, count = count) }
    }

    fun resourceLoadFailedStep(host: String?, statusCode: Int?, errorCode: Int?) {
        steps.step("resource_load_failed", limit = RESOURCE_LOAD_FAILED_LIMIT) { step, _ ->
            step.copy(
                charge3dsId = chargeId,
                serverAddress = host?.takeIf { it.isNotEmpty() },
                httpStatus = statusCode,
                errorType = webViewErrorType(errorCode),
            )
        }
    }

    private companion object {
        const val RESOURCE_LOAD_FAILED_LIMIT = 5
        val STEP_STATUSES = setOf("success", "pending", "error", "rejected")
    }
}
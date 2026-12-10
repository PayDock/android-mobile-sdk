package com.paydock.feature.card.presentation.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.paydock.binprocessor.data.dto.BinDataResponse
import com.paydock.core.BaseKoinUnitTest
import com.paydock.core.MobileSDKTestConstants
import com.paydock.core.data.util.DispatchersProvider
import com.paydock.core.domain.error.exceptions.CardDetailsException
import com.paydock.core.network.dto.error.ApiError
import com.paydock.core.network.dto.error.ApiErrorResponse
import com.paydock.core.network.dto.error.ErrorSummary
import com.paydock.core.network.extensions.convertToDataClass
import com.paydock.core.telemetry.PaymentLifecycleSteps
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.telemetry.SdkWidget
import com.paydock.core.telemetry.WidgetSourceScan
import com.paydock.core.utils.MainDispatcherRule
import com.paydock.feature.card.domain.model.integration.SupportedSchemeConfig
import com.paydock.feature.card.domain.model.ui.TokenDetails
import com.paydock.feature.card.domain.usecase.CreateCardPaymentTokenUseCase
import com.paydock.feature.card.domain.usecase.GetCardSchemasUseCase
import com.paydock.feature.card.presentation.state.CardDetailsUIState
import com.paydock.telemetry.TelemetryEvent
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertSame
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.test.inject
import org.mockito.junit.MockitoJUnitRunner
import java.io.IOException
import kotlin.test.assertIs

@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
internal class CardDetailsViewModelTest : BaseKoinUnitTest() {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dispatchersProvider: DispatchersProvider by inject()

    private lateinit var viewModel: CardDetailsViewModel
    private lateinit var getCardSchemasUseCaseTest: GetCardSchemasUseCase
    private lateinit var createCardPaymentUseCase: CreateCardPaymentTokenUseCase
    private lateinit var telemetry: RecordingTelemetry

    private fun setupCreateCardPaymentUseCaseSuccess() {
        val mockToken = MobileSDKTestConstants.Card.MOCK_CARD_TOKEN
        val mockResult = Result.success(
            TokenDetails(
                token = mockToken,
                type = "token"
            )
        )
        coEvery {
            createCardPaymentUseCase(
                MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN,
                any()
            )
        } returns mockResult
    }

    private fun setupGetCardSchemasSuccess() {
        val json = """
            {
              "2": {
                "4": "v",
                "41": "v",
                "34": "a",
                "37": "a",
                "51": "m",
                "55": "m",
                "62": "u",
                "60": "d"
              },
              "4": {
                "4024": "v",
                "4208": "v",
                "4917": "v",
                "2356": "m",
                "5570": "m",
                "5499": "m",
                "3480": "a",
                "3714": "a",
                "3755": "a",
                "3031": "c",
                "3048": "c",
                "3624": "c",
                "2131": "j",
                "3569": "j",
                "6011": "d",
                "6018": "d",
                "6282": "u",
                "6285": "u",
                "8105": "u"
              },
              "6": {
                "402400": "v",
                "420800": "v",
                "491734": "v",
                "235699": "m",
                "557023": "m",
                "549929": "m",
                "348090": "a",
                "371400": "a",
                "375527": "a",
                "303125": "c",
                "304848": "c",
                "362400": "c",
                "213151": "j",
                "356901": "j",
                "601170": "d",
                "601182": "d",
                "601126": "d",
                "628212": "u",
                "628598": "u",
                "810512": "u",
                "622987": "u"
              },
              "v": 1,
              "s": {
                "m": "mastercard",
                "c": "diners",
                "j": "japcb",
                "a": "amex",
                "v": "visa",
                "d": "discover",
                "u": "unionpay"
              },
              "r": {
                "2": [],
                "4": [
                  ["2221", "2720", "m"]
                ],
                "6": []
              }
            }
        """.trimIndent()
        val binData = json.convertToDataClass<BinDataResponse>()
        coEvery {
            getCardSchemasUseCaseTest()
        } returns Result.success(binData)
    }

    private fun setupCreateCardPaymentUseCasFailure() {
        val mockError = CardDetailsException.TokenisingCardException(
            error = ApiErrorResponse(
                status = HttpStatusCode.InternalServerError.value,
                summary = ErrorSummary(
                    code = "tokenisation_error",
                    message = MobileSDKTestConstants.Errors.MOCK_TOKENIZATION_ERROR
                )
            )
        )
        val mockResult = Result.failure<TokenDetails>(mockError)
        coEvery {
            createCardPaymentUseCase(
                MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN,
                any()
            )
        } returns mockResult
    }

    @Before
    fun setup() {
        createCardPaymentUseCase = mockk()
        getCardSchemasUseCaseTest = mockk()
        telemetry = RecordingTelemetry()

        setupGetCardSchemasSuccess()

        viewModel = CardDetailsViewModel(
            MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN,
            MobileSDKTestConstants.General.MOCK_GATEWAY_ID,
            SupportedSchemeConfig(),
            getCardSchemasUseCaseTest,
            createCardPaymentUseCase,
            dispatchersProvider,
            SavedStateHandle(),
            telemetry
        )
    }

    private fun makeViewModel(
        savedStateHandle: SavedStateHandle,
        telemetry: RecordingTelemetry = RecordingTelemetry(),
    ) = CardDetailsViewModel(
        MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN,
        MobileSDKTestConstants.General.MOCK_GATEWAY_ID,
        SupportedSchemeConfig(),
        getCardSchemasUseCaseTest,
        createCardPaymentUseCase,
        dispatchersProvider,
        savedStateHandle,
        telemetry
    )

    // region Rotation / configuration-change state preservation

    @Test
    fun `config change restores cardholder name and save card but drops PAN CVV and expiry`() = runTest {
        setupGetCardSchemasSuccess()
        val savedState = SavedStateHandle()
        val original = makeViewModel(savedState)
        original.updateCardholderName("John Doe")
        original.updateSaveCard(true)
        original.updateCardNumber("4111111111111111")
        original.updateExpiry("0536")
        original.updateSecurityCode("123")

        // A rotation/process death recreates the ViewModel from the same SavedStateHandle.
        val recreated = makeViewModel(savedState)
        val state = recreated.inputStateFlow.first()

        // Non-sensitive fields survive the recreation.
        assertEquals("John Doe", state.cardholderName)
        assertTrue(state.saveCard)
        // PCI: PAN, CVV and expiry are never persisted, so they come back empty.
        assertEquals("", state.cardNumber)
        assertEquals("", state.code)
        assertEquals("", state.expiry)
    }

    @Test
    fun `config change with no prior input keeps defaults`() = runTest {
        setupGetCardSchemasSuccess()
        val savedState = SavedStateHandle()
        makeViewModel(savedState) // nothing entered

        val recreated = makeViewModel(savedState)
        val state = recreated.inputStateFlow.first()

        assertEquals(null, state.cardholderName)
        assertFalse(state.saveCard)
        assertEquals("", state.cardNumber)
    }

    // endregion

    @Test
    fun `updateCardholderName should update cardholderName and clear error`() = runTest {
        val newName = "John Doe"
        setupGetCardSchemasSuccess()
        // ACTION
        viewModel.updateCardholderName(newName)
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertEquals(newName, inputState.cardholderName)
    }

    @Test
    fun `updateCardNumber should update cardNumber and clear error`() = runTest {
        val newNumber = "4111111111111111"
        setupGetCardSchemasSuccess()
        // ACTION
        viewModel.updateCardNumber(newNumber)
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertEquals(newNumber, inputState.cardNumber)
    }

    @Test
    fun `updateExpiry should update card expiry and clear error`() = runTest {
        setupGetCardSchemasSuccess()
        val newExpiry = "0536"
        // ACTION
        viewModel.updateExpiry(newExpiry)
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertEquals(newExpiry, inputState.expiry)
    }

    @Test
    fun `updateSecurityCode should update security and clear error`() = runTest {
        setupGetCardSchemasSuccess()
        val newSecurityCode = "123"
        // ACTION
        viewModel.updateSecurityCode(newSecurityCode)
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertEquals(newSecurityCode, inputState.code)
    }

    @Test
    fun `updateSaveCard should update save card state`() = runTest {
        setupGetCardSchemasSuccess()
        // ACTION
        viewModel.updateSaveCard(true)
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertTrue(inputState.saveCard)
    }

    @Test
    fun `updating credit card details should have valid data`() = runTest {
        setupGetCardSchemasSuccess()
        // ACTION - Valid card details data
        viewModel.updateCardholderName("John Doe")
        viewModel.updateCardNumber("4111111111111111")
        viewModel.updateExpiry("0536")
        viewModel.updateSecurityCode("123")
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertTrue(inputState.isDataValid)
    }

    @Test
    fun `updating credit card details should have invalid data`() = runTest {
        setupGetCardSchemasSuccess()
        // ACTION - Invalid card details data
        viewModel.updateCardholderName("John Doe")
        viewModel.updateCardNumber("4111abc") // invalid characters
        viewModel.updateExpiry("0520") // expired
        viewModel.updateSecurityCode("1234") // too many numbers for CVV
        val state = viewModel.stateFlow.first()
        val inputState = viewModel.inputStateFlow.first()
        // CHECK
        assertEquals(CardDetailsUIState.Idle, state)
        assertFalse(inputState.isDataValid)
    }

    @Test
    fun `credit card tokeniseCard should update isLoading, call useCase, and update state on success`() =
        runTest {
            val testScope = this
            setupCreateCardPaymentUseCaseSuccess()
            setupGetCardSchemasSuccess()
            // Loading is now set synchronously (before dispatching to IO — see tokeniseCard's
            // re-entrancy guard), so by the time a collector subscribes it has already moved past
            // Idle; start observing from Loading rather than expecting Idle first.
            viewModel.tokeniseCard()
            // Allows for testing flow state
            viewModel.stateFlow.test {
                // Loading state - before execution
                assertIs<CardDetailsUIState.Loading>(awaitItem())
                // Let the launched coroutine actually reach the use-case call before verifying it.
                testScope.runCurrent()
                coVerify { createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any()) }
                // Result state - success
                awaitItem().let { state ->
                    assertIs<CardDetailsUIState.Success>(state)
                    assertEquals(MobileSDKTestConstants.Card.MOCK_CARD_TOKEN, state.token)
                }
            }
        }

    @Test
    fun `credit card tokeniseCard called twice while already loading only calls useCase once`() = runTest {
        // Regression test: a fast double-submit (e.g. the internal button and an external
        // state.submit() racing) must not fire two tokenisation requests.
        setupCreateCardPaymentUseCaseSuccess()
        setupGetCardSchemasSuccess()

        viewModel.tokeniseCard()
        viewModel.tokeniseCard() // Should be a no-op: state is already Loading synchronously.

        viewModel.stateFlow.first { it is CardDetailsUIState.Success }
        coVerify(exactly = 1) { createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any()) }
    }

    @Test
    fun `credit card tokeniseCard should update isLoading, call useCase, and update state on failure`() =
        runTest {
            val testScope = this
            setupCreateCardPaymentUseCasFailure()
            setupGetCardSchemasSuccess()
            // Loading is now set synchronously (before dispatching to IO — see tokeniseCard's
            // re-entrancy guard), so by the time a collector subscribes it has already moved past
            // Idle; start observing from Loading rather than expecting Idle first.
            viewModel.tokeniseCard()
            // Allows for testing flow state
            viewModel.stateFlow.test {
                // Loading state - before execution
                assertIs<CardDetailsUIState.Loading>(awaitItem())
                // Let the launched coroutine actually reach the use-case call before verifying it.
                testScope.runCurrent()
                coVerify { createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any()) }
                // Result state - failure
                awaitItem().let { state ->
                    assertIs<CardDetailsUIState.Error>(state)
                    assertIs<CardDetailsException.TokenisingCardException>(state.exception)
                    assertEquals(
                        MobileSDKTestConstants.Errors.MOCK_TOKENIZATION_ERROR,
                        state.exception.message
                    )
                }
            }
        }

    @Test
    fun `resetResultState should reset data state`() = runTest {
        setupCreateCardPaymentUseCaseSuccess()
        setupGetCardSchemasSuccess()
        viewModel.stateFlow.test {
            // ACTION
            viewModel.tokeniseCard()
            // CHECK
            // Initial state
            assertIs<CardDetailsUIState.Idle>(awaitItem())
            // Loading state - before execution
            assertIs<CardDetailsUIState.Loading>(awaitItem())
            // Success state - after execution
            assertIs<CardDetailsUIState.Success>(awaitItem())
            viewModel.resetResultState()
            // Reset State
            assertIs<CardDetailsUIState.Idle>(awaitItem())
        }
    }

    // region Telemetry: one SdkError per failure path (CD1, CD2), merchant-visible results unchanged

    @Test
    fun `getCardSchemas failure reports one SdkError and still drops the BIN data (CD1)`() = runTest {
        coEvery { getCardSchemasUseCaseTest() } returns Result.failure(IOException())
        val reporting = RecordingTelemetry()

        val failing = makeViewModel(SavedStateHandle(), reporting)
        advanceUntilIdle()

        assertNull(failing.inputStateFlow.value.binData)
        val reported = reporting.sdkErrors.single()
        assertEquals(SdkWidget.CARD_DETAILS, reported.widget)
        assertNull(reported.errorCode)
        assertEquals(IOException::class.java.name, reported.error.type)
    }

    @Test
    fun `tokeniseCard SdkException failure reports one SdkError and hands on the same exception (CD2)`() =
        runTest {
            val failure = CardDetailsException.TokenisingCardException(
                error = ApiErrorResponse(
                    status = HttpStatusCode.InternalServerError.value,
                    summary = ErrorSummary(
                        code = "tokenisation_error",
                        message = MobileSDKTestConstants.Errors.MOCK_TOKENIZATION_ERROR
                    )
                )
            )
            coEvery {
                createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
            } returns Result.failure(failure)

            viewModel.tokeniseCard()
            val state = viewModel.stateFlow.first { it is CardDetailsUIState.Error }

            assertIs<CardDetailsUIState.Error>(state)
            assertSame(failure, state.exception)
            val reported = telemetry.sdkErrors.single()
            assertEquals(SdkWidget.CARD_DETAILS, reported.widget)
            assertEquals("TokenisingCardException", reported.errorCode)
            assertEquals(HttpStatusCode.InternalServerError.value, reported.apiError?.status)
            assertEquals("tokenisation_error", reported.apiError?.summaryCode)
        }

    @Test
    fun `tokeniseCard other failure reports one SdkError and still stays Loading (CD2)`() = runTest {
        coEvery {
            createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
        } returns Result.failure(IllegalStateException())

        viewModel.tokeniseCard()
        advanceUntilIdle()

        assertIs<CardDetailsUIState.Loading>(viewModel.stateFlow.value)
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.CARD_DETAILS, reported.widget)
        assertNull(reported.errorCode)
        assertEquals(IllegalStateException::class.java.name, reported.error.type)
    }

    @Test
    fun `tokeniseCard failure in a cancelled scope reports nothing and still hands on the same exception (CD2)`() =
        runTest {
            // What the mapper builds from a coroutine cancellation: an SdkException with the original dropped.
            val failure = CardDetailsException.UnknownException("synthetic")
            coEvery {
                createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
            } coAnswers {
                viewModel.viewModelScope.cancel()
                Result.failure(failure)
            }

            viewModel.tokeniseCard()
            advanceUntilIdle()

            val state = viewModel.stateFlow.value
            assertIs<CardDetailsUIState.Error>(state)
            assertSame(failure, state.exception)
            assertTrue(telemetry.sdkErrors.isEmpty())
            // The view model is cleared mid-tokenise: the attempt is started and abandoned, never finished.
            assertEquals(1, telemetry.paymentsStarted.size)
            assertTrue(telemetry.paymentsFinished.isEmpty())
        }

    // endregion

    // region Telemetry: one payment attempt per tokeniseCard (§ 5.9, R_06 to R_08)

    @Test
    fun `tokeniseCard success starts one attempt and finishes it as success with the same id`() = runTest {
        setupCreateCardPaymentUseCaseSuccess()

        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Success }

        val started = telemetry.paymentsStarted.single()
        val finished = telemetry.paymentsFinished.single()
        assertEquals(SdkWidget.CARD_DETAILS, started.widget)
        assertEquals(started.paymentId, finished.paymentId)
        assertEquals(SdkWidget.CARD_DETAILS, finished.widget)
        assertEquals(TelemetryEvent.PaymentOutcome.SUCCESS, finished.outcome)
        assertNull(finished.errorCode)
        assertNull(finished.durationMs)
    }

    @Test
    fun `tokeniseCard SdkException failure finishes as error with its code`() = runTest {
        setupCreateCardPaymentUseCasFailure()

        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Error }

        val finished = telemetry.paymentsFinished.single()
        assertEquals(telemetry.paymentsStarted.single().paymentId, finished.paymentId)
        assertEquals(TelemetryEvent.PaymentOutcome.ERROR, finished.outcome)
        assertEquals("TokenisingCardException", finished.errorCode)
    }

    @Test
    fun `tokeniseCard silent failure finishes as error without a code and still stays Loading`() = runTest {
        coEvery {
            createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
        } returns Result.failure(IllegalStateException())

        viewModel.tokeniseCard()
        advanceUntilIdle()

        assertIs<CardDetailsUIState.Loading>(viewModel.stateFlow.value)
        val finished = telemetry.paymentsFinished.single()
        assertEquals(telemetry.paymentsStarted.single().paymentId, finished.paymentId)
        assertEquals(TelemetryEvent.PaymentOutcome.ERROR, finished.outcome)
        assertNull(finished.errorCode)
    }

    @Test
    fun `a retry after an error is a second attempt with a new id`() = runTest {
        setupCreateCardPaymentUseCasFailure()
        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Error }

        setupCreateCardPaymentUseCaseSuccess()
        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Success }

        val ids = telemetry.paymentsStarted.map { it.paymentId }
        assertEquals(2, ids.toSet().size)
        assertEquals(ids, telemetry.paymentsFinished.map { it.paymentId })
        assertEquals(
            listOf(TelemetryEvent.PaymentOutcome.ERROR, TelemetryEvent.PaymentOutcome.SUCCESS),
            telemetry.paymentsFinished.map { it.outcome }
        )
    }

    @Test
    fun `with inactive telemetry tokeniseCard gives the same states and reports nothing`() = runTest {
        val inactive = RecordingTelemetry(isActive = false)
        val quiet = makeViewModel(SavedStateHandle(), inactive)
        setupCreateCardPaymentUseCasFailure()

        quiet.tokeniseCard()
        assertIs<CardDetailsUIState.Loading>(quiet.stateFlow.value)
        val error = quiet.stateFlow.first { it is CardDetailsUIState.Error }
        assertIs<CardDetailsUIState.Error>(error)
        assertIs<CardDetailsException.TokenisingCardException>(error.exception)

        setupCreateCardPaymentUseCaseSuccess()
        quiet.tokeniseCard()
        val success = quiet.stateFlow.first { it is CardDetailsUIState.Success }
        assertIs<CardDetailsUIState.Success>(success)
        assertEquals(MobileSDKTestConstants.Card.MOCK_CARD_TOKEN, success.token)
        assertTrue(inactive.events.isEmpty())
    }

    @Test
    fun `tokeniseCard success gives one step, token_request_started, with the start's id`() = runTest {
        setupCreateCardPaymentUseCaseSuccess()

        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Success }
        advanceUntilIdle()

        val step = telemetry.paymentSteps.single()
        assertEquals(SdkWidget.CARD_DETAILS, step.widget)
        assertEquals(telemetry.paymentsStarted.single().paymentId, step.paymentId)
        assertEquals("token_request_started", step.name)
        assertEquals(1, step.seq)
    }

    @Test
    fun `tokeniseCard SdkException failure with an API body gives widget_failed with its code, status and API code`() =
        runTest {
            coEvery {
                createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
            } returns Result.failure(
                CardDetailsException.TokenisingCardException(
                    error = ApiErrorResponse(
                        status = HttpStatusCode.UnprocessableEntity.value,
                        error = ApiError(message = "synthetic", code = "invalid_card"),
                        summary = ErrorSummary(code = "tokenisation_error", message = "synthetic")
                    )
                )
            )

            viewModel.tokeniseCard()
            viewModel.stateFlow.first { it is CardDetailsUIState.Error }
            advanceUntilIdle()

            val paymentId = telemetry.paymentsStarted.single().paymentId
            assertEquals(
                listOf(
                    TelemetryEvent.PaymentStep(SdkWidget.CARD_DETAILS, paymentId, "token_request_started", 1, 0),
                    TelemetryEvent.PaymentStep(
                        widget = SdkWidget.CARD_DETAILS,
                        paymentId = paymentId,
                        name = "widget_failed",
                        seq = 2,
                        elapsedMs = 0,
                        errorCode = "TokenisingCardException",
                        apiStatus = HttpStatusCode.UnprocessableEntity.value,
                        apiErrorCode = "invalid_card",
                    )
                ),
                telemetry.paymentSteps.map { it.copy(elapsedMs = 0) }
            )
            val finished = telemetry.events.indexOfFirst { it is TelemetryEvent.PaymentFinished }
            assertTrue(finished < telemetry.events.indexOf(telemetry.paymentSteps.last()))
        }

    @Test
    fun `tokeniseCard failure that is not an SdkException gives widget_failed with no code`() = runTest {
        coEvery {
            createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
        } returns Result.failure(IllegalStateException())

        viewModel.tokeniseCard()
        advanceUntilIdle()

        assertEquals(listOf("token_request_started", "widget_failed"), telemetry.paymentSteps.map { it.name })
        val failed = telemetry.paymentSteps.last()
        assertEquals(
            TelemetryEvent.PaymentStep(SdkWidget.CARD_DETAILS, failed.paymentId, "widget_failed", 2, failed.elapsedMs),
            failed
        )
    }

    @Test
    fun `tokeniseCard failure in a cancelled scope gives token_request_started only`() = runTest {
        coEvery {
            createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
        } coAnswers {
            viewModel.viewModelScope.cancel()
            Result.failure(CardDetailsException.UnknownException("synthetic"))
        }

        viewModel.tokeniseCard()
        advanceUntilIdle()

        assertEquals(listOf("token_request_started"), telemetry.paymentSteps.map { it.name })
        assertTrue(telemetry.paymentsFinished.isEmpty())
    }

    @Test
    fun `a retry after an error is a second trail starting at seq 1`() = runTest {
        setupCreateCardPaymentUseCasFailure()
        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Error }
        advanceUntilIdle()

        setupCreateCardPaymentUseCaseSuccess()
        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Success }
        advanceUntilIdle()

        val ids = telemetry.paymentsStarted.map { it.paymentId }
        assertEquals(
            listOf(
                Triple(ids[0], "token_request_started", 1),
                Triple(ids[0], "widget_failed", 2),
                Triple(ids[1], "token_request_started", 1)
            ),
            telemetry.paymentSteps.map { Triple(it.paymentId, it.name, it.seq) }
        )
    }

    @Test
    fun `the trail is open while tokenising and ended after a success and after a failure`() = runTest {
        val lifecycle = PaymentLifecycleSteps(viewModel.steps)
        setupCreateCardPaymentUseCasFailure()

        viewModel.tokeniseCard()
        assertFalse(viewModel.steps.ended)
        viewModel.stateFlow.first { it is CardDetailsUIState.Error }
        advanceUntilIdle()
        assertTrue(viewModel.steps.ended)
        lifecycle.onStop(mockk())
        lifecycle.onStart(mockk())

        setupCreateCardPaymentUseCaseSuccess()
        viewModel.tokeniseCard()
        assertFalse(viewModel.steps.ended)
        viewModel.stateFlow.first { it is CardDetailsUIState.Success }
        advanceUntilIdle()
        assertTrue(viewModel.steps.ended)
        lifecycle.onStop(mockk())
        lifecycle.onStart(mockk())

        assertEquals(
            listOf("token_request_started", "widget_failed", "token_request_started"),
            telemetry.paymentSteps.map { it.name }
        )
    }

    @Test
    fun `a lifecycle stop while the token request is in flight reports app_backgrounded`() = runTest {
        val lifecycle = PaymentLifecycleSteps(viewModel.steps)
        coEvery {
            createCardPaymentUseCase(MobileSDKTestConstants.General.MOCK_ACCESS_TOKEN, any())
        } coAnswers {
            lifecycle.onStop(mockk())
            Result.success(TokenDetails(token = MobileSDKTestConstants.Card.MOCK_CARD_TOKEN, type = "token"))
        }

        viewModel.tokeniseCard()
        viewModel.stateFlow.first { it is CardDetailsUIState.Success }
        advanceUntilIdle()

        assertEquals(listOf("token_request_started", "app_backgrounded"), telemetry.paymentSteps.map { it.name })
        assertTrue(telemetry.paymentSteps.all { it.terminalIndex == null })
    }

    @Test
    fun `the card widget reports its lifecycle once, after its state effect`() {
        val source = WidgetSourceScan.read("feature/card/presentation/CardDetailsWidget.kt")
        val afterStateEffect = source.substringAfter("LaunchedEffect(uiState) {", missingDelimiterValue = "")

        assertEquals(1, WidgetSourceScan.count(source, "ReportPaymentLifecycle("))
        assertEquals(1, WidgetSourceScan.count(afterStateEffect, "ReportPaymentLifecycle(viewModel.steps)"))
    }

    // endregion
}

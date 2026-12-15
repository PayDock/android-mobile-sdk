package com.paydock.feature.paypal.checkout.presentation.viewmodels

import android.app.Activity
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.paydock.core.BaseKoinUnitTest
import com.paydock.core.MobileSDKTestConstants
import com.paydock.core.data.util.DispatchersProvider
import com.paydock.core.domain.error.exceptions.PayPalException
import com.paydock.core.network.dto.error.ApiError
import com.paydock.core.network.dto.error.ApiErrorResponse
import com.paydock.core.network.dto.error.ErrorSummary
import com.paydock.core.network.exceptions.ApiException
import com.paydock.core.network.extensions.convertToDataClass
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.telemetry.SdkWidget
import com.paydock.core.telemetry.WidgetSourceScan
import com.paydock.core.utils.MainDispatcherRule
import com.paydock.feature.paypal.checkout.domain.model.integration.PayPalWidgetConfig
import com.paydock.feature.paypal.checkout.presentation.state.PayPalCheckoutUIState
import com.paydock.feature.paypal.checkout.presentation.utils.approvalResult
import com.paydock.feature.paypal.checkout.presentation.utils.approvalStarted
import com.paydock.feature.paypal.checkout.presentation.viewmodel.PayPalViewModel
import com.paydock.feature.paypal.core.domain.usecase.GetPayPalClientIdUseCase
import com.paydock.feature.wallet.data.dto.CaptureChargeResponse
import com.paydock.feature.wallet.data.dto.WalletCallbackResponse
import com.paydock.feature.wallet.data.mapper.asEntity
import com.paydock.feature.wallet.domain.model.integration.ChargeResponse
import com.paydock.feature.wallet.domain.model.integration.WalletTokenResult
import com.paydock.feature.wallet.domain.model.ui.WalletCallback
import com.paydock.feature.wallet.domain.usecase.CaptureWalletChargeUseCase
import com.paydock.feature.wallet.domain.usecase.DeclineWalletChargeUseCase
import com.paydock.feature.wallet.domain.usecase.GetWalletCallbackUseCase
import com.paydock.telemetry.TelemetryEvent
import com.paypal.android.paypalwebpayments.PayPalWebCheckoutFundingSource
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertSame
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.test.inject
import org.mockito.junit.MockitoJUnitRunner
import kotlin.test.assertIs

@ExperimentalCoroutinesApi
@Suppress("LargeClass")
@RunWith(MockitoJUnitRunner::class)
internal class PayPalViewModelTest : BaseKoinUnitTest() {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dispatchersProvider: DispatchersProvider by inject()

    private lateinit var viewModel: PayPalViewModel
    private lateinit var savedStateHandle: SavedStateHandle
    private lateinit var captureWalletChargeUseCase: CaptureWalletChargeUseCase
    private lateinit var declineWalletChargeUseCase: DeclineWalletChargeUseCase
    private lateinit var getWalletCallbackUseCase: GetWalletCallbackUseCase
    private lateinit var getPayPalClientIdUseCase: GetPayPalClientIdUseCase
    private lateinit var widgetConfig: PayPalWidgetConfig
    private lateinit var telemetry: RecordingTelemetry

    @Before
    fun setup() {
        savedStateHandle = SavedStateHandle()
        captureWalletChargeUseCase = mockk()
        declineWalletChargeUseCase = mockk()
        getWalletCallbackUseCase = mockk()
        getPayPalClientIdUseCase = mockk()
        telemetry = RecordingTelemetry()
        widgetConfig = PayPalWidgetConfig(
            accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN,
            gatewayId = "GATEWAY_ID_TEST",
            fundingSource = PayPalWidgetConfig.PayPalFundingSource.PAYPAL
        )
        viewModel = PayPalViewModel(
            widgetConfig,
            savedStateHandle,
            captureWalletChargeUseCase,
            declineWalletChargeUseCase,
            getWalletCallbackUseCase,
            dispatchersProvider,
            getPayPalClientIdUseCase,
            telemetry
        )
        val mockToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN
        viewModel.setWalletToken(mockToken)
    }

    @Test
    fun `handlePayPalButtonClick success triggers wallet callback and emits LaunchIntent`() = runTest {
        // GIVEN token success, wallet callback success with ORDER_ID, and clientId success
        val tokenResult = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN
        val walletCallbackResponse = readResourceFile("wallet/success_paypal_wallet_callback_response.json")
            .convertToDataClass<WalletCallbackResponse>()
        val walletCallbackSuccess = Result.success(walletCallbackResponse.asEntity())
        coEvery { getWalletCallbackUseCase(any(), any()) } returns walletCallbackSuccess
        coEvery {
            getPayPalClientIdUseCase(widgetConfig.accessToken, widgetConfig.gatewayId)
        } returns Result.success(MobileSDKTestConstants.PayPalVault.MOCK_CLIENT_ID)

        viewModel.uiState.test {
            // ACTION: simulate button click providing token success via callback
            viewModel.handlePayPalButtonClick(
                config = widgetConfig,
                tokenRequest = { callback -> callback(Result.success(WalletTokenResult(tokenResult))) }
            )
            // Initial Idle
            assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
            // Loading from handlePayPalButtonClick
            assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
            // Result LaunchIntent
            awaitItem().let { state ->
                assertIs<PayPalCheckoutUIState.LaunchIntent>(state)
                assertEquals(MobileSDKTestConstants.PayPalVault.MOCK_CLIENT_ID, state.clientId)
                assertNotNull(state.orderId)
            }
        }
    }

    @Test
    fun `handlePayPalButtonClick failure emits InitialisationWalletTokenException`() = runTest {
        viewModel.uiState.test {
            // ACTION: simulate tokenization failure via callback
            viewModel.handlePayPalButtonClick(
                config = widgetConfig,
                tokenRequest = { callback -> callback(Result.failure(Exception(MobileSDKTestConstants.Errors.MOCK_TOKENIZATION_ERROR))) }
            )
            // Initial Idle
            assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
            // Loading
            assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
            // Error
            awaitItem().let { state ->
                assertIs<PayPalCheckoutUIState.Error>(state)
                assertIs<PayPalException.InitialisationWalletTokenException>(state.exception)
                assertEquals(MobileSDKTestConstants.Errors.MOCK_TOKENIZATION_ERROR, state.exception.message)
            }
        }
    }

    // Removed obsolete parsePayPalUrl test since the flow now passes data via SDK results

    @Test
    fun `capture PayPal wallet charge should update isLoading, call useCase, and update state on success`() =
        runTest {
            val paymentMethodId = MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID
            val payerId = MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
            val response =
                readResourceFile("wallet/success_capture_wallet_response.json").convertToDataClass<CaptureChargeResponse>()
            val mockResult = Result.success(response.asEntity())
            coEvery { captureWalletChargeUseCase(any(), any()) } returns mockResult
            // Allows for testing flow state
            viewModel.uiState.test {
                // ACTION
                viewModel.captureWalletTransaction(paymentMethodId, payerId)
                // CHECK
                // Initial state
                assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
                // Loading state - before execution
                assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
                coVerify { captureWalletChargeUseCase(any(), any()) }
                // Result state - success
                awaitItem().let { state ->
                    assertIs<PayPalCheckoutUIState.Success>(state)
                    assertEquals(mockResult.getOrNull(), state.chargeData)
                }
            }
        }

    @Test
    fun `capture PayPal wallet charge should update isLoading, call useCase, and update state on failure`() =
        runTest {
            val invalidAccessToken = MobileSDKTestConstants.Wallet.MOCK_INVALID_WALLET_TOKEN
            viewModel.setWalletToken(invalidAccessToken)
            val paymentMethodId = MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID
            val payerId = MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
            val mockError = ApiException(
                error = ApiErrorResponse(
                    status = HttpStatusCode.InternalServerError.value,
                    summary = ErrorSummary(
                        code = "unexpected_error",
                        message = MobileSDKTestConstants.Errors.MOCK_GENERAL_ERROR
                    )
                )
            )
            val mockResult = Result.failure<ChargeResponse>(mockError)
            coEvery { captureWalletChargeUseCase(any(), any()) } returns mockResult
            // Allows for testing flow state
            viewModel.uiState.test {
                // ACTION
                viewModel.captureWalletTransaction(paymentMethodId, payerId)
                // CHECK
                // 4.
                // Initial state
                assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
                // Loading state - before execution
                assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
                coVerify { captureWalletChargeUseCase(any(), any()) }
                // Resul state - failure
                awaitItem().let { state ->
                    assertIs<PayPalCheckoutUIState.Error>(state)
                    assertIs<PayPalException.CapturingChargeException>(state.exception)
                    assertEquals(
                        MobileSDKTestConstants.Errors.MOCK_GENERAL_ERROR,
                        state.exception.message
                    )
                }
            }
        }

    @Test
    fun `get PayPal wallet callback should update isLoading, call useCase, and update state to launch intent`() =
        runTest {
            val accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN

            val response = readResourceFile("wallet/success_paypal_wallet_callback_response.json")
                .convertToDataClass<WalletCallbackResponse>()
            val mockResult = Result.success(response.asEntity())
            coEvery { getWalletCallbackUseCase(any(), any()) } returns mockResult
            coEvery {
                getPayPalClientIdUseCase(widgetConfig.accessToken, widgetConfig.gatewayId)
            } returns Result.success(MobileSDKTestConstants.PayPalVault.MOCK_CLIENT_ID)
            // Allows for testing flow state
            viewModel.uiState.test {
                // ACTION
                viewModel.getWalletCallback(walletToken = accessToken, requestShipping = true)
                // CHECK
                // Initial state
                assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
                // Loading state - before execution
                assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
                coVerify { getWalletCallbackUseCase(any(), any()) }
                // Result state - success (LaunchIntent with clientId and orderId)
                awaitItem().let { state ->
                    assertIs<PayPalCheckoutUIState.LaunchIntent>(state)
                    assertEquals(MobileSDKTestConstants.PayPalVault.MOCK_CLIENT_ID, state.clientId)
                    assertNotNull(state.orderId)
                }
            }
        }

    @Test
    fun `get PayPal wallet callback should update isLoading, call useCase, and update state on failure`() =
        runTest {
            val accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN
            val mockError = ApiException(
                error = ApiErrorResponse(
                    status = HttpStatusCode.InternalServerError.value,
                    summary = ErrorSummary(
                        code = "unexpected_error",
                        message = MobileSDKTestConstants.Errors.MOCK_WALLET_TYPE_ERROR
                    )
                )
            )
            val mockResult = Result.failure<WalletCallback>(mockError)
            coEvery { getWalletCallbackUseCase(any(), any()) } returns mockResult
            // Allows for testing flow state
            viewModel.uiState.test {
                // ACTION
                viewModel.setWalletToken(accessToken)
                viewModel.getWalletCallback(walletToken = accessToken, requestShipping = true)
                // CHECK
                // Initial state
                assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
                // Loading state - before execution
                assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
                coVerify { getWalletCallbackUseCase(any(), any()) }
                // Result state - failure
                awaitItem().let { state ->
                    assertIs<PayPalCheckoutUIState.Error>(state)
                    assertIs<PayPalException.FetchingUrlException>(state.exception)
                    assertEquals(
                        MobileSDKTestConstants.Errors.MOCK_WALLET_TYPE_ERROR,
                        state.exception.message
                    )
                }
            }
        }

    @Test
    fun `resetResultState should reset UI state`() = runTest {
        val paymentMethodId = MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID
        val payerId = MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        val response =
            readResourceFile("wallet/success_capture_wallet_response.json").convertToDataClass<CaptureChargeResponse>()
        val mockResult = Result.success(response.asEntity())
        coEvery { captureWalletChargeUseCase(any(), any()) } returns mockResult
        viewModel.captureWalletTransaction(paymentMethodId, payerId)
        // Allows for testing flow state
        viewModel.uiState.test {
            // ACTION
            viewModel.resetResultState()
            assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
        }
    }

    @Test
    fun `get PayPal wallet callback with missing ORDER_ID emits configuration error`() = runTest {
        val accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN
        val walletCallback = WalletCallback(
            callbackId = "cb_123",
            status = "CREATED",
            callbackUrl = MobileSDKTestConstants.PayPal.MOCK_CALLBACK_URL,
            refToken = null,
            id = null // missing order id
        )
        val mockResult = Result.success(walletCallback)
        coEvery { getWalletCallbackUseCase(any(), any()) } returns mockResult

        viewModel.uiState.test {
            viewModel.getWalletCallback(walletToken = accessToken, requestShipping = true)
            assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
            assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
            awaitItem().let { state ->
                assertIs<PayPalCheckoutUIState.Error>(state)
                assertIs<PayPalException.ConfigurationException>(state.exception)
            }
        }
    }

    @Test
    fun `get PayPal client id failure maps to PayPalException_GetPayPalClientIdException`() = runTest {
        val accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN
        val walletCallback = WalletCallback(
            callbackId = "cb_123",
            status = "CREATED",
            callbackUrl = MobileSDKTestConstants.PayPal.MOCK_CALLBACK_URL,
            refToken = null,
            id = MobileSDKTestConstants.PayPal.MOCK_ORDER_ID
        )
        val callbackSuccess = Result.success(walletCallback)
        val apiError = ApiException(
            error = ApiErrorResponse(
                status = HttpStatusCode.InternalServerError.value,
                summary = ErrorSummary(
                    code = "unexpected_error",
                    message = MobileSDKTestConstants.Errors.MOCK_CLIENT_ID_ERROR
                )
            )
        )
        coEvery { getWalletCallbackUseCase(any(), any()) } returns callbackSuccess
        coEvery { getPayPalClientIdUseCase(widgetConfig.accessToken, widgetConfig.gatewayId) } returns Result.failure(apiError)

        viewModel.uiState.test {
            viewModel.getWalletCallback(walletToken = accessToken, requestShipping = true)
            assertIs<PayPalCheckoutUIState.Idle>(awaitItem())
            assertIs<PayPalCheckoutUIState.Loading>(awaitItem())
            awaitItem().let { state ->
                assertIs<PayPalCheckoutUIState.Error>(state)
                assertIs<PayPalException.GetPayPalClientIdException>(state.exception)
            }
        }
    }

    @Test
    fun `get funding source maps to correct PayPal enum for PAYPAL`() = runTest {
        // Given
        widgetConfig = PayPalWidgetConfig(
            accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN,
            gatewayId = "GATEWAY_ID_TEST",
            fundingSource = PayPalWidgetConfig.PayPalFundingSource.PAYPAL
        )
        viewModel = PayPalViewModel(
            widgetConfig,
            savedStateHandle,
            captureWalletChargeUseCase,
            declineWalletChargeUseCase,
            getWalletCallbackUseCase,
            dispatchersProvider,
            getPayPalClientIdUseCase,
            telemetry
        )

        // When
        val result = viewModel.getFundingSource()

        // Then
        assertEquals(result, PayPalWebCheckoutFundingSource.PAYPAL)
    }

    @Test
    fun `get funding source maps to correct PayPal enum for PAY_LATER`() = runTest {
        // Given
        widgetConfig = PayPalWidgetConfig(
            accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN,
            gatewayId = "GATEWAY_ID_TEST",
            fundingSource = PayPalWidgetConfig.PayPalFundingSource.PAY_LATER
        )
        viewModel = PayPalViewModel(
            widgetConfig,
            savedStateHandle,
            captureWalletChargeUseCase,
            declineWalletChargeUseCase,
            getWalletCallbackUseCase,
            dispatchersProvider,
            getPayPalClientIdUseCase,
            telemetry
        )

        // When
        val result = viewModel.getFundingSource()

        // Then
        assertEquals(result, PayPalWebCheckoutFundingSource.PAY_LATER)
    }

    @Test
    fun `get funding source maps to correct PayPal enum for PAYPAL_CREDIT`() = runTest {
        // Given
        widgetConfig = PayPalWidgetConfig(
            accessToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN,
            gatewayId = "GATEWAY_ID_TEST",
            fundingSource = PayPalWidgetConfig.PayPalFundingSource.PAYPAL_CREDIT
        )
        viewModel = PayPalViewModel(
            widgetConfig,
            savedStateHandle,
            captureWalletChargeUseCase,
            declineWalletChargeUseCase,
            getWalletCallbackUseCase,
            dispatchersProvider,
            getPayPalClientIdUseCase,
            telemetry
        )

        // When
        val result = viewModel.getFundingSource()

        // Then
        assertEquals(result, PayPalWebCheckoutFundingSource.PAYPAL_CREDIT)
    }

    // region Telemetry: one SdkError per failure path (PP1-PP8), merchant-visible results unchanged

    private fun walletCallbackWithOrderId(orderId: String?) = WalletCallback(
        callbackId = "cb_123",
        status = "CREATED",
        callbackUrl = MobileSDKTestConstants.PayPal.MOCK_CALLBACK_URL,
        refToken = null,
        id = orderId
    )

    private fun apiFailure(status: HttpStatusCode, code: String) = ApiException(
        error = ApiErrorResponse(
            status = status.value,
            summary = ErrorSummary(code = code, message = MobileSDKTestConstants.Errors.MOCK_GENERAL_ERROR)
        )
    )

    @Test
    fun `missing order id reports one SdkError and still sets ConfigurationException (PP1)`() = runTest {
        coEvery { getWalletCallbackUseCase(any(), any()) } returns Result.success(walletCallbackWithOrderId(null))

        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

        assertIs<PayPalCheckoutUIState.Error>(state)
        assertIs<PayPalException.ConfigurationException>(state.exception)
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.PAYPAL, reported.widget)
        assertEquals("ConfigurationException", reported.errorCode)
        assertNull(reported.error.cause)
    }

    @Test
    fun `wallet callback failure reports one SdkError with the API cause and still sets FetchingUrlException (PP2)`() =
        runTest {
            coEvery { getWalletCallbackUseCase(any(), any()) } returns
                Result.failure(apiFailure(HttpStatusCode.BadRequest, "unexpected_error"))

            viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
            val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

            assertIs<PayPalCheckoutUIState.Error>(state)
            assertIs<PayPalException.FetchingUrlException>(state.exception)
            val reported = telemetry.sdkErrors.single()
            assertEquals(SdkWidget.PAYPAL, reported.widget)
            assertEquals("FetchingUrlException", reported.errorCode)
            assertEquals(ApiException::class.java.name, reported.error.cause?.type)
            assertEquals(HttpStatusCode.BadRequest.value, reported.apiError?.status)
            assertEquals("unexpected_error", reported.apiError?.summaryCode)
        }

    @Test
    fun `wallet callback failure in a cancelled scope reports nothing and still sets FetchingUrlException (PP2)`() =
        runTest {
            coEvery { getWalletCallbackUseCase(any(), any()) } coAnswers {
                viewModel.viewModelScope.cancel()
                Result.failure(apiFailure(HttpStatusCode.BadRequest, "unexpected_error"))
            }

            viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
            val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

            assertIs<PayPalCheckoutUIState.Error>(state)
            assertIs<PayPalException.FetchingUrlException>(state.exception)
            assertTrue(telemetry.sdkErrors.isEmpty())
        }

    @Test
    fun `capture failure reports one SdkError with the API cause and still sets CapturingChargeException (PP3)`() =
        runTest {
            coEvery { captureWalletChargeUseCase(any(), any()) } returns
                Result.failure(apiFailure(HttpStatusCode.InternalServerError, "capture_error"))

            viewModel.captureWalletTransaction(
                MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
                MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
            )
            val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

            assertIs<PayPalCheckoutUIState.Error>(state)
            assertIs<PayPalException.CapturingChargeException>(state.exception)
            val reported = telemetry.sdkErrors.single()
            assertEquals(SdkWidget.PAYPAL, reported.widget)
            assertEquals("CapturingChargeException", reported.errorCode)
            assertEquals(ApiException::class.java.name, reported.error.cause?.type)
            assertEquals(HttpStatusCode.InternalServerError.value, reported.apiError?.status)
            assertEquals("capture_error", reported.apiError?.summaryCode)
        }

    @Test
    fun `client id API failure reports the mapped exception with the raw cause and still sets it (PP4)`() = runTest {
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.success(walletCallbackWithOrderId(MobileSDKTestConstants.PayPal.MOCK_ORDER_ID))
        coEvery { getPayPalClientIdUseCase(widgetConfig.accessToken, widgetConfig.gatewayId) } returns
            Result.failure(apiFailure(HttpStatusCode.InternalServerError, "gateway_client_id"))

        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

        assertIs<PayPalCheckoutUIState.Error>(state)
        assertIs<PayPalException.GetPayPalClientIdException>(state.exception)
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.PAYPAL, reported.widget)
        assertEquals("GetPayPalClientIdException", reported.errorCode)
        assertEquals(ApiException::class.java.name, reported.error.cause?.type)
        assertEquals("gateway_client_id", reported.apiError?.summaryCode)
    }

    @Test
    fun `client id SdkException failure reports the same exception with no cause and still sets it (PP4)`() = runTest {
        val sdkFailure = PayPalException.GetPayPalClientIdException(
            error = ApiErrorResponse(
                status = HttpStatusCode.InternalServerError.value,
                summary = ErrorSummary(
                    code = "gateway_client_id",
                    message = MobileSDKTestConstants.Errors.MOCK_CLIENT_ID_ERROR
                )
            )
        )
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.success(walletCallbackWithOrderId(MobileSDKTestConstants.PayPal.MOCK_ORDER_ID))
        coEvery { getPayPalClientIdUseCase(widgetConfig.accessToken, widgetConfig.gatewayId) } returns
            Result.failure(sdkFailure)

        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

        assertIs<PayPalCheckoutUIState.Error>(state)
        assertSame(sdkFailure, state.exception)
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.PAYPAL, reported.widget)
        assertEquals("GetPayPalClientIdException", reported.errorCode)
        assertNull(reported.error.cause)
        assertEquals("gateway_client_id", reported.apiError?.summaryCode)
    }

    @Test
    fun `lost wallet token reports one SdkError and still sets InitialisationWalletTokenException (PP5)`() = runTest {
        viewModel.resetResultState()

        viewModel.captureWalletTransaction(
            MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
            MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        )

        val state = viewModel.uiState.value
        assertIs<PayPalCheckoutUIState.Error>(state)
        assertIs<PayPalException.InitialisationWalletTokenException>(state.exception)
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.PAYPAL, reported.widget)
        assertEquals("InitialisationWalletTokenException", reported.errorCode)
        assertNull(reported.error.cause)
    }

    @Test
    fun `merchant token failure reports no SdkError and still sets the error (PP6)`() =
        runTest {
            viewModel.handlePayPalButtonClick(
                config = widgetConfig,
                tokenRequest = { callback -> callback(Result.failure(IllegalStateException())) }
            )

            val state = viewModel.uiState.value
            assertIs<PayPalCheckoutUIState.Error>(state)
            assertIs<PayPalException.InitialisationWalletTokenException>(state.exception)
            assertTrue(telemetry.sdkErrors.isEmpty())
        }

    @Test
    fun `reportWidgetError reports one PayPal SdkError and changes no state (PP7)`() = runTest {
        val before = viewModel.uiState.value

        viewModel.reportWidgetError(PayPalException.PayPalSDKException(code = -1, description = "synthetic"))

        assertSame(before, viewModel.uiState.value)
        val reported = telemetry.sdkErrors.single()
        assertEquals(SdkWidget.PAYPAL, reported.widget)
        assertEquals("PayPalSDKException", reported.errorCode)
        assertNull(reported.error.cause)
    }

    @Test
    fun `the web result handler reports the web checkout error it hands on once, and never the cancellation (PP7, PP8)`() {
        val source = WidgetSourceScan.read("feature/paypal/checkout/presentation/PayPalWidget.kt")
        val handler = WidgetSourceScan.function(source, "handlePayPalResult")
        val cancellation = WidgetSourceScan.between(handler, "CancellationStatus.USER_INITIATED", "else ->")
        val webCheckout = WidgetSourceScan.between(handler, "else ->", "viewModel.resetResultState()")

        assertEquals(1, WidgetSourceScan.count(source, "viewModel.reportWidgetError("))
        assertEquals(1, WidgetSourceScan.count(cancellation, "PayPalException.CancellationException("))
        assertEquals(0, WidgetSourceScan.count(cancellation, "reportWidgetError("))
        assertEquals(1, WidgetSourceScan.count(cancellation, "completion("))
        assertEquals(1, WidgetSourceScan.count(webCheckout, "PayPalException.PayPalSDKException("))
        assertEquals(1, WidgetSourceScan.count(webCheckout, "viewModel.reportWidgetError(failure)"))
        assertEquals(1, WidgetSourceScan.count(webCheckout, "viewModel.failAttempt(failure)"))
        assertEquals(1, WidgetSourceScan.count(cancellation, "viewModel.cancelAttempt()"))
        assertEquals(1, WidgetSourceScan.count(webCheckout, "completion(Result.failure(failure))"))
    }

    // endregion

    // region Telemetry: one payment attempt per PayPal tap (§ 5.9, R_06 to R_08)

    /** Taps the button with a merchant token request that has not answered yet: the attempt is open. */
    private fun tap(vm: PayPalViewModel = viewModel) = vm.handlePayPalButtonClick(config = widgetConfig) { }

    private fun finished() = telemetry.paymentsFinished.single().also {
        assertEquals(telemetry.paymentsStarted.single().paymentId, it.paymentId)
        assertEquals(SdkWidget.PAYPAL, it.widget)
    }

    @Test
    fun `a captured charge finishes the attempt as success`() = runTest {
        val response =
            readResourceFile("wallet/success_capture_wallet_response.json").convertToDataClass<CaptureChargeResponse>()
        coEvery { captureWalletChargeUseCase(any(), any()) } returns Result.success(response.asEntity())

        tap()
        viewModel.captureWalletTransaction(
            MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
            MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        )
        viewModel.uiState.first { it is PayPalCheckoutUIState.Success }

        assertEquals(TelemetryEvent.PaymentOutcome.SUCCESS, finished().outcome)
        assertNull(finished().errorCode)
    }

    private fun captured(status: String?) = ChargeResponse(
        status = HttpStatusCode.OK.value,
        resource = ChargeResponse.ChargeResource(
            type = "charge",
            data = status?.let { ChargeResponse.ChargeData(status = it) }
        )
    )

    @Test
    fun `a captured charge in review finishes the attempt as unconfirmed with the status and still sets Success`() =
        runTest {
            val chargeData = captured("inreview")
            coEvery { captureWalletChargeUseCase(any(), any()) } returns Result.success(chargeData)

            tap()
            capture()
            val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Success }

            assertIs<PayPalCheckoutUIState.Success>(state)
            assertSame(chargeData, state.chargeData)
            assertEquals(TelemetryEvent.PaymentOutcome.UNCONFIRMED, finished().outcome)
            assertEquals(TelemetryEvent.ChargeStatus.IN_REVIEW, finished().chargeStatus)
            assertNull(finished().errorCode)
            assertSame(finished(), telemetry.events.last())
            assertTrue(telemetry.sdkErrors.isEmpty())
            assertTrue(failedSteps().isEmpty())
            assertTrue(viewModel.steps.ended)
        }

    @Test
    fun `each capture status finishes the attempt with its outcome and status, any other or none as plain success`() =
        runTest {
            val success = TelemetryEvent.PaymentOutcome.SUCCESS
            val unconfirmed = TelemetryEvent.PaymentOutcome.UNCONFIRMED
            val cases = listOf(
                "complete" to (success to TelemetryEvent.ChargeStatus.COMPLETE),
                "pending" to (success to TelemetryEvent.ChargeStatus.PENDING),
                "inreview" to (unconfirmed to TelemetryEvent.ChargeStatus.IN_REVIEW),
                "wallet_initialized" to (unconfirmed to TelemetryEvent.ChargeStatus.WALLET_INITIALIZED),
                "failed" to (success to null),
                null to (success to null),
            )

            cases.forEach { (status, _) ->
                val chargeData = captured(status)
                coEvery { captureWalletChargeUseCase(any(), any()) } returns Result.success(chargeData)
                viewModel.resetResultState()
                viewModel.setWalletToken(MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN)
                tap()
                capture()
                val state = viewModel.uiState.first { it is PayPalCheckoutUIState.Success }
                assertIs<PayPalCheckoutUIState.Success>(state)
                assertSame(chargeData, state.chargeData)
            }

            assertEquals(cases.map { it.second }, telemetry.paymentsFinished.map { it.outcome to it.chargeStatus })
            assertEquals(telemetry.paymentsStarted.map { it.paymentId }, telemetry.paymentsFinished.map { it.paymentId })
            assertTrue(telemetry.paymentsFinished.all { it.errorCode == null })
        }

    @Test
    fun `a shopper cancellation finishes the attempt as cancelled`() {
        tap()
        viewModel.cancelAttempt()
        viewModel.cancelAttempt()

        assertEquals(TelemetryEvent.PaymentOutcome.CANCELLED, finished().outcome)
    }

    @Test
    fun `a capture failure finishes the attempt as error with its code`() = runTest {
        coEvery { captureWalletChargeUseCase(any(), any()) } returns
            Result.failure(apiFailure(HttpStatusCode.InternalServerError, "capture_error"))

        tap()
        viewModel.captureWalletTransaction(
            MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
            MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        )
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }

        assertEquals(TelemetryEvent.PaymentOutcome.ERROR, finished().outcome)
        assertEquals("CapturingChargeException", finished().errorCode)
    }

    @Test
    fun `the other failure paths finish the attempt as error with the merchant's exception code`() = runTest {
        // Missing order id.
        coEvery { getWalletCallbackUseCase(any(), any()) } returns Result.success(walletCallbackWithOrderId(null))
        tap()
        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        // Client id failure.
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.success(walletCallbackWithOrderId(MobileSDKTestConstants.PayPal.MOCK_ORDER_ID))
        coEvery { getPayPalClientIdUseCase(any(), any()) } returns
            Result.failure(apiFailure(HttpStatusCode.InternalServerError, "gateway_client_id"))
        viewModel.resetResultState()
        tap()
        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        // Wallet callback failure.
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.failure(apiFailure(HttpStatusCode.InternalServerError, "callback_error"))
        viewModel.resetResultState()
        tap()
        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        // Lost wallet token.
        viewModel.resetResultState()
        tap()
        viewModel.captureWalletTransaction(
            MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
            MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        )

        assertEquals(4, telemetry.paymentsStarted.size)
        assertEquals(telemetry.paymentsStarted.map { it.paymentId }, telemetry.paymentsFinished.map { it.paymentId })
        assertTrue(telemetry.paymentsFinished.all { it.outcome == TelemetryEvent.PaymentOutcome.ERROR })
        assertEquals(
            listOf(
                "ConfigurationException",
                "GetPayPalClientIdException",
                "FetchingUrlException",
                "InitialisationWalletTokenException"
            ),
            telemetry.paymentsFinished.map { it.errorCode }
        )
    }

    @Test
    fun `a merchant token failure finishes the attempt as error with the InitialisationWalletTokenException code`() {
        viewModel.handlePayPalButtonClick(
            config = widgetConfig,
            tokenRequest = { callback -> callback(Result.failure(IllegalStateException())) }
        )

        assertEquals(TelemetryEvent.PaymentOutcome.ERROR, finished().outcome)
        assertEquals("InitialisationWalletTokenException", finished().errorCode)
    }

    @Test
    fun `each silent end and the web checkout error finish the attempt as error, the silent ones with no code`() {
        tap()
        viewModel.failAttempt()
        viewModel.failAttempt()
        tap()
        viewModel.failAttempt(PayPalException.PayPalSDKException(code = -1, description = "synthetic"))

        assertEquals(listOf(null, "PayPalSDKException"), telemetry.paymentsFinished.map { it.errorCode })
        assertTrue(telemetry.paymentsFinished.all { it.outcome == TelemetryEvent.PaymentOutcome.ERROR })
    }

    @Test
    fun `an error before the tap sends no payment record`() {
        viewModel.resetResultState()
        viewModel.captureWalletTransaction(
            MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
            MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        )
        viewModel.cancelAttempt()
        viewModel.failAttempt()

        assertTrue(telemetry.paymentsStarted.isEmpty())
        assertTrue(telemetry.paymentsFinished.isEmpty())
    }

    @Test
    fun `with inactive telemetry the same states are set and nothing is reported`() {
        val inactive = RecordingTelemetry(isActive = false)
        val quiet = PayPalViewModel(
            widgetConfig,
            SavedStateHandle(),
            captureWalletChargeUseCase,
            declineWalletChargeUseCase,
            getWalletCallbackUseCase,
            dispatchersProvider,
            getPayPalClientIdUseCase,
            inactive
        )

        tap(quiet)
        assertIs<PayPalCheckoutUIState.Loading>(quiet.uiState.value)
        quiet.cancelAttempt()
        quiet.failAttempt()
        assertIs<PayPalCheckoutUIState.Loading>(quiet.uiState.value)
        quiet.captureWalletTransaction(
            MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
            MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
        )
        val state = quiet.uiState.value
        assertIs<PayPalCheckoutUIState.Error>(state)
        assertIs<PayPalException.InitialisationWalletTokenException>(state.exception)
        assertTrue(inactive.events.isEmpty())
    }

    @Test
    fun `the web result handler ends the attempt on every silent end`() {
        val source = WidgetSourceScan.read("feature/paypal/checkout/presentation/PayPalWidget.kt")
        val handler = WidgetSourceScan.function(source, "handlePayPalResult")

        assertEquals(1, WidgetSourceScan.count(handler, "} ?: viewModel.failAttempt()"))
        assertEquals(1, WidgetSourceScan.count(handler, "else -> viewModel.failAttempt()"))
        assertEquals(3, WidgetSourceScan.count(handler, "viewModel.failAttempt()"))
    }

    // endregion

    private fun apiFailureWithCode(status: HttpStatusCode, code: String) = ApiException(
        error = ApiErrorResponse(
            status = status.value,
            error = ApiError(message = MobileSDKTestConstants.Errors.MOCK_GENERAL_ERROR, code = code),
            summary = ErrorSummary(code = "summary", message = MobileSDKTestConstants.Errors.MOCK_GENERAL_ERROR)
        )
    )

    private fun failedSteps() = telemetry.paymentSteps.filter { it.name == "widget_failed" }

    private fun capture() = viewModel.captureWalletTransaction(
        MobileSDKTestConstants.PayPal.MOCK_PAYMENT_METHOD_ID,
        MobileSDKTestConstants.PayPal.MOCK_PAYER_ID
    )

    @Test
    fun `the success path gives its three steps in order with the start's ID and nothing after the finish`() = runTest {
        val response =
            readResourceFile("wallet/success_capture_wallet_response.json").convertToDataClass<CaptureChargeResponse>()
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.success(walletCallbackWithOrderId(MobileSDKTestConstants.PayPal.MOCK_ORDER_ID))
        coEvery { getPayPalClientIdUseCase(any(), any()) } returns
            Result.success(MobileSDKTestConstants.PayPalVault.MOCK_CLIENT_ID)
        coEvery { captureWalletChargeUseCase(any(), any()) } returns Result.success(response.asEntity())

        viewModel.handlePayPalButtonClick(config = widgetConfig) { callback ->
            callback(Result.success(WalletTokenResult(MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN)))
        }
        viewModel.uiState.first { it is PayPalCheckoutUIState.LaunchIntent }
        assertEquals(false, viewModel.steps.ended)
        capture()
        viewModel.uiState.first { it is PayPalCheckoutUIState.Success }

        val steps = telemetry.paymentSteps
        assertEquals(listOf("wallet_token_received", "order_created", "capture_started"), steps.map { it.name })
        assertEquals(listOf(1, 2, 3), steps.map { it.seq })
        assertTrue(steps.all { it.paymentId == telemetry.paymentsStarted.single().paymentId })
        assertTrue(steps.all { it.widget == SdkWidget.PAYPAL && it.terminalIndex == null && it.errorCode == null })
        assertSame(finished(), telemetry.events.last())
        assertTrue(viewModel.steps.ended)
    }

    @Test
    fun `each failure path gives one widget_failed with its code, the API ones with status and API code`() = runTest {
        coEvery { getWalletCallbackUseCase(any(), any()) } returns Result.success(walletCallbackWithOrderId(null))
        tap()
        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.failure(apiFailureWithCode(HttpStatusCode.BadRequest, "callback_error"))
        viewModel.resetResultState()
        tap()
        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        coEvery { getWalletCallbackUseCase(any(), any()) } returns
            Result.success(walletCallbackWithOrderId(MobileSDKTestConstants.PayPal.MOCK_ORDER_ID))
        coEvery { getPayPalClientIdUseCase(any(), any()) } returns
            Result.failure(apiFailureWithCode(HttpStatusCode.InternalServerError, "gateway_client_id"))
        viewModel.resetResultState()
        tap()
        viewModel.getWalletCallback(walletToken = MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN, requestShipping = true)
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        coEvery { captureWalletChargeUseCase(any(), any()) } returns
            Result.failure(apiFailureWithCode(HttpStatusCode.UnprocessableEntity, "capture_error"))
        viewModel.resetResultState()
        tap()
        viewModel.setWalletToken(MobileSDKTestConstants.Wallet.MOCK_WALLET_TOKEN)
        capture()
        viewModel.uiState.first { it is PayPalCheckoutUIState.Error }
        viewModel.resetResultState()
        tap()
        capture()
        viewModel.handlePayPalButtonClick(config = widgetConfig) { it(Result.failure(IllegalStateException())) }

        val failed = failedSteps()
        assertEquals(
            listOf(
                Triple("ConfigurationException", null, null),
                Triple("FetchingUrlException", 400, "callback_error"),
                Triple("GetPayPalClientIdException", 500, "gateway_client_id"),
                Triple("CapturingChargeException", 422, "capture_error"),
                Triple("InitialisationWalletTokenException", null, null),
                Triple("InitialisationWalletTokenException", null, null),
            ),
            failed.map { Triple(it.errorCode, it.apiStatus, it.apiErrorCode) }
        )
        assertTrue(failed.all { it.terminalIndex == 1 })
        assertEquals(telemetry.paymentsStarted.map { it.paymentId }, failed.map { it.paymentId })
        assertEquals(telemetry.paymentsFinished.map { it.errorCode }, failed.map { it.errorCode })
        assertEquals(
            listOf("order_created", "widget_failed", "capture_started", "widget_failed", "widget_failed", "widget_failed"),
            telemetry.paymentSteps.drop(2).map { it.name }
        )
    }

    @Test
    fun `a failAttempt with no error gives widget_failed with no code and a cancel gives no step`() {
        tap()
        viewModel.failAttempt()
        tap()
        viewModel.cancelAttempt()

        val failed = telemetry.paymentSteps.single()
        assertEquals("widget_failed", failed.name)
        assertEquals(telemetry.paymentsStarted.first().paymentId, failed.paymentId)
        assertEquals(1, failed.seq)
        assertEquals(1, failed.terminalIndex)
        assertNull(failed.errorCode)
        assertNull(failed.apiStatus)
        assertNull(failed.apiErrorCode)
        assertEquals(2, telemetry.paymentsFinished.size)
    }

    @Test
    fun `a second failure after the first end gives terminal_index 2 and no second finish`() {
        tap()
        viewModel.failAttempt()
        viewModel.failAttempt(PayPalException.PayPalSDKException(code = -1, description = "synthetic"))

        assertEquals(listOf(1, 2), failedSteps().map { it.terminalIndex })
        assertEquals(listOf(1, 2), failedSteps().map { it.seq })
        assertEquals(listOf(null, "PayPalSDKException"), failedSteps().map { it.errorCode })
        assertNull(finished().errorCode)
    }

    @Test
    fun `a failure after a cancel gives widget_failed with terminal_index 1 and no second finish`() {
        tap()
        viewModel.cancelAttempt()
        viewModel.failAttempt()

        assertEquals(1, failedSteps().single().terminalIndex)
        assertEquals(TelemetryEvent.PaymentOutcome.CANCELLED, finished().outcome)
    }

    @Test
    fun `with the view model cleared widget_failed is not sent`() {
        tap()
        viewModel.viewModelScope.cancel()
        viewModel.failAttempt()
        viewModel.failAttempt(PayPalException.PayPalSDKException(code = -1, description = "synthetic"))
        viewModel.handlePayPalButtonClick(config = widgetConfig) { it(Result.failure(IllegalStateException())) }

        assertTrue(telemetry.paymentSteps.isEmpty())
        assertTrue(telemetry.paymentsFinished.isEmpty())
    }

    @Test
    fun `after a success and after a cancel the trail is ended`() = runTest {
        val response =
            readResourceFile("wallet/success_capture_wallet_response.json").convertToDataClass<CaptureChargeResponse>()
        coEvery { captureWalletChargeUseCase(any(), any()) } returns Result.success(response.asEntity())

        tap()
        assertEquals(false, viewModel.steps.ended)
        viewModel.cancelAttempt()
        assertTrue(viewModel.steps.ended)
        tap()
        assertEquals(false, viewModel.steps.ended)
        capture()
        viewModel.uiState.first { it is PayPalCheckoutUIState.Success }
        assertTrue(viewModel.steps.ended)
        assertEquals(listOf("capture_started"), telemetry.paymentSteps.map { it.name })
    }

    @Test
    fun `a failure before the tap gives no step`() {
        viewModel.failAttempt()
        viewModel.resetResultState()
        capture()

        assertTrue(telemetry.paymentSteps.isEmpty())
    }

    private fun resultData(
        paymentMethodId: String? = null,
        payerId: String? = null,
        cancellation: String? = null,
        status: Int = -1,
    ) = mockk<Intent> {
        every { getStringExtra(any()) } returns null
        every { getStringExtra("PAYPAL_PAYMENT_METHOD_ID") } returns paymentMethodId
        every { getStringExtra("PAYPAL_PAYER_ID") } returns payerId
        every { getStringExtra("PAYPAL_CANCELLATION_STATUS") } returns cancellation
        every { getIntExtra(any(), any()) } returns status
    }

    @Test
    fun `an approved result gives approval_finished before capture_started`() = runTest {
        val response =
            readResourceFile("wallet/success_capture_wallet_response.json").convertToDataClass<CaptureChargeResponse>()
        coEvery { captureWalletChargeUseCase(any(), any()) } returns Result.success(response.asEntity())

        tap()
        viewModel.steps.approvalStarted()
        viewModel.steps.approvalResult(Activity.RESULT_OK, resultData(paymentMethodId = "method", payerId = "payer"))
        capture()
        viewModel.uiState.first { it is PayPalCheckoutUIState.Success }

        assertEquals(
            listOf("approval_started", "approval_finished", "capture_started"),
            telemetry.paymentSteps.map { it.name }
        )
        assertEquals(listOf(1, 2, 3), telemetry.paymentSteps.map { it.seq })
        assertSame(finished(), telemetry.events.last())
    }

    @Test
    fun `a PayPal SDK error gives approval_failed before widget_failed and the finish`() {
        val failure = PayPalException.PayPalSDKException(code = 7, description = "synthetic")

        tap()
        viewModel.steps.approvalStarted()
        viewModel.steps.approvalResult(Activity.RESULT_CANCELED, resultData(status = 7))
        viewModel.failAttempt(failure)

        val steps = telemetry.paymentSteps
        assertEquals(listOf("approval_started", "approval_failed", "widget_failed"), steps.map { it.name })
        assertEquals(listOf(null, "sdk_error", null), steps.map { it.reason })
        assertEquals(listOf(null, 7, null), steps.map { it.payPalErrorCode })
        assertEquals(listOf(null, null, 1), steps.map { it.terminalIndex })
        assertEquals(listOf(null, null, "PayPalSDKException"), steps.map { it.errorCode })
        assertSame(finished(), telemetry.events.last())
    }

    @Test
    fun `a result with no data gives approval_failed before widget_failed and the finish`() {
        tap()
        viewModel.steps.approvalStarted()
        viewModel.steps.approvalResult(Activity.RESULT_OK, null)
        viewModel.failAttempt()

        val steps = telemetry.paymentSteps
        assertEquals(listOf("approval_started", "approval_failed", "widget_failed"), steps.map { it.name })
        assertEquals(listOf(null, "no_data", null), steps.map { it.reason })
        assertSame(finished(), telemetry.events.last())
    }

    @Test
    fun `a shopper cancel gives no result step and the cancelled finish`() {
        tap()
        viewModel.steps.approvalStarted()
        viewModel.steps.approvalResult(Activity.RESULT_CANCELED, resultData(cancellation = "USER_INITIATED"))
        viewModel.cancelAttempt()

        assertEquals(listOf("approval_started"), telemetry.paymentSteps.map { it.name })
        assertEquals(TelemetryEvent.PaymentOutcome.CANCELLED, finished().outcome)
        assertSame(finished(), telemetry.events.last())
    }

    @Test
    fun `the widget reports each approval step once and the result before the handler's existing statements`() {
        val source = WidgetSourceScan.read("feature/paypal/checkout/presentation/PayPalWidget.kt")
        val handler = WidgetSourceScan.function(source, "handlePayPalResult")

        assertEquals(1, WidgetSourceScan.count(source, "steps.approvalStarted()"))
        assertEquals(1, WidgetSourceScan.count(source, "steps.approvalResult("))
        assertEquals(1, WidgetSourceScan.count(source, "ReportPaymentLifecycle(viewModel.steps)"))
        val result = handler.indexOf("steps.approvalResult(")
        assertTrue(result >= 0)
        assertTrue(result < handler.indexOf("result.data?.let"))
        assertTrue(result < handler.indexOf("viewModel.failAttempt("))
        assertTrue(result < handler.indexOf("viewModel.captureWalletTransaction("))
        val launch = source.indexOf("resolvePaymentForResult.launch(intent)")
        assertTrue(launch >= 0)
        assertTrue(launch < source.indexOf("steps.approvalStarted()"))
    }
}

package com.paydock.telemetry

import com.paydock.telemetry.AttributeValue.Bool
import com.paydock.telemetry.AttributeValue.Num
import com.paydock.telemetry.AttributeValue.Str
import com.paydock.telemetry.TelemetryEvent.CrashKind
import com.paydock.telemetry.TelemetryEvent.CrashSource
import com.paydock.telemetry.TelemetryEvent.ErrorInfo
import com.paydock.telemetry.TelemetryEvent.HttpMethod
import com.paydock.telemetry.TelemetryEvent.NetworkError
import com.paydock.telemetry.TelemetryEvent.PaymentOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for [RecordFactory] (R_01, R_17), beyond what the golden fixtures cover: severities, the record time,
 * the in-SDK check, the network variants and the bodies. Events are synthetic and carry no message text.
 */
internal class RecordFactoryTest {

    private val sdkFrame = "com.paydock.feature.card.CardRepository.tokenise(CardRepository.kt:42)"
    private val appFrame = "com.merchant.shop.Checkout.pay(Checkout.kt:9)"

    private fun create(event: TelemetryEvent, connection: NetworkConnectionType = NetworkConnectionType.CELL) =
        RecordFactory.create(PendingRecord("$SESSION_ID-4", SESSION_ID, event, createdAt = CREATED_AT), connection)

    private fun network(failure: NetworkError, apiError: TelemetryEvent.ApiError? = null) =
        TelemetryEvent.NetworkFailure(
            method = HttpMethod.GET,
            urlTemplate = "/v1/charges/{id}",
            serverAddress = "api-sandbox.paydock.com",
            failure = failure,
            attempt = 3,
            apiError = apiError
        )

    private fun crash(kind: CrashKind, error: ErrorInfo? = null, reason: String? = null, occurredAt: Long? = null) =
        TelemetryEvent.Crash(error, CrashSource.EXIT_INFO, kind, reason = reason, occurredAt = occurredAt)

    @Test
    fun everyRecord_carriesItsIdsConnectionAndEventName() {
        val record = create(TelemetryEvent.WidgetOpened("CardDetailsWidget"))

        assertEquals("$SESSION_ID-4", record.id)
        assertEquals(
            listOf(
                Attribute("event.name", Str("paydock.widget.opened")),
                Attribute("session.id", Str(SESSION_ID)),
                Attribute("log.record.uid", Str("$SESSION_ID-4")),
                Attribute("network.connection.type", Str("cell")),
                Attribute("paydock.widget", Str("CardDetailsWidget"))
            ),
            record.attributes
        )
        assertEquals(Severity.INFO, record.severity)
        assertEquals("paydock.widget.opened · CardDetailsWidget", record.body)
    }

    @Test
    fun time_isTheCrashsOwnTimeElseCreatedAt() {
        assertEquals(OCCURRED_AT, create(crash(CrashKind.OS_KILL, occurredAt = OCCURRED_AT)).timeUnixMillis)
        assertEquals(CREATED_AT, create(crash(CrashKind.OS_KILL)).timeUnixMillis)
        assertEquals(CREATED_AT, create(TelemetryEvent.WidgetOpened("CardDetailsWidget")).timeUnixMillis)
    }

    @Test
    fun severity_isFatalForEveryCrashKind_errorForErrorsAndFailures_warnForDropped() {
        CrashKind.entries.forEach { kind -> assertEquals(kind.name, Severity.FATAL, create(crash(kind)).severity) }
        val error = ErrorInfo("java.lang.IllegalStateException", listOf(sdkFrame))
        assertEquals(Severity.ERROR, create(TelemetryEvent.SdkError(error)).severity)
        assertEquals(Severity.ERROR, create(TelemetryEvent.UncaughtException(error)).severity)
        assertEquals(Severity.ERROR, create(network(NetworkError.HttpStatus(500))).severity)
        assertEquals(
            Severity.WARN,
            create(TelemetryEvent.Dropped(TelemetryEvent.DroppedReason.STORE_FULL, 2)).severity
        )
    }

    @Test
    fun inSdk_isTrueForAnSdkFrameAnywhereInTheChain_andFalseWithoutAnError() {
        val causeInSdk = ErrorInfo("Outer", listOf(appFrame), cause = ErrorInfo("Inner", listOf(sdkFrame)))
        val outsideSdk = ErrorInfo("Outer", listOf(appFrame))

        assertEquals(Bool(true), create(TelemetryEvent.SdkError(causeInSdk)).value("paydock.exception.in_sdk"))
        assertEquals(Bool(false), create(TelemetryEvent.SdkError(outsideSdk)).value("paydock.exception.in_sdk"))
        assertEquals(Bool(false), create(crash(CrashKind.OS_KILL)).value("paydock.exception.in_sdk"))
    }

    @Test
    fun crash_omitsAReasonEqualToTheKind_andFallsBackToTheExceptionType() {
        val anr = create(crash(CrashKind.ANR, ErrorInfo(null, listOf(sdkFrame)), reason = "ANR"))
        val native = create(crash(CrashKind.NATIVE, reason = "CRASH_NATIVE"))
        val typed = create(crash(CrashKind.EXCEPTION, ErrorInfo("java.lang.Error", emptyList())))

        assertEquals("paydock.crash · anr", anr.body)
        assertNull(anr.value("exception.type"))
        assertEquals(Str("\tat $sdkFrame"), anr.value("exception.stacktrace"))
        assertEquals("paydock.crash · native · CRASH_NATIVE", native.body)
        assertEquals(Str("CRASH_NATIVE"), native.value("paydock.crash.reason"))
        assertEquals(Str("exit_info"), native.value("paydock.crash.source"))
        assertNull(native.value("exception.stacktrace"))
        assertEquals("paydock.crash · exception · java.lang.Error", typed.body)
    }

    @Test
    fun errors_carryTheirKindCodeWidgetAndThread() {
        val error = ErrorInfo("java.lang.IllegalStateException", listOf(sdkFrame))

        val uncaught = create(TelemetryEvent.UncaughtException(error, threadName = "worker-1", widget = "ZipWidget"))
        val sdkError = create(TelemetryEvent.SdkError(error, errorCode = "TokenisingCardException"))
        val bare = create(TelemetryEvent.SdkError(ErrorInfo(type = null, frames = emptyList())))

        assertEquals(Str("uncaught"), uncaught.value("paydock.error.kind"))
        assertEquals(Str("worker-1"), uncaught.value("thread.name"))
        assertEquals(Str("ZipWidget"), uncaught.value("paydock.widget"))
        assertEquals("paydock.error · uncaught · java.lang.IllegalStateException", uncaught.body)
        assertEquals(Str("sdk_error"), sdkError.value("paydock.error.kind"))
        assertEquals(Str("TokenisingCardException"), sdkError.value("paydock.error.code"))
        assertEquals("paydock.error · sdk_error · TokenisingCardException", sdkError.body)
        assertEquals("paydock.error · sdk_error", bare.body)
    }

    @Test
    fun sdkError_withAnApiError_carriesTheFourApiKeys_inAllowlistOrder() {
        val error = ErrorInfo("com.paydock.core.domain.error.exceptions.TokenisingException", listOf(sdkFrame))
        val apiError = TelemetryEvent.ApiError(
            status = 400,
            code = "invalid_request",
            summaryCode = "validation_error",
            gatewayCodes = listOf("05", "N7")
        )

        val record = create(
            TelemetryEvent.SdkError(error, errorCode = "TokenisingCardException", widget = "CardDetailsWidget", apiError)
        )
        val without = create(TelemetryEvent.SdkError(error, "TokenisingCardException", widget = "CardDetailsWidget"))

        assertEquals(Num(400), record.value("paydock.api.status"))
        assertEquals(Str("invalid_request"), record.value("paydock.api.error.code"))
        assertEquals(Str("validation_error"), record.value("paydock.api.error.summary_code"))
        assertEquals(Str("05, N7"), record.value("paydock.api.gateway.codes"))
        val order = Allowlist.RECORD_KEYS.keys.toList()
        val keys = record.attributes.map { it.key }
        assertEquals(keys.sortedBy { order.indexOf(it) }, keys)
        assertEquals(keys.distinct(), keys)
        assertEquals(
            listOf(
                "paydock.api.status",
                "paydock.api.error.code",
                "paydock.api.error.summary_code",
                "paydock.api.gateway.codes"
            ),
            keys.filter { it.startsWith("paydock.api.") }
        )
        assertEquals("paydock.error · sdk_error · TokenisingCardException", record.body)
        assertEquals(without.body, record.body)
        assertEquals(emptyList<String>(), without.attributes.map { it.key }.filter { it.startsWith("paydock.api.") })
        assertEquals(without.attributes, record.attributes.filterNot { it.key.startsWith("paydock.api.") })
    }

    @Test
    fun httpFailure_carriesStatusErrorTypeApiFieldsAndGroupKey() {
        val record = create(
            network(
                NetworkError.HttpStatus(404),
                TelemetryEvent.ApiError(status = 404, code = "not_found", gatewayCodes = listOf("A", "B"))
            )
        )

        assertEquals(Num(404), record.value("http.response.status_code"))
        assertEquals(Str("http_4xx"), record.value("error.type"))
        assertEquals(Num(404), record.value("paydock.api.status"))
        assertEquals(Str("not_found"), record.value("paydock.api.error.code"))
        assertNull(record.value("paydock.api.error.summary_code"))
        assertEquals(Str("A, B"), record.value("paydock.api.gateway.codes"))
        assertEquals(Num(3), record.value("paydock.http.attempt"))
        assertEquals(Str("http GET /v1/charges/{id} 404"), record.value("paydock.group.key"))
        assertEquals("paydock.network.failure · http_4xx 404 · GET /v1/charges/{id}", record.body)
        assertEquals(Str("http_5xx"), create(network(NetworkError.HttpStatus(500))).value("error.type"))
    }

    @Test
    fun transportFailure_carriesItsKindAndException_withoutStatusOrGroupKey() {
        val error = ErrorInfo("javax.net.ssl.SSLHandshakeException", listOf("okhttp3.RealCall.execute(RealCall.kt:1)"))

        val record = create(network(NetworkError.Transport(TelemetryEvent.TransportKind.TLS, error)))

        assertEquals(Str("tls"), record.value("error.type"))
        assertEquals(Str("javax.net.ssl.SSLHandshakeException"), record.value("exception.type"))
        assertEquals(
            Str("javax.net.ssl.SSLHandshakeException\n\tat okhttp3.RealCall.execute(RealCall.kt:1)"),
            record.value("exception.stacktrace")
        )
        assertNull(record.value("http.response.status_code"))
        assertNull(record.value("paydock.group.key"))
        assertNull(record.value("paydock.exception.in_sdk"))
        assertEquals("paydock.network.failure · tls · GET /v1/charges/{id}", record.body)
    }

    @Test
    fun decodeFailure_carriesItsStatusInTheAttributesAndTheBody_whenItHasOne() {
        val withStatus = create(network(NetworkError.Decode(statusCode = 200)))
        val withoutStatus = create(network(NetworkError.Decode()))

        assertEquals(Num(200), withStatus.value("http.response.status_code"))
        assertEquals(Str("decode"), withStatus.value("error.type"))
        assertNull(withStatus.value("paydock.group.key"))
        assertEquals("paydock.network.failure · decode 200 · GET /v1/charges/{id}", withStatus.body)
        assertNull(withoutStatus.value("http.response.status_code"))
        assertEquals("paydock.network.failure · decode · GET /v1/charges/{id}", withoutStatus.body)
    }

    @Test
    fun dropped_carriesReasonAndCount() {
        val record = create(TelemetryEvent.Dropped(TelemetryEvent.DroppedReason.TOO_OLD, 12))

        assertEquals(Str("too_old"), record.value("paydock.dropped.reason"))
        assertEquals(Num(12), record.value("paydock.dropped.count"))
        assertEquals("paydock.telemetry.dropped · too_old · 12 records", record.body)
        assertEquals(true, record.isDroppedNotice)
    }

    // ---- payments (§ 5.9, R_01) ----

    @Test
    fun paymentStarted_isInfo_withTheWidgetAndTheId() {
        val record = create(TelemetryEvent.PaymentStarted("PayPalWidget", PAYMENT_ID))

        assertEquals(Severity.INFO, record.severity)
        assertEquals(
            listOf(
                "event.name" to Str("paydock.payment.started"),
                "session.id" to Str(SESSION_ID),
                "log.record.uid" to Str("$SESSION_ID-4"),
                "network.connection.type" to Str("cell"),
                "paydock.widget" to Str("PayPalWidget"),
                "paydock.payment.id" to Str(PAYMENT_ID)
            ),
            record.attributes.map { it.key to it.value }
        )
        assertEquals("paydock.payment.started · PayPalWidget", record.body)
    }

    @Test
    fun paymentFinished_isInfo_withTheOutcomeAndTheDurationAsANumber() {
        PaymentOutcome.entries.filterNot { it == PaymentOutcome.ERROR }.forEach {
            val record = create(TelemetryEvent.PaymentFinished("PayPalWidget", PAYMENT_ID, it, "Unused", 41_873))

            assertEquals(Severity.INFO, record.severity)
            assertEquals(
                listOf(
                    "event.name",
                    "session.id",
                    "log.record.uid",
                    "network.connection.type",
                    "paydock.widget",
                    "paydock.payment.id",
                    "paydock.payment.outcome",
                    "paydock.payment.duration_ms"
                ),
                record.attributes.map { a -> a.key }
            )
            assertEquals(Str(it.value), record.value("paydock.payment.outcome"))
            assertEquals(Num(41_873), record.value("paydock.payment.duration_ms"))
            assertNull(record.value("paydock.error.code"))
            assertEquals("paydock.payment.finished · PayPalWidget · ${it.value}", record.body)
        }
    }

    @Test
    fun paymentFinished_error_carriesItsCode_beforeThePaymentKeys_andWithoutACode_none() {
        val withCode = create(
            TelemetryEvent.PaymentFinished(
                "CardDetailsWidget",
                PAYMENT_ID,
                PaymentOutcome.ERROR,
                errorCode = "TokenisingCardException",
                durationMs = 2_215
            )
        )
        val keys = withCode.attributes.map { it.key }
        assertEquals(keys.indexOf("paydock.widget") + 1, keys.indexOf("paydock.error.code"))
        assertEquals(keys.indexOf("paydock.error.code") + 1, keys.indexOf("paydock.payment.id"))
        assertEquals(Str("TokenisingCardException"), withCode.value("paydock.error.code"))
        assertEquals("paydock.payment.finished · CardDetailsWidget · error · TokenisingCardException", withCode.body)

        val silent = create(
            TelemetryEvent.PaymentFinished("CardDetailsWidget", PAYMENT_ID, PaymentOutcome.ERROR)
        )
        assertNull(silent.value("paydock.error.code"))
        assertNull(silent.value("paydock.payment.duration_ms"))
        assertEquals("paydock.payment.finished · CardDetailsWidget · error", silent.body)
    }

    // ---- 3DS charge ID and flow (D25) ----

    @Test
    fun paymentStarted_carriesTheChargeId_lastAndOnlyWhenKnown() {
        val with = create(TelemetryEvent.PaymentStarted("Standalone3DSWidget", PAYMENT_ID, CHARGE_ID))
        val without = create(TelemetryEvent.PaymentStarted("Standalone3DSWidget", PAYMENT_ID))
        val empty = create(TelemetryEvent.PaymentStarted("Standalone3DSWidget", PAYMENT_ID, ""))

        assertEquals("paydock.3ds.charge_id" to Str(CHARGE_ID), with.attributes.last().let { it.key to it.value })
        assertEquals("paydock.payment.started · Standalone3DSWidget", with.body)
        assertNull(without.value("paydock.3ds.charge_id"))
        assertNull(empty.value("paydock.3ds.charge_id"))
        assertEquals(without, empty)
    }

    @Test
    fun paymentStep_isInfo_withItsKeysInOrder_andTheChargeIdOnlyWhenKnown() {
        val with = create(
            TelemetryEvent.PaymentStep("Standalone3DSWidget", PAYMENT_ID, "challenge_started", 7, 3_120, CHARGE_ID)
        )

        assertEquals(Severity.INFO, with.severity)
        assertEquals(
            listOf(
                "event.name" to Str("paydock.payment.step"),
                "session.id" to Str(SESSION_ID),
                "log.record.uid" to Str("$SESSION_ID-4"),
                "network.connection.type" to Str("cell"),
                "paydock.widget" to Str("Standalone3DSWidget"),
                "paydock.payment.id" to Str(PAYMENT_ID),
                "paydock.3ds.charge_id" to Str(CHARGE_ID),
                "paydock.step.name" to Str("challenge_started"),
                "paydock.step.seq" to Num(7),
                "paydock.step.elapsed_ms" to Num(3_120)
            ),
            with.attributes.map { it.key to it.value }
        )
        assertEquals("paydock.payment.step · Standalone3DSWidget · challenge_started", with.body)

        val without = create(TelemetryEvent.PaymentStep("CardDetailsWidget", PAYMENT_ID, "widget_removed", 1, 0))
        val empty = create(TelemetryEvent.PaymentStep("CardDetailsWidget", PAYMENT_ID, "widget_removed", 1, 0, ""))
        assertNull(without.value("paydock.3ds.charge_id"))
        assertEquals(without.attributes.map { it.key }, with.attributes.map { it.key } - "paydock.3ds.charge_id")
        assertEquals(without, empty)
    }

    @Test
    fun paymentStep_writesEachFieldToItsKey_inRecordKeysOrder() {
        val record = create(
            TelemetryEvent.PaymentStep(
                widget = "Standalone3DSWidget",
                paymentId = PAYMENT_ID,
                name = "widget_failed",
                seq = 9,
                elapsedMs = 30_012,
                charge3dsId = CHARGE_ID,
                durationMs = 870,
                count = 2,
                reason = "sdk_error",
                source = "poll",
                errorName = "TypeError",
                terminalIndex = 1,
                pageId = PAGE_ID,
                clientSdkVersion = "1.127.2",
                threeDSStatus = "error",
                threeDSErrorCode = "invalid_transaction",
                threeDSProcessCode = "ACS-101.2",
                threeDSErrorMessage = "Not authenticated",
                inBackground = true,
                didCrash = false,
                payPalErrorCode = 3,
                payPalErrorDomain = "PayPalClientErrorDomain",
                errorCode = "WebViewException",
                serverAddress = "widget.paydock.com",
                httpStatus = 503,
                errorType = TelemetryEvent.TransportKind.TLS,
                apiStatus = 422,
                apiErrorCode = "validation_error"
            )
        )

        assertEquals(
            listOf(
                "event.name" to Str("paydock.payment.step"),
                "session.id" to Str(SESSION_ID),
                "log.record.uid" to Str("$SESSION_ID-4"),
                "network.connection.type" to Str("cell"),
                "paydock.widget" to Str("Standalone3DSWidget"),
                "paydock.error.code" to Str("WebViewException"),
                "server.address" to Str("widget.paydock.com"),
                "http.response.status_code" to Num(503),
                "error.type" to Str("tls"),
                "paydock.api.status" to Num(422),
                "paydock.api.error.code" to Str("validation_error"),
                "paydock.payment.id" to Str(PAYMENT_ID),
                "paydock.3ds.charge_id" to Str(CHARGE_ID),
                "paydock.step.name" to Str("widget_failed"),
                "paydock.step.seq" to Num(9),
                "paydock.step.elapsed_ms" to Num(30_012),
                "paydock.step.duration_ms" to Num(870),
                "paydock.step.count" to Num(2),
                "paydock.step.reason" to Str("sdk_error"),
                "paydock.step.source" to Str("poll"),
                "paydock.step.error_name" to Str("TypeError"),
                "paydock.step.terminal_index" to Num(1),
                "paydock.page.id" to Str(PAGE_ID),
                "paydock.client_sdk.version" to Str("1.127.2"),
                "paydock.3ds.status" to Str("error"),
                "paydock.3ds.error.code" to Str("invalid_transaction"),
                "paydock.3ds.error.process_code" to Str("ACS-101.2"),
                "paydock.3ds.error.message" to Str("Not authenticated"),
                "paydock.app.in_background" to Bool(true),
                "paydock.webview.did_crash" to Bool(false),
                "paydock.paypal.error.code" to Num(3),
                "paydock.paypal.error.domain" to Str("PayPalClientErrorDomain")
            ),
            record.attributes.map { it.key to it.value }
        )
        val order = Allowlist.RECORD_KEYS.keys.toList()
        assertEquals(record.attributes.map { it.key }.sortedBy { order.indexOf(it) }, record.attributes.map { it.key })
        assertEquals("paydock.payment.step · Standalone3DSWidget · widget_failed", record.body)
    }

    @Test
    fun paymentStep_writesNothingForANullOrEmptyField() {
        val bare = create(TelemetryEvent.PaymentStep("CardDetailsWidget", PAYMENT_ID, "widget_removed", 1, 0))
        val empty = create(
            TelemetryEvent.PaymentStep(
                widget = "CardDetailsWidget",
                paymentId = PAYMENT_ID,
                name = "widget_removed",
                seq = 1,
                elapsedMs = 0,
                charge3dsId = "",
                reason = "",
                source = "",
                errorName = "",
                pageId = "",
                clientSdkVersion = "",
                threeDSStatus = "",
                threeDSErrorCode = "",
                threeDSProcessCode = "",
                threeDSErrorMessage = "",
                payPalErrorDomain = "",
                errorCode = "",
                serverAddress = "",
                apiErrorCode = ""
            )
        )

        assertEquals(
            listOf(
                "event.name",
                "session.id",
                "log.record.uid",
                "network.connection.type",
                "paydock.widget",
                "paydock.payment.id",
                "paydock.step.name",
                "paydock.step.seq",
                "paydock.step.elapsed_ms"
            ),
            bare.attributes.map { it.key }
        )
        assertEquals(bare, empty)
    }

    @Test
    fun paymentStep_writesTheTransportKindValue_asTheErrorType() {
        TelemetryEvent.TransportKind.entries.forEach { kind ->
            val record = create(
                TelemetryEvent.PaymentStep("Standalone3DSWidget", PAYMENT_ID, "widget_failed", 4, 12, errorType = kind)
            )

            assertEquals(Str(kind.value), record.value("error.type"))
        }
    }

    @Test
    fun paymentFinished_carriesTheChargeIdAfterTheDuration_andWithoutOne_none() {
        val with = create(
            TelemetryEvent.PaymentFinished(
                "MPGS3dsWidget",
                PAYMENT_ID,
                PaymentOutcome.DECLINED,
                durationMs = 9_120,
                charge3dsId = CHARGE_ID
            )
        )
        val keys = with.attributes.map { it.key }
        assertEquals(keys.indexOf("paydock.payment.duration_ms") + 1, keys.indexOf("paydock.3ds.charge_id"))
        assertEquals(Str(CHARGE_ID), with.value("paydock.3ds.charge_id"))
        assertNull(with.value("paydock.3ds.flow"))
        assertEquals("paydock.payment.finished · MPGS3dsWidget · declined", with.body)

        val without = create(TelemetryEvent.PaymentFinished("MPGS3dsWidget", PAYMENT_ID, PaymentOutcome.DECLINED))
        val empty = create(
            TelemetryEvent.PaymentFinished("MPGS3dsWidget", PAYMENT_ID, PaymentOutcome.DECLINED, charge3dsId = "")
        )
        assertNull(without.value("paydock.3ds.charge_id"))
        assertNull(empty.value("paydock.3ds.charge_id"))
    }

    @Test
    fun paymentFinished_keepsTheFlowForSuccessAndDeclined_andDropsItForErrorAndCancelled() {
        fun finish(outcome: PaymentOutcome, flow: TelemetryEvent.ThreeDSFlow) = create(
            TelemetryEvent.PaymentFinished(
                "Standalone3DSWidget",
                PAYMENT_ID,
                outcome,
                errorCode = "ChargeErrorException",
                charge3dsId = CHARGE_ID,
                flow = flow
            )
        )

        TelemetryEvent.ThreeDSFlow.entries.forEach { flow ->
            listOf(PaymentOutcome.SUCCESS, PaymentOutcome.DECLINED).forEach { outcome ->
                val record = finish(outcome, flow)
                assertEquals("paydock.3ds.flow" to Str(flow.value), record.attributes.last().let { it.key to it.value })
                assertEquals(Str(CHARGE_ID), record.value("paydock.3ds.charge_id"))
            }
            listOf(PaymentOutcome.ERROR, PaymentOutcome.CANCELLED).forEach { outcome ->
                val record = finish(outcome, flow)
                assertNull(record.value("paydock.3ds.flow"))
                assertEquals(Str(CHARGE_ID), record.value("paydock.3ds.charge_id"))
            }
        }
        assertEquals("frictionless", TelemetryEvent.ThreeDSFlow.FRICTIONLESS.value)
        assertEquals("challenge", TelemetryEvent.ThreeDSFlow.CHALLENGE.value)
        assertEquals("decoupled", TelemetryEvent.ThreeDSFlow.DECOUPLED.value)
    }

    @Test
    fun paymentFinished_keepsTheChargeStatusForSuccessAndUnconfirmed_rightAfterTheDuration() {
        fun finish(outcome: PaymentOutcome, status: TelemetryEvent.ChargeStatus?) = create(
            TelemetryEvent.PaymentFinished(
                "PayPalWidget",
                PAYMENT_ID,
                outcome,
                errorCode = "CapturingChargeException",
                durationMs = 24_310,
                chargeStatus = status
            )
        )

        TelemetryEvent.ChargeStatus.entries.forEach { status ->
            listOf(PaymentOutcome.SUCCESS, PaymentOutcome.UNCONFIRMED).forEach { outcome ->
                val record = finish(outcome, status)
                val keys = record.attributes.map { it.key }
                assertEquals(Severity.INFO, record.severity)
                assertEquals(Str(status.value), record.value("paydock.charge.status"))
                assertEquals(keys.indexOf("paydock.payment.duration_ms") + 1, keys.indexOf("paydock.charge.status"))
                assertEquals("paydock.charge.status", keys.last())
                assertNull(record.value("paydock.error.code"))
                assertEquals("paydock.payment.finished · PayPalWidget · ${outcome.value}", record.body)
            }
            listOf(PaymentOutcome.DECLINED, PaymentOutcome.ERROR, PaymentOutcome.CANCELLED).forEach { outcome ->
                assertNull(finish(outcome, status).value("paydock.charge.status"))
            }
        }
        listOf(PaymentOutcome.SUCCESS, PaymentOutcome.UNCONFIRMED).forEach { outcome ->
            val record = finish(outcome, status = null)
            assertNull(record.value("paydock.charge.status"))
            assertEquals("paydock.payment.duration_ms", record.attributes.last().key)
        }
    }

    @Test
    fun paymentFinished_putsTheChargeStatusBetweenTheDurationAndTheChargeId() {
        val record = create(
            TelemetryEvent.PaymentFinished(
                "PayPalWidget",
                PAYMENT_ID,
                PaymentOutcome.SUCCESS,
                durationMs = 24_310,
                charge3dsId = CHARGE_ID,
                flow = TelemetryEvent.ThreeDSFlow.CHALLENGE,
                chargeStatus = TelemetryEvent.ChargeStatus.COMPLETE
            )
        )

        assertEquals(
            listOf(
                "paydock.payment.outcome" to Str("success"),
                "paydock.payment.duration_ms" to Num(24_310),
                "paydock.charge.status" to Str("complete"),
                "paydock.3ds.charge_id" to Str(CHARGE_ID),
                "paydock.3ds.flow" to Str("challenge")
            ),
            record.attributes.takeLast(5).map { it.key to it.value }
        )
    }

    @Test
    fun paymentFinished_unconfirmed_writesItsOutcomeValue_andNeverAnErrorCode() {
        val record = create(
            TelemetryEvent.PaymentFinished(
                "PayPalWidget",
                PAYMENT_ID,
                PaymentOutcome.UNCONFIRMED,
                errorCode = "CapturingChargeException",
                chargeStatus = TelemetryEvent.ChargeStatus.WALLET_INITIALIZED
            )
        )

        assertEquals("unconfirmed", PaymentOutcome.UNCONFIRMED.value)
        assertEquals(Str("unconfirmed"), record.value("paydock.payment.outcome"))
        assertEquals(Str("wallet_initialized"), record.value("paydock.charge.status"))
        assertNull(record.value("paydock.error.code"))
        assertEquals("paydock.payment.finished · PayPalWidget · unconfirmed", record.body)
    }

    @Test
    fun attributes_followTheAllowlistOrder_eachKeyOnce() {
        val error = ErrorInfo("Outer", listOf(sdkFrame), cause = ErrorInfo("Inner", emptyList()))
        val record = create(TelemetryEvent.UncaughtException(error, threadName = "main", widget = "CardDetailsWidget"))

        val order = Allowlist.RECORD_KEYS.keys.toList()
        val keys = record.attributes.map { it.key }
        assertEquals(keys.sortedBy { order.indexOf(it) }, keys)
        assertEquals(keys.distinct(), keys)
        assertFalse(keys.any { it !in order })
        assertEquals(Str("Inner"), record.value("paydock.exception.cause_types"))
    }

    @Test
    fun create_isDeterministic() {
        val event = network(NetworkError.HttpStatus(503), TelemetryEvent.ApiError(status = 503))

        assertEquals(create(event), create(event))
    }

    private companion object {
        const val SESSION_ID = "b2f6c0a4-1d3e-4e8f-9a71-5c2d8e0f4b13"
        const val CREATED_AT = 1_793_852_047_512L
        const val OCCURRED_AT = 1_793_851_121_000L
        const val PAYMENT_ID = "9b2e4f61-7c3a-4d58-a1e9-3f0d6b8c2a17"
        const val CHARGE_ID = "6741b9c2e4a17f0d3c5b8a9e"
        const val PAGE_ID = "b4d7e2a9-6c13-4f85-9a0e-2d8c5f7b1a36"
    }
}

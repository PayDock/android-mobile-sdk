package com.paydock.feature.threeDS.standalone.presentation.utils

import android.webkit.JavascriptInterface
import com.paydock.core.MobileSDKConstants
import com.paydock.core.telemetry.PaymentStepTrail
import com.paydock.core.telemetry.RecordingTelemetry
import com.paydock.core.telemetry.SdkWidget
import com.paydock.core.telemetry.WidgetSourceScan
import com.paydock.telemetry.Telemetry
import com.paydock.telemetry.TelemetryEvent
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class Standalone3DSStepBridgeTest {

    private val telemetry = RecordingTelemetry()
    private val steps = PaymentStepTrail(telemetry, SdkWidget.STANDALONE_3DS, nanoTime = { 0L }).apply { begin(PAYMENT_ID) }
    private val bridge = Standalone3DSStepBridge(steps, CHARGE_ID)

    private fun expected(name: String, seq: Int = 1) = TelemetryEvent.PaymentStep(
        widget = SdkWidget.STANDALONE_3DS,
        paymentId = PAYMENT_ID,
        name = name,
        seq = seq,
        elapsedMs = 0,
        charge3dsId = CHARGE_ID,
        pageId = PAGE_ID,
    )

    @Test
    fun `page_html_loaded gives one step with the page ID`() {
        bridge.postStep("""{"step":"page_html_loaded","pageId":"$PAGE_ID","seq":1}""")

        assertEquals(listOf(expected("page_html_loaded")), telemetry.paymentSteps)
    }

    @Test
    fun `client_sdk_loaded gives one step with the version and the duration`() {
        bridge.postStep("""{"step":"client_sdk_loaded","pageId":"$PAGE_ID","version":"1.127.2","durationMs":870}""")

        assertEquals(
            listOf(expected("client_sdk_loaded").copy(durationMs = 870, clientSdkVersion = "1.127.2")),
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `load_called gives one step`() {
        bridge.postStep("""{"step":"load_called","pageId":"$PAGE_ID"}""")

        assertEquals(listOf(expected("load_called")), telemetry.paymentSteps)
    }

    @Test
    fun `load_failed gives one step with each listed error name`() {
        val names = listOf("TypeError", "ReferenceError", "SyntaxError", "RangeError", "Error")

        names.forEach { bridge.postStep("""{"step":"load_failed","pageId":"$PAGE_ID","errorName":"$it"}""") }

        assertEquals(
            names.mapIndexed { index, name -> expected("load_failed", seq = index + 1).copy(errorName = name) },
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `error_detail gives one step with the error code and the process code`() {
        bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","errorCode":"invalid_3ds_token","processCode":"3DS-101"}""")

        assertEquals(
            listOf(expected("error_detail").copy(threeDSErrorCode = "invalid_3ds_token", threeDSProcessCode = "3DS-101")),
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `an unknown or missing error name maps to other`() {
        bridge.postStep("""{"step":"load_failed","pageId":"$PAGE_ID","errorName":"Card 4111 declined for jane"}""")
        bridge.postStep("""{"step":"load_failed","pageId":"$PAGE_ID","errorName":7}""")
        bridge.postStep("""{"step":"load_failed","pageId":"$PAGE_ID"}""")

        assertEquals(listOf("other", "other", "other"), telemetry.paymentSteps.map { it.errorName })
    }

    @Test
    fun `malformed JSON, a non-object, an unknown name and a missing name give no step and do not throw`() {
        listOf(
            "",
            "not json",
            """{"step":"page_html_loaded"""",
            "null",
            "42",
            """"page_html_loaded"""",
            """["page_html_loaded"]""",
            """{"step":"chargeAuthSuccess"}""",
            """{"step":"auth_success"}""",
            """{"step":"widget_failed"}""",
            """{"step":"PAGE_HTML_LOADED"}""",
            """{"step":7}""",
            """{"step":null}""",
            """{"step":{"name":"page_html_loaded"}}""",
            """{"pageId":"$PAGE_ID"}""",
            """{"event":"chargeAuthSuccess","data":{"status":"success"}}""",
            "{}",
        ).forEach(bridge::postStep)

        assertTrue(telemetry.events.isEmpty())
    }

    @Test
    fun `a page ID that is not a UUID is left out and the step is kept`() {
        listOf(""""not-a-uuid"""", """"$PAGE_ID """", "7", "null", """{"id":"$PAGE_ID"}""").forEach {
            bridge.postStep("""{"step":"page_html_loaded","pageId":$it}""")
        }
        bridge.postStep("""{"step":"page_html_loaded"}""")

        assertEquals(6, telemetry.paymentSteps.size)
        assertTrue(telemetry.paymentSteps.all { it.name == "page_html_loaded" && it.pageId == null })
    }

    @Test
    fun `an out-of-range or non-integer duration is left out and the step is kept`() {
        listOf("-1", "600001", "1.5", """"870"""", "true", "null", "[870]").forEach {
            bridge.postStep("""{"step":"client_sdk_loaded","pageId":"$PAGE_ID","version":"1.127.2","durationMs":$it}""")
        }

        assertEquals(7, telemetry.paymentSteps.size)
        assertTrue(telemetry.paymentSteps.all { it.durationMs == null && it.clientSdkVersion == "1.127.2" })
    }

    @Test
    fun `the duration bounds are kept`() {
        bridge.postStep("""{"step":"client_sdk_loaded","durationMs":0}""")
        bridge.postStep("""{"step":"client_sdk_loaded","durationMs":600000}""")

        assertEquals(listOf(0L, 600_000L), telemetry.paymentSteps.map { it.durationMs })
    }

    @Test
    fun `a version of the wrong shape is left out and the step is kept`() {
        listOf(""""1.127.2 beta"""", """"<script>"""", """"${"1".repeat(33)}"""", """""""", "1.127", "null").forEach {
            bridge.postStep("""{"step":"client_sdk_loaded","pageId":"$PAGE_ID","version":$it,"durationMs":870}""")
        }

        assertEquals(6, telemetry.paymentSteps.size)
        assertTrue(telemetry.paymentSteps.all { it.clientSdkVersion == null && it.durationMs == 870L && it.pageId == PAGE_ID })
    }

    @Test
    fun `prose in a code field is left out and the step is kept`() {
        bridge.postStep(
            """{"step":"error_detail","pageId":"$PAGE_ID","errorCode":"Your card was declined","processCode":"3DS-101"}""",
        )
        bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","errorCode":"E1","processCode":"see https://a.b/c?d=e"}""")

        assertEquals(
            listOf(
                expected("error_detail", seq = 1).copy(threeDSProcessCode = "3DS-101"),
                expected("error_detail", seq = 2).copy(threeDSErrorCode = "E1"),
            ),
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `error_detail with one code gives one step with that code`() {
        bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","errorCode":"invalid_3ds_token"}""")
        bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","processCode":"3DS-101"}""")

        assertEquals(
            listOf(
                expected("error_detail", seq = 1).copy(threeDSErrorCode = "invalid_3ds_token"),
                expected("error_detail", seq = 2).copy(threeDSProcessCode = "3DS-101"),
            ),
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `error_detail with a message alone gives one step with the trimmed message`() {
        bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","message":" Not authenticated\n"}""")

        assertEquals(listOf(expected("error_detail").copy(threeDSErrorMessage = "Not authenticated")), telemetry.paymentSteps)
    }

    @Test
    fun `error_detail with a raw API rejection gives the code, the gateway code and the message`() {
        bridge.postStep(
            """{"step":"error_detail","pageId":"$PAGE_ID","errorCode":"token_inactive","processCode":"402",""" +
                """"message":"Token inactive","gateway_specific_description":"zzyzx","description":"zzyzx"}""",
        )

        assertEquals(
            listOf(
                expected("error_detail").copy(
                    threeDSErrorCode = "token_inactive",
                    threeDSProcessCode = "402",
                    threeDSErrorMessage = "Token inactive",
                ),
            ),
            telemetry.paymentSteps,
        )
        assertFalse(telemetry.events.toString().contains("zzyzx"))
    }

    @Test
    fun `error_detail with no valid code and no message gives no step`() {
        listOf(
            "",
            ""","errorCode":"","processCode":""""",
            ""","errorCode":101,"processCode":{"code":"x"}""",
            ""","errorCode":"Your card was declined","processCode":"see https://a.b/c?d=e"""",
            ""","errorCode":"${"z".repeat(65)}"""",
            ""","errorCode":"stale_session\n"""",
            ""","description":"zzyzx","error_description":"zzyzx"""",
            ""","message":""""",
            ""","message":" \n\t """",
            ""","message":7""",
            ""","message":["zzyzx"]""",
            ""","message":{"text":"zzyzx"}""",
            ""","message":null""",
        ).forEach { bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID"$it}""") }

        assertTrue(telemetry.events.isEmpty())
    }

    @Test
    fun `a message over 200 characters is cut at 200`() {
        listOf("a".repeat(201), "a".repeat(200_000), "b".repeat(200), " " + "c".repeat(199) + " ").forEach {
            bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","message":"$it"}""")
        }

        assertEquals(
            listOf("a".repeat(200), "a".repeat(200), "b".repeat(200), "c".repeat(199)),
            telemetry.paymentSteps.map { it.threeDSErrorMessage },
        )
    }

    @Test
    fun `a non-string or empty message is left out and the codes are kept`() {
        listOf("7", "\"\"", "\"  \"", "null", "[\"zzyzx\"]").forEach {
            bridge.postStep("""{"step":"error_detail","pageId":"$PAGE_ID","errorCode":"stale_session","message":$it}""")
        }

        assertEquals(
            (1..5).map { expected("error_detail", seq = it).copy(threeDSErrorCode = "stale_session") },
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `a step carries only its own fields and nothing the message adds`() {
        val extras = """"pageId":"$PAGE_ID","version":"1.127.2","durationMs":870,"errorName":"TypeError",""" +
            """"errorCode":"E1","processCode":"P1","message":"free text","charge3dsId":"other","paymentId":"other",""" +
            """"reason":"x","source":"y","count":9,"terminalIndex":1,"serverAddress":"a.b","errorCodeText":"z""""

        listOf("page_html_loaded", "client_sdk_loaded", "load_called", "load_failed", "error_detail").forEach {
            bridge.postStep("""{"step":"$it",$extras}""")
        }

        assertEquals(
            listOf(
                expected("page_html_loaded", seq = 1),
                expected("client_sdk_loaded", seq = 2).copy(durationMs = 870, clientSdkVersion = "1.127.2"),
                expected("load_called", seq = 3),
                expected("load_failed", seq = 4).copy(errorName = "TypeError"),
                expected("error_detail", seq = 5)
                    .copy(threeDSErrorCode = "E1", threeDSProcessCode = "P1", threeDSErrorMessage = "free text"),
            ),
            telemetry.paymentSteps,
        )
    }

    @Test
    fun `no step is terminal and none ends the trail`() {
        listOf("page_html_loaded", "client_sdk_loaded", "load_called", "load_failed", "error_detail").forEach {
            bridge.postStep("""{"step":"$it","errorCode":"E1"}""")
        }

        assertEquals(5, telemetry.paymentSteps.size)
        assertTrue(telemetry.paymentSteps.all { it.terminalIndex == null })
        assertFalse(steps.ended)
    }

    @Test
    fun `a step without a charge ID or an open attempt`() {
        Standalone3DSStepBridge(steps).postStep("""{"step":"load_called"}""")
        assertNull(telemetry.paymentSteps.single().charge3dsId)

        val closed = RecordingTelemetry()
        Standalone3DSStepBridge(PaymentStepTrail(closed, SdkWidget.STANDALONE_3DS)).postStep("""{"step":"load_called"}""")
        assertTrue(closed.events.isEmpty())
    }

    @Test
    fun `with inactive telemetry nothing is reported`() {
        val inactive = RecordingTelemetry(isActive = false)
        val trail = PaymentStepTrail(inactive, SdkWidget.STANDALONE_3DS).apply { begin(PAYMENT_ID) }

        Standalone3DSStepBridge(trail).postStep("""{"step":"page_html_loaded","pageId":"$PAGE_ID"}""")

        assertTrue(inactive.events.isEmpty())
    }

    @Test
    fun `a throwing trail does not throw out of the method`() {
        val throwing = object : Telemetry {
            override val isActive: Boolean get() = error("isActive")
            override fun report(event: TelemetryEvent): Unit = error("report")
        }
        val trail = PaymentStepTrail(throwing, SdkWidget.STANDALONE_3DS, nanoTime = { error("clock") }).apply {
            runCatching { begin(PAYMENT_ID) }
        }

        Standalone3DSStepBridge(trail).postStep("""{"step":"page_html_loaded","pageId":"$PAGE_ID"}""")
    }

    @Test
    fun `a null message gives no step and does not throw`() {
        bridge.postStep(null)

        assertTrue(telemetry.events.isEmpty())
    }

    @Test
    fun `the bridge exposes one JavaScript method whose body is one runCatching`() {
        val annotated = Standalone3DSStepBridge::class.java.declaredMethods.filter {
            it.isAnnotationPresent(JavascriptInterface::class.java)
        }
        assertEquals(listOf("postStep"), annotated.map { it.name })

        val source = WidgetSourceScan.read("$UTILS/Standalone3DSStepBridge.kt")
        val body = WidgetSourceScan.between(source, "fun postStep(message: String?) {", "\n    }\n")
            .substringAfter("{").trim()
        assertTrue(body.startsWith("runCatching {") && body.endsWith("\n        }"))
        assertEquals(1, WidgetSourceScan.count(source, "runCatching"))
    }

    @Test
    fun `the bridge never touches the event bridges`() {
        val source = WidgetSourceScan.read("$UTILS/Standalone3DSStepBridge.kt")

        listOf("SdkJSBridge", "Standalone3DSJSBridge", "ClientSdkLoadGuardBridge", "postMessage", "eventCallback").forEach {
            assertEquals(0, WidgetSourceScan.count(source, it), it)
        }
    }

    @Test
    fun `the web view registers the step bridge under its own name, after the existing interface`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/ui/StandaloneThreeDSWebView.kt")
        val existing = "MobileSDKConstants.JS_BRIDGE_NAME\n"
        val added = "stepBridge?.let { webView.addJavascriptInterface(it, MobileSDKConstants.JS_STEP_BRIDGE_NAME) }"

        assertEquals(2, WidgetSourceScan.count(source, "addJavascriptInterface("))
        assertEquals(1, WidgetSourceScan.count(source, existing))
        assertEquals(1, WidgetSourceScan.count(source, added))
        assertEquals(1, WidgetSourceScan.count(source, "JS_STEP_BRIDGE_NAME"))
        assertTrue(source.indexOf("jsBridge?.let") < source.indexOf(existing))
        assertTrue(source.indexOf(existing) < source.indexOf(added))
        assertEquals(1, WidgetSourceScan.count(source, "stepBridge: Any? = null"))
        assertTrue(MobileSDKConstants.JS_STEP_BRIDGE_NAME != MobileSDKConstants.JS_BRIDGE_NAME)
    }

    @Test
    fun `the widget builds the step bridge once and passes it to the web view`() {
        val source = WidgetSourceScan.read("feature/threeDS/standalone/presentation/Standalone3DSWidget.kt")

        assertEquals(1, WidgetSourceScan.count(source, "remember { Standalone3DSStepBridge(viewModel.steps, charge3dsId) }"))
        assertEquals(1, WidgetSourceScan.count(source, "stepBridge = stepBridge,"))
    }

    private companion object {
        const val PAYMENT_ID = "e7a3c915-4d2b-4f80-b6c1-0a9d5e72f348"
        const val PAGE_ID = "b4d7e2a9-6c13-4f85-9a0e-2d8c5f7b1a36"
        const val CHARGE_ID = "6741b9c2e4a17f0d3c5b8a9e"
        const val UTILS = "feature/threeDS/standalone/presentation/utils"
    }
}

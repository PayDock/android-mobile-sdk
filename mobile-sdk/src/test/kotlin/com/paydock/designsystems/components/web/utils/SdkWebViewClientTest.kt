package com.paydock.designsystems.components.web.utils

import android.net.Uri
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class SdkWebViewClientTest {

    private val webView: WebView = mockk(relaxed = true)
    private val criticalCodes = listOf(
        WebViewClient.ERROR_HOST_LOOKUP,
        WebViewClient.ERROR_CONNECT,
        WebViewClient.ERROR_TIMEOUT,
        WebViewClient.ERROR_IO,
    )

    @Test
    fun `default policy keeps critical sub-resource network errors fatal`() {
        criticalCodes.forEach { code ->
            val errors = mutableListOf<Int>()
            val client = client(onError = { errors += it })

            client.onReceivedError(webView, request("acs.issuer.example", mainFrame = false), error(code))

            assertEquals(listOf(code), errors, "Code $code should be fatal by default")
        }
    }

    @Test
    fun `standalone 3DS policy ignores network errors on requests inside the page`() {
        val hosts = listOf("acs.issuer.example", "api.paydock.com", "widget.paydock.com", "paydock.as1.gpayments.net")
        (criticalCodes + WebViewClient.ERROR_UNKNOWN).forEach { code ->
            hosts.forEach { host ->
                val errors = mutableListOf<Int>()
                val client = standalone3DSClient(onError = { errors += it })

                client.onReceivedError(webView, request(host, mainFrame = false), error(code))

                assertTrue(errors.isEmpty(), "Code $code on $host should not be fatal")
            }
        }
    }

    @Test
    fun `standalone 3DS policy keeps network errors on the client sdk script fatal`() {
        criticalCodes.forEach { code ->
            val errors = mutableListOf<Int>()
            val client = standalone3DSClient(onError = { errors += it })

            client.onReceivedError(webView, libraryRequest(), error(code))

            assertEquals(listOf(code), errors, "Code $code on the Client SDK script should be fatal")
        }
    }

    @Test
    fun `main frame errors are fatal regardless of host or policy`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it }, policy = { false })

        client.onReceivedError(webView, request("acs.issuer.example", mainFrame = true), error(WebViewClient.ERROR_UNKNOWN))

        assertEquals(listOf(WebViewClient.ERROR_UNKNOWN), errors)
    }

    @Test
    fun `non-critical sub-resource errors are never fatal`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it })

        client.onReceivedError(webView, request("widget.paydock.com", mainFrame = false), error(WebViewClient.ERROR_UNKNOWN))

        assertTrue(errors.isEmpty())
    }

    @Test
    fun `only the first fatal error in a session is reported`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it })

        client.onReceivedError(webView, request("widget.paydock.com", mainFrame = false), error(WebViewClient.ERROR_CONNECT))
        client.onReceivedError(webView, request("api.paydock.com", mainFrame = false), error(WebViewClient.ERROR_TIMEOUT))

        assertEquals(listOf(WebViewClient.ERROR_CONNECT), errors)
    }

    @Test
    fun `ignored third-party network errors are logged as warnings with host only`() {
        mockkStatic(Log::class)
        try {
            val message = slot<String>()
            every { Log.w(any(), capture(message)) } returns 0
            val errors = mutableListOf<Int>()
            val client = client(onError = { errors += it }, policy = { false })

            client.onReceivedError(
                webView,
                request("h.online-metrix.net", mainFrame = false, path = "/fp/tags.js", query = "session=secret"),
                error(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED"),
            )

            assertTrue(errors.isEmpty())
            verify(exactly = 1) { Log.w(any(), any<String>()) }
            assertTrue(message.captured.contains("code ${WebViewClient.ERROR_HOST_LOOKUP}"))
            assertTrue(message.captured.contains("net::ERR_NAME_NOT_RESOLVED"))
            assertTrue(message.captured.contains("host: h.online-metrix.net"))
            assertFalse(message.captured.contains("/fp/tags.js"))
            assertFalse(message.captured.contains("secret"))
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `non-critical sub-resource errors are not logged as warnings`() {
        mockkStatic(Log::class)
        try {
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.d(any(), any()) } returns 0
            val client = client(onError = {}, policy = { false })

            client.onReceivedError(webView, request("acs.issuer.example", mainFrame = false), error(WebViewClient.ERROR_UNKNOWN))

            verify(exactly = 0) { Log.w(any(), any<String>()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `fatal errors are logged at error level with the host only`() {
        mockkStatic(Log::class)
        try {
            val message = slot<String>()
            every { Log.e(any(), capture(message)) } returns 0
            val client = client(onError = {})

            client.onReceivedError(
                webView,
                request("paydock-test.as1.gpayments.net", mainFrame = false, path = "/api/v2/brw/result/mon", query = "t=token"),
                error(WebViewClient.ERROR_CONNECT, "net::ERR_CONNECTION_RESET"),
            )

            verify(exactly = 1) { Log.e(any(), any<String>()) }
            assertTrue(message.captured.contains("net::ERR_CONNECTION_RESET"))
            assertTrue(message.captured.contains("host: paydock-test.as1.gpayments.net"))
            assertFalse(message.captured.contains("/api/v2/brw/result/mon"))
            assertFalse(message.captured.contains("token"))
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `failed request description keeps the host only`() {
        val uri = request("paydock-test.as1.gpayments.net", mainFrame = false, path = "/api/v2/brw/result/mon", query = "t=token").url

        assertEquals("paydock-test.as1.gpayments.net", SdkWebViewClient.describeFailedRequest(uri))
        assertEquals("unknown", SdkWebViewClient.describeFailedRequest(null))
    }

    @Test
    fun `url description keeps the host only`() {
        assertEquals(
            "paydock-test.as1.gpayments.net",
            SdkWebViewClient.describeUrl("https://paydock-test.as1.gpayments.net/api/v2/brw/callback?transId=1&t=token#x"),
        )
        assertEquals("paydock.com", SdkWebViewClient.describeUrl("https://paydock.com/#token"))
        assertEquals("paydock.com", SdkWebViewClient.describeUrl("https://paydock.com?t=token"))
        assertEquals("paydock.com", SdkWebViewClient.describeUrl("https://user:secret@paydock.com/path"))
        assertEquals("unknown", SdkWebViewClient.describeUrl(null))
    }

    @Test
    fun `query strings are redacted from urls inside free text`() {
        assertEquals(
            "LOG: Collecting browser info ... at https://paydock-test.as1.gpayments.net/api/v2/brw/callback done",
            SdkWebViewClient.redactUrlQueries(
                "LOG: Collecting browser info ... at https://paydock-test.as1.gpayments.net/api/v2/brw/callback?transId=1&t=token done"
            ),
        )
        assertEquals("no urls here", SdkWebViewClient.redactUrlQueries("no urls here"))
    }

    @Test
    fun `http error on the client sdk script ends the session when the url is critical`() {
        listOf(400, 403, 404, 500, 503).forEach { status ->
            val errors = mutableListOf<Pair<Int, String>>()
            val client =
                client(onError = {}, httpUrls = setOf(SCRIPT_URL), onErrorWithMessage = { c, m -> errors += c to m })

            client.onReceivedHttpError(webView, libraryRequest(), httpError(status))

            assertEquals(1, errors.size, "HTTP $status on the Client SDK script should be fatal")
            assertEquals(status, errors.single().first)
            assertTrue(errors.single().second.contains("HTTP $status"))
        }
    }

    @Test
    fun `http errors are ignored by default`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it })

        client.onReceivedHttpError(webView, libraryRequest(), httpError(404))

        assertTrue(errors.isEmpty())
    }

    @Test
    fun `http errors on other resources are ignored even with critical urls configured`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it }, httpUrls = setOf(SCRIPT_URL))

        client.onReceivedHttpError(webView, request("paydock.com", mainFrame = false, path = "/favicon-32x32.png"), httpError(404))
        client.onReceivedHttpError(webView, request("api.paydock.com", mainFrame = false, path = "/v1/charges/standalone-3ds/process"), httpError(400))
        client.onReceivedHttpError(webView, request("acs.issuer.example", mainFrame = false, path = "/assets/logo.png"), httpError(403))

        assertTrue(errors.isEmpty())
    }

    @Test
    fun `script http error and a later network error are reported once per session`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it }, httpUrls = setOf(SCRIPT_URL))

        client.onReceivedHttpError(webView, libraryRequest(), httpError(503))
        client.onReceivedError(webView, request("api.paydock.com", mainFrame = false), error(WebViewClient.ERROR_CONNECT))

        assertEquals(listOf(503), errors)
    }

    @Test
    fun `only the exact script url the page loads is watched`() {
        val errors = mutableListOf<Int>()
        val client = client(onError = { errors += it }, httpUrls = setOf(SCRIPT_URL))

        client.onReceivedHttpError(
            webView,
            request("widget.paydock.com", mainFrame = false, path = "/sdk/v1.150.1/widget.umd.min.js"),
            httpError(404),
        )

        assertTrue(errors.isEmpty())
    }

    @Test
    fun `script network error and a later script http error are reported once per session`() {
        val errors = mutableListOf<Int>()
        val client = standalone3DSClient(onError = { errors += it })

        client.onReceivedError(webView, libraryRequest(), error(WebViewClient.ERROR_HOST_LOOKUP))
        client.onReceivedHttpError(webView, libraryRequest(), httpError(503))

        assertEquals(listOf(WebViewClient.ERROR_HOST_LOOKUP), errors)
    }

    @Test
    fun `a client sdk load failure ends the session with file not found and the script host`() {
        val errors = mutableListOf<Int>()
        val hosts = mutableListOf<String?>()
        val client = client(onError = { errors += it }, onErrorHost = { hosts += it })

        client.reportClientSdkLoadFailed(SCRIPT_URL)
        client.reportClientSdkLoadFailed(SCRIPT_URL)

        assertEquals(listOf(WebViewClient.ERROR_FILE_NOT_FOUND), errors)
        assertEquals(listOf<String?>("widget.paydock.com"), hosts)
    }

    @Test
    fun `a client sdk load failure after the script network error is not reported again`() {
        val errors = mutableListOf<Int>()
        val client = standalone3DSClient(onError = { errors += it })

        client.onReceivedError(webView, libraryRequest(), error(WebViewClient.ERROR_HOST_LOOKUP))
        client.reportClientSdkLoadFailed(SCRIPT_URL)

        assertEquals(listOf(WebViewClient.ERROR_HOST_LOOKUP), errors)
    }

    @Test
    fun `a client sdk load failure without a known script reports no host`() {
        val hosts = mutableListOf<String?>()
        val client = client(onError = {}, onErrorHost = { hosts += it })

        client.reportClientSdkLoadFailed(null)

        assertEquals(listOf<String?>(null), hosts)
    }

    @Test
    fun `a page script failure ends the session once with the unknown error code, its message and no host`() {
        val errors = mutableListOf<Pair<Int, String>>()
        val hosts = mutableListOf<String?>()
        val client = client(
            onError = {},
            onErrorWithMessage = { code, message -> errors += code to message },
            onErrorHost = { hosts += it },
        )

        client.reportPageScriptFailed()
        client.reportPageScriptFailed()
        client.reportClientSdkLoadFailed(SCRIPT_URL)

        val message = "Failed to load the payment page. Please try again later."
        assertEquals(listOf(WebViewClient.ERROR_UNKNOWN to message), errors)
        assertEquals(listOf<String?>(null), hosts)
    }

    @Test
    fun `a page script failure after another critical error is not reported again`() {
        val errors = mutableListOf<Int>()
        val client = standalone3DSClient(onError = { errors += it })

        client.onReceivedError(webView, libraryRequest(), error(WebViewClient.ERROR_HOST_LOOKUP))
        client.reportPageScriptFailed()

        assertEquals(listOf(WebViewClient.ERROR_HOST_LOOKUP), errors)
    }

    @Test
    fun `critical errors report the failing host without path or query`() {
        val hosts = mutableListOf<String?>()
        val client = client(onError = {}, onErrorHost = { hosts += it })

        client.onReceivedError(
            webView,
            request("acs.issuer.example", mainFrame = false, query = "token=secret"),
            error(WebViewClient.ERROR_CONNECT),
        )

        assertEquals(listOf<String?>("acs.issuer.example"), hosts)
    }

    @Test
    fun `renderer gone is reported once and keeps the host app alive`() {
        val reports = mutableListOf<Boolean>()
        val client = client(onError = {}, onRendererGone = { reports += it })

        assertTrue(client.onRenderProcessGone(webView, rendererGone(crashed = false)))
        assertTrue(client.onRenderProcessGone(webView, rendererGone(crashed = true)))

        assertEquals(listOf(false), reports)
    }

    @Test
    fun `renderer gone after a critical error keeps the host app alive without a second report`() {
        val errors = mutableListOf<Int>()
        val reports = mutableListOf<Boolean>()
        val client = client(
            onError = { errors += it },
            policy = { false },
            httpUrls = setOf(SCRIPT_URL),
            onRendererGone = { reports += it },
        )

        client.onReceivedError(webView, libraryRequest(), error(WebViewClient.ERROR_HOST_LOOKUP))

        assertTrue(client.onRenderProcessGone(webView, rendererGone(crashed = true)))
        assertEquals(listOf(WebViewClient.ERROR_HOST_LOOKUP), errors)
        assertTrue(reports.isEmpty())
    }

    @Test
    fun `renderer gone without a handler defers to the platform default`() {
        val client = client(onError = {})

        assertFalse(client.onRenderProcessGone(webView, rendererGone(crashed = false)))
    }

    @Test
    fun `a page start calls onPageStarted once`() {
        var starts = 0
        val client = stepClient(onPageStarted = { starts += 1 })

        client.onPageStarted(webView, "https://example.com/page?token=secret", null)

        assertEquals(1, starts)
    }

    @Test
    fun `a non-fatal sub-resource network error reports its host and error code`() {
        val failures = mutableListOf<Triple<String?, Int?, Int?>>()
        val errors = mutableListOf<Int>()
        val client =
            stepClient(onError = { errors += it }, onResourceLoadFailed = { h, s, e -> failures += Triple(h, s, e) })

        client.onReceivedError(
            webView,
            request("acs.issuer.example", mainFrame = false, path = "/challenge", query = "token=secret"),
            error(WebViewClient.ERROR_TIMEOUT),
        )
        client.onReceivedError(webView, request("acs.issuer.example", mainFrame = false), error(WebViewClient.ERROR_UNKNOWN))

        val expected: List<Triple<String?, Int?, Int?>> = listOf(
            Triple("acs.issuer.example", null, WebViewClient.ERROR_TIMEOUT),
            Triple("acs.issuer.example", null, WebViewClient.ERROR_UNKNOWN),
        )
        assertEquals(expected, failures)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `a non-critical http error reports its host and status`() {
        val failures = mutableListOf<Triple<String?, Int?, Int?>>()
        val errors = mutableListOf<Int>()
        val client =
            stepClient(onError = { errors += it }, onResourceLoadFailed = { h, s, e -> failures += Triple(h, s, e) })

        client.onReceivedHttpError(
            webView,
            request("api.paydock.com", mainFrame = false, path = "/v1/charges", query = "token=secret"),
            httpError(503),
        )

        val expected: List<Triple<String?, Int?, Int?>> = listOf(Triple("api.paydock.com", 503, null))
        assertEquals(expected, failures)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `fatal, critical url and main frame failures do not report a resource load failure`() {
        val failures = mutableListOf<String?>()
        val errors = mutableListOf<Int>()
        fun fresh() = stepClient(onError = { errors += it }, onResourceLoadFailed = { h, _, _ -> failures += h })

        fresh().onReceivedError(webView, libraryRequest(), error(WebViewClient.ERROR_HOST_LOOKUP))
        fresh().onReceivedError(webView, request("example.com", mainFrame = true), error(WebViewClient.ERROR_UNKNOWN))
        fresh().onReceivedHttpError(webView, libraryRequest(), httpError(404))
        fresh().onReceivedHttpError(webView, request("example.com", mainFrame = true), httpError(500))
        SdkWebViewClient(
            onWebViewError = { code, _, _ -> errors += code },
            delegateToAccompanist = false,
            onResourceLoadFailed = { h, _, _ -> failures += h },
        ).onReceivedError(webView, request("acs.issuer.example", mainFrame = false), error(WebViewClient.ERROR_CONNECT))

        assertTrue(failures.isEmpty())
        assertEquals(
            listOf(WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_UNKNOWN, 404, WebViewClient.ERROR_CONNECT),
            errors,
        )
    }

    @Test
    fun `throwing step callbacks change nothing and the error callback still fires once`() {
        val errors = mutableListOf<Int>()
        val client = stepClient(
            onError = { errors += it },
            onPageStarted = { throw IllegalStateException() },
            onResourceLoadFailed = { _, _, _ -> throw IllegalStateException() },
        )

        client.onPageStarted(webView, "https://example.com/", null)
        client.onReceivedError(webView, request("acs.issuer.example", mainFrame = false), error(WebViewClient.ERROR_TIMEOUT))
        client.onReceivedHttpError(webView, request("api.paydock.com", mainFrame = false), httpError(500))
        client.onReceivedError(webView, libraryRequest(), error(WebViewClient.ERROR_HOST_LOOKUP))

        assertEquals(listOf(WebViewClient.ERROR_HOST_LOOKUP), errors)
    }

    private fun stepClient(
        onError: (Int) -> Unit = {},
        onPageStarted: (() -> Unit)? = null,
        onResourceLoadFailed: ((String?, Int?, Int?) -> Unit)? = null,
    ) = SdkWebViewClient(
        onWebViewError = { code, _, _ -> onError(code) },
        delegateToAccompanist = false,
        isSubResourceNetworkErrorFatal = { false },
        criticalResourceUrls = setOf(SCRIPT_URL),
        onPageStarted = onPageStarted,
        onResourceLoadFailed = onResourceLoadFailed,
    )

    private fun rendererGone(crashed: Boolean): RenderProcessGoneDetail = mockk {
        every { this@mockk.didCrash() } returns crashed
    }

    private fun standalone3DSClient(onError: (Int) -> Unit) = client(
        onError = onError,
        policy = { false },
        httpUrls = setOf(SCRIPT_URL),
    )

    private fun libraryRequest(): WebResourceRequest {
        val url = SCRIPT_URL
        val uri = mockk<Uri> {
            every { host } returns "widget.paydock.com"
            every { scheme } returns "https"
            every { path } returns url.removePrefix("https://widget.paydock.com")
            every { this@mockk.toString() } returns url
        }
        return mockk {
            every { this@mockk.url } returns uri
            every { isForMainFrame } returns false
        }
    }

    private fun httpError(status: Int): WebResourceResponse = mockk {
        every { statusCode } returns status
    }

    private fun client(
        onError: (Int) -> Unit,
        policy: (String?) -> Boolean = { true },
        httpUrls: Set<String> = emptySet(),
        onErrorWithMessage: ((Int, String) -> Unit)? = null,
        onErrorHost: (String?) -> Unit = {},
        onRendererGone: ((Boolean) -> Unit)? = null,
    ) = SdkWebViewClient(
        onWebViewError = { code, message, host ->
            onErrorHost(host)
            onErrorWithMessage?.invoke(code, message) ?: onError(code)
        },
        delegateToAccompanist = false,
        isSubResourceNetworkErrorFatal = policy,
        criticalResourceUrls = httpUrls,
        onRendererGone = onRendererGone,
    )

    private fun request(
        host: String,
        mainFrame: Boolean,
        path: String = "/resource",
        query: String? = null,
    ): WebResourceRequest {
        val uri = mockk<Uri> {
            every { this@mockk.host } returns host
            every { scheme } returns "https"
            every { this@mockk.path } returns path
            every { this@mockk.toString() } returns "https://$host$path" + (query?.let { "?$it" } ?: "")
        }
        return mockk {
            every { url } returns uri
            every { isForMainFrame } returns mainFrame
        }
    }

    private fun error(code: Int, description: String = "net::ERR_FAILED"): WebResourceError = mockk {
        every { errorCode } returns code
        every { this@mockk.description } returns description
    }

    private companion object {
        // The production default (the supported line's stable alias): callers pass the exact URL their page loads.
        const val SCRIPT_URL = "https://widget.paydock.com/sdk/v1.150.stable/widget.umd.min.js"
    }
}

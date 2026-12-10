package com.paydock.core.telemetry

import android.webkit.WebViewClient
import com.paydock.telemetry.TelemetryEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class WebViewErrorTypeTest {

    @Test
    fun `a timeout code gives timeout`() {
        assertEquals(TelemetryEvent.TransportKind.TIMEOUT, webViewErrorType(WebViewClient.ERROR_TIMEOUT))
    }

    @Test
    fun `a failed SSL handshake code gives tls`() {
        assertEquals(TelemetryEvent.TransportKind.TLS, webViewErrorType(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE))
    }

    @Test
    fun `host lookup, connect and IO codes give connection`() {
        listOf(WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_IO).forEach {
            assertEquals(TelemetryEvent.TransportKind.CONNECTION, webViewErrorType(it))
        }
    }

    @Test
    fun `any other negative code gives unknown`() {
        listOf(WebViewClient.ERROR_UNKNOWN, WebViewClient.ERROR_FILE_NOT_FOUND, WebViewClient.ERROR_BAD_URL, -99).forEach {
            assertEquals(TelemetryEvent.TransportKind.UNKNOWN, webViewErrorType(it))
        }
    }

    @Test
    fun `a positive code, zero and no code give no type`() {
        listOf(503, 404, 0, null).forEach { assertNull(webViewErrorType(it)) }
    }
}

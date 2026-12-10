package com.paydock.core.telemetry

import android.webkit.WebViewClient
import com.paydock.telemetry.TelemetryEvent

internal fun webViewErrorType(code: Int?): TelemetryEvent.TransportKind? = when {
    code == null || code >= 0 -> null
    code == WebViewClient.ERROR_TIMEOUT -> TelemetryEvent.TransportKind.TIMEOUT
    code == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> TelemetryEvent.TransportKind.TLS
    code == WebViewClient.ERROR_HOST_LOOKUP ||
        code == WebViewClient.ERROR_CONNECT ||
        code == WebViewClient.ERROR_IO -> TelemetryEvent.TransportKind.CONNECTION
    else -> TelemetryEvent.TransportKind.UNKNOWN
}

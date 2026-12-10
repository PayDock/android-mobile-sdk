package com.paydock.feature.threeDS.standalone.presentation.utils

import android.webkit.JavascriptInterface
import com.paydock.core.telemetry.PaymentStepTrail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal class Standalone3DSStepBridge(
    private val steps: PaymentStepTrail,
    private val charge3dsId: String? = null,
) {

    @JavascriptInterface
    fun postStep(message: String?) {
        runCatching {
            val json = Json.parseToJsonElement(message ?: return) as JsonObject
            val name = json.text("step")?.takeIf { it in STEPS } ?: return
            val errorCode = json.text("errorCode")?.takeIf { name == ERROR_DETAIL && CODE.matches(it) }
            val processCode = json.text("processCode")?.takeIf { name == ERROR_DETAIL && CODE.matches(it) }
            val errorMessage = json.errorMessage().takeIf { name == ERROR_DETAIL }
            if (name == ERROR_DETAIL && listOfNotNull(errorCode, processCode, errorMessage).isEmpty()) return
            steps.step(name) { event, _ ->
                event.copy(
                    charge3dsId = charge3dsId,
                    durationMs = json.duration().takeIf { name == CLIENT_SDK_LOADED },
                    errorName = json.errorName().takeIf { name == LOAD_FAILED },
                    pageId = json.text("pageId")?.takeIf(UUID::matches),
                    clientSdkVersion = json.text("version")?.takeIf { name == CLIENT_SDK_LOADED && VERSION.matches(it) },
                    threeDSErrorCode = errorCode,
                    threeDSProcessCode = processCode,
                    threeDSErrorMessage = errorMessage,
                )
            }
        }
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.duration(): Long? =
        (get("durationMs") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in 0..MAX_DURATION_MS }

    private fun JsonObject.errorName(): String = text("errorName")?.takeIf { it in ERROR_NAMES } ?: "other"

    private fun JsonObject.errorMessage(): String? = text("message")?.trim()?.take(MAX_MESSAGE_LENGTH)?.ifEmpty { null }

    private companion object {
        const val CLIENT_SDK_LOADED = "client_sdk_loaded"
        const val LOAD_FAILED = "load_failed"
        const val ERROR_DETAIL = "error_detail"
        const val MAX_DURATION_MS = 600_000L
        const val MAX_MESSAGE_LENGTH = 200
        val STEPS = setOf("page_html_loaded", CLIENT_SDK_LOADED, "load_called", LOAD_FAILED, ERROR_DETAIL)
        val ERROR_NAMES = setOf("TypeError", "ReferenceError", "SyntaxError", "RangeError", "Error")
        val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        val VERSION = Regex("[0-9A-Za-z.+-]{1,32}")
        val CODE = Regex("[A-Za-z0-9_.-]{1,64}")
    }
}

package com.paydock.feature.threeDS.standalone.presentation.utils

import com.paydock.core.ClientSDKConstants
import com.paydock.core.MobileSDKConstants
import com.paydock.designsystems.components.web.config.WidgetStepScripts

private const val BRIDGE = MobileSDKConstants.JS_STEP_BRIDGE_NAME
private const val PAGE = "window.mobileSdkStepPage"
private const val SDK = "window.${ClientSDKConstants.WIDGET_ID}"

internal val standalone3DSStepScripts = WidgetStepScripts(
    pageLoaded = """
        try {
            $PAGE = {
                id: (window.crypto && typeof window.crypto.randomUUID === "function")
                    ? window.crypto.randomUUID()
                    : "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, function (c) {
                        var r = Math.floor(Math.random() * 16);
                        return (c === "x" ? r : (r % 4) + 8).toString(16);
                    }),
                startedAt: Date.now(),
                errorName: null
            };
            window.addEventListener("error", function (event) {
                try {
                    if ($PAGE.errorName === null) {
                        var name = event && event.error && event.error.name;
                        $PAGE.errorName = typeof name === "string" ? name : "other";
                    }
                } catch (e) {}
            }, { passive: true });
            if (typeof $BRIDGE !== "undefined") {
                $BRIDGE.postStep(JSON.stringify({ step: "page_html_loaded", pageId: $PAGE.id }));
            }
        } catch (e) {}
    """.trimIndent(),
    clientSdkLoaded = """
        try {
            if ($SDK && typeof $BRIDGE !== "undefined") {
                $BRIDGE.postStep(JSON.stringify({
                    step: "client_sdk_loaded",
                    pageId: $PAGE.id,
                    version: $SDK.version,
                    durationMs: Math.round(Date.now() - $PAGE.startedAt)
                }));
            }
        } catch (e) {}
    """.trimIndent(),
    loadCalled = """
        try {
            if (typeof $BRIDGE !== "undefined") {
                if ($PAGE.errorName !== null) {
                    $BRIDGE.postStep(JSON.stringify({ step: "load_failed", pageId: $PAGE.id, errorName: $PAGE.errorName }));
                } else if (typeof widget !== "undefined") {
                    $BRIDGE.postStep(JSON.stringify({ step: "load_called", pageId: $PAGE.id }));
                }
                if (typeof widget !== "undefined") {
                    widget.on("error", function (data) {
                        try {
                            var error = (data && data.error) || {};
                            var gateway = (error.details && error.details.messages && error.details.messages[0]) || {};
                            var errorCode = typeof error.error_code === "string" ? error.error_code : error.code;
                            var processCode = typeof error.process_error_code === "string"
                                ? error.process_error_code : gateway.gateway_specific_code;
                            var message = typeof error.error_description === "string" ? error.error_description : error.message;
                            var detail = { step: "error_detail", pageId: $PAGE.id };
                            if (typeof errorCode === "string") {
                                detail.errorCode = errorCode;
                            }
                            if (typeof processCode === "string") {
                                detail.processCode = processCode;
                            }
                            if (typeof message === "string") {
                                detail.message = message;
                            }
                            if (detail.errorCode || detail.processCode || detail.message) {
                                $BRIDGE.postStep(JSON.stringify(detail));
                            }
                        } catch (e) {}
                    });
                }
            }
        } catch (e) {}
    """.trimIndent(),
    scriptFailed = """
        try {
            if ($PAGE.errorName === null) {
                $PAGE.errorName = typeof (e && e.name) === "string" ? e.name : "other";
            }
        } catch (ignored) {}
    """.trimIndent(),
)

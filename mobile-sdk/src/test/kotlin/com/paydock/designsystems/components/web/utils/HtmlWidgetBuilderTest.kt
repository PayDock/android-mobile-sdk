package com.paydock.designsystems.components.web.utils

import com.paydock.designsystems.components.web.config.WidgetConfig
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class HtmlWidgetBuilderTest {

    @Test
    fun `standalone 3DS html subscribes to challenge loaded and completed events`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())

        listOf(
            "chargeAuthSuccess",
            "chargeAuthReject",
            "chargeAuthChallenge",
            "chargeAuthChallengeLoaded",
            "chargeAuthChallengeCompleted",
            "chargeAuthDecoupled",
            "chargeAuthInfo",
            "error"
        ).forEach { event ->
            assertTrue(html.contains("watchEvent(\"$event\");"), "Missing subscription for $event")
        }
    }

    @Test
    fun `standalone 3DS html forwards a sanitised payload guarded against failures`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())

        assertTrue(html.contains("const mapEventData = function (event, data)"))
        assertTrue(html.contains("data: mapEventData(event, data)"))
        assertTrue(html.contains("try {"))
        assertTrue(html.contains("charge_3ds_id: str(d.charge_3ds_id)"))
        assertTrue(html.contains("reason: str(d.reason)"))
        assertTrue(html.contains("source: str(d.source)"))
    }

    @Test
    fun `other web widgets keep forwarding the raw event data`() {
        val html = HtmlWidgetBuilder.createHtml(
            WidgetConfig.ThreeDSConfigBase.MPGS3dsConfig(
                jsLibraryUrl = JS_LIBRARY_URL,
                environment = ENVIRONMENT,
                token = TOKEN
            )
        )

        assertTrue(html.contains("data: data"))
        assertFalse(html.contains("mapEventData"))
        assertFalse(html.contains("chargeAuthChallengeLoaded"))
    }

    @Test
    fun `every widget page guards the client sdk script in order`() {
        allConfigs().forEach { config ->
            val html = HtmlWidgetBuilder.createHtml(config)

            val guard = html.indexOf("function onClientSdkLoadFailed()")
            val scriptTag = html.indexOf("<script src=\"$JS_LIBRARY_URL\" onerror=\"onClientSdkLoadFailed()\"></script>")
            val globalCheck = html.indexOf("if (typeof window.paydock === \"undefined\") {")

            assertTrue(guard >= 0, "${config.title}: guard function missing")
            assertTrue(scriptTag >= 0, "${config.title}: script tag with onerror missing")
            assertTrue(globalCheck >= 0, "${config.title}: global check missing")
            assertTrue(guard < scriptTag && scriptTag < globalCheck, "${config.title}: guard, script tag, then check")
        }
    }

    @Test
    fun `the guard posts clientSdkLoadFailed over the bridge once and never throws`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())
        val guard = html.substring(
            html.indexOf("function onClientSdkLoadFailed()"),
            html.indexOf("<script src=")
        )

        assertTrue(guard.contains("if (clientSdkLoadFailedReported) {"))
        assertTrue(guard.contains("clientSdkLoadFailedReported = true;"))
        assertTrue(guard.contains("typeof PayDockMobileSDK !== \"undefined\""))
        assertTrue(guard.contains("PayDockMobileSDK.postMessage(JSON.stringify({ event: \"clientSdkLoadFailed\" }));"))
        assertTrue(guard.contains("try {") && guard.contains("} catch (e) {"))
    }

    @Test
    fun `the widget's inline script runs only inside the global check`() {
        allConfigs().forEach { config ->
            val html = HtmlWidgetBuilder.createHtml(config)
            val globalCheck = html.indexOf("if (typeof window.paydock === \"undefined\") {")
            val elseBranch = html.indexOf("} else {", globalCheck)
            val widgetScript = html.indexOf("var widget = ")
            val load = html.indexOf("widget.load();")
            val afterLoad = html.substring(load + "widget.load();".length)

            assertTrue(html.indexOf("onClientSdkLoadFailed();", globalCheck) in globalCheck..elseBranch)
            assertTrue(elseBranch in globalCheck..widgetScript, "${config.title}: widget script before the else branch")
            assertTrue(widgetScript < load, "${config.title}: widget script order")
            val catch = if (config.failOnScriptError) """\s*} catch \(e\) \{[^<]*onPageScriptFailed\(\);\s*}""" else ""
            assertTrue(
                Regex("""^$catch\s*}\s*</script>""").containsMatchIn(afterLoad),
                "${config.title}: the else branch must close right after the widget script"
            )
            assertEquals(1, Regex("var widget = ").findAll(html).count(), "${config.title}: one widget script")
        }
    }

    @Test
    fun `the standalone 3DS page holds the three step blocks in order around the unchanged scripts`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())
        val (first, second, third) = stepBlocks().map { html.indexOf("<script>$it</script>") }
        val container = html.indexOf("<div id=\"widgetContainer\">")
        val guard = html.indexOf("function onClientSdkLoadFailed()")
        val scriptTag = html.indexOf("<script src=\"$JS_LIBRARY_URL\" onerror=\"onClientSdkLoadFailed()\"></script>")
        val globalCheck = html.indexOf("if (typeof window.paydock === \"undefined\") {")
        val inlineEnd = html.indexOf("</script>", html.indexOf("widget.load();"))

        assertTrue(first >= 0 && second >= 0 && third >= 0, "each block is its own script element")
        assertTrue(html.indexOf("<body>") < first && first < container && container < guard)
        assertTrue(scriptTag < second && second < globalCheck)
        assertTrue(inlineEnd < third)
        assertEquals(6, Regex("<script").findAll(html).count())
        stepBlocks().forEach { assertEquals(1, Regex(Regex.escape(it)).findAll(html).count()) }
    }

    @Test
    fun `each step block is one try catch that posts only to the step interface`() {
        stepBlocks().forEach { block ->
            assertTrue(block.startsWith("try {"))
            assertTrue(block.endsWith("} catch (e) {}"))
            assertTrue(block.lines().drop(1).dropLast(1).all { it.startsWith(" ") })
            assertFalse(block.contains("postMessage"))
            assertEquals(block == stepBlocks().last(), block.contains(".message"))
            assertFalse(block.contains("filename"))
            assertFalse(block.contains("preventDefault"))
            assertFalse(block.contains("</script"))
            val posts = Regex("""PayDockMobileSDKSteps\.postStep\(""").findAll(block).toList()
            val check = block.indexOf("typeof PayDockMobileSDKSteps !== \"undefined\"")
            assertTrue(posts.isNotEmpty() && check >= 0 && posts.all { it.range.first > check })
        }
    }

    @Test
    fun `the step blocks post their five steps with the page ID and an integer duration`() {
        val (first, second, third) = stepBlocks()
        val steps = Regex("""step: "([a-z_]+)"""")

        assertEquals(listOf("page_html_loaded"), steps.findAll(first).map { it.groupValues[1] }.toList())
        assertEquals(listOf("client_sdk_loaded"), steps.findAll(second).map { it.groupValues[1] }.toList())
        val thirdSteps = steps.findAll(third).map { it.groupValues[1] }.toList()
        assertEquals(listOf("load_failed", "load_called", "error_detail"), thirdSteps)
        stepBlocks().forEach { block ->
            assertEquals(steps.findAll(block).count(), Regex("pageId: window.mobileSdkStepPage.id").findAll(block).count())
        }
        assertTrue(first.contains("window.crypto.randomUUID()") && first.contains("xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx"))
        assertTrue(first.contains("event.error.name"))
        assertTrue(second.contains("version: window.paydock.version"))
        assertTrue(second.contains("durationMs: Math.round("))
        assertTrue(third.contains("errorName: window.mobileSdkStepPage.errorName"))
        assertTrue(third.indexOf("errorName !== null") in 0 until third.indexOf("load_failed"))
        assertTrue(third.indexOf("typeof widget !== \"undefined\"") in third.indexOf("load_failed") until third.indexOf("load_called"))
    }

    @Test
    fun `the standalone 3DS page holds a second error listener after the inline script, inside a try`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())
        val inlineEnd = html.indexOf("</script>", html.indexOf("widget.load();"))
        val listeners = Regex("""widget\.on\("error"""").findAll(html).map { it.range.first }.toList()
        val listener = html.substring(listeners.single(), html.indexOf("</script>", listeners.single()))

        assertTrue(html.contains("watchEvent(\"error\");"))
        assertTrue(inlineEnd < listeners.single())
        assertTrue(Regex("""^widget\.on\("error", function \(data\) \{\s*try \{""").containsMatchIn(listener))
        assertTrue(Regex("""\} catch \(e\) \{\}\s*\}\);""").containsMatchIn(listener))
        assertEquals(1, Regex("""postStep\(""").findAll(listener).count())
        assertTrue(listener.indexOf("step: \"error_detail\"") in 0 until listener.indexOf("postStep("))
        assertTrue(listener.indexOf("typeof widget !== \"undefined\"") < 0)
        assertFalse(listener.contains("postMessage") || listener.contains("mapEventData"))
    }

    @Test
    fun `the second error listener reads the codes and the message with their fallbacks, strings only`() {
        val third = stepBlocks().last()
        val listener = third.substring(third.indexOf("widget.on(\"error\""))

        assertTrue(listener.contains("data.error"))
        listOf(
            "error.error_code" to "error.code",
            "error.process_error_code" to "gateway.gateway_specific_code",
            "error.error_description" to "error.message",
        ).forEach { (first, fallback) ->
            assertTrue(listener.contains("typeof $first === \"string\""), first)
            assertTrue(listener.indexOf(first) in 0 until listener.indexOf(fallback), fallback)
        }
        assertTrue(listener.contains("error.details.messages[0]"))
        listOf("errorCode", "processCode", "message").forEach {
            assertTrue(Regex("""if \(typeof $it === "string"\) \{\s*detail\.$it = $it;""").containsMatchIn(listener), it)
        }
        assertTrue(listener.contains("if (detail.errorCode || detail.processCode || detail.message) {"))
        assertFalse(listener.contains("gateway_specific_description"))
        assertFalse(Regex("""\.description\b""").containsMatchIn(listener))
    }

    @Test
    fun `the MPGS and Click to Pay pages carry no step block`() {
        allConfigs().drop(1).forEach { config ->
            val html = HtmlWidgetBuilder.createHtml(config)

            assertEquals(null, config.stepScripts, config.title)
            assertFalse(html.contains("PayDockMobileSDKSteps"), config.title)
            assertFalse(html.contains("mobileSdkStepPage"), config.title)
            assertEquals(3, Regex("<script").findAll(html).count(), config.title)
            assertTrue(Regex("""<body>\s*<div id="widgetContainer">""").containsMatchIn(html), config.title)
        }
    }

    @Test
    fun `the standalone 3DS page guard posts pageScriptFailed over the bridge once and never throws`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())
        val guard = html.substring(html.indexOf("function onPageScriptFailed()"), html.indexOf("<script src="))

        assertTrue(html.indexOf("function onClientSdkLoadFailed()") in 0 until html.indexOf("function onPageScriptFailed()"))
        assertTrue(guard.contains("if (pageScriptFailedReported) {"))
        assertTrue(guard.contains("pageScriptFailedReported = true;"))
        assertTrue(guard.contains("typeof PayDockMobileSDK !== \"undefined\""))
        assertTrue(guard.contains("PayDockMobileSDK.postMessage(JSON.stringify({ event: \"pageScriptFailed\" }));"))
        assertTrue(guard.contains("try {") && guard.contains("} catch (e) {"))
        assertEquals(1, Regex("""event: "pageScriptFailed"""").findAll(html).count())
    }

    @Test
    fun `the standalone 3DS page runs the whole inline script in a try whose catch reports the failure`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())
        val elseBranch = html.indexOf("} else {", html.indexOf("if (typeof window.paydock === \"undefined\") {"))
        val inline = html.substring(elseBranch, html.indexOf("</script>", elseBranch))
        val caught = inline.substring(inline.indexOf("widget.load();"))

        assertTrue(Regex("""^\} else \{\s*try \{\s*var widget = """).containsMatchIn(inline))
        assertTrue(Regex("""^widget\.load\(\);\s*\} catch \(e\) \{""").containsMatchIn(caught))
        assertEquals(1, Regex("""onPageScriptFailed\(\);""").findAll(caught).count())
        assertTrue(Regex("""onPageScriptFailed\(\);\s*}\s*}\s*$""").containsMatchIn(caught))
    }

    @Test
    fun `the catch records the error name for the load_failed step before it reports, and can not throw`() {
        val html = HtmlWidgetBuilder.createHtml(standaloneConfig())
        val record = standaloneConfig().stepScripts.scriptFailed
        val catch = html.indexOf("} catch (e) {", html.indexOf("widget.load();"))

        assertTrue(record.startsWith("try {") && record.endsWith("} catch (ignored) {}"))
        assertTrue(record.contains("window.mobileSdkStepPage.errorName === null"))
        assertTrue(record.contains("typeof (e && e.name) === \"string\" ? e.name : \"other\""))
        assertFalse(record.contains("postStep") || record.contains("postMessage") || record.contains(".message"))
        assertEquals(1, Regex(Regex.escape(record)).findAll(html).count())
        assertTrue(html.indexOf(record) in catch until html.indexOf("onPageScriptFailed();", catch))
        assertTrue(html.indexOf("onPageScriptFailed();", catch) < html.indexOf("step: \"load_failed\""))
    }

    @Test
    fun `the MPGS and Click to Pay pages carry no page script guard`() {
        allConfigs().drop(1).forEach { config ->
            val html = HtmlWidgetBuilder.createHtml(config)
            val afterLoad = html.substring(html.indexOf("widget.load();") + "widget.load();".length)

            assertFalse(config.failOnScriptError, config.title)
            assertFalse(html.contains("pageScriptFailed", ignoreCase = true), config.title)
            assertEquals(1, Regex("""try \{""").findAll(html).count(), config.title)
            assertEquals(1, Regex("""catch \(""").findAll(html).count(), config.title)
            assertTrue(Regex("""\} else \{\s*var widget = """).containsMatchIn(html), config.title)
            assertTrue(Regex("""^\s*}\s*</script>""").containsMatchIn(afterLoad), config.title)
        }
    }

    private fun stepBlocks(): List<String> = standaloneConfig().stepScripts.let {
        listOf(it.pageLoaded, it.clientSdkLoaded, it.loadCalled)
    }

    private fun allConfigs(): List<WidgetConfig> = listOf(
        standaloneConfig(),
        WidgetConfig.ThreeDSConfigBase.MPGS3dsConfig(jsLibraryUrl = JS_LIBRARY_URL, environment = ENVIRONMENT, token = TOKEN),
        WidgetConfig.ClickToPayConfig(
            jsLibraryUrl = JS_LIBRARY_URL,
            environment = ENVIRONMENT,
            accessToken = TOKEN,
            serviceId = "service",
            meta = null
        ),
    )

    private fun standaloneConfig() = WidgetConfig.ThreeDSConfigBase.Standalone3DSConfig(
        jsLibraryUrl = JS_LIBRARY_URL,
        environment = ENVIRONMENT,
        token = TOKEN
    )

    private companion object {
        const val JS_LIBRARY_URL = "https://widget.paydock.com/sdk/v1.150.stable/widget.umd.min.js"
        const val ENVIRONMENT = "sandbox"
        const val TOKEN = "token"
    }
}

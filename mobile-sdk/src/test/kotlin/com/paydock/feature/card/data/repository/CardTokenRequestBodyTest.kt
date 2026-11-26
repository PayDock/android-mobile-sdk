package com.paydock.feature.card.data.repository

import com.paydock.binprocessor.domain.repository.BinDataRepository
import com.paydock.core.network.NetworkClientBuilder
import com.paydock.feature.card.data.dto.CreateCardPaymentTokenRequest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.mockk.mockk
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Pins the body the SDK sends to `POST /v1/payment_sources/tokens`, through the production HTTP client: api-core reads
 * `type` (`card` or `gift_card`) to decide which checks apply.
 */
class CardTokenRequestBodyTest {

    private var sentBody: String? = null
    private val engine = MockEngine { request ->
        sentBody = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
        respond(
            content = """{"status":201,"error":null,"resource":{"type":"token","data":"token-id"}}""",
            status = HttpStatusCode.Created,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )
    }
    private val client = NetworkClientBuilder.create().setBaseUrl(HOST).setMockEngine(engine).build()
    private val repository = CardRepositoryImpl(UnconfinedTestDispatcher(), client, mockk<BinDataRepository>())

    @After
    fun tearDown() {
        client.close()
    }

    private fun sentJson(): JsonObject = Json.parseToJsonElement(requireNotNull(sentBody)).jsonObject

    @Test
    fun `GIVEN a gift card WHEN tokenising THEN type is gift_card and no card_type is sent`() = runTest {
        val request = CreateCardPaymentTokenRequest.TokeniseCardRequest.GiftCard(
            cardNumber = "1".repeat(13),
            cardPin = "1234",
            storePin = false,
        )

        repository.createPaymentToken(ACCESS_TOKEN, request)

        val body = sentJson()
        assertEquals("gift_card", body.getValue("type").jsonPrimitive.content)
        assertFalse("card_type" in body)
        assertEquals("vii_giftcard", body.getValue("card_scheme").jsonPrimitive.content)
        assertEquals("vii_giftcard", body.getValue("card_processing_network").jsonPrimitive.content)
    }

    @Test
    fun `GIVEN a card WHEN tokenising THEN type is card`() = runTest {
        val request = CreateCardPaymentTokenRequest.TokeniseCardRequest.CreditCard(
            cvv = "123",
            cardholderName = null,
            cardNumber = "1".repeat(16),
            expiryMonth = "12",
            expiryYear = "30",
            gatewayId = "gateway-id",
        )

        repository.createPaymentTokenFlow(ACCESS_TOKEN, request).collect {}

        assertEquals("card", sentJson().getValue("type").jsonPrimitive.content)
    }

    private companion object {
        const val HOST = "api.example.test"
        const val ACCESS_TOKEN = "access-token"
    }
}

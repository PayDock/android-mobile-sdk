package com.paydock.feature.card.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Represents a sealed class for creating payment token requests.
 *
 * The base for the card and gift card requests to `POST /v1/payment_sources/tokens`. Each subclass is sent with `type`
 * set to its serial name (`card`, `gift_card`), which the API reads to decide which checks apply.
 */
@Serializable
internal sealed class CreateCardPaymentTokenRequest {

    /**
     * Represents a request for tokenizing card details. This is a sealed class with multiple subclasses
     * for card and gift card tokenization requests.
     */
    @Serializable
    internal sealed class TokeniseCardRequest : CreateCardPaymentTokenRequest() {

        /**
         * Represents a tokenization request for a credit card.
         *
         * @property cvv The CVV (Card Verification Value) of the credit card.
         * @property cardholderName The name of the credit cardholder (optional).
         * @property cardNumber The number of the credit card.
         * @property expiryMonth The month the credit card expires.
         * @property expiryYear The year the credit card expires.
         * @property storeCVV A flag to be able to use a CCV value for the initial transaction.
         * If `null`, the `store_ccv` parameter will not be sent in the request.
         * @property savedCardConsentAccepted Indicates whether the user has accepted consent to save the card.
         * This value is derived from the save card toggle state in the widget UI.
         * It is `true` when the save card toggle is enabled, `false` when disabled.
         * @property gatewayId The unique identifier for the payment gateway handling the request.
         *
         * Sent with `type` = `card`, the class's serial name.
         */
        @Serializable
        @SerialName("card")
        data class CreditCard(
            @SerialName("card_ccv") val cvv: String,
            @SerialName("card_name") val cardholderName: String?,
            @SerialName("card_number") val cardNumber: String,
            @SerialName("expire_month") val expiryMonth: String,
            @SerialName("expire_year") val expiryYear: String,
            @SerialName("store_ccv") val storeCVV: Boolean? = null,
            @SerialName("saved_card_consent_accepted") val savedCardConsentAccepted: Boolean = false,
            @SerialName("gateway_id") val gatewayId: String?
        ) : TokeniseCardRequest()

        /**
         * Represents a tokenization request for a gift card.
         *
         * Sent with `type` = `gift_card`, the class's serial name.
         *
         * @property firstName The first name of the cardholder (optional).
         * @property lastName The last name of the cardholder (optional).
         * @property email The email address associated with the gift card (optional).
         * @property phone The phone number associated with the gift card (optional).
         * @property cardName The name on the gift card (optional).
         * @property cardNumber The number of the gift card.
         * @property cardPin The PIN of the gift card.
         * @property storePin Whether the PIN should be stored for future use.
         * @property cardScheme The scheme of the gift card, defaulting to "vii_giftcard".
         * @property cardProcessingNetwork The processing network for the card, defaulting to "vii_giftcard".
         */
        @Serializable
        @SerialName("gift_card")
        data class GiftCard(
            @SerialName("first_name") val firstName: String? = null,
            @SerialName("last_name") val lastName: String? = null,
            val email: String? = null,
            val phone: String? = null,
            @SerialName("card_name") val cardName: String? = null,
            @SerialName("card_number") val cardNumber: String,
            @SerialName("card_pin") val cardPin: String,
            @SerialName("store_pin") val storePin: Boolean,
            @SerialName("card_scheme") val cardScheme: String = "vii_giftcard",
            @SerialName("card_processing_network") val cardProcessingNetwork: String = "vii_giftcard"
        ) : TokeniseCardRequest()
    }
}
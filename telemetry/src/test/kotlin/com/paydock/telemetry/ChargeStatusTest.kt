package com.paydock.telemetry

import com.paydock.telemetry.TelemetryEvent.ChargeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for [ChargeStatus] (§ 5.9): its four values, and the parser that never lets a raw status through. */
internal class ChargeStatusTest {

    @Test
    fun values_areTheFourOfTheSpec() {
        assertEquals(
            listOf("complete", "pending", "inreview", "wallet_initialized"),
            ChargeStatus.entries.map { it.value }
        )
    }

    @Test
    fun from_givesEachAllowedStatus() {
        assertEquals(ChargeStatus.COMPLETE, ChargeStatus.from("complete"))
        assertEquals(ChargeStatus.PENDING, ChargeStatus.from("pending"))
        assertEquals(ChargeStatus.IN_REVIEW, ChargeStatus.from("inreview"))
        assertEquals(ChargeStatus.WALLET_INITIALIZED, ChargeStatus.from("wallet_initialized"))
    }

    @Test
    fun from_givesNullForAnyOtherValue() {
        listOf("failed", "refunded", "in_review", "COMPLETE", " complete", "complete ", "").forEach { raw ->
            assertNull(raw, ChargeStatus.from(raw))
        }
    }

    @Test
    fun from_givesNullForNone() {
        assertNull(ChargeStatus.from(null))
    }
}

package com.paydock.telemetry

import com.paydock.telemetry.TelemetryEffect.Drop
import com.paydock.telemetry.TelemetryEffect.DropReason
import com.paydock.telemetry.TelemetryEffect.Export
import com.paydock.telemetry.TelemetryEffect.Persist
import com.paydock.telemetry.TelemetryEffect.ScheduleFlush
import com.paydock.telemetry.TelemetryEvent.DroppedReason
import com.paydock.telemetry.TelemetryEvent.PaymentOutcome
import com.paydock.telemetry.TelemetryIntent.FlushSource
import com.paydock.telemetry.TelemetryLimits.BATCH_MAX_RECORDS
import com.paydock.telemetry.TelemetryLimits.FLUSH_INTERVAL_MILLIS
import com.paydock.telemetry.TelemetryLimits.FLUSH_THRESHOLD
import com.paydock.telemetry.TelemetryLimits.HOURLY_CAP
import com.paydock.telemetry.TelemetryLimits.HOUR_MILLIS
import com.paydock.telemetry.TelemetryLimits.MAX_OPEN_PAYMENTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure [TelemetryReducer] (R_01, R_04, R_07, R_09 to R_11, R_17, R_18), one test per rule. `now`
 * is UTC epoch ms and `elapsed` monotonic ms; events are synthetic and carry no message text.
 */
internal class TelemetryReducerTest {

    private val t0 = TelemetryTestFakes.T0
    private val e0 = 5_000L
    private val sessionId = TelemetryTestFakes.SESSION_ID

    private val error = TelemetryTestFakes.sdkError()
    private val crash = TelemetryTestFakes.crash()
    private val widgetOpened = TelemetryEvent.WidgetOpened(widget = "CardDetailsWidget")

    private var sequence = RecordSequence()

    private fun paymentId(n: Int) = "00000000-0000-4000-8000-%012d".format(n)

    private fun started(n: Int) = TelemetryEvent.PaymentStarted(widget = "CardDetailsWidget", paymentId = paymentId(n))

    private fun finished(n: Int, outcome: PaymentOutcome = PaymentOutcome.SUCCESS) =
        TelemetryEvent.PaymentFinished(widget = "CardDetailsWidget", paymentId = paymentId(n), outcome = outcome)

    private fun step(n: Int) = TelemetryEvent.PaymentStep(
        widget = "CardDetailsWidget",
        paymentId = paymentId(n),
        name = "token_request_started",
        seq = 1,
        elapsedMs = 40
    )

    private fun state(enabled: Boolean = true) = TelemetryState(enabled = enabled, sessionId = sessionId)

    private fun reduce(state: TelemetryState, intent: TelemetryIntent, now: Long = t0, elapsed: Long = e0) =
        TelemetryReducer.reduce(state, intent, now, elapsed, sequence)

    private fun report(state: TelemetryState, event: TelemetryEvent, now: Long = t0, elapsed: Long = e0) =
        reduce(state, TelemetryIntent.Reported(event, now, elapsed), now, elapsed)

    private fun pending(sequence: Long, event: TelemetryEvent, at: Long = t0) =
        PendingRecord("$sessionId-$sequence", sessionId, event, at)

    private fun persisted(effects: List<TelemetryEffect>): List<PendingRecord> =
        effects.filterIsInstance<Persist>().map { it.record }

    /** Reports [count] errors in a row from [start], returning the last state. */
    private fun reportMany(start: TelemetryState, count: Int, elapsed: Long = e0): TelemetryState =
        (0 until count).fold(start) { current, _ -> report(current, error, elapsed = elapsed).first }

    @Test
    fun recordIds_startAtSequence1_andComeFromTheInjectedSequence() {
        val (first, firstEffects) = report(state(), crash)
        val (_, secondEffects) = report(first, error, t0 + 1)

        assertEquals(listOf("$sessionId-1", "$sessionId-2"), persisted(firstEffects + secondEffects).map { it.id })
        assertTrue(persisted(firstEffects + secondEffects).all { it.sessionId == sessionId })

        val shared = RecordSequence()
        repeat(4) { shared.next() } // another path, a crash handler, took 1 to 4
        val (_, effects) = TelemetryReducer.reduce(state(), TelemetryIntent.Reported(error, t0, e0), t0, e0, shared)
        assertEquals("$sessionId-5", persisted(effects).single().id)
        assertEquals(6L, shared.next())
    }

    @Test
    fun reported_persistsTheRecord_raisesTheCounts_andArmsOneTimer() {
        val (first, effects) = report(state(), error)

        assertEquals(listOf(Persist(pending(1, error)), ScheduleFlush(FLUSH_INTERVAL_MILLIS)), effects)
        assertEquals(1, first.pending)
        assertEquals(1, first.createdInWindow)
        assertEquals(e0, first.windowStart)
        assertTrue(first.flushScheduled)

        val (second, secondEffects) = report(first, error, t0 + 1)

        assertEquals(listOf(Persist(pending(2, error, t0 + 1))), secondEffects)
        assertEquals(2, second.pending)
    }

    @Test
    fun onlyATimerFlush_clearsFlushScheduled() {
        val armed = state().copy(pending = 3, flushScheduled = true)

        listOf(FlushSource.START, FlushSource.RETRY).forEach { source ->
            val (flushed, effects) = reduce(armed, TelemetryIntent.Flush(source))
            assertEquals(listOf(Export(BATCH_MAX_RECORDS)), effects)
            assertTrue(flushed.flushScheduled)

            // The true count comes back after the flush: the armed timer covers it, so no second timer.
            val (counted, countedEffects) = reduce(flushed, TelemetryIntent.PendingCounted(2))
            assertTrue(countedEffects.isEmpty())
            assertTrue(counted.flushScheduled)
        }

        val (ticked, effects) = reduce(armed, TelemetryIntent.Flush(FlushSource.TIMER))
        assertEquals(listOf(Export(BATCH_MAX_RECORDS)), effects)
        assertFalse(ticked.flushScheduled)
        val (_, countedEffects) = reduce(ticked, TelemetryIntent.PendingCounted(2))
        assertEquals(listOf(ScheduleFlush(FLUSH_INTERVAL_MILLIS)), countedEffects)
    }

    @Test
    fun flushAndAppBackgrounded_exportEvenWhenPendingReadsZero() {
        val (flushed, flushEffects) = reduce(state(), TelemetryIntent.Flush(FlushSource.START))
        assertEquals(listOf(Export(BATCH_MAX_RECORDS)), flushEffects)
        assertEquals(0, flushed.pending)
        assertEquals(t0, flushed.lastExport)

        val (backgrounded, backgroundEffects) = reduce(state(), TelemetryIntent.AppBackgrounded, now = t0 + 7)
        assertEquals(listOf(Export(BATCH_MAX_RECORDS)), backgroundEffects)
        assertEquals(t0 + 7, backgrounded.lastExport)
        assertFalse(backgrounded.flushScheduled)
    }

    @Test
    fun export_resetsPendingToZero_andRecordsTheTime() {
        val (next, effects) = reduce(state().copy(pending = 120), TelemetryIntent.AppBackgrounded, now = t0 + 3)

        assertEquals(listOf(Export(BATCH_MAX_RECORDS)), effects)
        assertEquals(0, next.pending)
        assertEquals(t0 + 3, next.lastExport)
    }

    @Test
    fun reported_atTheThresholdOf20_exportsAtOnce() {
        val nearly = reportMany(state(), FLUSH_THRESHOLD - 1)
        assertEquals(FLUSH_THRESHOLD - 1, nearly.pending)

        val (next, effects) = report(nearly, error, t0 + 100)

        assertEquals(Persist(pending(FLUSH_THRESHOLD.toLong(), error, t0 + 100)), effects.first())
        assertEquals(Export(BATCH_MAX_RECORDS), effects.last())
        assertEquals(1, effects.count { it is Export })
        assertEquals(0, next.pending)
        assertEquals(t0 + 100, next.lastExport)
    }

    @Test
    fun pendingCounted_setsPending_thenSchedules() {
        val (counted, effects) = reduce(state(), TelemetryIntent.PendingCounted(7))
        assertEquals(7, counted.pending)
        assertEquals(listOf(ScheduleFlush(FLUSH_INTERVAL_MILLIS)), effects)
        assertTrue(counted.flushScheduled)

        val (empty, emptyEffects) = reduce(state(), TelemetryIntent.PendingCounted(0))
        assertEquals(0, empty.pending)
        assertTrue(emptyEffects.isEmpty())
        assertFalse(empty.flushScheduled)
    }

    @Test
    fun afterExportStopped_noExportAndNoTimer_evenAt20Pending() {
        val (stopped, stopEffects) = reduce(state().copy(flushScheduled = true), TelemetryIntent.ExportStopped)
        assertTrue(stopEffects.isEmpty())
        assertTrue(stopped.exportStopped)

        // The armed timer fires once more, exports nothing and is not re-armed.
        val (ticked, tickEffects) = reduce(stopped, TelemetryIntent.Flush(FlushSource.TIMER))
        assertTrue(tickEffects.isEmpty())
        assertFalse(ticked.flushScheduled)

        val full = reportMany(ticked, FLUSH_THRESHOLD + 5)
        assertEquals(FLUSH_THRESHOLD + 5, full.pending)
        val (_, effects) = report(full, error)
        assertEquals(1, effects.size)
        assertTrue(effects.single() is Persist)

        val intents = listOf(
            TelemetryIntent.Flush(FlushSource.START),
            TelemetryIntent.Flush(FlushSource.RETRY),
            TelemetryIntent.AppBackgrounded,
            TelemetryIntent.PendingCounted(30),
            TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, 2)
        )
        intents.forEach { intent ->
            val produced = reduce(full, intent).second
            assertTrue("$intent", produced.none { it is Export || it is ScheduleFlush })
        }
    }

    @Test
    fun the401stRecordInAnHour_isDropped_andTheHoursNoticeCountsEveryDropInOneRecord() {
        val atCap = reportMany(state(), HOURLY_CAP, elapsed = e0)
        assertEquals(HOURLY_CAP, atCap.createdInWindow)
        val idsUsed = HOURLY_CAP.toLong()

        val (first, firstEffects) = report(atCap, error, t0 + 1, e0 + 1)

        val noticeId = "$sessionId-${idsUsed + 1}"
        val firstNotice =
            PendingRecord(noticeId, sessionId, TelemetryEvent.Dropped(DroppedReason.RATE_LIMIT, 1), t0 + 1)
        assertEquals(Drop(DropReason.RATE_LIMIT), firstEffects.first())
        assertEquals(listOf(firstNotice), persisted(firstEffects))
        assertEquals(HOURLY_CAP, first.createdInWindow)
        assertEquals(DroppedNotice(noticeId, 1, t0 + 1), first.notices[DroppedReason.RATE_LIMIT])

        val (second, secondEffects) = report(first, crash, t0 + 2, e0 + 2)
        val (third, thirdEffects) = report(second, widgetOpened, t0 + 3, e0 + 3)

        assertEquals(Drop(DropReason.RATE_LIMIT), secondEffects.first())
        assertEquals(Drop(DropReason.RATE_LIMIT), thirdEffects.first())
        val notices = persisted(secondEffects + thirdEffects)
        assertEquals(listOf(noticeId, noticeId), notices.map { it.id })
        assertEquals(listOf(t0 + 1, t0 + 1), notices.map { it.createdAt })
        assertEquals(TelemetryEvent.Dropped(DroppedReason.RATE_LIMIT, 3), notices.last().event)
        assertEquals(DroppedNotice(noticeId, 3, t0 + 1), third.notices[DroppedReason.RATE_LIMIT])
        assertEquals(HOURLY_CAP, third.createdInWindow)
    }

    @Test
    fun theHourRollsOnElapsedAlone_soAWallClockJumpChangesNothing() {
        val atCap = reportMany(state(), HOURLY_CAP, elapsed = e0)

        // A wall clock a day ahead, an hour not yet over on the monotonic clock: still capped.
        val (jumped, jumpedEffects) = report(atCap, error, now = t0 + 24 * HOUR_MILLIS, elapsed = e0 + HOUR_MILLIS - 1)
        assertEquals(Drop(DropReason.RATE_LIMIT), jumpedEffects.first())
        assertEquals(e0, jumped.windowStart)

        // A wall clock set back, the hour over on the monotonic clock: a new hour, the record kept.
        val (rolled, rolledEffects) = report(jumped, error, now = t0 - HOUR_MILLIS, elapsed = e0 + HOUR_MILLIS)
        assertTrue(rolledEffects.none { it is Drop })
        assertEquals(1, persisted(rolledEffects).size)
        assertEquals(e0 + HOUR_MILLIS, rolled.windowStart)
        assertEquals(1, rolled.createdInWindow)
        assertTrue(rolled.notices.isEmpty())
    }

    @Test
    fun recordsDropped_createsTheNotice_thenUpdatesIt_andNoticesSkipTheCap() {
        val (created, createdEffects) = reduce(state(), TelemetryIntent.RecordsDropped(DroppedReason.STORE_FULL, 2))

        val id = "$sessionId-1"
        assertEquals(
            listOf(
                Persist(PendingRecord(id, sessionId, TelemetryEvent.Dropped(DroppedReason.STORE_FULL, 2), t0)),
                ScheduleFlush(FLUSH_INTERVAL_MILLIS)
            ),
            createdEffects
        )
        assertEquals(1, created.pending)
        assertEquals(0, created.createdInWindow)

        val (updated, updatedEffects) = reduce(
            created,
            TelemetryIntent.RecordsDropped(DroppedReason.STORE_FULL, 3),
            now = t0 + 50
        )
        assertEquals(
            listOf(Persist(PendingRecord(id, sessionId, TelemetryEvent.Dropped(DroppedReason.STORE_FULL, 5), t0))),
            updatedEffects
        )
        assertEquals(DroppedNotice(id, 5, t0), updated.notices[DroppedReason.STORE_FULL])
        assertEquals(2, updated.pending)

        // At the cap, a notice is still created: notices never count toward it.
        val atCap = reportMany(state(), HOURLY_CAP)
        val (noticed, noticedEffects) = reduce(atCap, TelemetryIntent.RecordsDropped(DroppedReason.TOO_OLD, 1))
        assertEquals(1, persisted(noticedEffects).size)
        assertTrue(noticedEffects.none { it is Drop })
        assertEquals(HOURLY_CAP, noticed.createdInWindow)
    }

    @Test
    fun recordsDropped_isIgnoredForNoRecords_andWhenDisabled() {
        listOf(
            state() to TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, 0),
            state() to TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, -1),
            state(enabled = false) to TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, 2)
        ).forEach { (start, intent) ->
            val (next, effects) = reduce(start, intent)
            assertEquals(start, next)
            assertTrue(effects.isEmpty())
        }
        assertEquals(1L, sequence.next())
    }

    @Test
    fun afterNoticesExported_theNextDropStartsANewNotice_withANewIdAndOnlyTheNewCount() {
        val (noticed, _) = reduce(state(), TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, 4))
        val oldId = noticed.notices.getValue(DroppedReason.REJECTED).id
        val (other, _) = reduce(noticed, TelemetryIntent.RecordsDropped(DroppedReason.TOO_OLD, 1))

        val (exported, exportedEffects) = reduce(other, TelemetryIntent.NoticesExported(setOf(oldId)))
        assertTrue(exportedEffects.isEmpty())
        assertNull(exported.notices[DroppedReason.REJECTED])
        assertEquals(other.notices[DroppedReason.TOO_OLD], exported.notices[DroppedReason.TOO_OLD])

        val (renewed, renewedEffects) = reduce(
            exported,
            TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, 2),
            now = t0 + 9
        )
        val notice = persisted(renewedEffects).single()
        assertNotEquals(oldId, notice.id)
        assertEquals("$sessionId-3", notice.id)
        assertEquals(TelemetryEvent.Dropped(DroppedReason.REJECTED, 2), notice.event)
        assertEquals(t0 + 9, notice.createdAt)
        assertEquals(DroppedNotice(notice.id, 2, t0 + 9), renewed.notices[DroppedReason.REJECTED])
    }

    @Test
    fun dropped_cannotBeReported() {
        val start = state()

        val (next, effects) = report(start, TelemetryEvent.Dropped(DroppedReason.RATE_LIMIT, 3))

        assertEquals(start, next)
        assertEquals(listOf(Drop(DropReason.NOT_REPORTABLE)), effects)
        assertEquals(1L, sequence.next())
    }

    @Test
    fun reported_disabled_dropsWithoutStateChange() {
        val start = state(enabled = false)

        val (next, effects) = report(start, crash)

        assertEquals(start, next)
        assertEquals(listOf(Drop(DropReason.DISABLED)), effects)
    }

    @Test
    fun widgetOpened_isRecordedOncePerWidget_andASecondOpeningDropsAsAlreadyOpened() {
        val (first, firstEffects) = report(state(), widgetOpened)
        assertEquals(TelemetryEvent.WidgetOpened("CardDetailsWidget"), persisted(firstEffects).single().event)
        assertEquals(setOf("CardDetailsWidget"), first.openedWidgets)

        val (second, secondEffects) = report(first, widgetOpened, t0 + 1)
        assertEquals(first, second)
        assertEquals(listOf(Drop(DropReason.ALREADY_OPENED)), secondEffects)

        val other = TelemetryEvent.WidgetOpened(widget = "ZipWidget")
        val (third, thirdEffects) = report(second, other, t0 + 2)
        assertEquals(other, persisted(thirdEffects).single().event)
        assertEquals(setOf("CardDetailsWidget", "ZipWidget"), third.openedWidgets)
        assertTrue(third.notices.isEmpty())

        val (_, errorEffects) = report(third, error, t0 + 3)
        assertEquals(1, persisted(errorEffects).size)
    }

    @Test
    fun widgetOpened_isRecordedAgainInANewSession() {
        val (opened, _) = report(state(), widgetOpened)
        assertEquals(listOf(Drop(DropReason.ALREADY_OPENED)), report(opened, widgetOpened).second)

        val newSession = state() // a new runtime starts from a new state
        val (reopened, effects) = report(newSession, widgetOpened)
        assertEquals(widgetOpened, persisted(effects).single().event)
        assertEquals(setOf("CardDetailsWidget"), reopened.openedWidgets)
    }

    @Test
    fun widgetOpened_droppedByTheCap_isNotRemembered() {
        val capped = reportMany(state(), HOURLY_CAP)
        val (afterCap, capEffects) = report(capped, widgetOpened)
        assertEquals(Drop(DropReason.RATE_LIMIT), capEffects.first())
        assertTrue(afterCap.openedWidgets.isEmpty())
        val (nextHour, nextHourEffects) = report(afterCap, widgetOpened, elapsed = e0 + HOUR_MILLIS)
        assertEquals(widgetOpened, persisted(nextHourEffects).single().event)
        assertEquals(setOf("CardDetailsWidget"), nextHour.openedWidgets)
    }

    @Test
    fun widgetOpened_alreadyOpened_isCheckedBeforeTheCap() {
        val (opened, _) = report(state(), widgetOpened)

        val full = opened.copy(createdInWindow = HOURLY_CAP)
        val (next, effects) = report(full, widgetOpened)
        assertEquals(full, next)
        assertEquals(listOf(Drop(DropReason.ALREADY_OPENED)), effects)
    }

    // ---- payment attempts (§ 5.9, R_02 to R_04) ----

    @Test
    fun paymentStarted_opensTheAttempt_andItsFinishCarriesTheDurationFromElapsed() {
        val (opened, startEffects) = report(state(), started(1), elapsed = e0)
        assertEquals(listOf(Persist(pending(1, started(1)))), startEffects.filterIsInstance<Persist>())
        assertEquals(mapOf(paymentId(1) to e0), opened.openPayments)

        val (closed, finishEffects) = report(opened, finished(1), now = t0 + 99_999, elapsed = e0 + 41_873)

        val expected = finished(1).copy(durationMs = 41_873)
        assertEquals(listOf(Persist(pending(2, expected, t0 + 99_999))), finishEffects.filterIsInstance<Persist>())
        assertTrue(closed.openPayments.isEmpty())
        assertEquals(2, closed.createdInWindow)
    }

    @Test
    fun paymentFinished_withADurationFromTheSdk_isReplacedByTheReducers_andNeverNegative() {
        val (opened, _) = report(state(), started(1), elapsed = e0)

        val (_, effects) = report(opened, finished(1).copy(durationMs = 7), elapsed = e0 - 10)

        assertEquals(0L, (persisted(effects).single().event as TelemetryEvent.PaymentFinished).durationMs)
    }

    @Test
    fun aStartAndAFinish_processedLate_keepTheTimesOfTheirReports() {
        val start = TelemetryIntent.Reported(started(1), t0, e0)
        val finish = TelemetryIntent.Reported(finished(1), t0 + 60_000, e0 + 60_000)

        val (opened, startEffects) = reduce(state(), start, now = t0 + 12_000, elapsed = e0 + 12_000)
        val (closed, finishEffects) = reduce(opened, finish, now = t0 + 61_000, elapsed = e0 + 61_000)

        assertEquals(mapOf(paymentId(1) to e0), opened.openPayments)
        assertEquals(e0 + 12_000, opened.windowStart)
        assertEquals(
            listOf(pending(1, started(1), t0), pending(2, finished(1).copy(durationMs = 60_000), t0 + 60_000)),
            persisted(startEffects + finishEffects)
        )
        assertTrue(closed.openPayments.isEmpty())
    }

    @Test
    fun aReportProcessedLate_keepsTheWorkersTimes_forTheExportAndTheCapNotice() {
        val late = TelemetryIntent.Reported(error, t0, e0)

        val (exported, effects) = reduce(state().copy(pending = FLUSH_THRESHOLD - 1), late, now = t0 + 500)
        assertEquals(t0, persisted(effects).single().createdAt)
        assertEquals(t0 + 500, exported.lastExport)

        val atCap = reportMany(state(), HOURLY_CAP)
        val (capped, cappedEffects) = reduce(atCap, late, now = t0 + 500, elapsed = e0 + HOUR_MILLIS - 1)
        assertEquals(t0 + 500, persisted(cappedEffects).single().createdAt)
        assertEquals(e0, capped.windowStart)
    }

    @Test
    fun paymentFinished_withoutAStart_isDroppedAsNotStarted_withNoNoticeAndNoStateChange() {
        val start = state()

        val (next, effects) = report(start, finished(1))

        assertEquals(start, next)
        assertEquals(listOf(Drop(DropReason.NOT_STARTED)), effects)
        assertEquals(1L, sequence.next())
    }

    @Test
    fun aSecondFinish_ofTheSameAttempt_isDroppedAsNotStarted() {
        val (opened, _) = report(state(), started(1))
        val (closed, _) = report(opened, finished(1, PaymentOutcome.ERROR))

        val (next, effects) = report(closed, finished(1, PaymentOutcome.ERROR))

        assertEquals(closed, next)
        assertEquals(listOf(Drop(DropReason.NOT_STARTED)), effects)
    }

    @Test
    fun the21stOpenAttempt_evictsTheOldest_whoseFinishIsThenNotSent() {
        val full = (1..MAX_OPEN_PAYMENTS).fold(state()) { current, n ->
            report(current, started(n), elapsed = e0 + n).first
        }
        assertEquals(MAX_OPEN_PAYMENTS, full.openPayments.size)

        val (over, _) = report(full, started(MAX_OPEN_PAYMENTS + 1), elapsed = e0 + 100)

        assertEquals(MAX_OPEN_PAYMENTS, over.openPayments.size)
        assertFalse(paymentId(1) in over.openPayments)
        assertEquals((2..MAX_OPEN_PAYMENTS + 1).map(::paymentId), over.openPayments.keys.toList())
        assertEquals(listOf(Drop(DropReason.NOT_STARTED)), report(over, finished(1)).second)
        assertEquals(1, persisted(report(over, finished(2)).second).size)
    }

    @Test
    fun aStartDroppedByTheCap_isNotOpened_andItsFinishIsNotSent() {
        val capped = reportMany(state(), HOURLY_CAP)

        val (afterCap, capEffects) = report(capped, started(1))
        assertEquals(Drop(DropReason.RATE_LIMIT), capEffects.first())
        assertTrue(afterCap.openPayments.isEmpty())

        val (next, effects) = report(afterCap, finished(1))
        assertEquals(afterCap, next)
        assertEquals(listOf(Drop(DropReason.NOT_STARTED)), effects)
    }

    @Test
    fun aFinishAtTheCap_ofARecordedStart_isSent_andStillCountsAsCreated() {
        val (opened, _) = report(state(), started(1), elapsed = e0)
        val atCap = reportMany(opened, HOURLY_CAP - 1, elapsed = e0)
        assertEquals(HOURLY_CAP, atCap.createdInWindow)

        val (next, effects) = report(atCap, finished(1), elapsed = e0 + 5)

        assertTrue(effects.none { it is Drop })
        assertEquals(finished(1).copy(durationMs = 5), persisted(effects).single().event)
        assertEquals(HOURLY_CAP + 1, next.createdInWindow)
        assertTrue(next.notices.isEmpty())
        assertTrue(next.openPayments.isEmpty())
    }

    // ---- payment steps (§ 5.10) ----

    @Test
    fun aStep_ofAnAttemptNeverStarted_isPersisted_andLeavesOpenPaymentsUnchanged() {
        val (next, effects) = report(state(), step(1))

        assertEquals(listOf(pending(1, step(1))), persisted(effects))
        assertEquals(emptyMap<String, Long>(), next.openPayments)

        val (open, _) = report(state(), started(2))
        val (after, afterEffects) = report(open, step(2), elapsed = e0 + 900)

        assertEquals(step(2), persisted(afterEffects).single().event)
        assertEquals(open.openPayments, after.openPayments)
    }

    @Test
    fun aStep_atTheCap_isDroppedAsRateLimit_andCountedInTheNotice() {
        val capped = reportMany(state(), HOURLY_CAP)

        val (next, effects) = report(capped, step(1), t0 + 1)

        assertEquals(Drop(DropReason.RATE_LIMIT), effects.first())
        assertEquals(TelemetryEvent.Dropped(DroppedReason.RATE_LIMIT, 1), persisted(effects).single().event)
        assertEquals(1, next.notices[DroppedReason.RATE_LIMIT]?.count)
        assertEquals(capped.openPayments, next.openPayments)
    }

    @Test
    fun payments_whenDisabled_dropAsDisabled_andOpenNothing() {
        val start = state(enabled = false)

        val (afterStart, startEffects) = report(start, started(1))
        val (afterFinish, finishEffects) = report(afterStart, finished(1))

        assertEquals(start, afterFinish)
        assertEquals(listOf(Drop(DropReason.DISABLED)), startEffects)
        assertEquals(listOf(Drop(DropReason.DISABLED)), finishEffects)
    }

    @Test
    fun reduce_isDeterministic_withTwoFreshSequences_andTheInputIsNotMutated() {
        val notice = DroppedNotice("$sessionId-1", 2, t0 - 5)
        val start = state().copy(
            pending = 19,
            windowStart = e0 - 10,
            createdInWindow = 7,
            notices = mapOf(DroppedReason.REJECTED to notice),
            openPayments = mapOf(paymentId(1) to e0 - 3)
        )
        val snapshot = start.copy(notices = HashMap(start.notices), openPayments = HashMap(start.openPayments))
        val intents = listOf(
            TelemetryIntent.Reported(error, t0, e0),
            TelemetryIntent.Reported(crash, t0, e0),
            TelemetryIntent.Reported(started(2), t0, e0),
            TelemetryIntent.Reported(finished(1), t0, e0),
            TelemetryIntent.Flush(FlushSource.TIMER),
            TelemetryIntent.Flush(FlushSource.START),
            TelemetryIntent.AppBackgrounded,
            TelemetryIntent.RecordsDropped(DroppedReason.REJECTED, 1),
            TelemetryIntent.RecordsDropped(DroppedReason.STORE_FULL, 1),
            TelemetryIntent.PendingCounted(3),
            TelemetryIntent.NoticesExported(setOf(notice.id)),
            TelemetryIntent.ExportStopped
        )

        intents.forEach { intent ->
            val first = TelemetryReducer.reduce(start, intent, t0, e0, RecordSequence())
            val second = TelemetryReducer.reduce(start, intent, t0, e0, RecordSequence())
            assertEquals(first, second)
            assertEquals(snapshot, start)
        }
    }
}

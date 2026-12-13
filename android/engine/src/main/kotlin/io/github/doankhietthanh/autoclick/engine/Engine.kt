package io.github.doankhietthanh.autoclick.engine

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Port of main.txt as an explicit flow, driven by accessibility events instead
 * of fixed sleeps. The rules proven on Macrorify are kept:
 *
 * - a ride already on screen is opened before tapping "Search this area";
 * - no Search-area state is carried across swipes;
 * - a tap never counts as success until the next screen confirms it
 *   (Reserve -> popup opened, Confirm -> popup closed and no "no longer available");
 * - the run stops after the first reservation.
 *
 * New compared to main.txt: an unknown Lyft dialog stops the run
 * ([Outcome.NeedsReview]) instead of being tapped through, so a success or
 * error screen we have never seen cannot lead to a second reservation.
 *
 * Cancel the calling coroutine to stop.
 */
class Engine(
    private val device: Device,
    private val config: Config = Config(),
    private val logger: Logger = Logger { },
    private val clock: () -> Long,
) {
    private sealed class Step {
        /** Nothing reserved; keep scanning. */
        object Continue : Step()
        class Done(val outcome: Outcome) : Step()
    }

    private var startedAt = 0L

    suspend fun run(): Outcome {
        startedAt = clock()
        log(if (config.stopBeforeReserve) "start (CHẠY THỬ: dừng trước Reserve)" else "start")
        log("windows: ${device.describe()}")
        var direction = Direction.RIGHT
        var cycle = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            waitForLyft()

            (recover() as? Step.Done)?.let { return finish(it.outcome) }

            cycle++
            val t0 = clock()
            if (!device.swipe(direction)) log("swipe $direction bị từ chối")
            log("cycle $cycle: swipe $direction (${clock() - t0} ms)")

            (scanAfterSwipe() as? Step.Done)?.let { return finish(it.outcome) }
            direction = direction.opposite()
        }
    }

    private fun finish(outcome: Outcome): Outcome {
        log("kết thúc: $outcome")
        return outcome
    }

    private suspend fun waitForLyft() {
        if (device.snapshot().lyftVisible) return
        log("Lyft không ở trên cùng màn hình, tạm dừng. windows: ${device.describe()}")
        var polls = 0
        while (!device.snapshot().lyftVisible) {
            currentCoroutineContext().ensureActive()
            device.awaitChange(config.lyftWaitPollMs)
            if (++polls % config.describeEveryPolls == 0) log("vẫn chờ Lyft. windows: ${device.describe()}")
        }
        log("Lyft đã trở lại, chạy tiếp")
    }

    /** Pre-swipe guard (recoverReserveScreen in main.txt). */
    private suspend fun recover(): Step {
        val s = device.snapshot()
        return when {
            s.rideUnavailable -> {
                log("recover: ride đã mất, rời màn hình")
                leaveDeadRide()
                Step.Continue
            }
            s.foreignDialog != null -> Step.Done(Outcome.NeedsReview("dialog lạ trước khi swipe", s.foreignDialog))
            s.confirmPopup -> {
                log("recover: popup xác nhận đang mở")
                confirmReservation()
            }
            s.reserveButton != null -> {
                log("recover: đang ở màn chi tiết ride")
                reserve()
            }
            else -> Step.Continue
        }
    }

    private suspend fun scanAfterSwipe(): Step {
        val tSwipe = clock()
        var s = awaitUntil(config.searchAppearTimeoutMs) { it.rideCard != null || it.searchArea != null || it.blocked }
        if (s.blocked) return Step.Continue

        // Priority probe: a ride already listed is opened before searching.
        s.rideCard?.let {
            log("ride có sẵn sau swipe (${clock() - tSwipe} ms)")
            return openRide(it)
        }

        val ridesBefore = s.rides
        var accepted = false
        for (attempt in 1..config.searchAttempts) {
            val search = s.searchArea ?: break
            device.click(search)
            val tClick = clock()
            s = awaitUntil(config.searchAcceptTimeoutMs) { it.searchArea == null || it.rideCard != null || it.blocked }
            if (s.searchArea == null || s.rideCard != null) {
                log("search tap nhận sau ${clock() - tClick} ms (lần $attempt)")
                accepted = true
                break
            }
            if (s.blocked) return Step.Continue
            log("search tap chưa được nhận, lần $attempt")
        }
        if (!accepted) {
            log("không bấm được Search this area")
            return Step.Continue
        }

        val tSearch = clock()
        s = awaitUntil(config.resultsTimeoutMs) {
            it.rideCard != null || it.blocked || (it.rides == RidesState.NONE && ridesBefore != RidesState.NONE)
        }
        val card = s.rideCard
        if (card == null) {
            log("không có ride (${clock() - tSearch} ms, rides=${s.rides})")
            return Step.Continue
        }
        log("ride xuất hiện sau ${clock() - tSearch} ms")
        return openRide(card)
    }

    private suspend fun openRide(card: Tap): Step {
        var tap = card
        for (attempt in 1..config.openRideAttempts) {
            device.click(tap)
            val t0 = clock()
            val s = awaitUntil(config.openRideTimeoutMs) {
                it.reserveButton != null || it.confirmPopup || it.rideUnavailable || it.foreignDialog != null || !it.lyftVisible
            }
            when {
                s.reserveButton != null || s.confirmPopup -> {
                    log("mở ride sau ${clock() - t0} ms")
                    return reserve()
                }
                s.rideUnavailable -> {
                    leaveDeadRide()
                    return Step.Continue
                }
                s.foreignDialog != null -> return Step.Done(Outcome.NeedsReview("dialog lạ khi mở ride", s.foreignDialog))
                !s.lyftVisible -> return Step.Continue
            }
            tap = s.rideCard ?: break
            log("tap ride chưa được nhận, lần $attempt")
        }
        log("không mở được ride")
        return Step.Continue
    }

    /** openConfirmPopup in main.txt. */
    private suspend fun reserve(): Step {
        for (attempt in 1..config.reserveAttempts) {
            var s = device.snapshot()
            when {
                s.confirmPopup -> return confirmReservation()
                s.rideUnavailable -> {
                    leaveDeadRide()
                    return Step.Continue
                }
                s.foreignDialog != null -> return Step.Done(Outcome.NeedsReview("dialog lạ ở màn chi tiết", s.foreignDialog))
            }
            val button = s.reserveButton ?: run {
                log("mất nút Reserve")
                return Step.Continue
            }
            if (config.stopBeforeReserve) return stopForTest("đã mở màn chi tiết ride, KHÔNG bấm Reserve")
            device.click(button)
            val t0 = clock()
            s = awaitUntil(config.popupOpenTimeoutMs) { it.confirmPopup || it.rideUnavailable || it.foreignDialog != null }
            if (s.confirmPopup) {
                log("popup mở sau ${clock() - t0} ms")
                return confirmReservation()
            }
            if (!s.rideUnavailable && s.foreignDialog == null) log("Reserve tap chưa được nhận, lần $attempt")
        }
        log("không mở được popup xác nhận")
        return Step.Continue
    }

    /** confirmReservation in main.txt. */
    private suspend fun confirmReservation(): Step {
        if (config.stopBeforeReserve) return stopForTest("popup xác nhận đang mở, KHÔNG bấm Confirm")
        for (attempt in 1..config.reserveAttempts) {
            var s = device.snapshot()
            if (!s.confirmPopup) return evaluateOutcome()
            val button = s.confirmButton ?: run {
                log("popup mở nhưng không thấy nút Reserve trong popup")
                return Step.Continue
            }
            device.click(button)
            val t0 = clock()
            s = awaitUntil(config.popupVanishTimeoutMs) { !it.confirmPopup }
            if (!s.confirmPopup) {
                log("popup đóng sau ${clock() - t0} ms")
                return evaluateOutcome()
            }
            log("Confirm tap chưa được nhận, lần $attempt")
        }
        log("popup vẫn mở sau ${config.reserveAttempts} lần Confirm")
        return Step.Continue
    }

    private suspend fun evaluateOutcome(): Step {
        val s = awaitUntil(config.outcomeWindowMs) { it.rideUnavailable || it.foreignDialog != null }
        return when {
            s.rideUnavailable -> {
                log("ride no longer available")
                leaveDeadRide()
                Step.Continue
            }
            s.foreignDialog != null -> Step.Done(Outcome.NeedsReview("dialog lạ sau Confirm", s.foreignDialog))
            else -> Step.Done(Outcome.Reserved(clock() - startedAt))
        }
    }

    private fun stopForTest(reason: String): Step {
        log("chạy thử: $reason")
        return Step.Done(Outcome.StoppedBeforeReserve(reason, clock() - startedAt))
    }

    /** Close "no longer available", then leave the dead ride's detail screen. */
    private suspend fun leaveDeadRide() {
        device.back()
        var s = awaitUntil(config.backSettleTimeoutMs) { !it.rideUnavailable }
        if (s.reserveButton == null) {
            s = awaitUntil(config.backSettleTimeoutMs) { it.reserveButton != null || it.searchArea != null || it.rideCard != null }
        }
        if (s.reserveButton != null) {
            device.back()
            awaitUntil(config.backSettleTimeoutMs) { it.reserveButton == null }
        }
    }

    /** Read the screen until [done] holds or [timeoutMs] passed; returns the last snapshot. */
    private suspend fun awaitUntil(timeoutMs: Long, done: (Snapshot) -> Boolean): Snapshot {
        val deadline = clock() + timeoutMs
        while (true) {
            currentCoroutineContext().ensureActive()
            val s = device.snapshot()
            if (done(s)) return s
            val left = deadline - clock()
            if (left <= 0) return s
            device.awaitChange(minOf(left, config.pollIntervalMs))
        }
    }

    /** Something other than the map is in front: let recover() deal with it. */
    private val Snapshot.blocked: Boolean
        get() = !lyftVisible || confirmPopup || reserveButton != null || rideUnavailable || foreignDialog != null

    private fun log(message: String) = logger.log("[+${clock() - startedAt}ms] $message")
}

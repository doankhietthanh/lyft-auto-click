package io.github.doankhietthanh.autoclick.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngineTest {
    private val logs = mutableListOf<String>()

    private fun TestScope.engine(lyft: FakeLyft, config: Config = Config()) =
        Engine(lyft, config, { logs += it }, clock = { testScheduler.currentTime })

    private fun FakeLyft.clicks() = actions.filter { it.startsWith("click") }

    @Test
    fun reservesRideFoundAfterSearch() = runTest {
        val lyft = FakeLyft(this).apply { searchResults += listOf(false, true) }

        val outcome = engine(lyft).run()

        assertIs<Outcome.Reserved>(outcome)
        assertEquals(
            listOf(
                "swipe RIGHT", "click SEARCH_AREA",
                "swipe LEFT", "click SEARCH_AREA", "click RIDE_CARD", "click BTN_RESERVE", "click BTN_CONFIRM",
            ),
            lyft.actions,
        )
    }

    @Test
    fun opensListedRideBeforeTappingSearch() = runTest {
        val lyft = FakeLyft(this).apply { cardVisible = true; rides = RidesState.AVAILABLE }

        assertIs<Outcome.Reserved>(engine(lyft).run())

        assertEquals(listOf("swipe RIGHT", "click RIDE_CARD", "click BTN_RESERVE", "click BTN_CONFIRM"), lyft.actions)
    }

    @Test
    fun retriesSwallowedTapsUntilNextScreenConfirms() = runTest {
        val lyft = FakeLyft(this).apply {
            searchResults += true
            swallowSearchTaps = 1
            swallowCardTaps = 1
            swallowReserveTaps = 2
            swallowConfirmTaps = 1
        }

        assertIs<Outcome.Reserved>(engine(lyft).run())

        assertEquals(
            listOf(
                "click SEARCH_AREA", "click SEARCH_AREA",
                "click RIDE_CARD", "click RIDE_CARD",
                "click BTN_RESERVE", "click BTN_RESERVE", "click BTN_RESERVE",
                "click BTN_CONFIRM", "click BTN_CONFIRM",
            ),
            lyft.clicks(),
        )
    }

    @Test
    fun lostRideIsLeftAndScanningContinues() = runTest {
        val lyft = FakeLyft(this).apply {
            searchResults += listOf(true, true)
            confirmOutcomes += listOf("lost", "ok")
        }

        assertIs<Outcome.Reserved>(engine(lyft).run())

        val firstConfirm = lyft.actions.indexOf("click BTN_CONFIRM")
        assertEquals(listOf("back", "back", "swipe LEFT"), lyft.actions.subList(firstConfirm + 1, firstConfirm + 4))
        assertEquals(2, lyft.actions.count { it == "click BTN_CONFIRM" })
    }

    @Test
    fun unknownDialogAfterConfirmStopsInsteadOfReservingAgain() = runTest {
        val lyft = FakeLyft(this).apply {
            searchResults += listOf(true, true)
            confirmOutcomes += "foreign"
        }

        val outcome = engine(lyft).run()

        val review = assertIs<Outcome.NeedsReview>(outcome)
        assertEquals(listOf("Something new", "OK"), review.texts)
        assertEquals("click BTN_CONFIRM", lyft.actions.last(), "nothing may happen after the unknown dialog")
    }

    @Test
    fun finishesReservationLeftOpenWithoutSwiping() = runTest {
        val lyft = FakeLyft(this).apply { screen = FakeLyft.Screen.POPUP }

        assertIs<Outcome.Reserved>(engine(lyft).run())

        assertEquals(listOf("click BTN_CONFIRM"), lyft.actions)
    }

    @Test
    fun continuesFromDetailScreenWithoutSwiping() = runTest {
        val lyft = FakeLyft(this).apply { screen = FakeLyft.Screen.DETAIL }

        assertIs<Outcome.Reserved>(engine(lyft).run())

        assertEquals(listOf("click BTN_RESERVE", "click BTN_CONFIRM"), lyft.actions)
    }

    @Test
    fun leavesDeadRideFoundAtStart() = runTest {
        val lyft = FakeLyft(this).apply {
            screen = FakeLyft.Screen.UNAVAILABLE
            searchResults += true
        }

        assertIs<Outcome.Reserved>(engine(lyft).run())

        assertEquals(listOf("back", "back", "swipe RIGHT"), lyft.actions.take(3))
    }

    @Test
    fun waitsWhileLyftIsNotOnScreen() = runTest {
        val lyft = FakeLyft(this).apply {
            screen = FakeLyft.Screen.OTHER_APP
            searchResults += true
            later(5_000) { screen = FakeLyft.Screen.MAP }
        }

        val run = async { engine(lyft).run() }
        testScheduler.advanceTimeBy(4_999)
        assertTrue(lyft.actions.isEmpty(), "must not touch the phone while another app is in front")

        assertIs<Outcome.Reserved>(run.await())
        assertEquals("swipe RIGHT", lyft.actions.first())
    }

    @Test
    fun keepsAlternatingSwipesWhenThereAreNoRides() = runTest {
        val lyft = FakeLyft(this)

        val result = withTimeoutOrNull(20_000) { engine(lyft).run() }

        assertNull(result, "engine runs until cancelled")
        val swipes = lyft.actions.filter { it.startsWith("swipe") }
        assertTrue(swipes.size >= 6, "expected several cycles, got $swipes")
        swipes.zipWithNext().forEach { (a, b) -> assertTrue(a != b, "directions must alternate: $swipes") }
        assertTrue(lyft.actions.none { it.contains("RIDE_CARD") || it.contains("BTN_") })
    }

    @Test
    fun testModeStopsOnDetailScreenWithoutTappingReserve() = runTest {
        val lyft = FakeLyft(this).apply { searchResults += listOf(false, true) }

        val outcome = engine(lyft, Config(stopBeforeReserve = true)).run()

        assertIs<Outcome.StoppedBeforeReserve>(outcome)
        assertEquals(
            listOf("swipe RIGHT", "click SEARCH_AREA", "swipe LEFT", "click SEARCH_AREA", "click RIDE_CARD"),
            lyft.actions,
        )
        assertEquals(FakeLyft.Screen.DETAIL, lyft.screen, "stops on the detail screen")
    }

    @Test
    fun testModeNeverTapsReserveOrConfirmLeftOpen() = runTest {
        for (start in listOf(FakeLyft.Screen.DETAIL, FakeLyft.Screen.POPUP)) {
            val lyft = FakeLyft(this).apply { screen = start }

            val outcome = engine(lyft, Config(stopBeforeReserve = true)).run()

            assertIs<Outcome.StoppedBeforeReserve>(outcome, "start on $start")
            assertTrue(lyft.actions.isEmpty(), "start on $start: no tap at all, got ${lyft.actions}")
        }
    }

    @Test
    fun testModeStillLeavesDeadRide() = runTest {
        val lyft = FakeLyft(this).apply { screen = FakeLyft.Screen.UNAVAILABLE; searchResults += true }

        assertIs<Outcome.StoppedBeforeReserve>(engine(lyft, Config(stopBeforeReserve = true)).run())

        assertTrue(lyft.actions.none { it.startsWith("click BTN_") })
    }

    @Test
    fun logsWindowListWhenLyftIsNotOnScreen() = runTest {
        val lyft = FakeLyft(this).apply {
            screen = FakeLyft.Screen.OTHER_APP
            later(12_000) { screen = FakeLyft.Screen.MAP }
            searchResults += true
        }

        engine(lyft, Config(stopBeforeReserve = true)).run()

        assertTrue(logs.any { it.contains("windows: fake-windows(screen=OTHER_APP)") && it.contains("tạm dừng") })
        assertTrue(logs.any { it.contains("vẫn chờ Lyft") }, "window list is logged again while waiting")
    }

    @Test
    fun ridePollingIsEventDrivenNotFixedSleep() = runTest {
        val lyft = FakeLyft(this).apply { searchResults += true; apiDelay = 120 }

        engine(lyft).run()

        // The card appears 120 ms after the Search tap; with 50 ms polling the
        // engine must tap it well before the 1000 ms results timeout.
        val line = logs.first { it.contains("ride xuất hiện sau") }
        val ms = Regex("sau (\\d+) ms").find(line)!!.groupValues[1].toLong()
        assertTrue(ms in 120..170, "ride noticed after $ms ms: $line")
    }
}

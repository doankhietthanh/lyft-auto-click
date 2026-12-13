package io.github.doankhietthanh.autoclick.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope

/**
 * Simulated Lyft "Scheduled Rides" screen on virtual time. Reactions are
 * scheduled with the delays below and applied when the engine next reads the
 * screen, like a real UI that renders a little after each tap.
 *
 * A tap on something that is not on screen fails the test: the engine must
 * only ever act on what the current snapshot shows.
 */
class FakeLyft(private val scope: TestScope) : Device {
    enum class Screen { MAP, DETAIL, POPUP, UNAVAILABLE, FOREIGN, SUCCESS, OTHER_APP }

    var screen = Screen.MAP
    var searchVisible = true
    var cardVisible = false
    var rides = RidesState.NONE

    /** Per accepted Search tap: does the API return a ride? Default: no. */
    val searchResults = ArrayDeque<Boolean>()

    /** Per Confirm tap: "ok", "lost" or "foreign". Default: "ok". */
    val confirmOutcomes = ArrayDeque<String>()
    var swallowSearchTaps = 0
    var swallowCardTaps = 0
    var swallowReserveTaps = 0
    var swallowConfirmTaps = 0

    var searchAppearDelay = 150L
    var apiDelay = 300L
    var openDelay = 200L
    var popupDelay = 150L
    var vanishDelay = 100L
    var outcomeDelay = 100L

    /** Everything the engine did, e.g. "swipe RIGHT", "click SEARCH_AREA", "back". */
    val actions = mutableListOf<String>()

    private val now get() = scope.testScheduler.currentTime
    private val pending = mutableListOf<Pair<Long, () -> Unit>>()

    fun later(ms: Long, change: () -> Unit) {
        pending += (now + ms) to change
    }

    private fun applyDue() {
        while (true) {
            val due = pending.filter { it.first <= now }.minByOrNull { it.first } ?: return
            pending.remove(due)
            due.second()
        }
    }

    override fun snapshot(): Snapshot {
        applyDue()
        return when (screen) {
            Screen.MAP -> Snapshot(
                lyftVisible = true,
                searchArea = if (searchVisible) Tap("SEARCH_AREA") else null,
                rideCard = if (cardVisible) Tap("RIDE_CARD") else null,
                rides = rides,
            )
            Screen.DETAIL -> Snapshot(lyftVisible = true, reserveButton = Tap("BTN_RESERVE"))
            Screen.POPUP -> Snapshot(lyftVisible = true, confirmPopup = true, confirmButton = Tap("BTN_CONFIRM"))
            Screen.UNAVAILABLE -> Snapshot(lyftVisible = true, rideUnavailable = true)
            Screen.FOREIGN -> Snapshot(lyftVisible = true, foreignDialog = listOf("Something new", "OK"))
            Screen.SUCCESS -> Snapshot(lyftVisible = true, rides = rides)
            Screen.OTHER_APP -> Snapshot.NOT_VISIBLE
        }
    }

    override suspend fun awaitChange(timeoutMs: Long) {
        val next = pending.minOfOrNull { it.first }
        val wait = if (next == null) timeoutMs else minOf(timeoutMs, maxOf(1, next - now))
        delay(wait)
    }

    override suspend fun click(tap: Tap): Boolean {
        actions += "click ${tap.what}"
        val visible = snapshot()
        when (tap.what) {
            "SEARCH_AREA" -> {
                check(visible.searchArea != null) { "tapped Search this area while it is not on screen" }
                if (swallowSearchTaps > 0) {
                    swallowSearchTaps--
                } else {
                    searchVisible = false
                    val hit = searchResults.removeFirstOrNull() ?: false
                    later(apiDelay) {
                        if (hit) {
                            cardVisible = true
                            rides = RidesState.AVAILABLE
                        } else {
                            rides = RidesState.NONE
                        }
                    }
                }
            }
            "RIDE_CARD" -> {
                check(visible.rideCard != null) { "tapped a ride card that is not on screen" }
                if (swallowCardTaps > 0) swallowCardTaps-- else later(openDelay) { screen = Screen.DETAIL }
            }
            "BTN_RESERVE" -> {
                check(visible.reserveButton != null) { "tapped Reserve while not on the detail screen" }
                if (swallowReserveTaps > 0) swallowReserveTaps-- else later(popupDelay) { screen = Screen.POPUP }
            }
            "BTN_CONFIRM" -> {
                check(visible.confirmPopup && visible.confirmButton != null) { "tapped Confirm without the popup" }
                if (swallowConfirmTaps > 0) {
                    swallowConfirmTaps--
                } else {
                    when (confirmOutcomes.removeFirstOrNull() ?: "ok") {
                        "ok" -> later(vanishDelay) { screen = Screen.SUCCESS }
                        "lost" -> later(vanishDelay) { screen = Screen.DETAIL; later(outcomeDelay) { screen = Screen.UNAVAILABLE } }
                        "foreign" -> later(vanishDelay) { screen = Screen.DETAIL; later(outcomeDelay) { screen = Screen.FOREIGN } }
                    }
                }
            }
            else -> error("unknown tap ${tap.what}")
        }
        return true
    }

    override suspend fun swipe(direction: Direction): Boolean {
        check(snapshot().lyftVisible) { "swiped while Lyft is not on screen" }
        actions += "swipe $direction"
        delay(120)
        searchVisible = false
        later(searchAppearDelay) { searchVisible = true }
        return true
    }

    override fun describe(): String = "fake-windows(screen=$screen)"

    override suspend fun back() {
        actions += "back"
        screen = when (screen) {
            Screen.UNAVAILABLE -> Screen.DETAIL
            Screen.DETAIL, Screen.FOREIGN, Screen.POPUP -> {
                cardVisible = false // the dead ride left the list
                Screen.MAP
            }
            else -> screen
        }
    }
}

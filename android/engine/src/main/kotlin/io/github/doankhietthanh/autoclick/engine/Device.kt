package io.github.doankhietthanh.autoclick.engine

enum class Direction {
    LEFT, RIGHT;

    fun opposite(): Direction = if (this == LEFT) RIGHT else LEFT
}

/**
 * What the engine needs from the phone. On Android this is backed by the
 * AccessibilityService; in tests by a simulated Lyft screen.
 */
interface Device {
    /** Read the screen now. */
    fun snapshot(): Snapshot

    /**
     * Suspend until the UI may have changed (an accessibility event arrived)
     * or [timeoutMs] elapsed, whichever is first.
     */
    suspend fun awaitChange(timeoutMs: Long)

    /** Tap [tap]. Returns false when the platform refused the action. */
    suspend fun click(tap: Tap): Boolean

    /** Swipe the map; returns after the gesture finished. */
    suspend fun swipe(direction: Direction): Boolean

    suspend fun back()

    /** Human-readable list of on-screen windows, for the log when the engine is confused. */
    fun describe(): String = ""
}

fun interface Logger {
    fun log(message: String)
}

/** Timings in milliseconds. Defaults follow main.txt, see the plan doc §8. */
data class Config(
    /** After a swipe: wait for "Search this area" (or a ride card) to show. */
    val searchAppearTimeoutMs: Long = 1200,
    /** After tapping Search: the button must disappear, otherwise tap again. */
    val searchAcceptTimeoutMs: Long = 400,
    val searchAttempts: Int = 2,
    /** After the Search tap was accepted: wait for a ride card. */
    val resultsTimeoutMs: Long = 1000,
    /** After tapping a ride card: wait for the detail screen. */
    val openRideTimeoutMs: Long = 800,
    val openRideAttempts: Int = 2,
    /** After tapping Reserve: wait for the confirm popup. */
    val popupOpenTimeoutMs: Long = 600,
    val reserveAttempts: Int = 4,
    /** After tapping Confirm: wait for the popup to close. */
    val popupVanishTimeoutMs: Long = 800,
    /** After the popup closed: watch for "no longer available" or an unknown dialog. */
    val outcomeWindowMs: Long = 500,
    val backSettleTimeoutMs: Long = 600,
    /** Longest wait without an accessibility event before reading the screen again. */
    val pollIntervalMs: Long = 50,
    /** Re-check interval while Lyft is not on screen. */
    val lyftWaitPollMs: Long = 1000,
    /** While Lyft is not on screen, log the window list every this many checks. */
    val describeEveryPolls: Int = 10,
    /**
     * Test mode: stop on the ride detail screen right before tapping Reserve.
     * Neither Reserve nor Confirm is ever tapped, so no ride can be booked.
     */
    val stopBeforeReserve: Boolean = false,
)

sealed class Outcome {
    /** Confirm popup closed and Lyft did not report the ride as gone. */
    data class Reserved(val elapsedMs: Long) : Outcome()

    /** An unknown dialog appeared; the engine stopped so a human can look. */
    data class NeedsReview(val reason: String, val texts: List<String>) : Outcome()

    /** Test mode ([Config.stopBeforeReserve]) reached the point where it would tap Reserve/Confirm. */
    data class StoppedBeforeReserve(val reason: String, val elapsedMs: Long) : Outcome()
}

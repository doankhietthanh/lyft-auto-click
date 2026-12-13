package io.github.doankhietthanh.autoclick.engine

/** Something the engine can tap. [node] is null in engine tests that fake the screen. */
class Tap(val what: String, val node: UiNode? = null) {
    override fun toString(): String = what
}

enum class RidesState {
    /** Panel title not found (panel collapsed, other screen). */
    UNKNOWN,

    /** "0 rides available". */
    NONE,

    /** "Available rides" or "N rides available" with N > 0. */
    AVAILABLE,
}

/**
 * What the engine needs to know about the Lyft screen at one instant.
 * Built by [SnapshotParser] from the accessibility windows.
 */
data class Snapshot(
    /** Lyft is the top app window; when false the engine must not tap anything. */
    val lyftVisible: Boolean,
    val searchArea: Tap? = null,
    val rides: RidesState = RidesState.UNKNOWN,
    val rideCard: Tap? = null,
    /** "Reserve" on the ride detail screen; null while any dialog covers it. */
    val reserveButton: Tap? = null,
    /** The "Reserve this ride?" dialog is open. */
    val confirmPopup: Boolean = false,
    /** "Reserve" inside the confirm dialog. */
    val confirmButton: Tap? = null,
    /** "This ride is no longer available" is on screen. */
    val rideUnavailable: Boolean = false,
    /** Texts of a Lyft dialog the engine does not know; null when there is none. */
    val foreignDialog: List<String>? = null,
) {
    companion object {
        val NOT_VISIBLE = Snapshot(lyftVisible = false)
    }
}

/**
 * Turns accessibility windows into a [Snapshot] using the selectors chosen in
 * Phase 0 (docs/android-app/2026-12-10-android-app-plan.md §8).
 *
 * Lyft is Jetpack Compose with test tags exposed as resource ids, so ids are
 * preferred and visible English text is used only where no id exists.
 */
class SnapshotParser(private val lyftPackage: String = LYFT_PACKAGE) {

    fun parse(windows: List<UiWindow>): Snapshot {
        val apps = windows.filter { it.kind == WindowKind.APP }
        val top = apps.maxByOrNull { it.layer } ?: return Snapshot.NOT_VISIBLE
        if (top.packageName != lyftPackage) return Snapshot.NOT_VISIBLE

        val lyft = apps.filter { it.packageName == lyftPackage && it.root != null }.sortedBy { it.layer }
        val main = lyft.firstOrNull()?.root ?: return Snapshot.NOT_VISIBLE
        val dialogs = lyft.drop(1).mapNotNull { it.root }

        val confirmDialog = dialogs.lastOrNull { d -> d.walk().any { POPUP_TITLE.containsMatchIn(it.label.orEmpty()) } }
        val unavailable = (dialogs + main).any { root -> root.walk().any { UNAVAILABLE.containsMatchIn(it.label.orEmpty()) } }
        val foreign = dialogs
            .filter { it !== confirmDialog }
            .filterNot { root -> root.walk().any { UNAVAILABLE.containsMatchIn(it.label.orEmpty()) } }
            .lastOrNull()
            ?.let { root -> root.walk().mapNotNull { it.label }.toList() }

        // Anything covering the main window makes its buttons untouchable.
        val covered = dialogs.isNotEmpty()

        return Snapshot(
            lyftVisible = true,
            searchArea = if (covered) null else findSearchArea(main),
            rides = ridesState(main),
            rideCard = if (covered) null else findRideCard(main),
            reserveButton = if (covered) null else findReserveButton(main),
            confirmPopup = confirmDialog != null,
            confirmButton = confirmDialog?.let(::findConfirmButton),
            rideUnavailable = unavailable,
            foreignDialog = foreign,
        )
    }

    private fun findSearchArea(main: UiNode): Tap? =
        main.walk()
            .firstOrNull { it.label.equals("Search this area", ignoreCase = true) }
            ?.clickTarget(maxUp = 2)
            ?.let { Tap("SEARCH_AREA", it) }

    private fun ridesState(main: UiNode): RidesState {
        for (node in main.walk()) {
            val label = node.label?.trim() ?: continue
            if (label.equals("Available rides", ignoreCase = true)) return RidesState.AVAILABLE
            val m = RIDES_COUNT.matchEntire(label) ?: continue
            return if (m.groupValues[1].toInt() == 0) RidesState.NONE else RidesState.AVAILABLE
        }
        return RidesState.UNKNOWN
    }

    /**
     * A ride card is the clickable container of a `lyft_text` price node. On the
     * ride detail screen the same price node exists but nothing above it is
     * clickable, so it is not reported as a card.
     */
    private fun findRideCard(main: UiNode): Tap? {
        if (findReserveButton(main) != null) return null
        return main.walk()
            .filter { it.hasId("lyft_text") || PRICE.containsMatchIn(it.text.orEmpty()) }
            .mapNotNull { it.clickTarget(maxUp = 3) }
            .firstOrNull { card -> card.walk().any { it.hasId("ride_info") } || card.walk().any { PRICE.containsMatchIn(it.text.orEmpty()) } }
            ?.let { Tap("RIDE_CARD", it) }
    }

    private fun findReserveButton(main: UiNode): Tap? =
        main.walk()
            .firstOrNull { node -> node.hasId("primary_button") && node.walk().any { it.label.equals("Reserve", ignoreCase = true) } }
            ?.clickTarget(maxUp = 0)
            ?.let { Tap("BTN_RESERVE", it) }

    private fun findConfirmButton(dialog: UiNode): Tap? =
        dialog.walk()
            .firstOrNull { it.text?.trim().equals("Reserve", ignoreCase = true) }
            ?.clickTarget(maxUp = 2)
            ?.let { Tap("BTN_CONFIRM", it) }

    companion object {
        const val LYFT_PACKAGE = "com.lyft.android.driver"
        private val POPUP_TITLE = Regex("reserve\\s+this\\s+ride", RegexOption.IGNORE_CASE)
        private val UNAVAILABLE = Regex("no\\s+longer\\s+available", RegexOption.IGNORE_CASE)
        private val RIDES_COUNT = Regex("(\\d+)\\s+rides?\\s+available", RegexOption.IGNORE_CASE)
        private val PRICE = Regex("^\\s*\\$\\s?\\d")
    }
}

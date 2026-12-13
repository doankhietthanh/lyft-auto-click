package io.github.doankhietthanh.autoclick.engine

import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

/** Parser against the sanitized Phase 0 dumps (Samsung SM-S948U, Android 17). */
class SnapshotParserTest {
    private val parser = SnapshotParser()
    private val lyft = SnapshotParser.LYFT_PACKAGE

    private fun app(fixture: String, layer: Int, pkg: String = lyft) =
        UiWindow(WindowKind.APP, pkg, layer, loadFixture(fixture))

    private fun systemBars() = UiWindow(WindowKind.SYSTEM, "com.android.systemui", 30, UiNode())
    private fun ownOverlay() = UiWindow(WindowKind.OVERLAY, "io.github.doankhietthanh.autoclick", 40, UiNode(text = "Start"))

    @Test
    fun mapSearch_hasSearchAreaAndNoRides() {
        val s = parser.parse(listOf(app("map_search", 1), systemBars(), ownOverlay()))
        assertTrue(s.lyftVisible)
        val search = assertNotNull(s.searchArea).node!!
        assertTrue(search.isClickable)
        assertTrue(search.bounds.contains(Bounds(325, 1620, 755, 1733)), "clickable frame around the label")
        assertEquals(RidesState.NONE, s.rides)
        assertNull(s.rideCard)
        assertNull(s.reserveButton)
        assertFalse(s.confirmPopup)
        assertNull(s.foreignDialog)
    }

    @Test
    fun rideList_hasClickableRideCard() {
        val s = parser.parse(listOf(app("ride_list", 1)))
        val card = assertNotNull(s.rideCard).node!!
        assertTrue(card.isClickable)
        assertTrue(card.walk().any { it.hasId("ride_info") }, "card must be the container holding ride_info")
        assertTrue(card.bounds.contains(Bounds(91, 1385, 324, 1496)), "card must contain the price")
        assertEquals(RidesState.AVAILABLE, s.rides)
        assertNotNull(s.searchArea)
        assertNull(s.reserveButton)
    }

    @Test
    fun rideDetail_hasReserveButtonAndNoCard() {
        val s = parser.parse(listOf(app("ride_detail", 1)))
        val reserve = assertNotNull(s.reserveButton).node!!
        assertTrue(reserve.hasId("primary_button"))
        assertTrue(reserve.bounds.contains(Bounds(413, 2026, 667, 2113)), "must hold the Reserve label")
        assertNull(s.rideCard, "price on the detail screen is not a card")
        assertNull(s.searchArea)
        assertFalse(s.confirmPopup)
    }

    @Test
    fun confirmPopup_isDialogOverDetail() {
        val s = parser.parse(listOf(app("ride_detail", 1), app("confirm_popup", 2), systemBars()))
        assertTrue(s.confirmPopup)
        val confirm = assertNotNull(s.confirmButton).node!!
        assertTrue(confirm.isClickable)
        assertTrue(confirm.bounds.contains(Bounds(445, 1901, 636, 1968)), "must be the Reserve button, not View policy / Dismiss")
        assertNull(s.reserveButton, "detail button is covered by the dialog")
        assertNull(s.foreignDialog)
        assertFalse(s.rideUnavailable)
    }

    @Test
    fun unavailableDialog_isRecognisedNotForeign() {
        val dialog = UiNode(children = listOf(UiNode(text = "This ride is no longer available"), clickable("OK")))
        val s = parser.parse(listOf(app("ride_detail", 1), UiWindow(WindowKind.APP, lyft, 2, dialog)))
        assertTrue(s.rideUnavailable)
        assertNull(s.foreignDialog)
        assertNull(s.reserveButton)
    }

    @Test
    fun unknownDialog_isReportedWithItsTexts() {
        val dialog = UiNode(children = listOf(UiNode(text = "You're all set"), clickable("Done")))
        val s = parser.parse(listOf(app("ride_detail", 1), UiWindow(WindowKind.APP, lyft, 2, dialog)))
        assertEquals(listOf("You're all set", "Done"), s.foreignDialog)
        assertFalse(s.confirmPopup)
        assertNull(s.reserveButton)
    }

    @Test
    fun otherAppOnTop_isNotVisible() {
        val other = UiWindow(WindowKind.APP, "com.android.settings", 5, UiNode(text = "Settings"))
        val s = parser.parse(listOf(app("ride_detail", 1), other))
        assertFalse(s.lyftVisible)
        assertNull(s.reserveButton)
    }

    @Test
    fun ownOverlayAboveLyft_doesNotHideLyft() {
        val s = parser.parse(listOf(app("ride_list", 1), ownOverlay()))
        assertTrue(s.lyftVisible)
        assertNotNull(s.rideCard)
    }

    @Test
    fun noWindows_isNotVisible() {
        assertFalse(parser.parse(emptyList()).lyftVisible)
    }

    private fun clickable(text: String) =
        UiNode(isClickable = true, children = listOf(UiNode(text = text)))

    companion object {
        /** Load a `uiautomator dump` fixture into a [UiNode] tree. */
        fun loadFixture(name: String): UiNode {
            val stream = SnapshotParserTest::class.java.getResourceAsStream("/phase0/$name.xml")
                ?: error("missing fixture $name")
            val doc = stream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
            val root = doc.documentElement // <hierarchy>
            val nodes = root.childNodes.elements().map(::toNode)
            return if (nodes.size == 1) nodes[0] else UiNode(children = nodes)
        }

        private fun toNode(e: Element): UiNode = UiNode(
            text = e.getAttribute("text").ifEmpty { null },
            contentDescription = e.getAttribute("content-desc").ifEmpty { null },
            viewId = e.getAttribute("resource-id").ifEmpty { null },
            className = e.getAttribute("class").ifEmpty { null },
            isClickable = e.getAttribute("clickable") == "true",
            isEnabled = e.getAttribute("enabled") != "false",
            bounds = parseBounds(e.getAttribute("bounds")),
            children = e.childNodes.elements().map(::toNode),
        )

        private fun org.w3c.dom.NodeList.elements(): List<Element> =
            (0 until length).map(::item).filterIsInstance<Element>().filter { it.tagName == "node" }

        private fun parseBounds(raw: String): Bounds {
            val n = Regex("-?\\d+").findAll(raw).map { it.value.toInt() }.toList()
            return if (n.size == 4) Bounds(n[0], n[1], n[2], n[3]) else Bounds(0, 0, 0, 0)
        }
    }
}

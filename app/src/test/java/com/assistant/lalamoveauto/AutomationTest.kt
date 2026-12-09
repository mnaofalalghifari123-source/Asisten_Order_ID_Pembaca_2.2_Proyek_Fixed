package com.assistant.lalamoveauto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationTest {
    private val display = Box(0, 0, 1000, 2000)
    private val track = Box(60, 1680, 940, 1800)
    private val options = Options(minimumFare = 40000, fleet = "Motor")
    private fun text(value: String, id: String = "", bounds: Box = display) =
        VisibleBlock(fields = listOf(Field(id, value)), viewId = id, bounds = bounds)
    private fun order(id: String, fare: String = "Rp40.000", fleet: String = "Motor") =
        VisibleBlock(children = listOf(text("Ambil Sekarang (~2 km)"), text("Prioritas"),
            text("ID Order: $id"), text(fare, "order_price"), text(fleet, "vehicle_type")),
            item = true, interactive = true, bounds = display)
    private fun cards(vararg items: VisibleBlock) = ScreenOrderCheck.inspect(
        VisibleBlock(children = items.toList(), list = true, bounds = display), options).cards

    @Test fun pricesUseRupiahAndExcludeBonuses() {
        assertEquals(40000L, OrderRules.rupiah("Rp 40.000,00"))
        assertEquals(40000L, OrderRules.rupiah("IDR 40000"))
        assertNull(OrderRules.rupiah("Rp1,5"))
        assertNull(OrderRules.rupiah("Rp40.000–60.000"))
        assertNull(OrderRules.fare(listOf(Field("bonus_price", "Rp99.000"))))
        assertNull(OrderRules.fare(listOf(Field("", "Bonus"), Field("", "Rp99.000"))))
        assertNull(OrderRules.fare(listOf(Field("price", "Rp30.000"), Field("price", "Rp80.000"))))
        assertEquals(30000L, OrderRules.fare(listOf(Field("order_price", "Rp30.000"), Field("bonus", "Rp90.000"))))
    }

    @Test fun filtersArePerCardAndMissingValuesDoNotPass() {
        val rows = cards(order("A100", "Rp39.999"), order("A101", fleet = "Van"), order("A102"),
            order("A103", "Belum tersedia"), order("A104", fleet = ""))
        assertEquals(listOf(ReadingVerdict.FARE, ReadingVerdict.FLEET, ReadingVerdict.MATCH,
            ReadingVerdict.NO_FARE, ReadingVerdict.NO_FLEET), rows.map { it.verdict })
        assertEquals("a102", OrderCycle().next(rows, 0)!!.identity.id)
    }

    @Test fun openDetailSettleDispatchAndSuppressRepeatedOrder() {
        val card = cards(order("JOB123")).single()
        val cycle = OrderCycle()
        cycle.opened(card, options, 0, 500, true)
        assertNull(cycle.next(listOf(card), 0))
        assertFalse(cycle.detailReady(card.identity, 200))
        assertFalse(cycle.detailReady(card.identity, 699))
        assertTrue(cycle.detailReady(card.identity, 700))
        cycle.gesture(700, true)
        cycle.tick(4699, options)
        assertTrue(cycle.stage is OrderCycle.Stage.Cooldown)
        cycle.tick(4700, options)
        assertEquals(OrderCycle.Stage.Scan, cycle.stage)
        assertNull(cycle.next(listOf(card), 31000))
        assertNotNull(cycle.next(cards(order("JOB124")), 31000))
    }

    @Test fun wrongOrderTimeoutAndFilterEditsInvalidatePendingSwipe() {
        val card = cards(order("JOB123")).single()
        val cycle = OrderCycle()
        cycle.opened(card, options, 0, 350, true)
        val other = cards(order("JOB999")).single()
        assertFalse(cycle.detailReady(other.identity, 500))
        assertFalse(cycle.detailReady(other.identity, 1000))
        cycle.tick(5000, options)
        assertEquals(OrderCycle.Stage.Scan, cycle.stage)
        cycle.opened(card, options, 6000, 350, true)
        cycle.tick(6100, options.copy(minimumFare = 80000))
        assertEquals(OrderCycle.Stage.Scan, cycle.stage)
        assertFalse(cycle.detailReady(card.identity, 6800))
    }

    @Test fun newDetailMustSettleAgainAfterScreenChanges() {
        val card = cards(order("ABC123")).single()
        val cycle = OrderCycle()
        cycle.opened(card, options, 0, 350, true)
        assertFalse(cycle.detailReady(card.identity, 150))
        cycle.lostDetail()
        assertFalse(cycle.detailReady(card.identity, 700))
        assertTrue(cycle.detailReady(card.identity, 1050))
    }

    @Test fun duplicateFaresNeedAnotherIdentifier() {
        val card = cards(order("ABC123")).single()
        val cycle = OrderCycle()
        cycle.opened(card, options, 0, 350, false)
        val fareOnly = OrderIdentity.from(text("Rp40.000"))
        assertFalse(cycle.detailReady(fareOnly, 0))
        assertFalse(cycle.detailReady(fareOnly, 500))
    }

    @Test fun labelInsideTrackUsesTrackAndRespectsDisabledControl() {
        for (label in listOf("Geser", "Geser untuk mengambil order", "Ambil Order", "Ambil", "Terima")) {
            val caption = text(label, bounds = Box(410, 1700, 590, 1780))
            fun screen(enabled: Boolean) = VisibleBlock(bounds = display, children = listOf(
                text("Detail pesanan"), VisibleBlock(bounds = track, interactive = true, enabled = enabled,
                    children = listOf(caption))))
            val control = SwipeControl.find(screen(true))
            assertEquals(track, control.bar)
            assertTrue(control.lane(display, display, true)!!.inside(track))
            assertNull(SwipeControl.find(screen(false)).lane(display, display, true))
        }
    }

    @Test fun listAndUnknownScreenCannotTriggerCoordinateFallback() {
        val hidden = SwipeControl(false, null)
        val lane = hidden.lane(display, display, true)!!
        assertEquals(150f, lane.from, 0.001f)
        assertEquals(880f, lane.to, 0.001f)
        assertEquals(1800f, lane.y, 0.001f)
        assertNull(hidden.lane(display, display, false))
        assertNull(hidden.lane(display, Box(0, 0, 1000, 1280), true))
        val ambiguous = VisibleBlock(children = listOf(order("A200"), text("Ambil")), list = true, bounds = display)
        assertFalse(ScreenOrderCheck.inspect(ambiguous, options).detail)
    }

    @Test fun sharedPickupDoesNotOverrideChangedDestination() {
        fun address(to: String) = OrderIdentity.from(VisibleBlock(children = listOf(
            text("Pickup: Jl. Merdeka"), text("Tujuan: $to"), text("Rp40.000"))))
        assertFalse(address("Bandung").agreesWith(address("Cimahi")))
        assertTrue(address("Bandung").agreesWith(address("Bandung")))
    }

    @Test fun singleListCardWithActionAndDetailLabelRemainsAList() {
        val page = VisibleBlock(bounds = display, list = true, children = listOf(
            order("ONE123"), text("Detail pesanan"), text("Terima")))
        assertFalse(ScreenOrderCheck.inspect(page, options).detail)
    }

    @Test fun manualAndAutomaticFiltersAgreeOnFareAndFleet() {
        assertEquals(CheckResult.FARE, ManualCheck.evaluate(options, true, OrderMode.PRIORITAS_ONLY,
            "2", "", "39500", "Motor"))
        assertEquals(CheckResult.MATCH, ManualCheck.evaluate(options, true, OrderMode.PRIORITAS_ONLY,
            "2", "", "Rp40.000", "motor"))
        assertTrue(ScreenOrderCheck.conflicts(order("ABC123", "Rp39.999"), options))
        assertTrue(ScreenOrderCheck.conflicts(order("ABC123", fleet = "Van"), options))
    }
}

package com.assistant.lalamoveauto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOrderCheckTest {
    private fun text(value: String, id: String = "") = VisibleBlock(fields = listOf(Field(id, value)))
    private fun row(vararg nodes: VisibleBlock, top: Int = 0) =
        VisibleBlock(children = nodes.toList(), item = true, top = top)
    private fun page(vararg rows: VisibleBlock) = VisibleBlock(children = rows.toList(), list = true)
    private fun check(page: VisibleBlock, policy: Options = Options()) = ScreenOrderCheck.read(page, policy)
    private val now = text("Ambil Sekarang")
    private val regular = text("Regular")
    private val prior = text("Prioritas")

    @Test fun avoidsMixingDistanceAndTypeAcrossCards() {
        val ui = page(row(now, prior, top = 50), row(text("(~2 km) Ambil Sekarang"), regular, top = 200))
        assertEquals(listOf(ReadingVerdict.NO_DISTANCE, ReadingVerdict.TYPE),
            check(ui, Options(mode = OrderMode.PRIORITAS_ONLY)).items)
    }
    @Test fun sortedReadUsesVisibleOrderAndChecksScheduledVeto() {
        val ui = page(row(text("(~2 km) Ambil Sekarang"), regular, top = 400),
            row(text("Ambil sekarang"), text("Besok 09:30"), prior, top = 100))
        val result = check(ui)
        assertEquals(listOf(ReadingVerdict.SCHEDULED, ReadingVerdict.MATCH), result.items)
        assertTrue(result.message().contains("urutan 2"))
    }
    @Test fun unlabeledContainerNeedsPlausibleBoundaries() {
        val ui = VisibleBlock(children = listOf(now, text("2 km"), regular))
        assertTrue(check(ui).items.isEmpty())
    }
    @Test fun readsListWithoutCardResourceId() {
        val card = VisibleBlock(children = listOf(text("(~1,5 km) Ambil Sekarang"), regular))
        assertEquals(listOf(ReadingVerdict.MATCH), check(page(card)).items)
    }
    @Test fun adjacentHeaderDistanceAndDeliveryDistanceAreSeparate() {
        val header = VisibleBlock(children = listOf(now, text("~ 3 km")))
        val ui = page(row(header, regular, text("Jarak antar 16 km")))
        assertEquals(listOf(ReadingVerdict.MATCH), check(ui).items)
    }
    @Test fun twoPickupHeadersInsideOneContainerAreAmbiguous() {
        assertEquals(listOf(ReadingVerdict.AMBIGUOUS),
            check(page(row(text("(~1 km) Ambil Sekarang"), regular, text("(~2 km) Ambil Sekarang"), prior))).items)
    }
    @Test fun directionalOnlyUsesIdentifiedDestinationAndItsOwnRadius() {
        val options = Options(directional = true, distanceKm = 1, directionKm = 4,
            mode = OrderMode.PRIORITAS_ONLY, destinations = listOf("Cimahi"))
        val header = text("(~4 km) Ambil Sekarang")
        val pickup = text("CIMAHI", "pickup_address")
        assertEquals(listOf(ReadingVerdict.NO_DESTINATION), check(page(row(header, regular, pickup)), options).items)
        val address = VisibleBlock(viewId = "dropoff_address", children = listOf(text("Cimahi Utara")))
        assertEquals(listOf(ReadingVerdict.MATCH), check(page(row(header, regular, address)), options).items)
    }
    @Test fun detailReadProvidesResultOnlyWhenEvidenceSuffices() {
        val view = VisibleBlock(children = listOf(text("Mulai Sekarang"), now, text("2 km dari lokasimu sekarang"), prior))
        assertTrue(check(view).detail)
        assertEquals(listOf(ReadingVerdict.MATCH), check(view).items)
        val incomplete = VisibleBlock(children = listOf(text("Detail pesanan"), now))
        assertEquals(listOf(ReadingVerdict.NO_TYPE), check(incomplete).items)
    }
    @Test fun scheduledAndUnknownBadgeNeverMatchDistanceOff() {
        val view = page(row(text("Hari ini 11:30"), prior), row(now, text("Pooling")))
        assertEquals(listOf(ReadingVerdict.SCHEDULED, ReadingVerdict.NO_TYPE),
            check(view, Options(distanceOn = false)).items)
    }
    @Test fun scheduledTextOutsideClickableHeaderStillVetoesWholeRow() {
        val header = VisibleBlock(children = listOf(text("(~2 km) Ambil Sekarang"), prior), interactive = true)
        val card = VisibleBlock(children = listOf(header, text("Besok 07:30")))
        assertEquals(listOf(ReadingVerdict.SCHEDULED), check(page(card)).items)
    }
    @Test fun displayOmitsPrivateFields() {
        val view = page(row(text("(~2 km) Ambil Sekarang"), prior, text("Jl. Mawar 176")))
        assertFalse(check(view).message().contains("Mawar"))
    }
}

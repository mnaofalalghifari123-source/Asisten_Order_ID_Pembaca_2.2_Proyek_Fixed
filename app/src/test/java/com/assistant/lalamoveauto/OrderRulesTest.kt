package com.assistant.lalamoveauto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderRulesTest {
    private fun fields(vararg labels: String) = labels.map { Field("", it) }
    private val searah = Options(mode = OrderMode.PRIORITAS_ONLY, distanceOn = false,
        distanceKm = 1, directional = true, directionKm = 4, destinations = listOf("Lembang"))

    @Test fun immediateIsExactIgnoringCaseWhitespaceAndOptionalDistance() {
        for (header in listOf("ambil sekarang", "  AMBIL   SEKARANG ", "(~2 km) Ambil Sekarang",
            "(~1,5 km) Ambil Sekarang", "Ambil Sekarang (~1.5 km)")) {
            assertTrue(header, OrderRules.immediate(header))
        }
        for (header in listOf("Jangan Ambil Sekarang", "Ambil Sekarang nanti", "Mulai Sekarang")) {
            assertFalse(header, OrderRules.immediate(header))
        }
    }

    @Test fun scheduleVetoesImmediateAndPriority() {
        for (schedule in listOf("Hari ini", "Besok", "09:30", "Pukul 6.00", "Terjadwal", "Ambil nanti",
            "Lusa", "Jadwal tertunda", "22/12/2026")) {
            assertTrue(schedule, OrderRules.hasSchedule(fields("Ambil Sekarang", "Prioritas", schedule)))
        }
    }

    @Test fun addressWithWeekdayIsNotSchedule() {
        assertFalse(OrderRules.hasSchedule(fields("Ambil Sekarang", "Jl. Pasar Minggu")))
        assertTrue(OrderRules.hasSchedule(fields("Ambil Sekarang", "Senin, 7 Desember")))
    }

    @Test fun priorityBadgeOverridesBaseRegularBadge() {
        val both = OrderRules.kind(fields("Regular", "Prioritas"))
        assertEquals(OrderMode.PRIORITAS_ONLY, both)
        assertFalse(OrderRules.permitsKind(Options(mode = OrderMode.REGULAR_ONLY), both))
        assertTrue(OrderRules.permitsKind(Options(), both))
    }

    @Test fun regularAndUnknownAreDistinct() {
        assertTrue(OrderRules.permitsKind(Options(mode = OrderMode.REGULAR_ONLY), OrderRules.kind(fields("regular"))))
        assertFalse(OrderRules.permitsKind(Options(), OrderRules.kind(fields("Pooling"))))
    }

    @Test fun pickupAcceptsCommaDotTildeAndParentheses() {
        for (v in listOf("(~1,5 km)", "(~1.5 km)", "~ 1.5 km")) {
            assertEquals(1.5f, OrderRules.pickup(fields("Ambil Sekarang"), listOf(v))!!, 0f)
        }
        assertEquals(3f, OrderRules.pickup(fields("~ 3 km Ambil Sekarang"), emptyList())!!, 0f)
    }

    @Test fun detailUsesDistanceFromCurrentLocation() {
        assertEquals(3f, OrderRules.pickup(fields("Ambil Sekarang", "3 km dari lokasimu sekarang", "22 km"),
            emptyList())!!, 0f)
    }

    @Test fun routeLengthCannotSubstituteForPickup() {
        assertNull(OrderRules.pickup(fields("Ambil Sekarang", "Jarak pengantaran 2 km"), emptyList()))
        assertNull(OrderRules.pickup(fields("Ambil Sekarang", "2 km"), emptyList()))
    }

    @Test fun contradictoryEvidenceIsRejected() {
        assertNull(OrderRules.pickup(fields("(~2 km) Ambil Sekarang", "3 km dari lokasimu"), emptyList()))
    }

    @Test fun allFiveInclusiveLimits() {
        for (max in 1..5) {
            val policy = Options(distanceKm = max)
            assertTrue(OrderRules.passesDistance(policy, max.toFloat()))
            assertFalse(OrderRules.passesDistance(policy, max + 0.01f))
            assertFalse(OrderRules.passesDistance(policy, null))
        }
    }

    @Test fun normalDistanceToggleOffSkipsMissingDistance() {
        assertTrue(OrderRules.passesDistance(Options(distanceOn = false), null))
    }

    @Test fun directionalPolicyOwnsDistanceAndKind() {
        for (max in 3..4) {
            val policy = searah.copy(directionKm = max)
            assertTrue(OrderRules.passesDistance(policy, max.toFloat()))
            assertFalse(OrderRules.passesDistance(policy, max + 0.01f))
            assertFalse(OrderRules.passesDistance(policy, null))
            assertTrue(OrderRules.permitsKind(policy, OrderMode.REGULAR_ONLY))
            assertTrue(OrderRules.permitsKind(policy, OrderMode.PRIORITAS_ONLY))
        }
    }

    @Test fun directionalMatchesOnlyIdentifiedDropoff() {
        val wrong = OrderRules.dropoffs(fields("Pickup: Lembang", "Tujuan: Andir"))
        assertFalse(OrderRules.passesDestination(searah, wrong))
        val right = OrderRules.dropoffs(listOf(Field("dropoff_address", "Jl. Grand Hotel, LEMBANG")))
        assertTrue(OrderRules.passesDestination(searah, right))
    }

    @Test fun directionalRequiresKeywordsAndReadableDestination() {
        assertFalse(OrderRules.passesDestination(searah, emptyList()))
        assertFalse(OrderRules.passesDestination(searah.copy(destinations = emptyList()), listOf("Lembang")))
        assertTrue(OrderRules.passesDestination(Options(), emptyList()))
    }
}

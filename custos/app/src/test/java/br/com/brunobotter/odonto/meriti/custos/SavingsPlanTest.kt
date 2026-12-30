package br.com.brunobotter.odonto.meriti.custos

import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate

class SavingsPlanTest {
    @Test fun calendarsAndExactTotals() {
        for (year in listOf(2027, 2028)) for (weekdays in listOf(true,false)) {
            val days = savingDays(LocalDate.of(year,1,1), LocalDate.of(year,12,31), weekdays)
            if (weekdays) assertTrue(days.all { it.dayOfWeek.value <= 5 })
            else assertEquals(if (year == 2028) 366 else 365, days.size)
            if (year == 2027 && weekdays) assertEquals(261, days.size)
            repeat(50) {
                val values = savingsPlan(days, 500000, 500, 4000)
                assertEquals(days.size, values.size)
                assertEquals(500000L, values.sum())
                assertTrue(values.all { it in 500L..4000L })
                val totals = days.zip(values).groupBy { it.first.month }.values.map { group -> group.sumOf { it.second } }
                assertTrue(totals.max() - totals.min() <= 1)
            }
        }
    }

    @Test fun partialMonths() {
        val days = savingDays(LocalDate.parse("2027-01-31"), LocalDate.parse("2027-02-28"), false)
        val values = savingsPlan(days, 12345, 100, 500)
        assertEquals(500L, values.first())
        assertEquals(12345L, values.sum())
        assertTrue(runCatching { savingsPlan(days, 200, 100, 500) }.isFailure)
        assertTrue(runCatching { savingsPlan(days, 20000, 100, 500) }.isFailure)
    }
}

package br.com.brunobotter.odonto.meriti.custos

import java.time.LocalDate
import java.time.YearMonth
import kotlin.random.Random

internal fun savingDays(start: LocalDate, end: LocalDate, weekdays: Boolean): List<LocalDate> {
    require(!end.isBefore(start) && end < start.plusYears(1)) { "Escolha um período de até um ano." }
    return generateSequence(start) { it.plusDays(1) }.takeWhile { it <= end }
        .filter { !weekdays || it.dayOfWeek.value <= 5 }.toList()
        .also { require(it.isNotEmpty()) { "Inclua pelo menos um dia de segunda a sexta." } }
}

// Equalize month totals subject to the capacity of each month's eligible days.
internal fun savingsPlan(days: List<LocalDate>, goal: Long, min: Long, max: Long): List<Long> {
    require(min in 1..max && max <= 1_000_000_000_000L && goal in 1..1_000_000_000_000L)
        { "Confira a meta e os limites." }
    require(goal in min * days.size..max * days.size) { "A meta não cabe nesses limites. Ajuste o mínimo ou o máximo." }
    val counts = days.groupingBy { YearMonth.from(it) }.eachCount().values.toList()
    fun allocation(n: Int, target: Long) = target.coerceIn(n * min, n * max)
    var low = 0L
    var high = goal
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (counts.sumOf { allocation(it, mid) } <= goal) low = mid else high = mid - 1
    }
    var extra = goal - counts.sumOf { allocation(it, low) }
    return counts.flatMap { count ->
        var left = allocation(count, low)
        if (extra > 0 && allocation(count, low + 1) > left) { left++; extra-- }
        (count - 1 downTo 0).map { remaining ->
            val from = maxOf(min, left - remaining * max)
            val to = minOf(max, left - remaining * min)
            val whole = (from + 99) / 100
            val amount = if (whole <= to / 100) Random.nextLong(whole, to / 100 + 1) * 100
                else Random.nextLong(from, to + 1)
            left -= amount
            amount
        }.shuffled()
    }
}

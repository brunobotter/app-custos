package br.com.brunobotter.odonto.meriti.custos

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy")
private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag("pt-BR"))
private fun decimal(v: Long) = java.math.BigDecimal.valueOf(v, 2).stripTrailingZeros().toPlainString().replace('.', ',')

private data class Square(val day: LocalDate, val amount: Long, val record: JSONObject?) {
    val paid get() = record?.optString("paid_on").orEmpty()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Challenges(records: Map<String, JSONObject>, self: String, busy: Boolean, modifier: Modifier,
                        save: (JSONObject) -> Unit, permission: () -> Unit) {
    val plans = records.values.filter { it.optString("kind") == "challenge" }
    var selected by rememberSaveable { mutableStateOf("") }
    var creating by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("challenge_reminders", Context.MODE_PRIVATE)
    fun reminder(id: String, time: String) {
        prefs.edit().putString(id, time).apply()
        if (time.isNotEmpty()) permission()
    }
    if (creating || plans.isEmpty()) {
        BackHandler(enabled = plans.isNotEmpty()) { creating = false }
        NewChallenge(modifier, busy, plans.isNotEmpty(), { creating = false }) { row, time ->
            selected = row.getString("id")
            save(row)
            reminder(selected, time)
            creating = false
        }
        return
    }
    val plan = plans.find { it.getString("id") == selected } ?: plans.first()
    val id = plan.getString("id")
    val goal = plan.getLong("amount_cents")
    val start = LocalDate.parse(plan.getString("due_on"))
    val end = LocalDate.parse(plan.getString("end_on"))
    val days = savingDays(start, end, plan.optBoolean("weekdays"))
    val squares = days.zip(plan.getString("plan").split(",")) { day, amount ->
        Square(day, amount.toLong(), records[id + "_" + day])
    }
    val months = days.map { YearMonth.from(it) }.distinct()
    var monthly by rememberSaveable(id) { mutableStateOf(true) }
    var index by rememberSaveable(id) { mutableIntStateOf(months.indexOf(YearMonth.from(today())).coerceAtLeast(0)) }
    val visible = if (monthly) squares.filter { YearMonth.from(it.day) == months[index] } else squares
    val saved = squares.filter { it.paid.isNotEmpty() }
    val total = saved.sumOf { it.amount }
    val percent = total * 100 / goal
    var choice by remember(id) { mutableStateOf<Square?>(null) }
    var time by remember(id) { mutableStateOf(prefs.getString(id, "").orEmpty()) }
    val colors = MaterialTheme.colorScheme
    val available = visible.filter { it.paid.isEmpty() }
    var history by remember(id) { mutableStateOf(false) }
    if (history) AlertDialog(onDismissRequest = { history = false },
        title = { Text("Histórico de reservas") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(saved.sortedByDescending { it.paid }) { entry ->
                    Text(LocalDate.parse(entry.paid).format(dateFormat) + " • " + money(entry.amount))
                    Text("Meta de " + entry.day.format(monthFormat), style = MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton = { TextButton({ history = false }) { Text("Fechar") } })
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val groups = squares.groupBy { YearMonth.from(it.day) }
    val shape = RoundedCornerShape(13.dp)
    val dark = colors.background.luminance() < .5f
    val tile = if (dark) Color(0xFF1B2436) else colors.surfaceContainer
    val outline = BorderStroke(1.dp, colors.outlineVariant)
    var previous by remember(id) { mutableLongStateOf(percent) }
    val notices = remember { SnackbarHostState() }
    LaunchedEffect(id, percent) {
        val milestone = listOf(10, 25, 50, 75, 100).lastOrNull { it > previous && it <= percent }
        previous = percent
        if (milestone != null) notices.showSnackbar("🏆 Parabéns! Você atingiu $milestone% da meta!")
    }
    var drawing by remember(id, monthly, index) { mutableStateOf(false) }
    val spin = remember { Animatable(0f) }
    val currentOptions by rememberUpdatedState(available)
    LaunchedEffect(drawing) {
        if (drawing) {
            spin.snapTo(0f)
            spin.animateTo(360f, tween(450))
            choice = currentOptions.randomOrNull()
            drawing = false
        }
    }
    Column(modifier.fillMaxWidth()) {
        key(id, monthly, index) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (plans.size > 1) Box(Modifier.weight(1f)) {
                            Picker("Desafio", id, plans.associate { it.getString("id") to it.getString("name") }, true) { selected = it }
                        } else Text(plan.getString("name"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        if (saved.isNotEmpty()) TextButton({ history = true }) { Text("Histórico") }
                        TextButton({ creating = true }) { Text("+ Novo") }
                    }
                    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(
                        Color(0xFF234898), Color(0xFF0D1D42))), RoundedCornerShape(22.dp)).padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                val fullYear = start.dayOfYear == 1 && end == start.plusYears(1).minusDays(1)
                                Text(if (fullYear) "Guardado em ${start.year}" else "${start.format(dateFormat)} a ${end.format(dateFormat)}",
                                    color = Color.White, style = MaterialTheme.typography.bodyMedium)
                                Text(money(total), color = Color.White, style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold)
                                Text("de ${money(goal)}", color = Color(0xFFD8E5FF))
                            }
                            Image(painterResource(R.drawable.challenge_pig), null, Modifier.size(86.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SavingsBar(total, goal, Modifier.weight(1f))
                            Text("$percent%", Modifier.padding(start = 10.dp), color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth().background(colors.surfaceContainer, shape).padding(4.dp)) {
                        listOf(true, false).forEach { monthTab ->
                            val active = monthly == monthTab
                            Surface(onClick = { monthly = monthTab }, modifier = Modifier.weight(1f),
                                color = if (active) Color(0xFF395ECD) else Color.Transparent,
                                contentColor = if (active) Color.White else colors.onSurface, shape = shape) {
                                Box(Modifier.heightIn(min = 42.dp), contentAlignment = Alignment.Center) {
                                    Text(if (monthTab) "Por mês" else "Ano inteiro", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    if (monthly) {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            IconButton({ index-- }, enabled = index > 0) { Icon(Icons.Outlined.KeyboardArrowLeft, "Mês anterior") }
                            Text(months[index].format(monthFormat).replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.Bold)
                            IconButton({ index++ }, enabled = index < months.lastIndex) { Icon(Icons.Outlined.KeyboardArrowRight, "Próximo mês") }
                        }
                        val target = visible.sumOf { it.amount }
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Text("Meta do mês", style = MaterialTheme.typography.bodyMedium)
                            Text(money(target - available.sumOf { it.amount }) + " / " + money(target),
                                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        }
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        Text("Escolha um valor (R$)", style = MaterialTheme.typography.labelLarge)
                    } else Text("${saved.size} de ${squares.size} depósitos", Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                if (!monthly) {
                    items(months.indices.chunked(3)) { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(3) { col ->
                                val i = row.getOrNull(col)
                                if (i == null) Spacer(Modifier.weight(1f)) else {
                                    val month = months[i]
                                    val entries = groups.getValue(month)
                                    val amount = entries.filter { it.paid.isNotEmpty() }.sumOf { it.amount }
                                    val target = entries.sumOf { it.amount }
                                    Surface(onClick = { index = i; monthly = true }, modifier = Modifier.weight(1f),
                                        shape = shape, color = tile, border = if (i == index) BorderStroke(2.dp, colors.primary) else outline) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            val label = month.format(monthFormat).take(3).replaceFirstChar { it.uppercase() }
                                            Text(if (start.year == end.year) label else "$label ${month.year}", fontWeight = FontWeight.Bold)
                                            SavingsBar(amount, target, Modifier.fillMaxWidth())
                                            Text("${amount * 100 / target}%", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        OutlinedButton({ expanded = !expanded }, Modifier.fillMaxWidth(), shape = shape) {
                            Text(if (expanded) "Ocultar valores" else "Ver todos os valores")
                        }
                    }
                }
                if (monthly || expanded) {

                    val cols = when (visible.maxOf { it.amount }) { in 1L..9999L -> 5; in 10000L..999999L -> 3; else -> 2 }
                    items(visible.chunked(cols)) { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            repeat(cols) { i ->
                                val cell = line.getOrNull(i)
                                if (cell == null) Spacer(Modifier.weight(1f)) else {
                                    val marked = cell.paid.isNotEmpty()
                                    Surface(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = !busy && !drawing) { choice = cell },
                                        shape = shape, border = outline,
                                        color = if (marked) Color(0xFF11634D) else tile) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(if (marked) "✓" else decimal(cell.amount), color = if (marked) Color.White else colors.onSurface, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(notices)
        Button(onClick = { drawing = true }, enabled = !busy && !drawing && available.isNotEmpty(),
            shape = shape, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
            if (available.isNotEmpty()) {
                Icon(painterResource(R.drawable.ic_shuffle), null, Modifier.size(22.dp).rotate(spin.value))
                Spacer(Modifier.width(10.dp))
            }
            Text(if (available.isEmpty()) "Concluído ✓" else "Sortear valor", fontWeight = FontWeight.Bold)
        }
        Reminder(time) { time = it; reminder(id, it) }
    }
    choice?.let { cell ->
        val undo = cell.paid.isNotEmpty()
        AlertDialog(onDismissRequest = { choice = null },
            title = { Text((if (undo) "Desfazer reserva de " else "Guardar ") + money(cell.amount) + "?") },
            text = { Text("Meta de " + cell.day.format(monthFormat) +
                if (undo) "\nReservado em " + LocalDate.parse(cell.paid).format(dateFormat) else "\nO valor não entra nas despesas.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                save(JSONObject().put("kind", "reserve").put("id", id + "_" + cell.day)
                    .put("parent_id", id).put("due_on", cell.day.toString()).put("name", plan.getString("name"))
                    .put("amount_cents", cell.amount).put("version", cell.record?.optLong("version") ?: 0L)
                    .put("paid_on", if (undo) "" else today().toString()).put("paid_by", if (undo) "" else self))
                choice = null
            }) { Text(if (undo) "Desfazer" else "Guardar") } },
            dismissButton = { TextButton({ choice = null }) { Text("Cancelar") } })
    }
}

@Composable
private fun Reminder(value: String, set: (String) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        TextButton(onClick = {
            val time = LocalTime.parse(value.ifBlank { "20:00" })
            TimePickerDialog(context, { _, h, m -> set(LocalTime.of(h, m).toString()) }, time.hour, time.minute, true).show()
        }) {
            Icon(Icons.Outlined.Notifications, null)
            Spacer(Modifier.width(8.dp))
            Text(if (value.isEmpty()) "Lembrete" else "Lembrete · $value")
        }
        Switch(value.isNotEmpty(), { set(if (it) "20:00" else "") })
    }
}

@Composable
private fun NewChallenge(modifier: Modifier, busy: Boolean, cancel: Boolean, back: () -> Unit,
                         create: (JSONObject, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("Minha reserva") }
    var amount by rememberSaveable { mutableStateOf("5000") }
    var start by rememberSaveable { mutableStateOf(today().withDayOfYear(1)) }
    var end by rememberSaveable { mutableStateOf(start.plusYears(1).minusDays(1)) }
    var weekdays by rememberSaveable { mutableStateOf(false) }
    var time by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    fun pick(day: LocalDate, set: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, y, m, d -> set(LocalDate.of(y, m + 1, d)) },
            day.year, day.monthValue - 1, day.dayOfMonth).show()
    }
    val range = runCatching { savingDays(start, end, weekdays) }
    val days = range.getOrDefault(emptyList())
    val goal = cents(amount) ?: 0L
    val avg = goal.coerceIn(0L, 1_000_000_000_000L) / days.size.coerceAtLeast(1)
    var min by rememberSaveable(avg) { mutableStateOf(decimal(maxOf(1L, avg / 250 * 100))) }
    var max by rememberSaveable(avg) { mutableStateOf(decimal(maxOf(100L, (avg * 2 + 99) / 100 * 100).coerceAtMost(1_000_000_000_000L))) }
    val result = remember(days, goal, min, max) {
        runCatching { savingsPlan(days, goal, cents(min) ?: 0, cents(max) ?: 0) }
    }
    LazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Novo desafio", style = MaterialTheme.typography.headlineMedium) }
        item { Field(name, { name = it.take(48) }, "Nome do desafio") }
        item { Field(amount, { amount = it }, "Meta em R$", true) }
        item {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                OutlinedButton({ pick(start) { start = it; end = it.plusYears(1).minusDays(1) } }) { Text(start.format(dateFormat)) }
                OutlinedButton({ pick(end) { end = it } }) { Text(end.format(dateFormat)) }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(weekdays, { weekdays = it })
                Text(if (weekdays) "Somente segunda a sexta" else "Todos os dias", Modifier.padding(start = 10.dp))
            }
        }
        if (days.isNotEmpty() && goal in 1..1_000_000_000_000L) item {
            val months = days.distinctBy { YearMonth.from(it) }.size
            Text("${days.size} depósitos • média de ${money((goal + months / 2) / months)} por mês")
        }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { Field(min, { min = it }, "Mínimo (R$)", true) }
            Box(Modifier.weight(1f)) { Field(max, { max = it }, "Máximo (R$)", true) }
        } }
        item { Reminder(time) { time = it } }
        item {
            val error = when {
                start.year < 1900 || end.year > 2200 -> "Escolha datas entre 1900 e 2200."
                else -> range.exceptionOrNull()?.message ?: result.exceptionOrNull()?.message
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            Button(enabled = !busy && name.isNotBlank() && error == null, modifier = Modifier.fillMaxWidth(), onClick = {
                create(JSONObject().put("id", UUID.randomUUID().toString()).put("version", 0)
                    .put("kind", "challenge").put("name", name.trim()).put("amount_cents", goal)
                    .put("due_on", start.toString()).put("end_on", end.toString()).put("weekdays", weekdays)
                    .put("plan", result.getOrThrow().joinToString(",")), time)
            }) { Text("Criar desafio") }
            if (cancel) TextButton(back) { Text("Cancelar") }
        }
    }
}

@Composable
private fun SavingsBar(amount: Long, target: Long, modifier: Modifier) {
    val shape = RoundedCornerShape(50)
    Box(modifier.height(6.dp).background(Color(0x557B91B9), shape)) {
        if (amount > 0) Box(Modifier.fillMaxWidth(amount.toFloat() / target).height(6.dp)
            .background(Color(0xFF53E2B4), shape))
    }
}

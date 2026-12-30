package br.com.brunobotter.odonto.meriti.custos

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val dashboardTabs = listOf("Início", "Extrato", "Contas", "Resumo", "Desafios")

internal val dashboardIcons = listOf(Icons.Outlined.Home, Icons.AutoMirrored.Outlined.List,
    Icons.Outlined.DateRange, Icons.Outlined.Info, Icons.Outlined.Star)

private val portuguese = Locale.forLanguageTag("pt-BR")

internal fun monthTitle(month: YearMonth): String =
    month.format(DateTimeFormatter.ofPattern("MMMM 'de' uuuu", portuguese))
        .replaceFirstChar { it.titlecase(portuguese) }

internal fun shortDate(value: String): String = runCatching {
    val date = LocalDate.parse(value)
    if (date == today()) "Hoje" else date.format(DateTimeFormatter.ofPattern("dd/MM/uuuu"))
}.getOrDefault(value)

@Composable
internal fun MonthSelector(month: YearMonth, change: (YearMonth) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { change(month.minusMonths(1)) }) {
            Icon(Icons.Outlined.KeyboardArrowLeft, "Mês anterior")
        }
        TextButton(onClick = { choosing = true }, modifier = Modifier.weight(1f)) {
            Text(monthTitle(month), color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium)
        }
        IconButton(onClick = { change(month.plusMonths(1)) }) {
            Icon(Icons.Outlined.KeyboardArrowRight, "Próximo mês")
        }
    }
    if (choosing) {
        var year by remember { mutableIntStateOf(month.year) }
        AlertDialog(onDismissRequest = { choosing = false }, title = { Text("Escolher mês") },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { year-- }) { Icon(Icons.Outlined.KeyboardArrowLeft, "Ano anterior") }
                        Text(year.toString(), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        IconButton(onClick = { year++ }) { Icon(Icons.Outlined.KeyboardArrowRight, "Próximo ano") }
                    }
                    java.time.Month.values().toList().chunked(3).forEach { months ->
                        Row {
                            months.forEach { option ->
                                val period = YearMonth.of(year, option)
                                FilterChip(selected = period == month, onClick = {
                                    change(period)
                                    choosing = false
                                }, modifier = Modifier.weight(1f).padding(horizontal = 2.dp),
                                    label = { Text(option.getDisplayName(java.time.format.TextStyle.SHORT, portuguese).trimEnd('.')) })
                            }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancelar") } })
    }
}
@Composable
internal fun HighlightCard(title: String, amount: String, icon: ImageVector, warm: Boolean = false,
    detail: String? = null, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Surface(
        modifier = Modifier.fillMaxWidth().clip(shape).then(
            if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)),
        shape = shape,
        color = if (warm) colors.tertiaryContainer else colors.primary,
        contentColor = if (warm) colors.onTertiaryContainer else colors.onPrimary,
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(28.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(amount, style = if (warm) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (onClick != null) Icon(Icons.Outlined.KeyboardArrowRight, null)
        }
    }
}

@Composable
internal fun OverviewPanel(title: String?, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
internal fun MonthChart(selected: YearMonth, paidTotals: Map<String, Long>, change: (YearMonth) -> Unit) {
    val months = (5 downTo 0).map { selected.minusMonths(it.toLong()) }
    val maximum = months.maxOf { paidTotals[it.toString()] ?: 0L }.coerceAtLeast(1L)
    val colors = MaterialTheme.colorScheme
    OverviewPanel("Evolução mensal") {
        val selectedTotal = paidTotals[selected.toString()] ?: 0L
        Text(money(selectedTotal), Modifier.align(Alignment.End), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            months.forEach { month ->
                val amount = paidTotals[month.toString()] ?: 0L
                val fraction = (amount.toDouble() / maximum).toFloat()
                Column(Modifier.weight(1f).heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small).clickable(role = Role.Button) { change(month) }
                    .semantics(mergeDescendants = true) { contentDescription = monthTitle(month) + ", " + money(amount) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.height(84.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        if (amount > 0) Box(Modifier.fillMaxWidth(0.72f).height((84f * fraction).dp)
                            .background(if (month == selected) colors.primary else colors.primaryContainer,
                                RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp)))
                    }
                    Text(month.format(DateTimeFormatter.ofPattern("MMM", portuguese)).trimEnd('.')
                        .replaceFirstChar { it.titlecase(portuguese) }, Modifier.padding(vertical = 7.dp),
                        color = if (month == selected) colors.primary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (month == selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun categoryColor(index: Int): androidx.compose.ui.graphics.Color {
    val colors = MaterialTheme.colorScheme
    return when (index % 4) {
        0 -> colors.primary
        1 -> androidx.compose.ui.graphics.Color(0xFF5B9DD9)
        2 -> androidx.compose.ui.graphics.Color(0xFFE09A36)
        else -> androidx.compose.ui.graphics.Color(0xFF9277CC)
    }
}

@Composable
internal fun CategoryDistribution(amounts: List<Long>) {
    val total = amounts.sum()
    if (total <= 0) return
    Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50))) {
        amounts.forEachIndexed { index, amount ->
            if (amount > 0) Box(Modifier.weight((amount.toDouble() / total).toFloat())
                .fillMaxHeight().background(categoryColor(index)))
        }
    }
}

@Composable
internal fun SummaryCategoryRow(name: String, amount: Long, index: Int, onClick: () -> Unit) {
    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(10.dp).background(categoryColor(index), RoundedCornerShape(50)))
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(money(amount), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        Icon(Icons.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp))
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickExpenseSheet(initial: JSONObject, categories: Map<String, String>,
    usage: Map<String, Int>, favorites: Set<String>, members: Map<String, String>, enabled: Boolean,
    onClose: () -> Unit, onSave: (JSONObject) -> Unit, onDetails: (JSONObject) -> Unit) {
    var amount by remember(initial) { mutableStateOf("") }
    val value = cents(amount) ?: 0L
    var category by remember(initial) { mutableStateOf(initial.optString("category")) }
    var payer by remember(initial) { mutableStateOf(initial.optString("paid_by")) }
    var date by remember(initial) { mutableStateOf(initial.optString("paid_on")) }
    var chooseDate by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    fun draft() = JSONObject(initial.toString()).put("amount_cents", value)
        .put("category", category).put("paid_by", payer).put("paid_on", date).put("method", "pix")

    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.fillMaxWidth().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Novo gasto", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold)
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Fechar") }
                }
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                    Box(Modifier.padding(12.dp), contentAlignment = Alignment.Center) {
                        OutlinedTextField(amount, { amount = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("Valor em reais") }, placeholder = { Text("R$ 0,00") }, singleLine = true,
                            textStyle = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    }
                }
                Text("Categoria", style = MaterialTheme.typography.titleSmall)
                CategoryGrid(categories, usage, favorites, category) { category = it }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { Picker("Pessoa", payer, members) { payer = it } }
                    OutlinedButton(onClick = { chooseDate = true }) {
                        Icon(Icons.Outlined.DateRange, "Data", Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(shortDate(date))
                    }
                }
                TextButton(onClick = { onDetails(draft()) }) { Text("Mais detalhes") }
                Button(onClick = { onSave(draft()) },
                    enabled = enabled && value in 1L..1_000_000_000_000L && category in categories && payer in members,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Salvar gasto") }
            }
        }
        if (chooseDate) {
            val dateState = rememberDatePickerState(initialSelectedDateMillis = LocalDate.parse(date).toEpochDay() * 86_400_000L)
            DatePickerDialog(onDismissRequest = { chooseDate = false },
                confirmButton = {
                    TextButton(onClick = {
                        dateState.selectedDateMillis?.let { date = LocalDate.ofEpochDay(it / 86_400_000L).toString() }
                        chooseDate = false
                    }) { Text("Confirmar") }
                }, dismissButton = { TextButton(onClick = { chooseDate = false }) { Text("Cancelar") } }) {
                DatePicker(dateState, showModeToggle = false)
            }
        }
    }
}

internal fun categoryIcon(name: String): ImageVector = when {
    searchableCategory(name).contains("mercado") -> Icons.Outlined.ShoppingCart
    Regex("aliment|comida|restaurante").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.Place
    Regex("bebida|cafe").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.Favorite
    Regex("transporte|combustivel|carro").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.LocationOn
    Regex("saude|farmacia").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.FavoriteBorder
    Regex("lazer|jogo").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.PlayArrow
    Regex("conta|servico").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.List
    Regex("emprestimo|financ").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.Info
    Regex("casa|moradia").containsMatchIn(searchableCategory(name)) -> Icons.Outlined.Home
    else -> Icons.Outlined.Star
}

private fun searchableCategory(value: String): String =
    java.text.Normalizer.normalize(value.trim().lowercase(portuguese), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")

@Composable
internal fun CategoryGrid(categories: Map<String, String>, usage: Map<String, Int>,
    favorites: Set<String>, selected: String, select: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val sorted = remember(categories, usage, favorites) {
        categories.entries.sortedWith(compareByDescending<Map.Entry<String, String>> { usage[it.key] ?: 0 }
            .thenByDescending { it.key in favorites }.thenBy { searchableCategory(it.value) })
    }
    val query = searchableCategory(search)
    val matches = sorted.filter { searchableCategory(it.value).contains(query) }
    val visible = when {
        expanded || query.isNotEmpty() -> matches
        matches.take(9).none { it.key == selected } && selected in categories ->
            matches.take(8) + matches.first { it.key == selected }
        else -> matches.take(9)
    }
    OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        placeholder = { Text("Buscar categoria") },
        leadingIcon = { Icon(Icons.Outlined.Search, null) })
    if (visible.isEmpty()) Text("Nenhuma categoria encontrada")
    visible.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { (id, name) ->
                val active = id == selected
                val shape = MaterialTheme.shapes.medium
                Surface(modifier = Modifier.weight(1f).clip(shape)
                    .selectable(selected = active, role = Role.RadioButton, onClick = { select(id) }),
                    shape = shape, border = BorderStroke(1.dp, if (active) colors.primary else colors.outlineVariant),
                    color = if (active) colors.primaryContainer else colors.surface,
                    contentColor = if (active) colors.onPrimaryContainer else colors.onSurface) {
                    Column(Modifier.heightIn(min = 78.dp).padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(categoryIcon(name), null, tint = colors.primary)
                        Text(name, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (query.isEmpty() && matches.size > 9) TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Mostrar menos" else "Ver todas as categorias")
    }
}

internal fun dateWithMonth(value: String): String = runCatching {
    LocalDate.parse(value).format(DateTimeFormatter.ofPattern("d MMM", portuguese)).replace(".", "")
}.getOrDefault(value)

internal fun statementDate(value: String): String = runCatching {
    val date = LocalDate.parse(value)
    dateWithMonth(value) + " · " + if (date == today()) "hoje" else date.format(DateTimeFormatter.ofPattern("EEEE", portuguese))
}.getOrDefault(value)

@Composable
internal fun BillTabs(showPaid: Boolean, select: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = colors.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(3.dp)) {
            listOf(false, true).forEach { paid ->
                val selected = showPaid == paid
                Surface(onClick = { select(paid) }, shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f),
                    color = if (selected) colors.primary else colors.primaryContainer,
                    contentColor = if (selected) colors.onPrimary else colors.onPrimaryContainer) {
                    Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                        Text(if (paid) "Pagas" else "Em aberto", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BillsEmpty(paid: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(106.dp), contentAlignment = Alignment.Center) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer, modifier = Modifier.size(88.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.DateRange, null, Modifier.size(56.dp))
                }
            }
            Surface(shape = RoundedCornerShape(50), color = colors.primary, contentColor = colors.onPrimary,
                modifier = Modifier.size(34.dp).align(Alignment.BottomEnd)) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Check, null, Modifier.size(23.dp)) }
            }
        }
        Text(if (paid) "Nenhuma conta paga" else "Nenhuma conta em aberto",
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(if (paid) "As contas que você marcar como pagas aparecem aqui."
            else "Adicione uma conta para acompanhar o vencimento.",
            color = colors.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BillTypeSheet(onClose: () -> Unit, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onClose, containerColor = colors.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Nova conta", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Fechar") }
            }
            Text("Que tipo de conta você quer adicionar?", style = MaterialTheme.typography.bodyLarge)
            BillOption("Conta avulsa", "Um pagamento, como um conserto", Icons.Outlined.Build) { onSelect("bill") }
            BillOption("Conta mensal", "Repete todo mês, como aluguel", Icons.Outlined.DateRange) { onSelect("recurring") }
            BillOption("Empréstimo", "Acompanhe os pagamentos em parcelas", Icons.Outlined.List) { onSelect("loan") }
        }
    }
}

@Composable
private fun BillOption(title: String, description: String, icon: ImageVector, warm: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = if (warm) colors.tertiaryContainer else colors.primaryContainer,
        contentColor = if (warm) colors.onTertiaryContainer else colors.onPrimaryContainer) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, Modifier.size(29.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.Outlined.KeyboardArrowRight, null)
        }
    }
}

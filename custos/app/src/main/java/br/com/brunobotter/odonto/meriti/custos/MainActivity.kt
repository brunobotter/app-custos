package br.com.brunobotter.odonto.meriti.custos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import br.com.brunobotter.odonto.meriti.custos.ui.theme.CustosTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

internal fun today() = LocalDate.now(ZoneId.of("America/Sao_Paulo"))
internal fun money(cents: Long) = NumberFormat.getCurrencyInstance(Locale("pt", "BR"))
    .format(java.math.BigDecimal.valueOf(cents, 2))
internal fun cents(input: String) = runCatching {
    input.trim().replace(',', '.').toBigDecimal().movePointRight(2).longValueExact()
}.getOrNull()

class MainActivity : ComponentActivity() {
    private var reminderTarget by mutableStateOf<String?>(null)
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        reminderTarget = intent.getStringExtra("bill_id")
    }

    private lateinit var household: Household
    private var state by mutableStateOf(JSONObject())
    private var message by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) execute {
            val csv = household.request(household.read(), "/v1/export.csv")
            requireNotNull(contentResolver.openOutputStream(uri)).use {
                it.write(csv.toByteArray(Charsets.UTF_8))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reminderTarget = intent.getStringExtra("bill_id")
        BillReminderWorker.schedule(this)
        household = Household(applicationContext)
        state = household.initialize()
        WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData("household-sync")
            .observe(this) { state = household.read() }
        enableEdgeToEdge()
        setContent {
            CustosTheme {
                Scaffold { padding ->
                    Column(Modifier.padding(padding).padding(horizontal = 16.dp).fillMaxSize()) {
                        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                        Dashboard()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (state.has("token")) household.schedule()
    }

    private fun execute(onSuccess: () -> Unit = {}, action: () -> Unit) {
        if (busy) {
            message = "Aguarde a operação atual."
            return
        }
        busy = true
        message = ""
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                onSuccess()
                state = household.read()
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                message = error.message ?: "Não foi possível concluir a operação."
            } finally {
                busy = false
            }
        }
    }

    private fun syncAfterSave() {
        lifecycleScope.launch {
            state = household.read()
            try {
                withContext(Dispatchers.IO) { household.sync() }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                android.util.Log.w("CustosSync", "post-save sync failed type=${error.javaClass.simpleName}")
            } finally {
                state = household.read()
            }
        }
    }

    @Composable
    private fun ColumnScope.Dashboard() {
        var tab by remember { mutableIntStateOf(0) }
        var month by remember { mutableStateOf(YearMonth.from(today())) }
        var form by remember { mutableStateOf<JSONObject?>(null) }
        var quick by remember { mutableStateOf<JSONObject?>(null) }
        var chooseBill by remember { mutableStateOf(false) }
        var showPaidBills by remember { mutableStateOf(false) }
        var query by remember { mutableStateOf("") }
        var categoryFilter by remember { mutableStateOf("") }
        var payerFilter by remember { mutableStateOf("") }
        var paymentToConfirm by remember { mutableStateOf<JSONObject?>(null) }
        var showPeople by remember { mutableStateOf(false) }
        var allMonths by remember { mutableStateOf(false) }
        var monthFilter by remember { mutableStateOf<YearMonth?>(null) }
        var deleted by remember { mutableStateOf<JSONObject?>(null) }
        val snapshot = state.optJSONObject("snapshot")
        val members = snapshot?.optJSONObject("members")?.entries()?.associate { it.first to it.second.toString() }.orEmpty()
        val queue = (state.optJSONArray("queue") ?: JSONArray()).objects()
        val pendingIds = if (!state.has("token")) emptySet() else queue.flatMap { it.getJSONArray("records").objects() }.map { it.getString("id") }.toSet()
        val records = snapshot?.optJSONObject("records")?.entries()
            ?.associate { it.first to (it.second as JSONObject) }?.toMutableMap() ?: mutableMapOf()
        queue.forEach { operation ->
            operation.getJSONArray("records").objects().forEach { records[it.getString("id")] = it }
        }
        val rows = records.values.filterNot { it.optBoolean("deleted") }
        val categories = rows.filter { it.optString("kind") == "category" }
            .sortedBy { it.optString("name") }.associate { it.getString("id") to it.getString("name") }
        val ledger = rows.filter { it.optString("kind") in listOf("expense", "bill", "installment") }
        val categoryUsage = ledger.groupingBy { it.optString("category") }.eachCount()
        val paid = ledger.filter { it.optString("paid_on").startsWith(month.toString()) }
        val open = ledger.filter { it.optString("paid_on").isEmpty() && it.optString("due_on").isNotEmpty() }
            .sortedBy { it.optString("due_on") }
        val unpaid = open.filter { it.optString("due_on") <= month.atEndOfMonth().toString() }
        val self = state.getString("member_id")
        fun newForm(kind: String) = JSONObject().put("kind", kind).put("id", UUID.randomUUID().toString())
            .put("version", 0).put("category",
                (if (kind == "loan") categories.entries.firstOrNull {
                    it.value.trim().lowercase(Locale.ROOT) in listOf("empréstimo", "empréstimos", "emprestimo", "emprestimos")
                }?.key else null) ?: categories.keys.firstOrNull().orEmpty())
            .apply { if (kind == "expense") put("paid_on", today().toString()).put("paid_by", self) }
        fun pay(item: JSONObject) {
            val updated = JSONObject(item.toString()).put("paid_on", today().toString()).put("paid_by", self)
            if (item.optLong("amount_cents") == 0L) form = updated
            else paymentToConfirm = updated
        }

        val settings = getSharedPreferences("dashboard_$self", MODE_PRIVATE)
        var favorites by remember(self) { mutableStateOf(settings.getStringSet("favorites", emptySet()).orEmpty().toSet()) }
        var limit by remember(self, month) { mutableLongStateOf(settings.getLong("limit_$month", 0)) }
        var editServer by remember { mutableStateOf(false) }
        var editLimit by remember { mutableStateOf(false) }
        LaunchedEffect(reminderTarget, rows) {
            val id = reminderTarget ?: return@LaunchedEffect
            if (id == "challenges") { tab = 4; reminderTarget = null; return@LaunchedEffect }
            tab = 2
            rows.firstOrNull { it.optString("id") == id }?.let {
                form = it
                reminderTarget = null
            }
        }
        val colors = MaterialTheme.colorScheme
        val paidTotal = paid.sumOf { it.optLong("amount_cents") }
        val payments = ledger.filter { it.optString("paid_on").isNotEmpty() }
            .sortedByDescending { it.optString("paid_on") }
        Surface(color = colors.background, contentColor = colors.primary, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (tab == 4) dashboardIcons[4] else Icons.Outlined.Home, null)
                Text(if (tab == 5) "Configurações" else if (tab == 4) "Desafios" else "Gastos da Casa",
                    Modifier.weight(1f).padding(start = 9.dp), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold)
                IconButton(onClick = { tab = if (tab == 5) 0 else 5 }) {
                    Icon(Icons.Outlined.Settings, if (tab == 5) "Voltar ao início" else "Configurações")
                }
            }
        }
        val retryRejected = state.optString("error").isNotEmpty() && state.optInt("status") == 400
        val syncLabel = when {
            retryRejected -> "Tentar sincronizar novamente"
            state.optString("error").isNotEmpty() -> "Sincronização com erro"
            queue.size == 1 -> "1 alteração aguardando envio"
            queue.isNotEmpty() -> queue.size.toString() + " alterações aguardando envio"
            snapshot == null -> "Aguardando sincronização"
            else -> "Sincronizar agora"
        }
        if (state.has("token") && (queue.isNotEmpty() || snapshot == null || state.optString("error").isNotEmpty() || tab == 5)) TextButton(enabled = !busy, onClick = { execute { household.sync(retryRejected) } }) {
            Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(syncLabel, style = MaterialTheme.typography.labelMedium)
        }
        val error = state.optString("error")
        if (error.isNotEmpty()) {
            Text(error, color = MaterialTheme.colorScheme.error)
            if (state.optInt("status") == 409) {
                val local = queue.firstOrNull()?.getJSONArray("records")?.optJSONObject(0)
                val remote = local?.let { snapshot?.optJSONObject("records")?.optJSONObject(it.getString("id")) }
                if (local != null && remote != null) {
                    Text("Neste celular: ${describeChange(local)}")
                    Text("No servidor: ${describeChange(remote)}")
                }
            }
            Row {
                if (state.optInt("status") == 409) {
                    TextButton(onClick = { execute { household.resolve(true) } }) { Text("Manter minha alteração") }
                }
                if (queue.isNotEmpty() && state.optInt("status") != 401) {
                    TextButton(onClick = { execute { household.resolve(false) } }) { Text("Descartar alteração") }
                }
            }
        }
        if (tab == 4) Challenges(records, self, busy, Modifier.weight(1f), { row ->
            execute { household.enqueue(listOf(row)) }
        }, {
            if (android.os.Build.VERSION.SDK_INT >= 33) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }) else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tab in 1..3) item {
                Text(dashboardTabs[tab], style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            }
            if (tab == 0 || tab == 3) {
                item {
                    Box(Modifier.padding(bottom = if (tab == 0) 4.dp else 0.dp)) {
                        MonthSelector(month) { month = it }
                    }
                }
            }
            when (tab) {
                0 -> {
                    item {
                        Surface(color = colors.surface, contentColor = colors.onSurface,
                            shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Total gasto", style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurfaceVariant)
                                Text(money(paidTotal), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                                val reserved = rows.filter { it.optString("kind") == "reserve" &&
                                    it.optString("paid_on").startsWith(month.toString()) }.sumOf { it.optLong("amount_cents") }
                                if (reserved > 0) {
                                    Text("Reservado no mês: " + money(reserved), color = colors.primary)
                                    if (limit > 0) Text("Disponível após reservas: " + money(limit - paidTotal - reserved))
                                }
                                if (limit > 0) {
                                    val progress = (paidTotal.toDouble() / limit).coerceIn(0.0, 1.0).toFloat()
                                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        color = colors.primary, trackColor = colors.surfaceVariant)
                                    Text(if (paidTotal <= limit) "Restam ${money(limit - paidTotal)} de ${money(limit)}"
                                        else "${money(paidTotal - limit)} acima do limite de ${money(limit)}")
                                }
                                TextButton(onClick = { editLimit = true }, contentPadding = PaddingValues(end = 12.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
                                    Text(if (limit == 0L) "Definir limite" else "Editar limite")
                                }
                            }
                        }
                    }
                    item {
                        val unknown = unpaid.count { it.optLong("amount_cents") == 0L }
                        if (unpaid.isEmpty()) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.DateRange, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                                Text("Nenhuma conta em aberto no período", color = colors.onSurfaceVariant)
                            }
                        } else HighlightCard(if (unpaid.size == 1) "1 conta a pagar" else "${unpaid.size} contas a pagar", money(unpaid.sumOf { it.optLong("amount_cents") }),
                            Icons.Outlined.DateRange, warm = true,
                            detail = if (unknown == 0) null else "$unknown sem valor confirmado",
                            onClick = { tab = 2 })
                    }
                    open.firstOrNull()?.let { next ->
                        item { Text("Próximo vencimento", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        item { LedgerRow(next, categories, members, null,
                            if (next.getString("id") in pendingIds) null else ({ pay(next) })) }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Últimas movimentações", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            TextButton(onClick = {
                                query = ""
                                categoryFilter = ""
                                payerFilter = ""
                                allMonths = false
                                monthFilter = month
                                tab = 1
                            }) { Text("Ver extrato") }
                        }
                    }
                    if (paid.isEmpty()) item { Text("Nenhum pagamento neste mês", color = colors.onSurfaceVariant) }
                    items(paid.sortedByDescending { it.optString("paid_on") }.take(5)) { row ->
                        LedgerRow(row, categories, members,
                            edit = if (row.getString("id") in pendingIds) null else ({ form = row }))
                    }
                }
                1 -> {
                    item {
                        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Buscar movimentação") },
                            leadingIcon = { Icon(Icons.Outlined.Search, null) },
                            shape = MaterialTheme.shapes.large, singleLine = true)
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                Picker("Categoria", categoryFilter, mapOf("" to "Todas") + categories, filled = true) { categoryFilter = it }
                            }
                            Box(Modifier.weight(1f)) {
                                Picker("Pessoa", payerFilter, mapOf("" to "Todas") + members, filled = true) { payerFilter = it }
                            }
                        }
                    }
                    item {
                        if (allMonths) {
                            TextButton(onClick = { allMonths = false }) { Text("Voltar ao mês selecionado") }
                        } else {
                            MonthSelector(monthFilter ?: month) { monthFilter = it }
                            TextButton(onClick = { allMonths = true }) { Text("Ver todos os meses") }
                        }
                    }
                    val filtered = payments.filter {
                        (it.optString("name").contains(query, ignoreCase = true) || categories[it.optString("category")].orEmpty().contains(query, ignoreCase = true)) &&
                            (allMonths || it.optString("paid_on").startsWith((monthFilter ?: month).toString())) &&
                            (categoryFilter.isEmpty() || it.optString("category") == categoryFilter) &&
                            (payerFilter.isEmpty() || it.optString("paid_by") == payerFilter)
                    }.groupBy { it.optString("paid_on").ifEmpty { it.optString("due_on") } }.toSortedMap(reverseOrder())
                    if (filtered.isEmpty()) item { Text("Nenhuma movimentação encontrada.", color = colors.onSurfaceVariant) }
                    filtered.forEach { (date, group) ->
                        item {
                            Surface(color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
                                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(if (allMonths) shortDate(date) else statementDate(date), style = MaterialTheme.typography.titleSmall)
                                    Text(money(group.sumOf { it.optLong("amount_cents") }), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        items(group) { row ->
                            LedgerRow(row, categories, members, if (row.getString("id") in pendingIds) null else ({ form = row }), showDate = false)
                        }
                    }
                    deleted?.let { row ->
                        item {
                            val tombstone = snapshot?.optJSONObject("records")?.optJSONObject(row.getString("id"))
                            TextButton(enabled = tombstone?.optBoolean("deleted") == true && row.getString("id") !in pendingIds,
                                onClick = {
                                    execute {
                                        household.enqueue(listOf(JSONObject(row.toString())
                                            .put("version", tombstone!!.getLong("version"))))
                                    }
                                    deleted = null
                                }) { Text("Desfazer exclusão") }
                        }
                    }
                }
                2 -> {
                    val settled = payments.filter { it.optString("kind") != "expense" || it.optString("method") == "credit" }
                    val schedules = rows.filter { it.optString("kind") in listOf("loan", "recurring") }
                    if (open.isNotEmpty() || settled.isNotEmpty() || schedules.isNotEmpty()) {
                        item {
                            val unpriced = open.count { it.optLong("amount_cents") == 0L }
                            HighlightCard(if (showPaidBills) "Total pago" else "Em aberto",
                                money((if (showPaidBills) settled else open).sumOf { it.optLong("amount_cents") }),
                                Icons.Outlined.DateRange, detail = if (!showPaidBills && unpriced > 0) "$unpriced sem valor confirmado" else null)
                        }
                        item { BillTabs(showPaidBills) { showPaidBills = it } }
                    }
                    if (showPaidBills) {
                        if (settled.isEmpty()) item { BillsEmpty(true) }
                        items(settled) { row ->
                            LedgerRow(row, categories, members,
                                edit = if (row.getString("id") in pendingIds) null else ({ form = row }))
                        }
                    } else {
                        if (open.isEmpty()) item { BillsEmpty(false) }
                        open.filter { it.optString("method") == "credit" && it.optString("card").isNotEmpty() }
                            .groupBy { it.optString("card") to it.optString("due_on") }
                            .filterValues { it.size in 2..200 }.forEach { (invoice, group) ->
                                item {
                                    TextButton(enabled = !busy && group.none { it.getString("id") in pendingIds },
                                        onClick = {
                                            val date = today().toString()
                                            execute {
                                                household.enqueue(group.map { row ->
                                                    JSONObject(row.toString()).put("paid_on", date).put("paid_by", self)
                                                })
                                            }
                                        }) {
                                        Text("Pagar fatura ${invoice.first} · ${invoice.second} · ${money(group.sumOf { it.optLong("amount_cents") })}")
                                    }
                                }
                            }
                        open.groupBy {
                            when {
                                it.optString("due_on") < today().toString() -> "Atrasadas"
                                else -> "Próximos vencimentos"
                            }
                        }.forEach { (title, group) ->
                            item { Text(title, style = MaterialTheme.typography.titleMedium) }
                            items(group) { row ->
                                val pending = row.getString("id") in pendingIds
                                LedgerRow(row, categories, members, if (pending) null else ({ form = row }),
                                    if (pending) null else ({ pay(row) }), emphasizeDue = true)
                            }
                        }
                        if (schedules.isNotEmpty()) item { Text("Contas recorrentes e empréstimos", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        items(schedules) { row ->
                            val id = row.getString("id")
                            val installments = ledger.filter { it.optString("parent_id") == id }
                            if (row.optString("kind") == "loan") {
                                val summary = row.optString("name") + " · " +
                                    "${installments.count { it.optString("paid_on").isNotEmpty() }}/${row.optInt("installments")} pagas · " +
                                    money(installments.filter { it.optString("paid_on").isEmpty() }.sumOf { it.optLong("amount_cents") }) + " em aberto"
                                TextButton(enabled = id !in pendingIds, onClick = { form = row }) { Text(summary) }
                            } else if (id !in pendingIds) {
                                TextButton(onClick = { form = row }) { Text(row.optString("name") + " · mensal") }
                            }
                        }
                    }
                }
                3 -> {
                    val monthlyTotals = payments.groupingBy { it.optString("paid_on").take(7) }
                        .fold(0L) { total, row -> total + row.optLong("amount_cents") }
                    val byCategory = paid.groupingBy { it.optString("category") }
                        .fold(0L) { total, row -> total + row.optLong("amount_cents") }
                    val byPerson = paid.groupingBy { it.optString("paid_by") }
                        .fold(0L) { total, row -> total + row.optLong("amount_cents") }
                    item {
                        Surface(color = colors.surface, contentColor = colors.onSurface,
                            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Total pago", style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
                                Text(money(paidTotal), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    val ranked = byCategory.entries.sortedByDescending { it.value }
                    item {
                        OverviewPanel("Gastos por categoria") {
                            CategoryDistribution(ranked.map { it.value })
                            if (byCategory.isEmpty()) Text("Nenhum gasto no mês selecionado.")
                            ranked.forEachIndexed { index, (id, amount) ->
                                SummaryCategoryRow(categories[id] ?: "Sem categoria", amount, index) {
                                    categoryFilter = id
                                    payerFilter = ""
                                    query = ""
                                    allMonths = false
                                    monthFilter = month
                                    tab = 1
                                }
                            }
                        }
                    }
                    item { MonthChart(month, monthlyTotals) { month = it } }
                    if (byPerson.isNotEmpty()) item {
                        OverviewPanel(null) {
                            TextButton(onClick = { showPeople = !showPeople },
                                modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
                                Text("Por pessoa", Modifier.weight(1f), color = colors.onSurface,
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Icon(if (showPeople) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                    if (showPeople) "Recolher" else "Expandir")
                            }
                            if (showPeople) byPerson.entries.sortedByDescending { it.value }.forEach { (id, amount) ->
                                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable {
                                    categoryFilter = ""
                                    payerFilter = id
                                    query = ""
                                    allMonths = false
                                    monthFilter = month
                                    tab = 1
                                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Outlined.Person, null, tint = colors.primary)
                                    Text(members[id] ?: "Pessoa não identificada", Modifier.weight(1f))
                                    Text(money(amount), fontWeight = FontWeight.Bold)
                                    Icon(Icons.Outlined.KeyboardArrowRight, null)
                                }
                            }
                        }
                    }
                }
                5 -> {
                    item {
                        OverviewPanel("Participantes") {
                            members.values.forEach { name ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Outlined.Person, null, tint = colors.primary)
                                    Text(name)
                                }
                            }
                        }
                    }
                    item {
                        OverviewPanel("Dados e sincronização") {
                            Text(state.optString("server", "Somente neste aparelho"), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { editServer = true }) { Text(if (state.has("token")) "Alterar URL do servidor" else "Conectar ao servidor") }
                            val lastSync = state.optLong("synced_at")
                            val date = java.text.SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale.forLanguageTag("pt-BR"))
                            Text(if (!state.has("token")) "Ao conectar, os registros locais serão compartilhados com a casa." else if (lastSync == 0L) "Aguardando primeira sincronização"
                                else "Última sincronização: " + date.format(java.util.Date(lastSync)))
                            OutlinedButton(onClick = { export.launch("gastos-da-casa.csv") }, enabled = state.has("token") && !busy) {
                                Text("Exportar CSV")
                            }
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Categorias", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold)
                            Button(onClick = { form = newForm("category") }, enabled = !busy) {
                                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                                Text(" Nova categoria")
                            }
                        }
                    }
                    items(categories.entries.toList()) { (id, name) ->
                        Surface(onClick = { form = records[id] }, enabled = !busy && id !in pendingIds,
                            shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
                            color = colors.surface) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                IconButton(onClick = {
                                    favorites = if (id in favorites) favorites - id else favorites + id
                                    settings.edit().putStringSet("favorites", favorites).apply()
                                }) {
                                    Icon(if (id in favorites) Icons.Outlined.Star else Icons.Outlined.FavoriteBorder,
                                        if (id in favorites) "Remover dos atalhos" else "Fixar nos atalhos")
                                }
                                if (id in pendingIds) Text("Pendente", style = MaterialTheme.typography.labelSmall)
                                else Icon(Icons.Outlined.Edit, "Editar categoria", Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        if (tab == 2 && categories.isNotEmpty() && members.containsKey(self)) {
            Button(onClick = { chooseBill = true }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 48.dp),
                shape = MaterialTheme.shapes.medium) {
                Icon(Icons.Outlined.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("Nova conta", fontWeight = FontWeight.Bold)
            }
        } else if (tab < 3 && categories.isNotEmpty() && members.containsKey(self)) {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp), horizontalArrangement = Arrangement.End) {
                ExtendedFloatingActionButton(onClick = { if (!busy) quick = newForm("expense") },
                    icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("Gasto") },
                    containerColor = colors.primary, contentColor = colors.onPrimary)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
            dashboardTabs.forEachIndexed { index, title ->
                NavigationBarItem(selected = tab == index, onClick = { tab = index },
                    icon = { Icon(dashboardIcons[index], null) }, label = { Text(title, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = colors.primary,
                        selectedIconColor = colors.onPrimary, selectedTextColor = colors.primary))
            }
        }

        paymentToConfirm?.let { payment ->
            AlertDialog(onDismissRequest = { paymentToConfirm = null },
                title = { Text("Confirmar pagamento") },
                text = { Text("Marcar ${payment.optString("name").ifBlank { "esta conta" }} como paga por ${money(payment.optLong("amount_cents"))}?") },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        execute(onSuccess = { paymentToConfirm = null }) { household.enqueue(listOf(payment)) }
                    }) { Text("Confirmar pagamento") }
                },
                dismissButton = { TextButton(onClick = { paymentToConfirm = null }) { Text("Cancelar") } })
        }
        if (editServer) {
            var address by remember { mutableStateOf(state.optString("server")) }
            AlertDialog(onDismissRequest = { if (!busy) editServer = false },
                title = { Text("Alterar URL do servidor") },
                text = { Column {
                    Field(address, { address = it }, "URL HTTPS do servidor")
                    if (message.isNotBlank()) Text(message, color = colors.error)
                } },
                confirmButton = {
                    TextButton(enabled = !busy && address.isNotBlank(), onClick = {
                        execute(onSuccess = { editServer = false }) { household.changeServer(address) }
                    }) { Text("Verificar e salvar") }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { editServer = false }) { Text("Cancelar") } })
        }
        if (editLimit) {
            var input by remember(month) { mutableStateOf(if (limit == 0L) "" else java.math.BigDecimal.valueOf(limit, 2).toPlainString().replace('.', ',')) }
            val amount = cents(input)
            fun saveLimit(value: Long) {
                settings.edit().putLong("limit_$month", value).apply()
                limit = value
                editLimit = false
            }
            AlertDialog(onDismissRequest = { editLimit = false }, title = { Text("Limite de ${monthTitle(month)}") },
                text = { Field(input, { input = it }, "Valor em reais", decimal = true) },
                confirmButton = { TextButton(onClick = { amount?.let(::saveLimit) }, enabled = amount != null && amount > 0) { Text("Salvar") } },
                dismissButton = { TextButton(onClick = { if (limit > 0) saveLimit(0) else editLimit = false }) {
                    Text(if (limit > 0) "Remover limite" else "Cancelar")
                } })
        }
        if (chooseBill) {
            BillTypeSheet(onClose = { chooseBill = false }, onSelect = { kind ->
                chooseBill = false
                showPaidBills = false
                form = newForm(kind)
            })
        }

        quick?.let { draft ->
            QuickExpenseSheet(draft, categories, categoryUsage, favorites, members,
                enabled = !busy, onClose = { quick = null },
                onSave = { updated -> execute(onSuccess = {
                    quick = null
                    syncAfterSave()
                }) { household.enqueue(listOf(updated)) } },
                onDetails = { updated -> quick = null; form = updated })
        }

        form?.let { row ->
            RecordEditor(row, categories, categoryUsage, favorites, members, self, onClose = { form = null },
                onSave = { updated, remind ->
                    execute(onSuccess = {
                        if (remind != null) {
                            settings.edit().putBoolean("remind_" + updated.getString("id"), remind).apply()
                            if (remind && android.os.Build.VERSION.SDK_INT >= 33)
                                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                        form = null
                        syncAfterSave()
                    }) { household.enqueue(listOf(updated)) }
                },
                reminder = if (row.optString("kind") in listOf("bill", "recurring", "loan", "installment") && row.optString("paid_on").isEmpty())
                    settings.getBoolean("remind_" + row.getString("id"), false) else null,
                onPay = if (row.getString("id") !in pendingIds && row.optString("paid_on").isEmpty() &&
                    row.optString("kind") in listOf("bill", "installment") && row.optLong("amount_cents") > 0) ({
                    execute(onSuccess = { form = null }) {
                        household.enqueue(listOf(JSONObject(row.toString())
                            .put("paid_on", today().toString()).put("paid_by", self)))
                    }
                }) else null,
                onDelete = if (row.optLong("version") > 0 && row.optString("kind") !in listOf("loan", "installment")) ({
                    form = null
                    if (row.optString("kind") == "expense") deleted = row
                    execute { household.enqueue(listOf(JSONObject(row.toString()).put("deleted", true))) }
                }) else null
            )
        }
    }
}



private fun describeChange(row: JSONObject): String {
    if (row.optBoolean("deleted")) return "excluído"
    return listOf(row.optString("name"), money(row.optLong("amount_cents")),
        row.optString("paid_on").ifEmpty { row.optString("due_on") })
        .filter(String::isNotBlank).joinToString(" · ")
}

@Composable
private fun LedgerRow(row: JSONObject, categories: Map<String, String>, members: Map<String, String>,
    edit: (() -> Unit)? = null, pay: (() -> Unit)? = null, emphasizeDue: Boolean = false, showDate: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val category = categories[row.optString("category")].orEmpty()
    val amount = row.optLong("amount_cents")
    val paidOn = row.optString("paid_on")
    val date = paidOn.ifEmpty { row.optString("due_on") }
    val overdue = paidOn.isEmpty() && date.isNotEmpty() && date < today().toString()
    OutlinedCard(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.outlinedCardColors(containerColor = when {
            emphasizeDue && overdue -> colors.errorContainer
            emphasizeDue -> colors.tertiaryContainer
            else -> colors.surface
        }),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f))) {
        Column {
            Row(Modifier.fillMaxWidth().then(if (edit == null) Modifier else Modifier.clickable(onClickLabel = "Editar", onClick = edit)).padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = MaterialTheme.shapes.small,
                    color = when {
                        overdue -> colors.errorContainer
                        paidOn.isEmpty() -> colors.tertiaryContainer
                        else -> colors.primaryContainer
                    },
                    contentColor = when {
                        overdue -> colors.onErrorContainer
                        paidOn.isEmpty() -> colors.onTertiaryContainer
                        else -> colors.onPrimaryContainer
                    }) {
                    Icon(categoryIcon(category), null,
                        Modifier.padding(9.dp).size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    val name = row.optString("name").ifBlank { category.ifBlank { "Movimentação" } }
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val dateLabel = if (!showDate) "" else if (!emphasizeDue) shortDate(date)
                        else (if (overdue) "Venceu em " else "Vence em ") + dateWithMonth(date)
                    Text(listOf(dateLabel, category.takeUnless { it == name }.orEmpty(),
                        members[row.optString("paid_by").ifEmpty { row.optString("responsible_id") }].orEmpty()).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Text(if (amount == 0L) "A confirmar" else money(amount), style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold)
                if (edit != null) {
                    var menu by remember(row.optString("id")) { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Ações do lançamento") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Editar lançamento") }, onClick = { menu = false; edit() })
                        }
                    }
                }
            }
            if (pay != null) TextButton(onClick = pay, modifier = Modifier.align(Alignment.End).padding(end = 6.dp)) {
                Text("Marcar como paga")
            }
        }
    }
}

@Composable
internal fun Field(value: String, set: (String) -> Unit, label: String, decimal: Boolean = false) {
    OutlinedTextField(value, set, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Text))
}

@Composable
internal fun Picker(label: String, value: String, options: Map<String, String>, filled: Boolean = false, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        if (filled) {
            FilledTonalButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Text(if (value.isEmpty()) label else options[value] ?: label, Modifier.weight(1f), maxLines = 1)
                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp))
            }
        } else {
            OutlinedButton(onClick = { expanded = true }) {
                Text(options[value]?.let { selected -> "$label · $selected" } ?: label)
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { select(id); expanded = false })
            }
        }
    }
}

@Composable
private fun RecordEditor(initial: JSONObject, categories: Map<String, String>, usage: Map<String, Int>,
    favorites: Set<String>, members: Map<String, String>,
    self: String, onClose: () -> Unit, onSave: (JSONObject, Boolean?) -> Unit, reminder: Boolean?, onPay: (() -> Unit)?, onDelete: (() -> Unit)?) {
    var remind by remember(initial) { mutableStateOf(reminder ?: false) }
    val kind = initial.getString("kind")
    var name by remember(initial) { mutableStateOf(initial.optString("name")) }
    var value by remember(initial) { mutableStateOf(initial.optLong("amount_cents").takeIf { it > 0 }
        ?.let { java.math.BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') }.orEmpty()) }
    var category by remember(initial) { mutableStateOf(initial.optString("category")) }
    var due by remember(initial) { mutableStateOf(initial.optString("due_on").ifEmpty { today().toString() }) }
    var paid by remember(initial) { mutableStateOf(initial.optString("paid_on").ifEmpty { today().toString() }) }
    var payer by remember(initial) { mutableStateOf(initial.optString("paid_by").ifEmpty { self }) }
    var method by remember(initial) { mutableStateOf(initial.optString("method")) }
    var responsible by remember(initial) { mutableStateOf(initial.optString("responsible_id")) }
    var card by remember(initial) { mutableStateOf(initial.optString("card")) }
    var principal by remember(initial) { mutableStateOf(initial.optLong("principal_cents").takeIf { it > 0 }
        ?.let { java.math.BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') }.orEmpty()) }
    var count by remember(initial) { mutableStateOf(initial.optInt("installments", 1).toString()) }
    val editing = initial.optLong("version") > 0
    var choosingCategory by remember(initial) { mutableStateOf(false) }
    var error by remember(initial) { mutableStateOf("") }
    val credit = kind == "expense" && method == "credit"
    val pending = credit && (initial.optLong("version") == 0L || initial.optString("paid_on").isEmpty()) ||
        kind != "expense" && initial.optString("paid_on").isEmpty()
    val needsDue = kind in listOf("bill", "recurring", "loan", "installment") || credit
    val title = mapOf("expense" to "gasto", "bill" to "conta", "recurring" to "conta mensal",
        "loan" to "empréstimo", "installment" to "parcela", "category" to "categoria").getValue(kind)
    val colors = MaterialTheme.colorScheme
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Voltar") }
                    Text(if (editing) "Editar " + title else (if (kind in listOf("expense", "loan")) "Novo " else "Nova ") + title,
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (kind != "category") {
                        Surface(Modifier.fillMaxWidth(), color = colors.primaryContainer,
                            shape = MaterialTheme.shapes.large) {
                            Box(Modifier.padding(12.dp)) {
                                Field(value, { value = it }, if (kind == "loan") "Valor da parcela" else "Valor em reais", true)
                            }
                        }
                        Text("Categoria", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(onClick = { choosingCategory = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(categoryIcon(categories[category].orEmpty()), null)
                            Spacer(Modifier.width(8.dp))
                            Text(categories[category] ?: "Escolher categoria", Modifier.weight(1f))
                            Icon(Icons.Outlined.KeyboardArrowRight, null)
                        }
                    }
                    Field(name, { name = it }, if (kind == "expense") "Descrição" else "Nome")
                    if (!pending && kind != "category") {
                        CalendarField("Data do pagamento", paid) { paid = it }
                        Picker("Quem pagou", payer, members) { payer = it }
                    } else if (kind != "category") {
                        Picker("Pessoa responsável", responsible, mapOf("" to "Sem responsável") + members) { responsible = it }
                    }
                    if (kind in listOf("expense", "bill", "installment", "recurring")) {
                        Picker("Forma de pagamento", method, mapOf("" to "Não informada", "pix" to "Pix", "cash" to "Dinheiro",
                            "debit" to "Débito", "credit" to "Crédito", "boleto" to "Boleto", "other" to "Outra")) { method = it }
                        if (credit) Field(card, { card = it }, "Cartão")
                    }
                    if (needsDue && (kind != "recurring" || initial.optLong("version") == 0L)) {
                        CalendarField("Vencimento", due) { due = it }
                    }
                    if (kind == "loan") {
                        if (editing) Text("$count parcelas")
                        else Field(count, { count = it }, "Quantidade de parcelas", true)
                        Field(principal, { principal = it }, "Valor recebido (opcional)", true)
                    }
                    if (reminder != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Avisar um dia antes", Modifier.weight(1f))
                        Switch(checked = remind, onCheckedChange = { remind = it })
                    }
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    onPay?.let { markPaid ->
                        var confirmPayment by remember(initial) { mutableStateOf(false) }
                        TextButton(onClick = { if (confirmPayment) markPaid() else confirmPayment = true }) {
                            Text(if (confirmPayment) "Confirmar pagamento" else "Marcar como paga")
                        }
                    }
                    onDelete?.let { remove ->
                        var confirm by remember { mutableStateOf(false) }
                        TextButton(onClick = { if (confirm) remove() else confirm = true }) {
                            Text(if (confirm) "Confirmar exclusão" else "Excluir")
                        }
                    }
                }
                Button(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), onClick = {
                    val amount = if (value.isBlank()) 0L else cents(value)
                    val installments = count.toIntOrNull()
                    val received = if (principal.isBlank()) 0L else cents(principal)
                    error = when {
                        kind != "expense" && kind != "bill" && kind != "installment" && name.isBlank() -> "Informe o nome."
                        kind != "category" && (amount == null || amount < 0 || (!pending || kind == "expense" || kind == "loan") && amount == 0L) -> "Informe um valor válido."
                        kind != "category" && category.isEmpty() -> "Escolha uma categoria."
                        needsDue && runCatching { LocalDate.parse(due) }.isFailure -> "Informe o vencimento no formato AAAA-MM-DD."
                        !pending && kind != "category" && runCatching { LocalDate.parse(paid) }.isFailure -> "Informe uma data de pagamento válida."
                        credit && card.isBlank() -> "Informe o cartão."
                        kind == "loan" && (received == null || received < 0) -> "Informe um valor recebido válido."
                        kind == "loan" && (installments == null || installments !in 1..120) -> "Informe entre 1 e 120 parcelas."
                        else -> ""
                    }
                    if (error.isEmpty()) {
                        val updated = JSONObject(initial.toString()).put("name", name.trim())
                        if (kind != "category") updated.put("category", category).put("amount_cents", amount)
                            .put("due_on", if (needsDue) due else "").put("paid_on", if (pending) "" else paid)
                            .put("paid_by", if (pending) "" else payer)
                            .put("responsible_id", responsible)
                        if (kind in listOf("expense", "bill", "installment", "recurring")) updated.put("method", method)
                        if (kind == "expense") updated.put("card", if (credit) card.trim() else "")
                        if (kind == "loan") updated.put("installments", installments).put("principal_cents", received)
                        onSave(updated, reminder?.let { remind })
                    }
                }) { Text(if (editing) "Salvar alterações" else "Salvar") }
            }
        }
    }
    if (choosingCategory) AlertDialog(onDismissRequest = { choosingCategory = false },
        title = { Text("Escolher categoria") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()).imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CategoryGrid(categories, usage, favorites, category) {
                    category = it
                    choosingCategory = false
                }
            }
        }, confirmButton = { TextButton(onClick = { choosingCategory = false }) { Text("Fechar") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarField(label: String, value: String, onChange: (String) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(shortDate(value))
        }
        Icon(Icons.Outlined.DateRange, null)
    }
    if (choosing) {
        val date = runCatching { LocalDate.parse(value) }.getOrDefault(today())
        val picker = rememberDatePickerState(initialSelectedDateMillis = date.toEpochDay() * 86_400_000L)
        DatePickerDialog(onDismissRequest = { choosing = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { onChange(LocalDate.ofEpochDay(it / 86_400_000L).toString()) }
                    choosing = false
                }) { Text("Confirmar") }
            }, dismissButton = { TextButton(onClick = { choosing = false }) { Text("Cancelar") } }) {
            DatePicker(picker, showModeToggle = false)
        }
    }
}

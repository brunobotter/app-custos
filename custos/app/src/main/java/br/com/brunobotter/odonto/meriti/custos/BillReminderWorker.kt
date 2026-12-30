package br.com.brunobotter.odonto.meriti.custos

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class BillReminderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val state = Household(applicationContext).read()
        if (!state.has("member_id")) return Result.success()
        val settings = applicationContext.getSharedPreferences(
            "dashboard_" + state.getString("member_id"), Context.MODE_PRIVATE
        )
        val records = mutableMapOf<String, JSONObject>()
        val snapshot = state.optJSONObject("snapshot")?.optJSONObject("records")
        snapshot?.keys()?.forEach { records[it] = snapshot.getJSONObject(it) }
        val queue = state.optJSONArray("queue") ?: JSONArray()
        for (i in 0 until queue.length()) {
            val pending = queue.getJSONObject(i).getJSONArray("records")
            for (j in 0 until pending.length()) {
                val row = pending.getJSONObject(j)
                records[row.getString("id")] = row
            }
        }
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Vencimentos", NotificationManager.IMPORTANCE_DEFAULT))
        if (!manager.areNotificationsEnabled()) return Result.success()
        checkChallenges(manager, records)
        val tomorrow = today().plusDays(1).toString()
        records.forEach { (id, row) ->
            if (row.optBoolean("deleted") || row.optString("paid_on").isNotEmpty()) {
                manager.cancel(id, 0)
                return@forEach
            }
            if (row.optString("kind") !in listOf("bill", "installment") || row.optString("due_on") != tomorrow)
                return@forEach
            val parent = row.optString("parent_id")
            val enabled = if (settings.contains("remind_" + id)) settings.getBoolean("remind_" + id, false)
                else parent.isNotEmpty() && records[parent]?.optBoolean("deleted") != true &&
                    settings.getBoolean("remind_" + parent, false)
            if (!enabled) {
                manager.cancel(id, 0)
                return@forEach
            }
            if (settings.getString("notified_" + id, "") == tomorrow) return@forEach
            val intent = Intent(applicationContext, MainActivity::class.java)
                .setData(Uri.fromParts("custos-bill", id, null))
                .putExtra("bill_id", id)
            val tap = PendingIntent.getActivity(applicationContext, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            val reminder = NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Conta vence amanhã")
                .setContentText(row.optString("name").ifBlank { "Toque para conferir o vencimento." })
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            manager.notify(id, 0, reminder)
            settings.edit().putString("notified_" + id, tomorrow).apply()
        }
        return Result.success()
    }

    private fun checkChallenges(manager: NotificationManager, records: Map<String, JSONObject>) {
        val prefs = applicationContext.getSharedPreferences("challenge_reminders", Context.MODE_PRIVATE)
        val now = java.time.ZonedDateTime.now(java.time.ZoneId.of("America/Sao_Paulo"))
        val day = now.toLocalDate()
        val channel = "savings"
        manager.createNotificationChannel(NotificationChannel(channel, "Desafios", NotificationManager.IMPORTANCE_DEFAULT))
        val deposits = records.values.filter { it.optString("kind") == "reserve" && it.optString("paid_on").isNotEmpty() }
            .groupBy { it.optString("parent_id") }
        for ((id, plan) in records) {
            if (plan.optString("kind") != "challenge") continue
            val time = prefs.getString(id, "").orEmpty()
            val paid = deposits[id].orEmpty()
            if (time.isEmpty() || day.toString() !in plan.getString("due_on")..plan.getString("end_on") ||
                (plan.optBoolean("weekdays") && day.dayOfWeek.value > 5) ||
                paid.any { it.optString("paid_on") == day.toString() } ||
                paid.sumOf { it.optLong("amount_cents") } >= plan.getLong("amount_cents")) {
                manager.cancel(id, 1)
                continue
            }
            if (now.toLocalTime() < java.time.LocalTime.parse(time) || prefs.getString("sent_$id", "") == day.toString()) continue
            val intent = Intent(applicationContext, MainActivity::class.java)
                .setData(Uri.fromParts("custos-challenge", id, null)).putExtra("bill_id", "challenges")
            manager.notify(id, 1, NotificationCompat.Builder(applicationContext, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(plan.getString("name"))
                .setContentText("Ainda não houve reserva hoje. Quer sortear um valor?")
                .setContentIntent(PendingIntent.getActivity(applicationContext, 0, intent, PendingIntent.FLAG_IMMUTABLE))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).build())
            prefs.edit().putString("sent_$id", day.toString()).apply()
        }
    }

    companion object {
        private const val CHANNEL = "bill-due"
        internal fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                CHANNEL, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<BillReminderWorker>(15, TimeUnit.MINUTES).build()
            )
        }
    }
}

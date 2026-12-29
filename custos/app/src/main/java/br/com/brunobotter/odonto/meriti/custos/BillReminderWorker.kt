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
        if (!state.has("token")) return Result.success()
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

    companion object {
        private const val CHANNEL = "bill-due"
        internal fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                CHANNEL, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<BillReminderWorker>(4, TimeUnit.HOURS).build()
            )
        }
    }
}

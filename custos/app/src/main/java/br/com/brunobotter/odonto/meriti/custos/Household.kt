package br.com.brunobotter.odonto.meriti.custos

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import android.os.SystemClock
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

private const val SYNC_TAG = "CustosSync"

internal class ApiError(val status: Int, message: String) : IOException(message)

internal class Household(private val context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "household.json"))

    fun read(): JSONObject = synchronized(fileLock) {
        try {
            JSONObject(file.readFully().toString(Charsets.UTF_8)).apply {
                if (BuildConfig.DEBUG && optString("server") == "http://10.0.2.2:8080") {
                    put("server", "http://10.0.2.2:8085")
                }
            }
        } catch (_: java.io.FileNotFoundException) {
            JSONObject()
        }
    }

    private fun save(state: JSONObject) {
        val stream = file.startWrite()
        try {
            stream.write(state.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun request(state: JSONObject, path: String, body: JSONObject? = null): String {
        val trace = UUID.randomUUID().toString()
        val started = SystemClock.elapsedRealtime()
        val method = if (body == null) "GET" else "POST"
        val url = URI(state.getString("server") + path).toURL()
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("X-Request-ID", trace)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            state.optString("token").takeIf { it.isNotEmpty() }?.let {
                connection.setRequestProperty("Authorization", "Bearer $it")
            }
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            Log.d(SYNC_TAG, "http start method=$method route=$path request_id=$trace")
            val status = connection.responseCode
            Log.i(SYNC_TAG, "http method=$method route=$path status=$status duration_ms=${SystemClock.elapsedRealtime() - started} request_id=$trace")
            if (status !in 200..299) {
                val error = connection.errorStream?.bufferedReader()?.use { it.readText() }
                val message = runCatching { JSONObject(error.orEmpty()).getString("error") }.getOrNull()
                throw ApiError(status, message ?: "Servidor retornou HTTP $status")
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (error: IOException) {
            if (error !is ApiError) Log.w(SYNC_TAG, "http failed method=$method route=$path type=${error.javaClass.simpleName} duration_ms=${SystemClock.elapsedRealtime() - started} request_id=$trace")
            throw error
        } finally {
            connection.disconnect()
        }
    }

    fun initialize(): JSONObject = synchronized(fileLock) {
        val state = read()
        if (!state.has("member_id")) {
            val id = UUID.randomUUID().toString()
            val category = JSONObject().put("id", UUID.randomUUID().toString())
                .put("version", 0).put("kind", "category").put("name", "Outros")
            state.put("member_id", id).put("snapshot", JSONObject()
                .put("members", JSONObject().put(id, "Eu")).put("records", JSONObject()))
                .put("queue", JSONArray().put(operation(listOf(category))))
            save(state)
        }
        state
    }

    private fun join(server: String) {
        val uri = URI(server.trim().trimEnd('/'))
        require(uri.host != null && uri.userInfo == null && uri.path.isEmpty() &&
            uri.query == null && uri.fragment == null &&
            (uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http" &&
                uri.host in listOf("10.0.2.2", "127.0.0.1", "localhost")))) {
            "Informe a URL HTTPS do servidor. No emulador, use http://10.0.2.2:8085."
        }
        val state = JSONObject().put("server", uri.toString())
        val response = JSONObject(request(state, "/v1/join",
            JSONObject().put("name", android.os.Build.MODEL.take(24).ifBlank { "Celular" })))
        state.put("token", response.getString("token")).put("member_id", response.getString("member_id"))
        val snapshot = JSONObject(request(state, "/v1/sync"))
        synchronized(fileLock) {
            val local = read()
            val old = local.getString("member_id")
            val member = state.getString("member_id")
            val queue = local.getJSONArray("queue")
            val first = queue.getJSONObject(0).getJSONArray("records").getJSONObject(0)
            val other = snapshot.getJSONObject("records").entries().map { it.second as JSONObject }
                .firstOrNull { it.optString("kind") == "category" && !it.optBoolean("deleted") && it.optString("name") == "Outros" }
            if (other != null) queue.remove(0)
            queue.objects().forEach { op ->
                op.getJSONArray("records").objects().forEach { row ->
                    for (field in listOf("paid_by", "responsible_id", "created_by"))
                        if (row.optString(field) == old) row.put(field, member)
                    if (other != null && row.optString("category") == first.getString("id"))
                        row.put("category", other.getString("id"))
                    if (other != null && row.optString("id") == first.getString("id"))
                        row.put("id", other.getString("id")).put("version", other.getLong("version"))
                }
            }
            save(state.put("snapshot", snapshot).put("queue", queue))
        }
        schedule()
    }

    fun changeServer(address: String) {
        if (!read().has("token")) return join(address)
        val uri = URI(address.trim().trimEnd('/'))
        require(uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
            uri.path.isEmpty() && uri.query == null && uri.fragment == null) {
            "Informe o endereço HTTPS do servidor, sem /health."
        }
        val current = read()
        val generation = current.optJSONObject("snapshot")?.optString("generation").orEmpty()
        require(generation.isNotEmpty()) { "Sincronize com o servidor atual antes de trocar o endereço." }
        val candidate = JSONObject(current.toString()).put("server", uri.toString())
        val snapshot = JSONObject(request(candidate, "/v1/sync"))
        require(snapshot.optString("generation") == generation &&
            snapshot.optString("member_id") == current.getString("member_id")) {
            "O endereço informado não aponta para a mesma base e sessão."
        }
        synchronized(fileLock) {
            val latest = read()
            check(latest.optString("server") == current.optString("server") &&
                latest.optString("token") == current.optString("token")) {
                "A sessão mudou durante a verificação. Tente novamente."
            }
            save(latest.put("server", uri.toString()))
        }
        schedule()
    }

    fun enqueue(records: List<JSONObject>) {
        synchronized(fileLock) {
            val state = read()
            val queue = state.optJSONArray("queue") ?: JSONArray()
            if (!state.has("token") || records.any { it.optString("kind") == "reserve" }) {
                val latest = queue.objects().flatMap { it.getJSONArray("records").objects() }
                    .associateBy { it.getString("id") }
                records.forEach { row ->
                    latest[row.getString("id")]?.let { row.put("version", it.optLong("version") + 1) }
                }
            }
            queue.put(operation(records))
            save(state.put("queue", queue))
        }
        schedule()
    }

    fun resolve(keepLocal: Boolean) {
        synchronized(fileLock) {
            val state = read()
            val queue = state.getJSONArray("queue")
            if (keepLocal) {
                val remote = state.getJSONObject("snapshot").getJSONObject("records")
                val changes = queue.getJSONObject(0).getJSONArray("records").objects().map { local ->
                    val current = remote.optJSONObject(local.getString("id"))
                    require(current?.optBoolean("deleted") != true) { "O registro foi excluído no servidor." }
                    local.put("version", current?.optLong("version") ?: 0)
                }
                queue.put(0, operation(changes))
            } else {
                queue.remove(0)
            }
            save(state.put("error", ""))
        }
        schedule()
    }

    fun schedule() {
        if (!read().has("token")) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("household-sync",
            ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun sync(retryRejected: Boolean = false): Unit = synchronized(syncLock) {
        if (retryRejected) {
            synchronized(fileLock) {
                val state = read()
                if (state.optInt("status") == 400 && state.optString("error").isNotEmpty()) {
                    save(state.put("error", "").apply { remove("status") })
                }
            }
        }
        val start = read()
        if (!start.has("token") || start.optString("error").isNotEmpty()) {
            Log.i(SYNC_TAG, "sync skipped authenticated=${start.has("token")} blocked=${start.optString("error").isNotEmpty()} status=${start.optInt("status")}")
            return
        }
        Log.i(SYNC_TAG, "sync start pending=${start.optJSONArray("queue")?.length() ?: 0}")
        while (true) {
            val operation = read().optJSONArray("queue")?.optJSONObject(0)
            if (operation == null) {
                val snapshot = try {
                    JSONObject(request(start, "/v1/sync"))
                } catch (error: ApiError) {
                    if (error.status != 401) throw error
                    synchronized(fileLock) {
                        save(read().put("error", error.message).put("status", error.status))
                    }
                    return
                }
                synchronized(fileLock) {
                    save(read().put("snapshot", snapshot).put("synced_at", System.currentTimeMillis()))
                }
                return
            }
            try {
                request(start, "/v1/sync", operation)
            } catch (error: ApiError) {
                if (error.status !in listOf(400, 401, 409)) throw error
                val snapshot = if (error.status == 409) JSONObject(request(start, "/v1/sync")) else null
                synchronized(fileLock) {
                    val state = read().put("error", error.message).put("status", error.status)
                    if (snapshot != null) state.put("snapshot", snapshot)
                    save(state)
                }
                return
            }
            // Keep the operation until the refreshed snapshot is also durable.
            val snapshot = JSONObject(request(start, "/v1/sync"))
            synchronized(fileLock) {
                val state = read()
                state.getJSONArray("queue").remove(0)
                save(state.put("snapshot", snapshot).put("synced_at", System.currentTimeMillis()))
            }
        }
    }

    private fun operation(records: List<JSONObject>) = JSONObject()
        .put("operation_id", UUID.randomUUID().toString()).put("records", JSONArray(records))

    private companion object {
        val fileLock = Any()
        val syncLock = Any()
    }
}

class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Log.i(SYNC_TAG, "worker start attempt=$runAttemptCount")
            Household(applicationContext).sync()
            Log.i(SYNC_TAG, "worker finished")
            Result.success()
        } catch (error: IOException) {
            Log.w(SYNC_TAG, "worker retry type=${error.javaClass.simpleName} attempt=$runAttemptCount")
            Result.retry()
        } catch (_: org.json.JSONException) {
            Log.e(SYNC_TAG, "worker failed invalid_json")
            Result.failure()
        }
    }
}

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
internal fun JSONObject.entries() = keys().asSequence().map { it to get(it) }.toList()

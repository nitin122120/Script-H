package com.projectd0x.notebook

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Offline, append-only diagnostics. Each JSONL event carries a session/event ID,
 * wall-clock and monotonic timestamps, thread and process metadata.
 *
 * Document text and source-document bytes are excluded by default. The renderer
 * records structural information, style choices, offsets, geometry and errors.
 */
object D0xDiagnostics {
    private const val MAX_LOG_BYTES = 12L * 1024L * 1024L
    private const val MAX_FIELD_CHARS = 24_000
    private val lock = Any()
    private val pending = ArrayDeque<String>()
    private var sequence = 0L
    @Volatile private var eventFile: File? = null
    @Volatile private var previousFile: File? = null
    @Volatile private var sessionId: String = UUID.randomUUID().toString()
    @Volatile private var appVersion: String = "unknown"
    @Volatile private var storageFailure: String? = null
    @Volatile private var sessionStartWallMs: Long = System.currentTimeMillis()
    @Volatile private var sessionStartElapsedMs: Long = SystemClock.elapsedRealtime()

    fun initialize(context: Context, version: String) {
        synchronized(lock) {
            appVersion = version
            runCatching {
                val directory = File(context.applicationContext.filesDir, "diagnostics")
                check(directory.exists() || directory.mkdirs()) { "Cannot create diagnostics directory." }
                eventFile = File(directory, "events.jsonl")
                previousFile = File(directory, "events-previous.jsonl")
                if ((eventFile?.length() ?: 0L) > MAX_LOG_BYTES) rotateLocked()
                val queuedBeforeInitialization = pending.toList()
                pending.clear()
                queuedBeforeInitialization.forEach { appendLocked(it) }
            }.onFailure {
                storageFailure = it.stackTraceToString().take(MAX_FIELD_CHARS)
            }
            recordLocked("DIAGNOSTICS_INITIALIZED", mapOf(
                "appVersion" to appVersion,
                "sessionId" to sessionId,
                "previousLogAvailable" to (previousFile?.exists() == true),
                "storageFailure" to storageFailure
            ))
        }
    }

    fun record(event: String, vararg fields: Pair<String, Any?>) {
        val values = LinkedHashMap<String, Any?>()
        fields.forEach { values[it.first] = it.second }
        synchronized(lock) {
            val line = createEventLine(event, values)
            if (eventFile == null) {
                if (pending.size >= 2_000) pending.removeFirst()
                pending.addLast(line)
            } else {
                appendLocked(line)
            }
        }
    }

    fun recordFailure(event: String, error: Throwable, vararg fields: Pair<String, Any?>) {
        val values = LinkedHashMap<String, Any?>()
        fields.forEach { values[it.first] = it.second }
        values["exceptionType"] = error.javaClass.name
        values["exceptionMessage"] = error.message
        values["stackTrace"] = error.stackTraceToString().take(MAX_FIELD_CHARS)
        synchronized(lock) {
            val line = createEventLine(event, values)
            if (eventFile == null) {
                if (pending.size >= 2_000) pending.removeFirst()
                pending.addLast(line)
            } else appendLocked(line)
        }
    }

    private fun recordLocked(event: String, fields: Map<String, Any?>) {
        val line = createEventLine(event, fields)
        if (eventFile == null) pending.addLast(line) else appendLocked(line)
    }

    private fun createEventLine(event: String, fields: Map<String, Any?>): String {
        sequence++
        val now = System.currentTimeMillis()
        val json = JSONObject()
        json.put("schemaVersion", 1)
        json.put("sessionId", sessionId)
        json.put("sequence", sequence)
        json.put("eventId", UUID.randomUUID().toString())
        json.put("timestampUtc", utcTimestamp(now))
        json.put("wallTimeMs", now)
        json.put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
        json.put("thread", Thread.currentThread().name)
        json.put("pid", Process.myPid())
        json.put("appVersion", appVersion)
        json.put("event", event)
        val payload = JSONObject()
        fields.forEach { (key, value) -> payload.put(key, jsonValue(value)) }
        json.put("data", payload)
        return json.toString()
    }

    private fun jsonValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is JSONObject, is JSONArray, is String, is Number, is Boolean -> value
        is Throwable -> value.stackTraceToString().take(MAX_FIELD_CHARS)
        is Map<*, *> -> JSONObject().apply {
            value.forEach { (key, nested) -> if (key != null) put(key.toString(), jsonValue(nested)) }
        }
        is Iterable<*> -> JSONArray().apply { value.forEach { put(jsonValue(it)) } }
        is Array<*> -> JSONArray().apply { value.forEach { put(jsonValue(it)) } }
        is IntArray -> JSONArray().apply { value.forEach { put(it) } }
        is LongArray -> JSONArray().apply { value.forEach { put(it) } }
        is FloatArray -> JSONArray().apply { value.forEach { put(it) } }
        else -> value.toString().take(MAX_FIELD_CHARS)
    }

    private fun appendLocked(line: String) {
        val target = eventFile ?: return
        runCatching {
            if (target.length() + line.length + 1L > MAX_LOG_BYTES) rotateLocked()
            val active = eventFile ?: return
            FileOutputStream(active, true).bufferedWriter(Charsets.UTF_8).use {
                it.append(line).append('\n')
            }
            storageFailure = null
        }.onFailure {
            storageFailure = it.stackTraceToString().take(MAX_FIELD_CHARS)
            if (pending.size >= 2_000) pending.removeFirst()
            pending.addLast(line)
        }
    }

    private fun rotateLocked() {
        val current = eventFile ?: return
        val previous = previousFile ?: return
        if (previous.exists()) previous.delete()
        if (current.exists() && !current.renameTo(previous)) {
            throw IllegalStateException("Unable to rotate the diagnostic event log.")
        }
        if (!current.createNewFile() && !current.exists()) {
            throw IllegalStateException("Unable to create a fresh diagnostic event log.")
        }
    }

    fun eventCount(): Int = synchronized(lock) {
        val file = eventFile ?: return@synchronized pending.size
        if (!file.exists()) 0 else file.useLines { lines -> lines.count() } + pending.size
    }

    fun recentEvents(limit: Int = 30): String = synchronized(lock) {
        val fileLines = eventFile?.takeIf { it.exists() }?.useLines { it.toList() }.orEmpty()
        val all = (fileLines + pending.toList()).takeLast(limit.coerceIn(1, 200))
        all.joinToString("\n") { line ->
            runCatching {
                val item = JSONObject(line)
                val data = item.optJSONObject("data") ?: JSONObject()
                val summary = data.keys().asSequence()
                    .map { key -> key + "=" + data.opt(key) }
                    .take(6).joinToString(" ")
                item.optString("timestampUtc") + " " + item.optString("event") + " " + summary
            }.getOrDefault(line.take(500))
        }.ifBlank { "No diagnostic events recorded yet." }
    }

    fun summary(): String = synchronized(lock) {
        val currentLines = eventFile?.takeIf { it.exists() }?.useLines { it.toList() }.orEmpty()
        val all = currentLines + pending.toList()
        val counts = linkedMapOf<String, Int>()
        all.forEach { line ->
            runCatching {
                val name = JSONObject(line).optString("event", "UNKNOWN")
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        buildString {
            append("SESSION: ").append(sessionId).append('\n')
            append("APP VERSION: ").append(appVersion).append('\n')
            append("EVENTS IN CURRENT LOG: ").append(all.size).append('\n')
            append("LOG SIZE: ").append(eventFile?.length() ?: 0L).append(" bytes").append('\n')
            append("PREVIOUS LOG ROTATED: ").append(previousFile?.exists() == true).append('\n')
            append("EVENT TYPES: ").append(counts.size).append('\n')
            append("STORAGE FAILURE: ").append(storageFailure ?: "none")
        }
    }

    fun exportBundle(context: Context, output: java.io.OutputStream, state: JSONObject) {
        record("DIAGNOSTIC_EXPORT_BEGIN", "source" to "user_requested_bundle")
        record(
            "DIAGNOSTIC_EXPORT_SNAPSHOT_REQUESTED",
            "activeOperations" to state.optJSONObject("operations")?.toString(),
            "documentLoaded" to state.optBoolean("documentLoaded"),
            "importInProgress" to state.optBoolean("importInProgress"),
            "exportInProgress" to state.optBoolean("exportInProgress")
        )

        val zip = ZipOutputStream(output)
        var currentLogBytes = 0L
        var previousLogBytes = 0L
        var snapshotEventCount = 0
        var previousEventCount = 0
        var snapshotSequence = 0L
        var snapshotSessionId = ""
        var snapshotStorageFailure: String? = null
        var previousIncluded = false
        var currentInput: java.io.InputStream? = null
        var previousInput: java.io.InputStream? = null
        var currentLimit = 0L
        var previousLimit = 0L
        var pendingSnapshot: List<String> = emptyList()

        // Capture file handles, exact lengths and pending lines while holding
        // the lock, then release it before writing to the user-selected output.
        // Slow SAF destinations therefore cannot block diagnostic event logging.
        synchronized(lock) {
            snapshotSequence = sequence
            snapshotSessionId = sessionId
            snapshotStorageFailure = storageFailure
            val current = eventFile?.takeIf { it.exists() }
            val previous = previousFile?.takeIf { it.exists() }
            if (current != null) {
                currentLimit = current.length()
                currentInput = current.inputStream().buffered(64 * 1024)
            }
            if (previous != null && previous.length() > 0L) {
                previousLimit = previous.length()
                previousInput = previous.inputStream().buffered(64 * 1024)
            }
            pendingSnapshot = pending.toList()
        }

        fun streamCapturedLog(
            input: java.io.InputStream?,
            limit: Long,
            entryName: String
        ): Pair<Long, Int> {
            if (input == null || limit <= 0L) {
                input?.close()
                return 0L to 0
            }
            var remaining = limit
            var byteCount = 0L
            var lineCount = 0
            zip.putNextEntry(ZipEntry(entryName))
            input.use { source ->
                val buffer = ByteArray(64 * 1024)
                while (remaining > 0L) {
                    val requested = minOf(buffer.size.toLong(), remaining).toInt()
                    val count = source.read(buffer, 0, requested)
                    if (count < 0) break
                    zip.write(buffer, 0, count)
                    byteCount += count
                    remaining -= count
                    for (index in 0 until count) {
                        if (buffer[index] == '\n'.code.toByte()) lineCount++
                    }
                }
            }
            zip.closeEntry()
            return byteCount to lineCount
        }

        try {
            val currentSnapshot = streamCapturedLog(currentInput, currentLimit, "events.jsonl")
            currentInput = null
            currentLogBytes = currentSnapshot.first
            snapshotEventCount = currentSnapshot.second

            if (pendingSnapshot.isNotEmpty()) {
                zip.putNextEntry(ZipEntry("events-pending.jsonl"))
                pendingSnapshot.forEach { line ->
                    val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
                    zip.write(bytes)
                    currentLogBytes += bytes.size
                    snapshotEventCount++
                }
                zip.closeEntry()
            }

            val previousSnapshot = streamCapturedLog(
                previousInput, previousLimit, "events-previous.jsonl"
            )
            previousInput = null
            previousLogBytes = previousSnapshot.first
            previousEventCount = previousSnapshot.second
            previousIncluded = previousEventCount > 0
        } finally {
            runCatching { currentInput?.close() }
            runCatching { previousInput?.close() }
        }

        zip.putNextEntry(ZipEntry("device-environment.json"))
        zip.write(environmentSnapshot(context).toString(2).toByteArray(Charsets.UTF_8))
        zip.closeEntry()

        zip.putNextEntry(ZipEntry("current-app-state.json"))
        zip.write(JSONObject(state.toString()).toString(2).toByteArray(Charsets.UTF_8))
        zip.closeEntry()

        val summary = JSONObject().apply {
            put("schemaVersion", 2)
            put("sessionId", snapshotSessionId)
            put("appVersion", appVersion)
            put("eventCount", snapshotEventCount)
            put("previousEventCount", previousEventCount)
            put("currentLogBytes", currentLogBytes)
            put("previousLogBytes", previousLogBytes)
            put("previousLogIncluded", previousIncluded)
            put("storageFailure", snapshotStorageFailure ?: JSONObject.NULL)
            put("exportedAtUtc", utcTimestamp(System.currentTimeMillis()))
            put("elapsedSinceSessionStartMs", SystemClock.elapsedRealtime() - sessionStartElapsedMs)
            put("sessionStartedAtUtc", utcTimestamp(sessionStartWallMs))
            put("snapshotSequence", snapshotSequence)
            put("snapshotConsistency", "Current and previous JSONL files plus queued events were captured under the diagnostics lock.")
            put("activeOperations", state.optJSONObject("operations") ?: JSONObject())
            put("diagnosticZipMemoryMode", "Logs streamed directly from files; no full-log ByteArray copies.")
            put("privacy", "Document text and source-document bytes are not exported. Structural metadata, content lengths, layout geometry and errors are included.")
        }
        zip.putNextEntry(ZipEntry("bundle-index.json"))
        zip.write(summary.toString(2).toByteArray(Charsets.UTF_8))
        zip.closeEntry()

        zip.putNextEntry(ZipEntry("README.txt"))
        zip.write((
            "Project D0X diagnostic bundle\n\n" +
                "events.jsonl: consistent snapshot of the active structured event log.\n" +
                "events-previous.jsonl: previous rotated event log, when present.\n" +
                "device-environment.json: Android/device/build environment.\n" +
                "current-app-state.json: current document structure, operation state, page settings and font configuration.\n" +
                "bundle-index.json: event counts, exact log-byte counts, snapshot boundary and privacy notes.\n\n" +
                "Log files are streamed into the ZIP without loading complete logs into memory. Document text and source-document bytes are intentionally excluded.\n"
            ).toByteArray(Charsets.UTF_8)
        )
        zip.closeEntry()
        zip.finish()
        zip.flush()
        record(
            "DIAGNOSTIC_EXPORT_COMPLETE",
            "currentLogBytes" to currentLogBytes,
            "previousLogBytes" to previousLogBytes,
            "eventCount" to snapshotEventCount,
            "snapshotSequence" to snapshotSequence
        )
    }

    private fun environmentSnapshot(context: Context): JSONObject {
        val metrics = context.resources.displayMetrics
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        return JSONObject().apply {
            put("packageName", context.packageName)
            put("appVersion", appVersion)
            put("versionCode", if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode)
            put("manufacturer", Build.MANUFACTURER)
            put("brand", Build.BRAND)
            put("model", Build.MODEL)
            put("device", Build.DEVICE)
            put("product", Build.PRODUCT)
            put("androidRelease", Build.VERSION.RELEASE)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("buildId", Build.ID)
            put("abiList", JSONArray(Build.SUPPORTED_ABIS.toList()))
            put("locale", Locale.getDefault().toLanguageTag())
            put("timezone", TimeZone.getDefault().id)
            put("density", metrics.density)
            put("densityDpi", metrics.densityDpi)
            put("displayWidthPx", metrics.widthPixels)
            put("displayHeightPx", metrics.heightPixels)
            put("heapUsedBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
            put("heapMaxBytes", Runtime.getRuntime().maxMemory())
            put("nativeHeapAllocatedBytes", Debug.getNativeHeapAllocatedSize())
            put("nativeHeapFreeBytes", Debug.getNativeHeapFreeSize())
            put("nativeHeapSizeBytes", Debug.getNativeHeapSize())
            put("processPssKb", Debug.getPss())
            put("processId", Process.myPid())
            put("sessionId", sessionId)
        }
    }

    private fun utcTimestamp(timeMs: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(timeMs))
    }
}

package com.yasin.assistant.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import android.os.Environment
import android.provider.MediaStore
import com.yasin.assistant.data.automation.AutomationScheduler
import com.yasin.assistant.data.automation.WorkflowStore
import com.yasin.assistant.data.history.HistoryRepo
import com.yasin.assistant.data.memory.MemoryRepo
import com.yasin.assistant.service.ScheduleAlarms
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backup and restore of all app data as one JSON file in Downloads/AETHER.
 * Nothing is uploaded anywhere. Keys are included only when the user turns that on.
 */
object Backup {

    private val dataFiles = listOf("chat.json", "agents.json", "agent_memory.json", "agent_suggestions.json", "clients.json", "daily_log.json", "call_notes.json",
        "workflows.json", "workflow_history.json", "workflow_last.json", "pending_reminders.json")
    private const val MAX_BACKUP_BYTES = 32 * 1024 * 1024
    private const val MAX_DATA_FILE_BYTES = 4 * 1024 * 1024
    private const val MAX_SECRET_CHARS = 8_192
    private const val MAX_TEXT_CHARS = 32_768

    private val plainKeys = listOf(
        "provider_id", "base_url", "model", "language", "speak_replies", "edge_glow", "onboarded",
        "persona", "persona_custom", "voice_provider", "voice_id", "voice_gender", "voice_model",
        "voice_id_female", "voice_id_male", "voice_identity", "gemini_voice", "gemini_tts_model",
        "voice_speed", "voice_design_blocked", "wake_enabled", "voice_pitch", "wake_passphrase", "proactive", "proactive_minutes",
        "telegram_enabled", "telegram_chat_id", "payment_details", "daily_report_enabled", "daily_report_hour", "daily_report_minute",
        "capcut_enabled", "video_save_notes", "voice_profiles", "persona_favorites", "screen_watch", "announce_caller",
        "missed_call_sms", "missed_call_sms_text", "termux_enabled", "teach_enabled", "call_phone_control",
        "brain_mode", "brain_selected_provider", "brain_selected_model", "brain_judge_provider", "brain_judge_model",
        "brain_timeout_sec", "brain_stream", "aether_voice_server_enabled", "aether_voice_server_url",
        "aether_voice_server_profile", "aether_backend_url", "omnidesk_url", "local_tts_backup"
    )
    private val boolKeys = setOf(
        "speak_replies", "edge_glow", "onboarded", "wake_enabled", "proactive",
        "telegram_enabled", "daily_report_enabled", "capcut_enabled", "video_save_notes",
        "screen_watch", "announce_caller", "missed_call_sms", "termux_enabled", "teach_enabled", "call_phone_control",
        "voice_design_blocked", "brain_stream", "aether_voice_server_enabled", "local_tts_backup"
    )
    private val intKeys = setOf("proactive_minutes", "daily_report_hour", "daily_report_minute", "brain_timeout_sec")
    private val floatKeys = setOf("voice_pitch", "voice_speed")
    private val secretKeys = setOf("api_key", "voice_key", "telegram_token", "omnidesk_token", "aether_backend_token", "aether_voice_server_token")

    /** Writes the backup file and returns a plain message with the file name. */
    suspend fun export(context: Context, includeKeys: Boolean): String {
        val prefs = Prefs(context)
        val root = JSONObject()
        root.put("app", "AETHER")
        root.put("format", 2)
        root.put("created", System.currentTimeMillis())
        root.put("includes_secrets", includeKeys)

        val sp = prefs.raw()
        val values = JSONObject()
        for (k in plainKeys) {
            when {
                boolKeys.contains(k) -> values.put(k, sp.getBoolean(k, k == "daily_report_enabled" || k == "video_save_notes"))
                intKeys.contains(k) -> values.put(k, sp.getInt(k, if (k == "daily_report_hour") 21 else if (k == "proactive_minutes") 90 else 0))
                floatKeys.contains(k) -> values.put(k, sp.getFloat(k, 0f).toDouble())
                else -> values.put(k, sp.getString(k, "") ?: "")
            }
        }
        // Preserve provider-specific model and enablement settings that grow with the provider registry.
        for ((key, value) in sp.all) {
            when {
                key.startsWith("model_") && value is String -> values.put(key, value)
                key.startsWith("brain_enabled_") && value is Boolean -> values.put(key, value)
                key.startsWith("key_state_") && value is String -> values.put(key, value)
            }
            if (includeKeys && isSecretPreference(key) && value is String) values.put(key, value)
        }
        if (includeKeys) {
            for (key in secretKeys) {
                val value = sp.getString(key, "") ?: ""
                if (value.isNotBlank()) values.put(key, value)
            }
            // Provider key pools and legacy provider slots are secrets too; export only with consent.
            for ((key, value) in sp.all) {
                if ((key.startsWith("api_key_") || key.startsWith("api_keys_")) && value is String && value.isNotBlank()) {
                    values.put(key, value)
                }
            }
        }
        root.put("prefs", values)

        val files = JSONObject()
        for (name in dataFiles) {
            val f = File(context.filesDir, name)
            if (f.exists()) {
                val contents = try { f.readText(Charsets.UTF_8) } catch (e: Exception) {
                    return "Error: could not read $name; backup was not created."
                }
                if (contents.toByteArray(Charsets.UTF_8).size > MAX_DATA_FILE_BYTES) {
                    return "Error: $name exceeds the backup safety limit; backup was not created."
                }
                files.put(name, contents)
            }
        }
        root.put("files", files)
        // A database read error fails the export, so a backup is never silently incomplete.
        BackupTables.encode(root, HistoryRepo(context).snapshot(), MemoryRepo(context).all())

        val name = "AETHER_backup_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".json"
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BACKUP_BYTES) return "Error: backup is too large to export safely."
        if (Build.VERSION.SDK_INT >= 29) {
            val mediaValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AETHER")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, mediaValues)
                ?: return "Error: could not create the backup file in Downloads."
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("Backup output stream unavailable")
                output.use { it.write(bytes); it.flush() }
            } catch (e: Exception) {
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                return "Error: backup could not be written. No backup was saved."
            }
            return "Backup saved: Downloads/AETHER/$name" + (if (includeKeys) " (with keys)" else " (keys not included)")
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val dir = File(baseDir, "AETHER")
            if (!dir.exists() && !dir.mkdirs()) return "Error: could not create the backup folder."
            val f = File(dir, name)
            return try {
                writeAtomic(f, bytes)
                "Backup saved: ${f.absolutePath}" + (if (includeKeys) " (with keys)" else " (keys not included)")
            } catch (e: Exception) {
                "Error: backup could not be written. No backup was saved."
            }
        }
    }

    /** Restores from the JSON text read from a file the user picked. Returns a plain summary. */
    suspend fun restore(context: Context, json: String): String {
        if (json.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            return "Error: backup is larger than the 32 MB safety limit. Nothing was changed."
        }
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return "Error: this file is not a valid AETHER backup."
        }
        if (root.opt("app") !is String || root.optString("app") != "AETHER") {
            return "Error: this file is not an AETHER backup."
        }
        val rawFormat = root.opt("format")
        val format = if (rawFormat == null) 1 else {
            val number = rawFormat as? Number
                ?: return "Error: this AETHER backup format is invalid. Nothing was changed."
            val exact = number.toDouble()
            if (!exact.isFinite() || exact % 1.0 != 0.0 || exact !in 1.0..2.0) {
                return "Error: this AETHER backup format is not supported. Nothing was changed."
            }
            exact.toInt()
        }
        if (root.has("includes_secrets") && root.opt("includes_secrets") !is Boolean) {
            return "Error: the backup security metadata is invalid. Nothing was changed."
        }

        // Validate every section before touching Room, preferences, alarms or app-private files.
        val tables = try {
            BackupTables.decode(root)
        } catch (e: Exception) {
            return "Error: the chats or memories in this backup are damaged. Nothing was changed."
        }
        if (root.has("files") && root.optJSONObject("files") == null) {
            return "Error: the files section in this backup is invalid. Nothing was changed."
        }
        if (root.has("prefs") && root.optJSONObject("prefs") == null) {
            return "Error: the settings section in this backup is invalid. Nothing was changed."
        }
        val files = root.optJSONObject("files")
        val preparedFiles = try {
            validateDataFiles(files)
        } catch (e: Exception) {
            return "Error: an app data file in this backup is damaged or too large. Nothing was changed."
        }
        val values = root.optJSONObject("prefs")
        val preparedPrefs = try {
            validatePreferences(values, root.optBoolean("includes_secrets", false))
        } catch (e: Exception) {
            return "Error: settings in this backup contain invalid values. Nothing was changed."
        }
        val oldChatItems = if (tables.history == null && preparedFiles.containsKey("chat.json")) {
            try { decodeOldChat(preparedFiles.getValue("chat.json")) }
            catch (e: Exception) {
                return "Error: the old chat history in this backup is damaged. Nothing was changed."
            }
        } else null

        if (preparedPrefs.isEmpty() && preparedFiles.isEmpty() && tables.history == null && tables.memories == null) {
            return "Error: the backup file is empty."
        }

        // Snapshot every data store that can be modified before touching any of them. The legacy
        // chat.json import also modifies Room, so it must have a Room snapshot for rollback.
        val historyRepo = HistoryRepo(context)
        val memoryRepo = MemoryRepo(context)
        val historyWillChange = tables.history != null || !oldChatItems.isNullOrEmpty()
        val previousHistory = try { if (historyWillChange) historyRepo.snapshot() else null }
            catch (e: Exception) { return "Error: current chat history could not be read. Nothing was changed." }
        val previousMemories = try { if (tables.memories != null) memoryRepo.all() else null }
            catch (e: Exception) { return "Error: current memory could not be read. Nothing was changed." }

        val oldAgents = if (preparedFiles.containsKey("agents.json")) AgentStore(context).load() else emptyList()
        val oldReminders = if (preparedFiles.containsKey("pending_reminders.json")) ReminderLog.load(context) else emptyList()
        val oldWorkflows = if (preparedFiles.containsKey("workflows.json")) WorkflowStore(context).load() else emptyList()

        // Multi-file and SharedPreferences restore is not natively transactional. Keep bounded
        // snapshots and roll them back if a later write or Room transaction fails.
        val previousFiles = try {
            val snapshots = linkedMapOf<String, ByteArray?>()
            var total = 0L
            for (name in preparedFiles.keys) {
                val target = File(context.filesDir, name)
                val previous = if (target.exists()) target.readBytes() else null
                if (previous != null) {
                    total += previous.size
                    if (previous.size > MAX_DATA_FILE_BYTES || total > MAX_BACKUP_BYTES) {
                        throw IOException("existing app data exceeds rollback limit")
                    }
                }
                snapshots[name] = previous
            }
            snapshots
        } catch (e: Exception) {
            return "Error: current app data could not be safely snapshotted. Nothing was changed."
        }

        val sharedPrefs = Prefs(context).raw()
        val prefsStore = sharedPrefs.all
        val previousPrefs = preparedPrefs.keys.associateWith { key ->
            if (sharedPrefs.contains(key)) prefsStore[key] else null
        }
        val previouslyPresentPrefs = preparedPrefs.keys.associateWith { key -> sharedPrefs.contains(key) }

        fun rollbackFiles(): Boolean {
            var ok = true
            for ((name, previous) in previousFiles) {
                try {
                    val target = File(context.filesDir, name)
                    if (previous == null) {
                        AtomicFile(target).delete()
                    } else {
                        writeAtomic(target, previous)
                    }
                } catch (e: Exception) { ok = false }
            }
            return ok
        }

        fun rollbackPreferences(): Boolean {
            if (preparedPrefs.isEmpty()) return true
            return try {
                val editor = sharedPrefs.edit()
                for (key in preparedPrefs.keys) {
                    if (!previouslyPresentPrefs.getValue(key)) {
                        editor.remove(key)
                    } else {
                        when (val old = previousPrefs[key]) {
                            is Boolean -> editor.putBoolean(key, old)
                            is Int -> editor.putInt(key, old)
                            is Long -> editor.putLong(key, old)
                            is Float -> editor.putFloat(key, old)
                            is String -> editor.putString(key, old)
                            is Set<*> -> editor.putStringSet(key, old.filterIsInstance<String>().toSet())
                            else -> throw IllegalStateException("Unsupported previous preference type")
                        }
                    }
                }
                editor.commit()
            } catch (e: Exception) { false }
        }

        var fileCount = 0
        try {
            for ((name, contents) in preparedFiles) {
                writeAtomic(File(context.filesDir, name), contents.toByteArray(Charsets.UTF_8))
                fileCount++
            }
        } catch (e: Exception) {
            val rollbackOk = rollbackFiles()
            android.util.Log.w("AETHER_BACKUP", "data-file restore failed; rollbackComplete=$rollbackOk (${e.javaClass.simpleName})")
            return if (rollbackOk) "Error: app files could not be restored. Previous files were recovered."
            else "Error: app file restore failed and rollback was incomplete. Do not clear app data; preserve the original backup."
        }

        var prefCount = 0
        if (preparedPrefs.isNotEmpty()) {
            val editor = sharedPrefs.edit()
            for ((key, value) in preparedPrefs) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                }
                prefCount++
            }
            if (!editor.commit()) {
                val filesOk = rollbackFiles()
                val prefsOk = rollbackPreferences()
                return if (filesOk && prefsOk) {
                    "Error: settings could not be saved. Previous settings and app files were restored."
                } else {
                    "Error: settings restore failed and rollback was incomplete. Preserve the original backup and do not clear app data."
                }
            }
        }

        try {
            tables.history?.let { historyRepo.replaceAll(it) }
            tables.memories?.let { memoryRepo.replaceAll(it) }
            if (!oldChatItems.isNullOrEmpty()) {
                historyRepo.addChatWithMessages(java.util.UUID.randomUUID().toString(), "Restored chat", oldChatItems)
            }
        } catch (e: Exception) {
            var rollbackComplete = true
            try { previousMemories?.let { memoryRepo.replaceAll(it) } } catch (_: Exception) { rollbackComplete = false }
            try { previousHistory?.let { historyRepo.replaceAll(it) } } catch (_: Exception) { rollbackComplete = false }
            if (!rollbackFiles()) rollbackComplete = false
            if (!rollbackPreferences()) rollbackComplete = false
            android.util.Log.w("AETHER_BACKUP", "database restore failed; rollbackComplete=$rollbackComplete (${e.javaClass.simpleName})")
            return if (rollbackComplete) "Error: app data could not be restored. Previous databases, settings and files were recovered."
            else "Error: app data restore failed and automatic rollback was incomplete. Do not clear app data; preserve the original backup."
        }

        // Only cancel/recreate schedules after the replacement data is safely persisted.
        try {
            if (preparedFiles.containsKey("agents.json")) ScheduleAlarms.cancelAgents(context, oldAgents)
            if (preparedFiles.containsKey("pending_reminders.json")) {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager
                if (alarmManager != null) for (r in oldReminders) {
                    val intent = android.content.Intent(context, com.yasin.assistant.service.ReminderReceiver::class.java)
                        .putExtra("message", r.message).putExtra("id", r.id)
                    val pending = android.app.PendingIntent.getBroadcast(
                        context, r.id, intent,
                        android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                    if (pending != null) alarmManager.cancel(pending)
                }
            }
            if (preparedFiles.containsKey("workflows.json")) {
                for (w in oldWorkflows) AutomationScheduler.cancelWorkflow(context, w.id, record = false)
            }
            ScheduleAlarms.armFutureReminders(context)
            AutomationScheduler.rescheduleAll(context)
        } catch (e: Exception) {
            android.util.Log.w("AETHER_BACKUP", "schedule restore failed: ${e.javaClass.simpleName}")
            return "Restored data, but some alarms or workflows could not be rescheduled. Open AETHER to repair schedules."
        }

        val notes = when {
            tables.memories == null -> " Existing memories were kept."
            tables.history == null -> " Existing chats and history were kept."
            else -> " Chats, lessons and memories were restored."
        }
        return "Restored $prefCount settings and $fileCount data files from the backup.$notes"
    }

    private fun validateDataFiles(files: JSONObject?): LinkedHashMap<String, String> {
        val prepared = linkedMapOf<String, String>()
        if (files == null) return prepared
        val keys = files.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name !in dataFiles) continue // Ignore future-version files without writing arbitrary paths.
            val raw = files.opt(name) as? String ?: throw IllegalArgumentException("Invalid file entry")
            if (raw.toByteArray(Charsets.UTF_8).size > MAX_DATA_FILE_BYTES) throw IllegalArgumentException("Data file too large")
            validateJsonFile(name, raw)
            prepared[name] = raw
        }
        return prepared
    }

    private fun validateJsonFile(name: String, raw: String) {
        when (name) {
            "agent_memory.json", "agent_suggestions.json", "workflow_last.json" -> JSONObject(raw)
            "chat.json", "agents.json", "clients.json", "daily_log.json", "call_notes.json",
            "workflows.json", "workflow_history.json", "pending_reminders.json" -> JSONArray(raw)
            else -> throw IllegalArgumentException("Unsupported data file")
        }
    }

    private fun validatePreferences(values: JSONObject?, allowSecrets: Boolean): LinkedHashMap<String, Any> {
        val result = linkedMapOf<String, Any>()
        if (values == null) return result
        val dynamicKeys = values.keys().asSequence().filter { key ->
            key.startsWith("model_") || key.startsWith("brain_enabled_") || key.startsWith("key_state_") ||
                (allowSecrets && isSecretPreference(key))
        }.toSet()
        val allowedKeys = plainKeys.toSet() + dynamicKeys
        for (key in allowedKeys) {
            if (!values.has(key)) continue
            val raw = values.opt(key)
            val safe: Any = when {
                key in boolKeys || key.startsWith("brain_enabled_") -> raw as? Boolean ?: throw IllegalArgumentException("Invalid boolean")
                key in intKeys -> {
                    val number = raw as? Number ?: throw IllegalArgumentException("Invalid integer")
                    val long = number.toLong()
                    if (number.toDouble() != long.toDouble()) throw IllegalArgumentException("Non-integer preference")
                    when (key) {
                        "daily_report_hour" -> long.takeIf { it in 0L..23L }?.toInt() ?: throw IllegalArgumentException("Invalid report hour")
                        "daily_report_minute" -> long.takeIf { it in 0L..59L }?.toInt() ?: throw IllegalArgumentException("Invalid report minute")
                        "proactive_minutes" -> long.takeIf { it in 0L..1440L }?.toInt() ?: throw IllegalArgumentException("Invalid proactive interval")
                        "brain_timeout_sec" -> long.takeIf { it in 10L..60L }?.toInt() ?: throw IllegalArgumentException("Invalid brain timeout")
                        else -> long.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt() ?: throw IllegalArgumentException("Integer out of range")
                    }
                }
                key in floatKeys -> {
                    val number = (raw as? Number)?.toFloat() ?: throw IllegalArgumentException("Invalid float")
                    if (!number.isFinite()) throw IllegalArgumentException("Non-finite float")
                    when (key) {
                        "voice_pitch" -> number.takeIf { it in 0f..2_000f } ?: throw IllegalArgumentException("Invalid enrolled pitch")
                        "voice_speed" -> number.takeIf { it in 0.7f..1.2f } ?: throw IllegalArgumentException("Invalid voice speed")
                        else -> number
                    }
                }
                else -> {
                    val text = raw as? String ?: throw IllegalArgumentException("Invalid string")
                    val limit = if (isSecretPreference(key)) MAX_SECRET_CHARS else MAX_TEXT_CHARS
                    if (text.length > limit) throw IllegalArgumentException("Preference too long")
                    text
                }
            }
            result[key] = safe
        }
        if (!allowSecrets) {
            secretKeys.forEach { result.remove(it) }
            result.keys.filter { isSecretPreference(it) }.toList().forEach { result.remove(it) }
        } else {
            for (key in values.keys()) {
                if (!isSecretPreference(key) || !values.has(key)) continue
                val secret = values.opt(key) as? String ?: throw IllegalArgumentException("Invalid credential")
                if (secret.length > MAX_SECRET_CHARS) throw IllegalArgumentException("Credential too long")
                if (secret.isNotBlank()) result[key] = secret
            }
        }
        return result
    }

    private fun isSecretPreference(key: String): Boolean = key in secretKeys ||
        key.startsWith("api_key_") || key.startsWith("api_keys_")

    private fun decodeOldChat(json: String): List<Pair<String, String>> {
        val arr = JSONArray(json)
        val items = (0 until arr.length()).mapNotNull { index ->
            val item = arr.optJSONObject(index) ?: return@mapNotNull null
            val role = item.optString("role")
            val text = item.optString("text")
            if (text.isNotEmpty() && (role == "user" || role == "assistant")) role to text else null
        }
        if (items.size > 100_000 || items.any { it.second.length > 100_000 }) {
            throw IllegalArgumentException("Legacy chat exceeds limits")
        }
        return items
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val parent = file.parentFile ?: throw IOException("Missing parent folder")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot create parent folder")
        val atomic = AtomicFile(file)
        var output: java.io.FileOutputStream? = null
        try {
            output = atomic.startWrite()
            output.write(bytes)
            output.flush()
            output.fd.sync()
            atomic.finishWrite(output)
        } catch (e: Exception) {
            if (output != null) atomic.failWrite(output)
            throw e
        }
    }

}

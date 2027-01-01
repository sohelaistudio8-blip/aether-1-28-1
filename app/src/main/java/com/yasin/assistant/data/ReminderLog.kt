package com.yasin.assistant.data

import android.content.Context
import android.util.AtomicFile
import com.yasin.assistant.util.MissedSchedule
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 1.18: pending reminders kept on disk so a reminder whose time passed while the phone was off
 * is found and shown on the next app start (marked "missed", never as a fake on-time success).
 */
object ReminderLog {
    private const val FILE = "pending_reminders.json"

    private fun file(context: Context) = File(context.filesDir, FILE)

    @Synchronized
    fun add(context: Context, id: Int, at: Long, message: String) {
        try {
            val list = load(context).filter { it.id != id }.toMutableList()
            list.add(MissedSchedule.PendingReminder(id, at, message.take(300)))
            save(context, list)
        } catch (e: Exception) {}
    }

    @Synchronized
    fun remove(context: Context, id: Int) {
        try {
            val list = load(context).filter { it.id != id }
            save(context, list)
        } catch (e: Exception) {}
    }

    @Synchronized
    fun load(context: Context): List<MissedSchedule.PendingReminder> {
        return try {
            // AtomicFile recovers its backup after a process death during a previous write.
            val text = AtomicFile(file(context)).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optInt("id", 0)
                val at = o.optLong("at", 0L)
                val message = o.optString("message", "")
                if (id <= 0 || at <= 0L || message.isBlank()) null
                else MissedSchedule.PendingReminder(id, at, message.take(300))
            }
        } catch (e: Exception) { emptyList() }
    }

    @Synchronized
    private fun save(context: Context, list: List<MissedSchedule.PendingReminder>) {
        val arr = JSONArray()
        for (r in list) arr.put(JSONObject().put("id", r.id).put("at", r.at).put("message", r.message.take(300)))
        val atomic = AtomicFile(file(context))
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(arr.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            if (stream != null) atomic.failWrite(stream)
            throw e
        }
    }
}

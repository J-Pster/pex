package ly.anoma.hex.speech

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class HistorySource(val id: String) {
    PhoneLocal("phone_local"),
    PhonePcGpu("phone_pc_gpu"),
    PhoneCloud("phone_cloud"),
    DesktopPc("pc");

    val isPhone: Boolean get() = this != DesktopPc

    companion object {
        fun matching(id: String?): HistorySource =
            entries.firstOrNull { it.id == id } ?: PhoneLocal
    }
}

internal enum class HistoryFilter {
    All,
    Phone,
    Pc,
}

internal data class DictationHistoryItem(
    val id: String,
    val text: String,
    val timestampMs: Long,
    val source: HistorySource,
    val detail: String? = null,
)

/** Local persistent history of dictations spoken on this Android phone (both Bubble and Keyboard),
 * plus pure merge/filter helpers to unify with Desktop PC history. */
internal object DictationHistoryStore {
    private const val PREFS = "hex_dictation_history"
    private const val KEY_ITEMS = "items_json"
    private const val MAX_ITEMS = 200
    private val lock = Any()

    fun record(context: Context, text: String, source: HistorySource, detail: String? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val current = parseStoredJson(prefs.getString(KEY_ITEMS, null).orEmpty()).toMutableList()
            current.add(
                0,
                DictationHistoryItem(
                    id = "ph-${UUID.randomUUID()}",
                    text = clean,
                    timestampMs = System.currentTimeMillis(),
                    source = source,
                    detail = detail?.trim()?.takeIf { it.isNotEmpty() },
                )
            )
            val trimmed = current.take(MAX_ITEMS)
            prefs.edit().putString(KEY_ITEMS, serializeToJson(trimmed)).apply()
        }
    }

    fun list(context: Context): List<DictationHistoryItem> = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        parseStoredJson(prefs.getString(KEY_ITEMS, null).orEmpty())
    }

    fun clear(context: Context) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_ITEMS).apply()
    }

    /** Merges phone + desktop history, sorted newest-first, and applies the selected source filter. */
    fun mergeAndFilter(
        phoneItems: List<DictationHistoryItem>,
        pcItems: List<DictationHistoryItem>,
        filter: HistoryFilter,
    ): List<DictationHistoryItem> {
        val combined = when (filter) {
            HistoryFilter.All -> phoneItems + pcItems
            HistoryFilter.Phone -> phoneItems
            HistoryFilter.Pc -> pcItems
        }
        return combined.sortedByDescending { it.timestampMs }
    }

    private fun serializeToJson(items: List<DictationHistoryItem>): String {
        val arr = JSONArray()
        for (item in items) {
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("text", item.text)
            obj.put("ts", item.timestampMs)
            obj.put("src", item.source.id)
            if (item.detail != null) obj.put("detail", item.detail)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun parseStoredJson(raw: String): List<DictationHistoryItem> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("text").trim()
                    if (text.isEmpty()) continue
                    add(
                        DictationHistoryItem(
                            id = obj.optString("id").ifBlank { "ph-$i" },
                            text = text,
                            timestampMs = obj.optLong("ts", 0L),
                            source = HistorySource.matching(obj.optString("src")),
                            detail = obj.optString("detail").takeIf { it.isNotBlank() },
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

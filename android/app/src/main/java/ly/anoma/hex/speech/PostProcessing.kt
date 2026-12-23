package ly.anoma.hex.speech

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class RegexRule(
    val id: String,
    val name: String,
    val pattern: String,
    val replacement: String,
    val enabled: Boolean = true,
    val stripGroupSeparators: Boolean = false,
)

internal data class PostProcessingConfig(
    val enabled: Boolean = true,
    val cleanSpacing: Boolean = true,
    val removeFillers: Boolean = true,
    val fillerWords: List<String> = DEFAULT_FILLERS,
    val regexRules: List<RegexRule> = DEFAULT_RULES,
) {
    companion object {
        val DEFAULT_FILLERS = listOf("um", "uh", "tipo", "né", "assim", "então")

        val BID_TICKET_RULE = RegexRule(
            id = "builtin-normalize-bid-ids",
            name = "Normalize BID ticket IDs",
            pattern = """\bbid[eiê]?(?:\s*(?:-|–|—|#|tra[cç]o|h[ií]fen|dash|n[uú]mero)\s*|\s+)(\d{1,2}[.,]\d{3}|\d{1,5})\b""",
            replacement = "BID-$1",
            enabled = true,
            stripGroupSeparators = true,
        )

        val DEFAULT_RULES = listOf(BID_TICKET_RULE)
    }
}

/** Pure deterministic post-processing pipeline for Android dictations (runs on both PC GPU and on-device outputs). */
internal object PostProcessor {
    fun apply(input: String, config: PostProcessingConfig): String {
        if (!config.enabled || input.isBlank()) return input
        var out = input

        for (rule in config.regexRules) {
            if (!rule.enabled || rule.pattern.isBlank()) continue
            out = applyRegexRule(out, rule)
        }

        if (config.removeFillers && config.fillerWords.isNotEmpty()) {
            out = stripFillerWords(out, config.fillerWords)
        }

        if (config.cleanSpacing) {
            out = cleanSpacing(out)
        }

        return out
    }

    internal fun applyRegexRule(text: String, rule: RegexRule): String {
        val regex = try {
            Regex(rule.pattern, setOf(RegexOption.IGNORE_CASE))
        } catch (_: Exception) {
            return text
        }
        return try {
            regex.replace(text) { match ->
                var rep = rule.replacement
                for (idx in 1 until match.groupValues.size) {
                    val rawVal = match.groupValues[idx]
                    val value = if (rule.stripGroupSeparators) rawVal.replace(".", "").replace(",", "") else rawVal
                    rep = rep.replace("$$idx", value)
                }
                rep
            }
        } catch (_: Exception) {
            text
        }
    }

    internal fun stripFillerWords(text: String, fillers: List<String>): String {
        val cleanFillers = fillers.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanFillers.isEmpty()) return text
        val escaped = cleanFillers.joinToString("|") { Regex.escape(it) }
        // 1. Parenthetical filler surrounded by commas: "fazer, né, o deploy" -> "fazer o deploy"
        val parenthetical = Regex("""(?iu),\s*(?:$escaped)\s*,(?=\s|$)""")
        var out = parenthetical.replace(text, "")
        // 2. Standalone filler word with optional trailing comma: "tipo, preciso" -> "preciso"
        val standalone = Regex("""(?iu)(?:^|(?<=[\s,.;:!?]))(?:$escaped)(?:\s*,)?(?=\s|$|[.;:!?])""")
        out = standalone.replace(out, "")
        // Clean up orphaned leading commas or double commas left behind.
        out = out.replace(Regex("""^\s*,\s*"""), "")
        out = out.replace(Regex(""",\s*,+"""), ",")
        out = out.replace(Regex("""\s+([,.;:!?])"""), "$1")
        return out
    }

    internal fun cleanSpacing(text: String): String {
        return text
            .replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex(""" +([,.;:!?])"""), "$1")
            .trim()
    }
}

/** SharedPreferences-backed store for user-editable post-processing rules on Android. */
internal object PostProcessingStore {
    private const val PREFS = "hex_post_processing"
    private const val KEY_JSON = "config_json"
    private val lock = Any()

    fun load(context: Context): PostProcessingConfig = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_JSON, null) ?: return PostProcessingConfig()
        parseJson(raw)
    }

    fun save(context: Context, config: PostProcessingConfig) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_JSON, toJson(config)).apply()
    }

    fun newRule(name: String, pattern: String, replacement: String): RegexRule = RegexRule(
        id = "rule-${UUID.randomUUID()}",
        name = name.trim().ifEmpty { "Custom rule" },
        pattern = pattern.trim(),
        replacement = replacement,
        enabled = true,
        stripGroupSeparators = false,
    )

    private fun toJson(cfg: PostProcessingConfig): String {
        val obj = JSONObject()
        obj.put("enabled", cfg.enabled)
        obj.put("cleanSpacing", cfg.cleanSpacing)
        obj.put("removeFillers", cfg.removeFillers)
        val fillers = JSONArray()
        cfg.fillerWords.forEach { fillers.put(it) }
        obj.put("fillerWords", fillers)
        val rules = JSONArray()
        cfg.regexRules.forEach { r ->
            val ro = JSONObject()
            ro.put("id", r.id)
            ro.put("name", r.name)
            ro.put("pattern", r.pattern)
            ro.put("replacement", r.replacement)
            ro.put("enabled", r.enabled)
            ro.put("stripSep", r.stripGroupSeparators)
            rules.put(ro)
        }
        obj.put("regexRules", rules)
        return obj.toString()
    }

    private fun parseJson(raw: String): PostProcessingConfig {
        return try {
            val obj = JSONObject(raw)
            val fillersArr = obj.optJSONArray("fillerWords")
            val fillers = if (fillersArr != null) {
                buildList {
                    for (i in 0 until fillersArr.length()) {
                        val s = fillersArr.optString(i).trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            } else PostProcessingConfig.DEFAULT_FILLERS
            val rulesArr = obj.optJSONArray("regexRules")
            val rules = if (rulesArr != null) {
                buildList {
                    for (i in 0 until rulesArr.length()) {
                        val ro = rulesArr.optJSONObject(i) ?: continue
                        val pattern = ro.optString("pattern")
                        if (pattern.isBlank()) continue
                        add(
                            RegexRule(
                                id = ro.optString("id").ifBlank { "rule-$i" },
                                name = ro.optString("name").ifBlank { "Rule ${i + 1}" },
                                pattern = pattern,
                                replacement = ro.optString("replacement"),
                                enabled = ro.optBoolean("enabled", true),
                                stripGroupSeparators = ro.optBoolean("stripSep", false),
                            )
                        )
                    }
                }
            } else PostProcessingConfig.DEFAULT_RULES
            PostProcessingConfig(
                enabled = obj.optBoolean("enabled", true),
                cleanSpacing = obj.optBoolean("cleanSpacing", true),
                removeFillers = obj.optBoolean("removeFillers", true),
                fillerWords = fillers,
                regexRules = rules,
            )
        } catch (_: Exception) {
            PostProcessingConfig()
        }
    }
}

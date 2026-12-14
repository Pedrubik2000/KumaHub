package kumahub.settings

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class SettingsSync(
    private val state: File,
    private val device: () -> String,
    private val name: (String) -> String?,
    private val key: (String) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val defaults: Map<String, Any?> = emptyMap(),
    private val merge: (key: String, have: Any?, theirs: Any?) -> Any? = { _, _, theirs -> theirs },
    private val secrets: Set<String> = SECRETS,
) {
    companion object {
        const val PART = "settings"
        val SECRETS = setOf("rd_token", "anilist_token")

        fun names(keys: Set<String>, shared: Map<String, String>, app: String): Pair<(String) -> String?, (String) -> String?> {
            val name = { k: String -> if (k in keys) shared[k] ?: (app + k) else null }
            return name to { n: String -> keys.firstOrNull { name(it) == n } }
        }
    }

    fun name(key: String): String? = name.invoke(key)

    fun key(name: String): String? = key.invoke(name)

    fun recorded(key: String): Any? = name(key)?.let { read()?.optJSONObject(it)?.opt("v") }

    fun reset(values: Map<String, Any?>, vararg keys: String) {
        val o = read() ?: JSONObject()
        for (k in keys) name(k)?.let { o.put(it, JSONObject().put("v", json(values[k])).put("t", -1L).put("by", device())) }
        write(o)
    }

    fun outgoing(values: Map<String, Any?>): JSONObject {
        val saved = read()
        val first = saved == null
        val old = saved ?: JSONObject()
        val names = (old.keys().asSequence().toList() + values.keys.mapNotNull { name(it) }).toSet().filter { key(it) != null }
        val out = JSONObject()
        for (n in names) {
            val k = key(n)!!
            val v = json(values[k])
            val was = old.optJSONObject(n)
            if (was == null && k in defaults && same(v, json(defaults[k]))) continue
            out.put(n, if (was != null && same(was.opt("v"), v)) was else JSONObject().put("v", v).put("t", if (first) -1L else now()).put("by", device()))
        }
        write(out)
        return out
    }

    fun incoming(theirs: JSONObject?, values: Map<String, Any?>, apply: (Map<String, Any?>) -> Set<String>): Set<String> {
        if (theirs == null || theirs.length() == 0) return emptySet()
        val mine = if (!state.exists()) JSONObject() else read() ?: return emptySet()
        val changes = LinkedHashMap<String, Any?>()
        val taken = LinkedHashMap<String, JSONObject>()
        for (n in theirs.keys()) {
            val k = key(n) ?: continue
            val e = theirs.optJSONObject(n) ?: continue
            val m = mine.optJSONObject(n)
            if (m != null && !newer(e, m, k)) continue
            val have = values[k]
            val v = merge(k, have, decode(e.opt("v")))
            if (k in secrets && empty(v) && !empty(have)) continue
            if (!same(json(have), json(v))) {
                if (!fits(have, v)) continue
                changes[k] = v
            }
            taken[k] = e
        }
        val failed = if (changes.isEmpty()) emptySet() else apply(changes)
        for ((k, e) in taken) if (k !in failed) mine.put(name(k)!!, e)
        write(mine)
        return changes.keys - failed
    }

    private fun read() = runCatching { JSONObject(state.readText()) }.getOrNull()

    private fun write(o: JSONObject) {
        state.parentFile?.mkdirs()
        val part = File(state.path + ".part")
        java.io.FileOutputStream(part).use { it.write(o.toString().toByteArray()); it.fd.sync() }
        Files.move(part.toPath(), state.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun newer(a: JSONObject, b: JSONObject, key: String): Boolean {
        if (a.optLong("t") != b.optLong("t")) return a.optLong("t") > b.optLong("t")
        if (blank(a, key) != blank(b, key)) return blank(b, key)
        return a.optString("by") > b.optString("by")
    }

    private fun blank(e: JSONObject, key: String) = when (val v = e.opt("v")) {
        null, JSONObject.NULL -> true
        is String -> v.isEmpty() || v == "[]"
        is JSONArray -> v.length() == 0
        else -> false
    } || key in defaults && same(e.opt("v"), json(defaults[key]))

    private fun empty(v: Any?) = v == null || v == JSONObject.NULL || v is String && v.isBlank()

    private fun json(v: Any?): Any = when (v) {
        null, JSONObject.NULL -> JSONObject.NULL
        is Set<*> -> JSONArray(v.map { it.toString() }.sorted())
        is Collection<*> -> JSONArray(v.toList())
        else -> v
    }

    private fun decode(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONArray -> List(v.length()) { v.get(it) }
        else -> v
    }

    private fun same(a: Any?, b: Any?) = JSONArray().put(a ?: JSONObject.NULL).toString() == JSONArray().put(b ?: JSONObject.NULL).toString()

    private fun fits(have: Any?, v: Any?) = when (v) {
        null -> true
        is Boolean -> have == null || have is Boolean
        is String -> have == null || have is String
        is Number -> have == null || have is Number
        is List<*> -> have == null || have is Collection<*>
        else -> false
    }
}

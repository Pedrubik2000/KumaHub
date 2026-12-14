package kumahub.settings

import io.kotest.matchers.shouldBe
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SettingsSyncTest {
    private val shared = mapOf("rd_token" to "shared.rd_token", "anilist_token" to "shared.anilist_token")
    private val android = shared.keys + setOf("anki_deck", "anki_model", "anki_field_map", "anki_tags", "anki_dup_check", "anki_dup_scope", "anki_dup_action", "rd_sources_order", "rd_sources_off")
    private val desktop = shared.keys

    private fun make(keys: Set<String>, file: File, device: () -> String, now: () -> Long, defaults: Map<String, Any?> = emptyMap()) =
        SettingsSync.names(keys, shared, "kumahon.").let { (n, k) -> SettingsSync(file, device, n, k, now, defaults) }

    @TempDir lateinit var dir: File

    private var clock = 1_000L

    private fun sync(name: String, device: String, keys: Set<String> = android) =
        make(keys, File(dir, "$name.json"), { device }, { clock })

    private fun entry(v: Any?, t: Long, by: String) = JSONObject().put("v", v ?: JSONObject.NULL).put("t", t).put("by", by)

    private fun wire(o: JSONObject) = JSONObject(o.toString())

    @Test
    fun `names follow kumapie's shared keys and the kumahon prefix`() {
        val s = sync("a", "tab")
        s.name("rd_token") shouldBe "shared.rd_token"
        s.name("anilist_token") shouldBe "shared.anilist_token"
        s.name("anki_deck") shouldBe "kumahon.anki_deck"
        s.name("rd_sources_off") shouldBe "kumahon.rd_sources_off"
        s.key("shared.rd_token") shouldBe "rd_token"
        s.key("kumahon.anki_tags") shouldBe "anki_tags"
        s.key("kumapie.dict_order") shouldBe null
        s.key("kumahon.rd_token") shouldBe null
    }

    @Test
    fun `the desktop knows only the two shared keys`() {
        val s = sync("pc", "pc", desktop)
        s.key("shared.rd_token") shouldBe "rd_token"
        s.key("kumahon.anki_deck") shouldBe null
        s.name("anki_deck") shouldBe null
    }

    @Test
    fun `per device settings never leave and never arrive`() {
        val never = listOf("mine_target", "reader_layout", "page_turn", "eink", "folders", "hub", "nearby", "theme", "accent", "dictionary_order", "enabled_dictionaries")
        val s = sync("a", "tab")
        never.forEach { s.name(it) shouldBe null }
        val out = s.outgoing(never.associateWith { "x" } + mapOf("rd_token" to "k"))
        out.keys().asSequence().toSet() shouldBe setOf("shared.rd_token")
        val theirs = JSONObject().apply { never.forEach { put("kumahon.$it", entry("x", 5, "pc")) } }
        var applied = emptyMap<String, Any?>()
        s.incoming(theirs, emptyMap()) { applied = it; emptySet() } shouldBe emptySet()
        applied shouldBe emptyMap()
    }

    @Test
    fun `first outgoing is before any time, later ones stamp only what changed`() {
        val s = sync("a", "tab")
        val first = s.outgoing(mapOf("rd_token" to "k1", "anki_deck" to "Mining"))
        first.getJSONObject("shared.rd_token").getLong("t") shouldBe -1L
        clock = 2_000
        val second = s.outgoing(mapOf("rd_token" to "k2", "anki_deck" to "Mining"))
        second.getJSONObject("shared.rd_token").getLong("t") shouldBe 2_000L
        second.getJSONObject("shared.rd_token").getString("by") shouldBe "tab"
        second.getJSONObject("kumahon.anki_deck").getLong("t") shouldBe -1L
    }

    @Test
    fun `a removed setting goes out as null and a null removes it on the other side`() {
        val a = sync("a", "tab")
        val b = sync("b", "pc")
        a.outgoing(mapOf("anki_deck" to "k"))
        clock = 5_000
        val gone = wire(a.outgoing(emptyMap()))
        gone.getJSONObject("kumahon.anki_deck").isNull("v") shouldBe true
        gone.getJSONObject("kumahon.anki_deck").has("v") shouldBe true
        var applied = emptyMap<String, Any?>()
        b.incoming(wire(JSONObject().put("kumahon.anki_deck", entry("k", 0, "tab"))), emptyMap()) { applied = it; emptySet() }
        applied shouldBe mapOf("anki_deck" to "k")
        b.incoming(gone, mapOf("anki_deck" to "k")) { applied = it; emptySet() }
        applied shouldBe mapOf("anki_deck" to null)
    }

    @Test
    fun `a blank or null key from another device never wipes a saved key`() {
        val s = sync("a", "tab")
        var applied = emptyMap<String, Any?>()
        s.incoming(JSONObject().put("shared.rd_token", entry("", 9_000, "kp")), mapOf("rd_token" to "mine")) { applied = it; emptySet() } shouldBe emptySet()
        s.incoming(JSONObject().put("shared.anilist_token", entry(null, 9_000, "kp")), mapOf("anilist_token" to "mine")) { applied = it; emptySet() } shouldBe emptySet()
        applied shouldBe emptyMap()
        s.incoming(JSONObject().put("shared.rd_token", entry("new", 9_500, "kp")), mapOf("rd_token" to "mine")) { applied = it; emptySet() } shouldBe setOf("rd_token")
        s.incoming(JSONObject().put("shared.anilist_token", entry("t", 9_500, "kp")), emptyMap()) { applied = it; emptySet() } shouldBe setOf("anilist_token")
    }

    @Test
    fun `the newest change wins, a tie goes to the larger device name`() {
        val s = sync("a", "tab")
        var applied = emptyMap<String, Any?>()
        fun take(v: String, t: Long, by: String) = s.incoming(JSONObject().put("shared.rd_token", entry(v, t, by)), mapOf("rd_token" to "cur")) { applied = it; emptySet() }
        take("one", 10, "pc") shouldBe setOf("rd_token")
        applied = emptyMap()
        take("old", 5, "pc") shouldBe emptySet()
        applied shouldBe emptyMap()
        take("tie-low", 10, "aaa") shouldBe emptySet()
        take("tie-high", 10, "zzz") shouldBe setOf("rd_token")
        applied shouldBe mapOf("rd_token" to "tie-high")
        take("newer", 11, "aaa") shouldBe setOf("rd_token")
    }

    @Test
    fun `a reinstalled device takes the real first-run values and its blanks never beat them`() {
        val phone = sync("phone", "Pixel 8a")
        val real = wire(phone.outgoing(mapOf("rd_token" to "real", "anki_deck" to "Mining")))
        val tablet = sync("fresh", "SM-T970")
        val blanks = wire(tablet.outgoing(mapOf("rd_token" to null, "anki_deck" to "")))
        var applied = emptyMap<String, Any?>()
        phone.incoming(blanks, mapOf("rd_token" to "real", "anki_deck" to "Mining")) { applied = it; emptySet() } shouldBe emptySet()
        applied shouldBe emptyMap()
        tablet.incoming(real, mapOf("rd_token" to null, "anki_deck" to "")) { applied = it; emptySet() } shouldBe setOf("rd_token", "anki_deck")
        applied shouldBe mapOf("rd_token" to "real", "anki_deck" to "Mining")
    }

    @Test
    fun `a reinstalled device's default values never beat real first-run values`() {
        val defaults = mapOf("anki_tags" to "chimahon", "anki_dup_check" to true)
        val phone = make(android, File(dir, "p.json"), { "Pixel 8a" }, { clock }, defaults)
        val tablet = make(android, File(dir, "t.json"), { "SM-T970" }, { clock }, defaults)
        val real = wire(phone.outgoing(mapOf("anki_tags" to "mine", "anki_dup_check" to false)))
        val fresh = wire(tablet.outgoing(defaults))
        fresh.length() shouldBe 0
        tablet.incoming(JSONObject(), defaults) { emptySet() }
        clock = 3_000
        tablet.outgoing(defaults).length() shouldBe 0
        phone.incoming(fresh, mapOf("anki_tags" to "mine", "anki_dup_check" to false)) { emptySet() } shouldBe emptySet()
        tablet.incoming(real, defaults) { emptySet() } shouldBe setOf("anki_tags", "anki_dup_check")
        clock = 7_000
        val after = tablet.outgoing(mapOf("anki_tags" to "mine", "anki_dup_check" to false))
        after.getJSONObject("kumahon.anki_tags").getLong("t") shouldBe -1L
        after.getJSONObject("kumahon.anki_tags").getString("by") shouldBe "Pixel 8a"
    }

    @Test
    fun `two real first-run values settle on the same one everywhere`() {
        val a = sync("a", "aaa")
        val z = sync("z", "zzz")
        val fromA = wire(a.outgoing(mapOf("anki_deck" to "A")))
        val fromZ = wire(z.outgoing(mapOf("anki_deck" to "Z")))
        a.incoming(fromZ, mapOf("anki_deck" to "A")) { emptySet() } shouldBe setOf("anki_deck")
        z.incoming(fromA, mapOf("anki_deck" to "Z")) { emptySet() } shouldBe emptySet()
    }

    @Test
    fun `a broken state file counts as a first run and takes nothing`() {
        val s = sync("a", "tab")
        s.outgoing(mapOf("rd_token" to "k"))
        File(dir, "a.json").writeText("{\"shared.rd_tok")
        s.incoming(JSONObject().put("shared.rd_token", entry("x", 5, "pc")), mapOf("rd_token" to "k")) { emptySet() } shouldBe emptySet()
        clock = 9_000
        s.outgoing(mapOf("rd_token" to "stale")).getJSONObject("shared.rd_token").getLong("t") shouldBe -1L
    }

    @Test
    fun `a value equal to ours is recorded but not applied`() {
        val s = sync("a", "tab")
        var called = false
        s.incoming(JSONObject().put("shared.rd_token", entry("k", 7, "pc")), mapOf("rd_token" to "k")) { called = true; emptySet() } shouldBe emptySet()
        called shouldBe false
        s.incoming(JSONObject().put("shared.rd_token", entry("z", 6, "pc")), mapOf("rd_token" to "k")) { called = true; emptySet() } shouldBe emptySet()
        called shouldBe false
    }

    @Test
    fun `a value of the wrong type is refused and not remembered`() {
        val s = sync("a", "tab")
        val theirs = JSONObject().put("kumahon.anki_dup_check", entry("yes", 9, "pc"))
        s.incoming(theirs, mapOf("anki_dup_check" to true)) { error("must not apply") } shouldBe emptySet()
        s.incoming(JSONObject().put("kumahon.anki_dup_check", entry(false, 8, "pc")), mapOf("anki_dup_check" to true)) { emptySet() } shouldBe setOf("anki_dup_check")
    }

    @Test
    fun `a value the app could not store is tried again next time`() {
        val s = sync("a", "tab")
        val theirs = JSONObject().put("shared.anilist_token", entry("tok", 9, "pc"))
        s.incoming(theirs, emptyMap()) { setOf("anilist_token") } shouldBe emptySet()
        var applied = emptyMap<String, Any?>()
        s.incoming(theirs, emptyMap()) { applied = it; emptySet() } shouldBe setOf("anilist_token")
        applied shouldBe mapOf("anilist_token" to "tok")
    }

    @Test
    fun `every value type crosses the wire as it left, empty is not missing`() {
        val values = mapOf(
            "rd_token" to "",
            "anki_deck" to "Mining::日本語",
            "anki_dup_check" to false,
            "rd_sources_order" to listOf(30L, 10L, 20L),
            "rd_sources_off" to emptyList<Long>(),
            "anki_field_map" to """{"a":"{b}"}""",
        )
        val out = wire(sync("a", "tab").outgoing(values))
        var applied = emptyMap<String, Any?>()
        val have = mapOf("anki_deck" to "other", "anki_dup_check" to true, "rd_sources_order" to listOf(1L), "rd_sources_off" to listOf(1L), "anki_field_map" to "{}")
        sync("b", "pc").incoming(out, have) { applied = it; emptySet() }
        applied.keys shouldBe values.keys
        values.forEach { (k, v) ->
            val got = applied.getValue(k)
            if (v is List<*>) (got as List<*>).map { (it as Number).toLong() } shouldBe v else got shouldBe v
        }
        (applied["rd_sources_order"] as List<*>).map { (it as Number).toLong() } shouldBe listOf(30L, 10L, 20L)
    }

    @Test
    fun `the state survives a restart`() {
        sync("a", "tab").incoming(JSONObject().put("shared.rd_token", entry("k", 9, "pc")), emptyMap()) { emptySet() }
        var called = false
        sync("a", "tab").incoming(JSONObject().put("shared.rd_token", entry("k2", 9, "pc")), mapOf("rd_token" to "k")) { called = true; emptySet() }
        called shouldBe false
        JSONObject(File(dir, "a.json").readText()).getJSONObject("shared.rd_token").getLong("t") shouldBe 9L
    }

    @Test
    fun `string sets go out sorted and come back as a list, merge decides the value`() {
        val (n, k) = SettingsSync.names(setOf("addons", "dict_profiles"), mapOf("dict_profiles" to "shared.dict_profiles"), "kumapie.")
        val a = SettingsSync(File(dir, "set-a.json"), { "tab" }, n, k, { clock })
        val out = wire(a.outgoing(mapOf("addons" to setOf("b", "a", "c"))))
        out.getJSONObject("kumapie.addons").getJSONArray("v").toList() shouldBe listOf("a", "b", "c")
        var applied = emptyMap<String, Any?>()
        val b = SettingsSync(File(dir, "set-b.json"), { "pc" }, n, k, { clock }, merge = { key, have, theirs -> if (key == "dict_profiles") "$have+$theirs" else theirs })
        b.incoming(out, mapOf("addons" to setOf("z"))) { applied = it; emptySet() } shouldBe setOf("addons")
        applied shouldBe mapOf("addons" to listOf("a", "b", "c"))
        b.incoming(JSONObject().put("shared.dict_profiles", entry("theirs", 5, "tab")), mapOf("dict_profiles" to "mine")) { applied = it; emptySet() }
        applied shouldBe mapOf("dict_profiles" to "mine+theirs")
    }
}

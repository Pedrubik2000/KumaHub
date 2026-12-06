package kumahub.srs

/** In-memory [PeerPrefs] over a map, for tests. */
fun MutableMap<String, String?>.asPrefs() = object : PeerPrefs {
    override fun get(k: String) = this@asPrefs[k]
    override fun put(k: String, v: String?) { this@asPrefs[k] = v }
}

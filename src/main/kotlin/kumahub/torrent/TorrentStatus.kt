package kumahub.torrent

import org.json.JSONObject

class TorrentFile(val idx: Int, val name: String, val size: Long)

class TorrentStatus(val ready: Boolean, val peers: Int, val files: List<TorrentFile>) {
    companion object {
        fun parse(o: JSONObject): TorrentStatus {
            val a = o.optJSONArray("files")
            val files = List(a?.length() ?: 0) { i ->
                val f = a!!.getJSONObject(i)
                TorrentFile(f.getInt("idx"), f.getString("name"), f.optLong("size", 0))
            }
            return TorrentStatus(o.optBoolean("hasInfo", false), o.optInt("peers", 0), files)
        }

        fun parse(text: String): TorrentStatus = parse(JSONObject(text))
    }
}

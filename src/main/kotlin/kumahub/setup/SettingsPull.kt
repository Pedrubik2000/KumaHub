package kumahub.setup

import kumahub.srs.PeerPrefs
import kumahub.srs.PeerSync
import kumahub.srs.hub.HubServer
import org.json.JSONObject

object SettingsPull {
    sealed interface Result {
        class Got(val answer: JSONObject) : Result {
            val names: List<String> get() = answer.optJSONObject(kumahub.settings.SettingsSync.PART)?.keys()?.asSequence()?.toList().orEmpty()
        }
        data object Already : Result
        data object Failed : Result
    }

    fun pull(prefs: PeerPrefs, send: (device: String, body: ByteArray, sig: String) -> HubServer.Reply?): Result {
        val device = prefs.get(PeerSync.DEVICE_NAME)?.ifBlank { null } ?: return Result.Failed
        val secret = prefs.get(PeerSync.SECRET)?.ifBlank { null } ?: return Result.Failed
        val mine = SetupCopy.ephemeral()
        val body = SiblingPull({ device }).request(device, mine)
        val r = send(device, body, PeerSync.sign(secret, PeerSync.routeBytes(SiblingPull.PATH, body))) ?: return Result.Failed
        if (r.status == 410) return Result.Already
        if (r.status != 200 || !PeerSync.verify(secret, PeerSync.routeBytes(SiblingPull.PATH, r.body), r.sig)) return Result.Failed
        return runCatching { Result.Got(JSONObject(String(SetupCopy.open(secret, mine, r.body)))) }.getOrElse { Result.Failed }
    }
}

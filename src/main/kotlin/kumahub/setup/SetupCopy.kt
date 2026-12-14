package kumahub.setup

import kumahub.srs.PeerSync
import kumahub.srs.hub.HubServer
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object SetupCopy {
    const val WINDOW_MS = 10 * 60_000L
    const val FAILED = "Could not copy the setup."
    const val GONE = "Could not copy the setup: pair the devices again."
    const val NOT_PAIRED = "Not paired: allow this device on the other one first."
    const val WRONG_SIG = "Wrong signature: pair the devices again."

    class Bundle(val parts: Map<String, Map<String, Any?>>, val summary: Map<String, String> = emptyMap()) {
        fun toJson(): JSONObject = JSONObject()
            .put("parts", JSONObject().apply { parts.forEach { (g, m) -> put(g, JSONObject().apply { m.forEach { (k, v) -> put(k, encode(v)) } }) } })
            .put("summary", JSONObject(summary))
    }

    sealed interface Got {
        class Ok(val bundle: Bundle) : Got
        data object Old : Got
        class Failed(val message: String) : Got
    }

    fun read(o: JSONObject): Bundle {
        val parts = o.getJSONObject("parts")
        val summary = o.optJSONObject("summary") ?: JSONObject()
        return Bundle(
            parts.keys().asSequence().associateWith { g -> parts.getJSONObject(g).let { p -> p.keys().asSequence().associateWith { decode(p.get(it)) } } },
            parts.keys().asSequence().associateWith { summary.optString(it) },
        )
    }

    fun copy(bundle: Bundle, ticked: Set<String>, accept: (group: String, key: String, value: Any?) -> Boolean = { _, _, _ -> true }, put: (key: String, value: Any?) -> Unit): List<String> {
        val copied = ArrayList<String>()
        for ((group, part) in bundle.parts) {
            if (group !in ticked) continue
            for ((k, v) in part) if (accept(group, k, v)) { put(k, v); copied += k }
        }
        return copied
    }

    fun ephemeral(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun pub(pair: KeyPair): String = b64(pair.public.encoded)

    private fun derive(mine: PrivateKey, theirs: ByteArray, secret: String): SecretKeySpec {
        val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs))
        val shared = KeyAgreement.getInstance("ECDH").apply { init(mine); doPhase(peer, true) }.generateSecret()
        return SecretKeySpec(MessageDigest.getInstance("SHA-256").apply { update(shared); update(secret.toByteArray()) }.digest(), "AES")
    }

    fun seal(secret: String, clientPub: ByteArray, plain: ByteArray): ByteArray {
        val mine = ephemeral()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val box = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, derive(mine.private, clientPub, secret), GCMParameterSpec(128, iv)) }.doFinal(plain)
        return JSONObject().put("pub", pub(mine)).put("iv", b64(iv)).put("box", b64(box)).toString().toByteArray()
    }

    fun open(secret: String, mine: KeyPair, sealed: ByteArray): ByteArray {
        val o = JSONObject(String(sealed))
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, derive(mine.private, un64(o.getString("pub")), secret), GCMParameterSpec(128, un64(o.getString("iv")))) }
            .doFinal(un64(o.getString("box")))
    }

    fun fetch(address: String, device: String, secret: String, mine: KeyPair): Got = runCatching {
        val c = PeerSync.open(address, "/setup", device, secret, "{}".toByteArray())
        val code = c.responseCode
        when {
            code == 404 -> Got.Old
            code != 200 -> Got.Failed(GONE)
            else -> {
                val body = c.inputStream.use { it.readBytes() }
                if (!PeerSync.verify(secret, PeerSync.routeBytes("/setup", body), c.getHeaderField("X-Sig"))) Got.Failed(FAILED)
                else Got.Ok(read(JSONObject(String(open(secret, mine, body)))))
            }
        }
    }.getOrElse { Got.Failed(FAILED) }

    fun encode(v: Any?): Any = when (v) {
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

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    private fun un64(s: String) = Base64.getDecoder().decode(s)
}

class SetupHost(private val windowMs: Long = SetupCopy.WINDOW_MS, private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(val pub: String, val at: Long)

    private val granted = ConcurrentHashMap<String, Entry>()

    fun grant(device: String, pub: String) { if (pub.isNotEmpty()) granted[device] = Entry(pub, now()) }

    fun serve(secrets: List<String>, device: String?, sig: String?, body: ByteArray, build: () -> SetupCopy.Bundle): HubServer.Reply {
        fun refuse(status: Int, line: String) = HubServer.Reply(status, line.toByteArray())
        if (secrets.isEmpty()) return refuse(403, SetupCopy.NOT_PAIRED)
        val secret = secrets.firstOrNull { PeerSync.verify(it, PeerSync.routeBytes("/setup", body), sig) } ?: return refuse(403, SetupCopy.WRONG_SIG)
        val entry = device?.let { granted.remove(it) }
        val pub = entry?.takeIf { now() - it.at in 0..windowMs }?.pub ?: return refuse(403, SetupCopy.GONE)
        return runCatching {
            val out = SetupCopy.seal(secret, Base64.getDecoder().decode(pub), build().toJson().toString().toByteArray())
            HubServer.Reply(200, out, PeerSync.sign(secret, PeerSync.routeBytes("/setup", out)))
        }.getOrElse { refuse(422, SetupCopy.FAILED) }
    }
}

class SiblingPull(private val device: () -> String, private val now: () -> Long = System::currentTimeMillis) {
    private val pulled = ConcurrentHashMap.newKeySet<String>()

    fun answer(sibling: String, values: Map<String, Any?>, name: (String) -> String?): JSONObject? {
        if (!pulled.add(sibling)) return null
        val part = JSONObject()
        for ((k, v) in values) name(k)?.let { part.put(it, JSONObject().put("v", SetupCopy.encode(v)).put("t", now()).put("by", device())) }
        return JSONObject().put(kumahub.settings.SettingsSync.PART, part)
    }

    fun again(sibling: String) { pulled.remove(sibling) }
}

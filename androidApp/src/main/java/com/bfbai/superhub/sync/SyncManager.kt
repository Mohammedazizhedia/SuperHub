// Built with BFB.AI — Built For Benefits, by AI
package com.bfbai.superhub.sync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import com.bfbai.superhub.service.tr
import com.bfbai.superhub.utils.DiagLog
import com.bfbai.superhub.utils.HistoryRepository
import com.bfbai.superhub.utils.ItemKind
import com.bfbai.superhub.utils.PrivacyPolicy
import com.bfbai.superhub.utils.SecureStore
import com.bfbai.superhub.utils.SmartDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

const val DEFAULT_RELAY = "https://ntfy.sh"

/** إعدادات المزامنة (محلية على الجهاز، وسر الربط مشفّر بـ Keystore) */
object SyncPrefs {
    private var p: SharedPreferences? = null

    @Volatile
    private var secretCache: String? = null

    @Synchronized
    fun init(ctx: Context) {
        if (p == null) p = ctx.applicationContext.getSharedPreferences("hubsync_sync", Context.MODE_PRIVATE)
    }

    private fun s(k: String, d: String): String = p?.getString(k, d) ?: d
    private fun b(k: String, d: Boolean): Boolean = p?.getBoolean(k, d) ?: d
    private fun putS(k: String, v: String) { p?.edit()?.putString(k, v)?.apply() }
    private fun putB(k: String, v: Boolean) { p?.edit()?.putBoolean(k, v)?.apply() }

    var enabled: Boolean
        get() = b("enabled", false)
        set(v) = putB("enabled", v)

    var lan: Boolean
        get() = b("lan", true)
        set(v) = putB("lan", v)

    var relay: Boolean
        get() = b("relay", true)
        set(v) = putB("relay", v)

    var images: Boolean
        get() = b("images", true)
        set(v) = putB("images", v)

    // لما يوصل نص من جهاز تاني، يتحط في الحافظة كمان
    var setClipboard: Boolean
        get() = b("set_clipboard", false)
        set(v) = putB("set_clipboard", v)

    var relayUrl: String
        get() = s("relay_url", DEFAULT_RELAY)
        set(v) = putS("relay_url", v)

    var deviceName: String
        get() = s("device_name", Build.MODEL ?: "Device")
        set(v) = putS("device_name", v)

    // آخر رسالة اتعالجت من السيرفر الوسيط ("" = أول مرة)
    var cursor: String
        get() = s("cursor", "")
        set(v) = putS("cursor", v)

    val deviceId: String
        @Synchronized get() {
            var v = s("device_id", "")
            if (v.isEmpty()) {
                val bytes = ByteArray(4)
                SecureRandom().nextBytes(bytes)
                v = bytes.joinToString("") { "%02x".format(it) }
                putS("device_id", v)
            }
            return v
        }

    // ---------- سر الربط (مشفّر بـ Keystore) ----------

    private fun writeSecret(v: String): Boolean {
        val sp = p ?: return false
        if (v.isEmpty()) {
            sp.edit().remove("secret_enc").remove("secret").apply()
            return true
        }
        val enc = SecureStore.encrypt(v)
        return if (enc != null) {
            sp.edit().putString("secret_enc", enc).remove("secret").apply()
            true
        } else {
            DiagLog.d("sync", "keystore unavailable, secret stored without wrapping")
            sp.edit().putString("secret", v).remove("secret_enc").apply()
            false
        }
    }

    var secret: String
        get() {
            secretCache?.let { return it }
            val sp = p ?: return ""
            var v = ""
            val enc = sp.getString("secret_enc", null)
            if (enc != null) {
                v = SecureStore.decrypt(enc) ?: ""
            } else {
                val legacy = sp.getString("secret", "") ?: ""
                if (legacy.isNotEmpty()) {
                    v = legacy
                    if (writeSecret(legacy)) sp.edit().remove("secret").apply()
                }
            }
            secretCache = v
            return v
        }
        set(v) {
            writeSecret(v)
            secretCache = v
        }

    // ---------- اشتقاق المفتاح واسم الغرفة (HKDF) ----------

    private var kFor = ""
    private var kKey = ByteArray(0)
    private var kRoom = ""

    @Synchronized
    private fun derive() {
        val sec = secret
        if (sec.isEmpty() || sec == kFor) return
        val ikm = Base64.decode(sec, Base64.NO_WRAP or Base64.URL_SAFE)
        kKey = SyncCrypto.hkdf(ikm, "key")
        kRoom = SyncCrypto.hkdf(ikm, "room").copyOf(16).joinToString("") { "%02x".format(it) }
        kFor = sec
    }

    fun key(): ByteArray {
        derive()
        return kKey
    }

    fun roomId(): String {
        derive()
        return kRoom
    }

    fun topic(): String = "hs-" + roomId()

    fun paired(): Boolean = secret.isNotEmpty()

    fun newSecret() {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        secret = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE)
        cursor = ""
    }

    fun pairingCode(): String {
        val o = JSONObject()
        o.put("v", 1)
        o.put("s", secret)
        o.put("r", relayUrl)
        return "HUBSYNC1:" + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
    }

    fun applyPairingCode(code: String): Boolean {
        return try {
            val c = code.trim().replace("\\s".toRegex(), "")
            if (!c.startsWith("HUBSYNC1:")) return false
            val o = JSONObject(String(Base64.decode(c.removePrefix("HUBSYNC1:"), Base64.NO_WRAP or Base64.URL_SAFE)))
            val sec = o.getString("s")
            if (Base64.decode(sec, Base64.NO_WRAP or Base64.URL_SAFE).size != 32) return false
            secret = sec
            val r = o.optString("r", "")
            if (r.startsWith("https://")) relayUrl = r
            cursor = ""
            true
        } catch (e: Exception) {
            false
        }
    }

    fun unpair() {
        secret = ""
        enabled = false
        cursor = ""
    }
}

/** AES-256-GCM + HKDF-SHA256: المفتاح عند الأجهزة بس، والسيرفر بيشوف نص مشفّر */
object SyncCrypto {
    private val rnd = SecureRandom()
    private val AAD = "hubsync1".toByteArray()
    private val SALT = "hubsync-v1".toByteArray()

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(data)
    }

    // HKDF (extract + expand لبلوك واحد = 32 بايت)
    fun hkdf(ikm: ByteArray, info: String): ByteArray {
        val prk = hmac(SALT, ikm)
        return hmac(prk, info.toByteArray() + byteArrayOf(1))
    }

    fun enc(plain: ByteArray): String {
        val iv = ByteArray(12)
        rnd.nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(SyncPrefs.key(), "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(AAD)
        return Base64.encodeToString(iv + c.doFinal(plain), Base64.NO_WRAP)
    }

    fun dec(line: String): ByteArray? {
        return try {
            val all = Base64.decode(line.trim(), Base64.NO_WRAP)
            if (all.size < 29) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(SyncPrefs.key(), "AES"),
                GCMParameterSpec(128, all.copyOfRange(0, 12))
            )
            c.updateAAD(AAD)
            c.doFinal(all.copyOfRange(12, all.size))
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * المزامنة: نفس الواي فاي مباشرة (NSD + سوكيت) + عبر النت (ntfy) + حزمة يدوية.
 * شكل الرسالة المشفّرة: [4 بايت طول الترويسة][ترويسة JSON][المحتوى]
 */
object SyncManager {

    private const val MAX_IMAGE = 4 * 1024 * 1024
    private const val MAX_TEXT = 90_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var started = false
    private var watchJob: Job? = null
    private var pollJob: Job? = null

    @Volatile
    private var relayConn: HttpURLConnection? = null

    private val seenKeys = HashSet<String>()
    private val seenIds = LinkedHashSet<String>()
    private val remoteTexts = HashMap<String, Long>()
    private val peers = ConcurrentHashMap<String, String>()

    private var server: ServerSocket? = null
    private var nsd: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private val resolveQ = java.util.ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    private var relayState = "-"
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    private fun active(): Boolean = SyncPrefs.enabled && SyncPrefs.paired()

    fun refresh() {
        _status.value = when {
            !SyncPrefs.paired() -> tr("غير مربوط", "Not paired")
            !SyncPrefs.enabled -> tr("متوقفة", "Off")
            else -> "LAN: ${peers.size} • " + tr("النت", "Internet") + ": $relayState"
        }
    }

    @Synchronized
    fun start(ctx: Context) {
        SyncPrefs.init(ctx)
        app = ctx.applicationContext
        if (started) return
        started = true
        watchJob = scope.launch { watch() }
        restart()
    }

    @Synchronized
    fun stop() {
        started = false
        watchJob?.cancel()
        watchJob = null
        stopTransports()
    }

    fun restart() {
        scope.launch { rebuild() }
    }

    @Synchronized
    private fun rebuild() {
        stopTransports()
        if (active()) startTransports()
        refresh()
    }

    private fun startTransports() {
        if (SyncPrefs.lan) startLan()
        if (SyncPrefs.relay) startRelay()
    }

    private fun stopTransports() {
        pollJob?.cancel()
        pollJob = null
        try { relayConn?.disconnect() } catch (e: Exception) { }
        relayConn = null
        try { server?.close() } catch (e: Exception) { }
        server = null
        val m = nsd
        if (m != null) {
            try { discListener?.let { m.stopServiceDiscovery(it) } } catch (e: Exception) { }
            try { regListener?.let { m.unregisterService(it) } } catch (e: Exception) { }
        }
        discListener = null
        regListener = null
        nsd = null
        peers.clear()
        synchronized(resolveQ) { resolveQ.clear(); resolving = false }
        relayState = "-"
    }

    // ---------- مراقبة العناصر الجديدة وإرسالها ----------

    private suspend fun watch() {
        var baselined = false
        combine(HistoryRepository.items, HistoryRepository.loaded) { a, b -> Pair(a, b) }
            .collect { (list, loaded) ->
                if (!loaded) return@collect
                if (!baselined) {
                    baselined = true
                    for (item in list) seenKeys.add(HistoryRepository.keyOf(item))
                    return@collect
                }
                val now = System.currentTimeMillis()
                for (item in list) {
                    if (!seenKeys.add(HistoryRepository.keyOf(item))) continue
                    if (HistoryRepository.isRemote(item)) continue
                    if (!active() || PrivacyPolicy.isPrivateMode()) continue

                    val path = item.imagePath
                    if (path != null) {
                        if (SyncPrefs.images) scope.launch { sendImage(path, item.source, item.timestamp) }
                        continue
                    }
                    if (item.text.length > MAX_TEXT) continue
                    // أكواد التحقق ما بتتزامنش أبداً
                    if (item.text.length <= 1000 && SmartDetector.detect(item.text).kind == ItemKind.OTP) continue
                    val rt = synchronized(remoteTexts) { remoteTexts[item.text] }
                    if (rt != null && now - rt < 60_000L) continue
                    dispatch("txt", item.source, item.timestamp, item.text.toByteArray(), null)
                }
            }
    }

    private fun sendImage(path: String, source: String, ts: Long) {
        try {
            val f = File(path)
            if (!f.exists()) return
            if (f.length() > MAX_IMAGE) {
                DiagLog.d("sync", "image too big to sync: ${f.length()}")
                return
            }
            val ext = f.extension.lowercase().let { if (it in setOf("jpg", "png", "webp", "gif")) it else "jpg" }
            dispatch("img", source, ts, f.readBytes(), ext)
        } catch (e: Exception) {
            DiagLog.d("sync", "image send failed: ${e.javaClass.simpleName}")
        }
    }

    private fun pack(header: JSONObject, body: ByteArray): String {
        val h = header.toString().toByteArray()
        val buf = ByteBuffer.allocate(4 + h.size + body.size)
        buf.putInt(h.size)
        buf.put(h)
        buf.put(body)
        return SyncCrypto.enc(buf.array())
    }

    private fun dispatch(kind: String, source: String, ts: Long, body: ByteArray, ext: String?) {
        val id = SyncPrefs.deviceId + ":" + ts
        val h = JSONObject()
        h.put("i", id)
        h.put("d", SyncPrefs.deviceId)
        h.put("n", SyncPrefs.deviceName)
        h.put("t", ts)
        h.put("k", kind)
        h.put("s", source)
        if (ext != null) h.put("e", ext)
        val line = pack(h, body)
        synchronized(seenIds) { seenIds.add(id) }
        DiagLog.d("sync", "send $kind ${body.size}B lan=${SyncPrefs.lan} relay=${SyncPrefs.relay}")
        if (SyncPrefs.lan) sendLan(line)
        if (SyncPrefs.relay) sendRelay(line)
    }

    fun sendTest() {
        val t = "HubSync test " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        dispatch("txt", "test", System.currentTimeMillis(), t.toByteArray(), null)
    }

    // ---------- الاستقبال ----------

    private fun handleLine(line: String, viaLan: Boolean) {
        val raw = SyncCrypto.dec(line) ?: return
        if (raw.size < 6) return
        val hl = ByteBuffer.wrap(raw).getInt(0)
        if (hl <= 0 || hl > 4096 || 4 + hl > raw.size) return
        val h = try { JSONObject(String(raw, 4, hl)) } catch (e: Exception) { return }
        val body = raw.copyOfRange(4 + hl, raw.size)

        val id = h.optString("i")
        if (id.isEmpty()) return
        if (h.optString("d") == SyncPrefs.deviceId) return
        // حماية من إعادة تشغيل رسالة قديمة
        val maxAge = if (viaLan) 10 * 60_000L else 24 * 3_600_000L
        if (abs(System.currentTimeMillis() - h.optLong("t", 0L)) > maxAge) return
        synchronized(seenIds) {
            if (!seenIds.add(id)) return
            if (seenIds.size > 500) seenIds.remove(seenIds.first())
        }
        val src = "↔ " + h.optString("n", "?")

        when (h.optString("k")) {
            "txt" -> {
                if (body.isEmpty() || body.size > MAX_TEXT * 4) return
                val text = String(body)
                if (text.isBlank() || text.length > MAX_TEXT) return
                synchronized(remoteTexts) {
                    remoteTexts[text] = System.currentTimeMillis()
                    if (remoteTexts.size > 200) remoteTexts.clear()
                }
                DiagLog.d("sync", "received text ${text.length} chars")
                HistoryRepository.add(text, src, null, true)
                if (SyncPrefs.setClipboard) main.post { setClip(text) }
            }
            "img" -> {
                if (!SyncPrefs.images || body.isEmpty() || body.size > MAX_IMAGE + 1024) return
                val path = saveRemoteImage(body, h.optString("e", "jpg")) ?: return
                DiagLog.d("sync", "received image ${body.size}B")
                HistoryRepository.addImage(path, src, null, true)
            }
        }
    }

    // بنتأكد إنها صورة فعلاً ونمتداد من قائمة محدودة قبل ما نحفظها
    private fun saveRemoteImage(body: ByteArray, ext: String): String? {
        val c = app ?: return null
        val e = if (ext in setOf("jpg", "png", "webp", "gif")) ext else "jpg"
        return try {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(body, 0, body.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0 || o.outWidth.toLong() * o.outHeight > 40_000_000L) {
                null
            } else {
                val dir = File(c.filesDir, "hubsync_images")
                dir.mkdirs()
                val f = File(dir, "img_" + System.currentTimeMillis() + "_" + (Math.random() * 10000).toInt() + "." + e)
                f.writeBytes(body)
                f.absolutePath
            }
        } catch (ex: Exception) {
            null
        }
    }

    private fun setClip(text: String) {
        val c = app ?: return
        try {
            HistoryRepository.ignoreClipUntil = System.currentTimeMillis() + 4000
            val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("hubsync-sync", text))
        } catch (e: Exception) {
        }
    }

    // ---------- نفس الواي فاي ----------

    private fun startLan() {
        val ctx = app ?: return
        try {
            val ss = ServerSocket(0)
            server = ss
            scope.launch {
                while (isActive && !ss.isClosed) {
                    try {
                        val s = ss.accept()
                        scope.launch { serve(s) }
                    } catch (e: Exception) {
                        break
                    }
                }
            }
            val mgr = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = mgr
            val tag = SyncPrefs.roomId().take(8)
            val me = SyncPrefs.deviceId

            val info = NsdServiceInfo()
            info.serviceName = "hubsync-$tag-$me"
            info.serviceType = "_hubsync._tcp."
            info.port = ss.localPort

            val reg = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(i: NsdServiceInfo?, c: Int) { DiagLog.d("sync", "nsd register failed $c") }
                override fun onUnregistrationFailed(i: NsdServiceInfo?, c: Int) { }
                override fun onServiceRegistered(i: NsdServiceInfo?) { DiagLog.d("sync", "nsd registered") }
                override fun onServiceUnregistered(i: NsdServiceInfo?) { }
            }
            regListener = reg
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)

            val disc = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(t: String?, c: Int) { DiagLog.d("sync", "nsd discovery failed $c") }
                override fun onStopDiscoveryFailed(t: String?, c: Int) { }
                override fun onDiscoveryStarted(t: String?) { }
                override fun onDiscoveryStopped(t: String?) { }
                override fun onServiceFound(si: NsdServiceInfo) {
                    val n = si.serviceName ?: return
                    if (n.startsWith("hubsync-$tag-") && !n.contains("-$me")) enqueueResolve(si)
                }

                override fun onServiceLost(si: NsdServiceInfo) {
                    peers.remove(si.serviceName)
                    refresh()
                }
            }
            discListener = disc
            mgr.discoverServices("_hubsync._tcp.", NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (e: Exception) {
            DiagLog.d("sync", "lan start failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun enqueueResolve(si: NsdServiceInfo) {
        synchronized(resolveQ) { resolveQ.add(si) }
        pumpResolve()
    }

    private fun pumpResolve() {
        val mgr = nsd ?: return
        var next: NsdServiceInfo? = null
        synchronized(resolveQ) {
            if (!resolving) {
                next = resolveQ.poll()
                if (next != null) resolving = true
            }
        }
        val target = next ?: return
        val done = {
            synchronized(resolveQ) { resolving = false }
            main.postDelayed({ pumpResolve() }, 200)
        }
        try {
            mgr.resolveService(target, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo?, e: Int) { done() }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    val h = s.host?.hostAddress
                    if (h != null) {
                        peers[s.serviceName] = h + ":" + s.port
                        DiagLog.d("sync", "peer found ${s.serviceName}")
                        refresh()
                    }
                    done()
                }
            })
        } catch (e: Exception) {
            done()
        }
    }

    private fun serve(s: Socket) {
        try {
            s.soTimeout = 20_000
            BufferedReader(InputStreamReader(s.getInputStream())).use { r ->
                while (true) {
                    val l = r.readLine() ?: break
                    if (l.length < 8_000_000) handleLine(l, true)
                }
            }
        } catch (e: Exception) {
        } finally {
            try { s.close() } catch (e: Exception) { }
        }
    }

    private fun sendLan(line: String) {
        for (addr in peers.values) {
            scope.launch {
                try {
                    val i = addr.lastIndexOf(':')
                    val host = addr.substring(0, i)
                    val port = addr.substring(i + 1).toInt()
                    Socket().use { sock ->
                        sock.connect(InetSocketAddress(host, port), 2000)
                        sock.getOutputStream().apply {
                            write((line + "\n").toByteArray())
                            flush()
                        }
                    }
                } catch (e: Exception) {
                    DiagLog.d("sync", "lan send failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    // ---------- عبر النت (ntfy: اتصال مفتوح لاستقبال فوري) ----------

    private fun relayBase(): String? {
        val b = SyncPrefs.relayUrl.trim().trimEnd('/')
        return if (b.startsWith("https://")) b else null
    }

    private fun sendRelay(line: String) {
        val base = relayBase()
        if (base == null) {
            relayState = tr("HTTPS بس", "HTTPS only")
            refresh()
            return
        }
        val url = "$base/${SyncPrefs.topic()}"
        scope.launch {
            val ok = httpPost(url, line, line.length > 3900)
            relayState = if (ok) "ok" else tr("فشل الإرسال", "send failed")
            refresh()
        }
    }

    private fun startRelay() {
        val ctx = app ?: return
        val base = relayBase()
        if (base == null) {
            relayState = tr("HTTPS بس", "HTTPS only")
            return
        }
        val topic = SyncPrefs.topic()
        pollJob = scope.launch {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            var backoff = 3000L
            while (isActive) {
                if (!pm.isInteractive) {
                    delay(3000)
                    continue
                }
                val since = SyncPrefs.cursor.ifEmpty { (System.currentTimeMillis() / 1000).toString() }
                var c: HttpURLConnection? = null
                try {
                    c = URL("$base/$topic/json?since=$since").openConnection() as HttpURLConnection
                    relayConn = c
                    c.connectTimeout = 10_000
                    c.readTimeout = 100_000
                    if (c.responseCode !in 200..299) throw IOException("http ${c.responseCode}")
                    relayState = "ok"
                    refresh()
                    backoff = 3000L
                    c.inputStream.bufferedReader().use { r ->
                        while (isActive) {
                            val l = r.readLine() ?: break
                            if (!pm.isInteractive) break
                            if (l.isNotBlank()) handleEvent(base, l)
                        }
                    }
                    delay(1000)
                } catch (e: Exception) {
                    if (!isActive) break
                    relayState = tr("خطأ اتصال", "connection error")
                    refresh()
                    delay(backoff)
                    backoff = minOf(backoff * 2, 60_000L)
                } finally {
                    try { c?.disconnect() } catch (e: Exception) { }
                }
            }
        }
    }

    private fun handleEvent(base: String, line: String) {
        val o = try { JSONObject(line) } catch (e: Exception) { return }
        if (o.optString("event") != "message") return
        val id = o.optString("id")
        var body = o.optString("message")
        val att = o.optJSONObject("attachment")
        if (att != null) {
            val u = att.optString("url")
            // بنقبل المرفقات من نفس السيرفر بس
            if (!u.startsWith("$base/") || att.optLong("size", 0L) > 12_000_000L) return
            body = httpGet(u) ?: return
        }
        if (id.isNotEmpty()) SyncPrefs.cursor = id
        handleLine(body, false)
    }

    private fun httpPost(url: String, body: String, asFile: Boolean): Boolean {
        var c: HttpURLConnection? = null
        return try {
            val bytes = body.toByteArray()
            c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = if (asFile) "PUT" else "POST"
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.doOutput = true
            c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("Content-Type", "text/plain")
            if (asFile) c.setRequestProperty("Filename", "p.txt")
            c.outputStream.use { it.write(bytes) }
            c.responseCode in 200..299
        } catch (e: Exception) {
            false
        } finally {
            c?.disconnect()
        }
    }

    private fun httpGet(url: String): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            if (c.responseCode !in 200..299) null else c.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    // ---------- الحزمة اليدوية (احتياطي) ----------

    fun buildPack(): String {
        val arr = JSONArray()
        val items = HistoryRepository.items.value
            .filter { it.imagePath == null && !(it.text.length <= 1000 && SmartDetector.detect(it.text).kind == ItemKind.OTP) }
            .take(20)
        for (it in items) {
            val o = JSONObject()
            o.put("x", it.text)
            o.put("s", it.source)
            arr.put(o)
        }
        return "HUBSYNCPACK1:" + SyncCrypto.enc(arr.toString().toByteArray())
    }

    // بيرجّع عدد العناصر اللي اتضافت، أو -1 لو الحزمة مش صالحة
    fun importPack(text: String): Int {
        val t = text.trim()
        if (!t.startsWith("HUBSYNCPACK1:")) return -1
        val raw = SyncCrypto.dec(t.removePrefix("HUBSYNCPACK1:")) ?: return -1
        return try {
            val arr = JSONArray(String(raw))
            var n = 0
            for (i in arr.length() - 1 downTo 0) {
                val o = arr.getJSONObject(i)
                val x = o.optString("x")
                if (x.isBlank() || x.length > MAX_TEXT) continue
                synchronized(remoteTexts) { remoteTexts[x] = System.currentTimeMillis() }
                HistoryRepository.add(x, "↔ " + o.optString("s", "pack"), null, true)
                n++
            }
            n
        } catch (e: Exception) {
            -1
        }
    }
}

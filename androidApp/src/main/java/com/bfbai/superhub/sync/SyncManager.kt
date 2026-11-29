// Built with BFB.AI
package com.bfbai.superhub.sync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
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
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** إعدادات المزامنة (بتتحفظ محلياً على الجهاز بس) */
object SyncPrefs {
    private var p: SharedPreferences? = null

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

    // لما يوصل نص من جهاز تاني، يتحط في الحافظة كمان (عشان تلصقه على طول)
    var setClipboard: Boolean
        get() = b("set_clipboard", false)
        set(v) = putB("set_clipboard", v)

    var relayUrl: String
        get() = s("relay_url", "")
        set(v) = putS("relay_url", v)

    var secret: String
        get() = s("secret", "")
        set(v) = putS("secret", v)

    var deviceName: String
        get() = s("device_name", Build.MODEL ?: "Device")
        set(v) = putS("device_name", v)

    // آخر رسالة اتسحبت من السيرفر الوسيط (-1 = أول مرة)
    var cursor: Long
        get() = p?.getLong("cursor", -1L) ?: -1L
        set(v) { p?.edit()?.putLong("cursor", v)?.apply() }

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

    fun paired(): Boolean = secret.isNotEmpty()

    fun newSecret() {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        secret = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE)
        cursor = -1L
    }

    private fun sha(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

    // اسم الغرفة على السيرفر (مش بيكشف المفتاح)
    fun roomId(): String = sha("room:" + secret).joinToString("") { "%02x".format(it) }.take(32)

    fun key(): ByteArray = sha("key:" + secret)

    fun pairingCode(): String {
        val o = JSONObject()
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
            if (sec.length < 20) return false
            secret = sec
            val r = o.optString("r", "")
            if (r.isNotEmpty()) relayUrl = r
            cursor = -1L
            true
        } catch (e: Exception) {
            false
        }
    }

    fun unpair() {
        secret = ""
        enabled = false
        cursor = -1L
    }
}

/** تشفير AES-256-GCM: المفتاح عند الأجهزة بس، والسيرفر بيشوف نص مشفّر */
object SyncCrypto {
    private val rnd = SecureRandom()

    fun enc(plain: ByteArray): String {
        val iv = ByteArray(12)
        rnd.nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(SyncPrefs.key(), "AES"), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + c.doFinal(plain), Base64.NO_WRAP)
    }

    fun dec(line: String): ByteArray? {
        return try {
            val all = Base64.decode(line.trim(), Base64.NO_WRAP)
            if (all.size < 29) return null
            val iv = all.copyOfRange(0, 12)
            val ct = all.copyOfRange(12, all.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(SyncPrefs.key(), "AES"), GCMParameterSpec(128, iv))
            c.doFinal(ct)
        } catch (e: Exception) {
            null
        }
    }
}

/** المزامنة: نفس الواي فاي مباشرة (NSD + سوكيت) + سيرفر وسيط عبر النت + حزمة يدوية */
object SyncManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var started = false
    private var watchJob: Job? = null
    private var pollJob: Job? = null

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
            else -> "LAN: ${peers.size} • " + tr("السيرفر", "Relay") + ": $relayState"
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
                    if (item.imagePath != null) continue
                    if (HistoryRepository.isRemote(item)) continue
                    if (!active()) continue
                    // أكواد التحقق ما بتتزامنش أبداً
                    if (item.text.length <= 1000 && SmartDetector.detect(item.text).kind == ItemKind.OTP) continue
                    val rt = synchronized(remoteTexts) { remoteTexts[item.text] }
                    if (rt != null && now - rt < 60_000L) continue
                    send(item.text, item.source, item.timestamp)
                }
            }
    }

    private fun send(text: String, source: String, ts: Long) {
        val id = SyncPrefs.deviceId + ":" + ts
        val o = JSONObject()
        o.put("i", id)
        o.put("d", SyncPrefs.deviceId)
        o.put("n", SyncPrefs.deviceName)
        o.put("t", ts)
        o.put("x", text)
        o.put("s", source)
        val line = SyncCrypto.enc(o.toString().toByteArray())
        synchronized(seenIds) { seenIds.add(id) }
        DiagLog.d("sync", "send ${text.length} chars lan=${SyncPrefs.lan} relay=${SyncPrefs.relay}")
        if (SyncPrefs.lan) sendLan(line)
        if (SyncPrefs.relay && SyncPrefs.relayUrl.isNotBlank()) {
            val url = SyncPrefs.relayUrl.trim().trimEnd('/') + "/push/" + SyncPrefs.roomId()
            scope.launch {
                val ok = httpPost(url, line)
                relayState = if (ok) "ok" else tr("فشل الإرسال", "send failed")
                refresh()
            }
        }
    }

    fun sendTest() {
        send("HubSync test " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()), "test", System.currentTimeMillis())
    }

    // ---------- الاستقبال ----------

    private fun handleLine(line: String) {
        val raw = SyncCrypto.dec(line) ?: return
        val o = try { JSONObject(String(raw)) } catch (e: Exception) { return }
        val id = o.optString("i")
        if (id.isEmpty()) return
        if (o.optString("d") == SyncPrefs.deviceId) return
        synchronized(seenIds) {
            if (!seenIds.add(id)) return
            if (seenIds.size > 500) seenIds.remove(seenIds.first())
        }
        val text = o.optString("x")
        if (text.isBlank() || text.length > 90_000) return
        val src = "↔ " + o.optString("n", "?")
        synchronized(remoteTexts) {
            remoteTexts[text] = System.currentTimeMillis()
            if (remoteTexts.size > 200) remoteTexts.clear()
        }
        DiagLog.d("sync", "received ${text.length} chars from ${o.optString("n")}")
        HistoryRepository.add(text, src, null, true)
        if (SyncPrefs.setClipboard) main.post { setClip(text) }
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
            s.soTimeout = 8000
            BufferedReader(InputStreamReader(s.getInputStream())).use { r ->
                while (true) {
                    val l = r.readLine() ?: break
                    if (l.length < 400_000) handleLine(l)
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

    // ---------- السيرفر الوسيط (عبر النت) ----------

    private fun startRelay() {
        val ctx = app ?: return
        val base = SyncPrefs.relayUrl.trim().trimEnd('/')
        if (base.isEmpty()) {
            relayState = tr("مفيش عنوان", "no URL")
            return
        }
        val room = SyncPrefs.roomId()
        pollJob = scope.launch {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            var fails = 0
            while (isActive) {
                if (pm.isInteractive) {
                    val first = SyncPrefs.cursor < 0L
                    val since = if (first) 0L else SyncPrefs.cursor
                    val body = httpGet("$base/pull/$room?since=$since")
                    if (body == null) {
                        fails++
                        relayState = tr("خطأ اتصال", "connection error")
                    } else {
                        fails = 0
                        try {
                            val j = JSONObject(body)
                            val arr = j.getJSONArray("items")
                            var maxTs = if (first) 0L else since
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val ts = o.getLong("ts")
                                if (ts > maxTs) maxTs = ts
                                if (!first) handleLine(o.getString("v"))
                            }
                            if (first) maxTs = maxOf(maxTs, j.optLong("now", 0L))
                            SyncPrefs.cursor = maxTs
                            relayState = "ok"
                        } catch (e: Exception) {
                            relayState = tr("رد غير صالح", "bad reply")
                        }
                    }
                    refresh()
                }
                delay(if (fails > 3) 30_000L else 5_000L)
            }
        }
    }

    private fun httpPost(url: String, body: String): Boolean {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain")
            c.outputStream.use { it.write(body.toByteArray()) }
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
            c.connectTimeout = 8000
            c.readTimeout = 8000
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
                if (x.isBlank()) continue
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

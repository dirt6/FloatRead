package com.floatread.reader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.UUID

object SyncManager {
    private const val TAG = "FloatReadSync"
    private const val HTTP_PORT = 42800
    private const val UDP_PORT = 42801
    private const val PREFS = "floatread_sync"
    private const val KEY_PAIRED = "paired"
    private const val SOCKET_TIMEOUT_MS = 30_000
    private const val PAIR_TIMEOUT_MS = 60_000L
    private const val PEER_STALE_MS = 8_000L
    private const val CHANNEL_TRANSFER = "transfers"

    data class Peer(
        val id: String,
        val name: String,
        val platform: String,
        val host: String,
        val port: Int,
        val paired: Boolean,
        val online: Boolean,
    )

    data class PairRequestInfo(
        val id: String,
        val name: String,
        val platform: String,
    )

    data class PairingStatus(
        val targetName: String,
        val host: String,
    )

    data class TransferStatus(
        val peerName: String,
        val fileName: String,
        val direction: String,
        val fraction: Float,
        val done: Boolean,
        val error: String? = null,
    )

    private data class Discovered(
        val id: String,
        val name: String,
        val platform: String,
        val host: String,
        val port: Int,
        val lastSeen: Long,
    )

    private data class Paired(
        val id: String,
        val token: String,
        val name: String,
        val platform: String,
        val host: String,
        val port: Int,
    )

    private data class PendingPair(
        val requesterId: String,
        val name: String,
        val platform: String,
        val host: String,
        val port: Int,
        val token: String,
        val deferred: CompletableDeferred<Boolean>,
    )

    private data class PendingUpload(
        val fromId: String,
        val name: String,
        val ext: String,
        val size: Long,
        val sha256: String?,
        val progress: String?,
        val notes: String?,
        val annotations: String?,
    )

    private data class SendTarget(
        val id: String,
        val name: String,
        val host: String,
        val port: Int,
        val token: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val discovered = HashMap<String, Discovered>()
    private val paired = HashMap<String, Paired>()
    private val uploads = HashMap<String, PendingUpload>()

    private var appContext: Context? = null
    private var prefs: SharedPreferences? = null
    private var server: HttpServer? = null
    @Volatile
    private var serverPort = HTTP_PORT
    @Volatile
    private var uiVisible = false
    @Volatile
    private var floatingActive = false
    private var started = false
    private var pendingPair: PendingPair? = null
    private var udpSocket: DatagramSocket? = null

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()
    private val _pairRequest = MutableStateFlow<PairRequestInfo?>(null)
    val pairRequest: StateFlow<PairRequestInfo?> = _pairRequest.asStateFlow()
    private val _pairing = MutableStateFlow<PairingStatus?>(null)
    val pairing: StateFlow<PairingStatus?> = _pairing.asStateFlow()
    private val _transfer = MutableStateFlow<TransferStatus?>(null)
    val transfer: StateFlow<TransferStatus?> = _transfer.asStateFlow()

    fun prepare(context: Context) {
        if (appContext != null) return
        synchronized(lock) {
            if (appContext != null) return
            val ctx = context.applicationContext
            appContext = ctx
            prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            loadPairedLocked()
            publishPeersLocked()
        }
    }

    fun onUiVisible(context: Context) {
        uiVisible = true
        scope.launch { ensureStarted(context) }
    }

    fun onUiHidden() {
        uiVisible = false
    }

    fun onFloatingActive(context: Context) {
        floatingActive = true
        scope.launch { ensureStarted(context) }
    }

    fun onFloatingInactive() {
        floatingActive = false
    }

    private fun discoveryActive(): Boolean = uiVisible || floatingActive

    @Synchronized
    private fun ensureStarted(context: Context) {
        if (started) return
        started = true
        prepare(context)
        val srv = try {
            var candidate = HttpServer(this, HTTP_PORT)
            try {
                candidate.start(SOCKET_TIMEOUT_MS, true)
            } catch (err: IOException) {
                candidate = HttpServer(this, 0)
                candidate.start(SOCKET_TIMEOUT_MS, true)
            }
            serverPort = candidate.listeningPort.takeIf { it > 0 } ?: HTTP_PORT
            server = candidate
            candidate
        } catch (err: Exception) {
            Log.e(TAG, "无法启动传输服务", err)
            null
        }
        if (srv == null) {
            Log.e(TAG, "传输服务未启动")
        }
        startUdp()
    }

    private fun deviceName(): String = Store.deviceName.value.ifBlank { Store.defaultDeviceName() }

    /* ---------------- 设备发现 ---------------- */

    private fun startUdp() {
        try {
            val socket = DatagramSocket(null)
            socket.reuseAddress = true
            socket.broadcast = true
            socket.soTimeout = 900
            socket.bind(InetSocketAddress(UDP_PORT))
            udpSocket = socket
            Thread({
                var lastBroadcast = 0L
                var lastPrune = 0L
                val buffer = ByteArray(2048)
                while (!socket.isClosed) {
                    val now = SystemClock.elapsedRealtime()
                    try {
                        if (discoveryActive() && now - lastBroadcast >= 1400) {
                            lastBroadcast = now
                            sendAnnouncement(socket)
                        }
                        if (now - lastPrune >= 1800) {
                            lastPrune = now
                            prunePeers()
                        }
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        handleAnnouncementPacket(packet)
                    } catch (_: SocketTimeoutException) {
                    } catch (err: Exception) {
                        if (socket.isClosed) break
                    }
                }
            }, "fr-udp").apply {
                isDaemon = true
                start()
            }
        } catch (err: Exception) {
            Log.e(TAG, "无法启动局域网发现", err)
        }
    }

    private fun sendAnnouncement(socket: DatagramSocket) {
        val payload = JSONObject().apply {
            put("app", "floatread")
            put("v", 1)
            put("id", Store.deviceId())
            put("name", deviceName())
            put("platform", "android")
            put("port", serverPort)
        }.toString().toByteArray(Charsets.UTF_8)
        val targets = ArrayList<InetAddress>()
        try {
            targets.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (iface in Collections.list(interfaces)) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (address in iface.interfaceAddresses) {
                        address.broadcast?.let { targets.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        for (address in targets.distinct()) {
            try {
                socket.send(DatagramPacket(payload, payload.size, address, UDP_PORT))
            } catch (_: Exception) {
            }
        }
    }

    private fun handleAnnouncementPacket(packet: DatagramPacket) {
        try {
            val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
            val jo = JSONObject(text)
            if (jo.optString("app") != "floatread") return
            val id = jo.optString("id")
            if (id.isBlank() || id == Store.deviceId()) return
            val name = jo.optString("name").ifBlank { "未知设备" }
            val platform = jo.optString("platform")
            val port = jo.optInt("port", HTTP_PORT).takeIf { it in 1..65535 } ?: HTTP_PORT
            val host = packet.address?.hostAddress ?: return
            val now = SystemClock.elapsedRealtime()
            synchronized(lock) {
                discovered[id] = Discovered(id, name, platform, host, port, now)
                publishPeersLocked()
            }
        } catch (_: Exception) {
        }
    }

    private fun prunePeers() {
        val now = SystemClock.elapsedRealtime()
        var changed = false
        synchronized(lock) {
            val iterator = discovered.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (now - entry.value.lastSeen > PEER_STALE_MS) {
                    iterator.remove()
                    changed = true
                }
            }
            if (changed) publishPeersLocked()
        }
    }

    private fun publishPeersLocked() {
        val result = LinkedHashMap<String, Peer>()
        for (d in discovered.values) {
            result[d.id] = Peer(
                id = d.id,
                name = d.name,
                platform = d.platform,
                host = d.host,
                port = d.port,
                paired = paired.containsKey(d.id),
                online = true,
            )
        }
        for (p in paired.values) {
            if (!result.containsKey(p.id)) {
                result[p.id] = Peer(
                    id = p.id,
                    name = p.name,
                    platform = p.platform,
                    host = p.host,
                    port = p.port,
                    paired = true,
                    online = false,
                )
            }
        }
        _peers.value = result.values.sortedWith(
            compareByDescending<Peer> { it.online }
                .thenByDescending { it.paired }
                .thenBy { it.name }
        )
    }

    fun localAddressString(): String {
        val ip = localIpv4() ?: return "未连接到局域网"
        return "$ip:$serverPort"
    }

    private fun localIpv4(): String? {
        var fallback: String? = null
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in Collections.list(interfaces)) {
                if (!iface.isUp || iface.isLoopback) continue
                for (address in iface.inetAddresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        if (address.isSiteLocalAddress) return address.hostAddress
                        if (fallback == null) fallback = address.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return fallback
    }

    /* ---------------- 配对 ---------------- */

    fun requestPairTo(hostInput: String, explicitPort: Int? = null, targetName: String? = null) {
        val ctx = appContext ?: return
        if (_pairing.value != null) {
            mainHandler.post { ctx.toast("正在配对中，请稍候") }
            return
        }
        var raw = hostInput.trim().removePrefix("http://").removePrefix("https://")
        raw = raw.substringBefore('/').trim()
        if (raw.isBlank()) {
            mainHandler.post { ctx.toast("请输入对方地址") }
            return
        }
        var host = raw
        var port = explicitPort ?: HTTP_PORT
        if (explicitPort == null && raw.count { it == ':' } == 1) {
            val parts = raw.split(':')
            val maybePort = parts[1].toIntOrNull()
            if (maybePort != null && maybePort in 1..65535) {
                host = parts[0]
                port = maybePort
            }
        }
        if (host.isBlank()) {
            mainHandler.post { ctx.toast("地址无效") }
            return
        }
        _pairing.value = PairingStatus(targetName?.takeIf { it.isNotBlank() } ?: host, host)
        scope.launch {
            var success: Paired? = null
            var errorMessage: String? = null
            try {
                success = doPairRequest(host, port)
            } catch (err: Exception) {
                errorMessage = err.message ?: "连接失败"
            }
            _pairing.value = null
            val pairedResult = success
            mainHandler.post {
                if (pairedResult != null) {
                    ctx.toast("已与 ${pairedResult.name} 配对")
                } else if (errorMessage != null) {
                    ctx.toast("配对失败：$errorMessage")
                } else {
                    ctx.toast("配对失败：对方未确认")
                }
            }
        }
    }

    private fun doPairRequest(host: String, port: Int): Paired? {
        val body = JSONObject().apply {
            put("id", Store.deviceId())
            put("name", deviceName())
            put("platform", "android")
            put("host", localIpv4() ?: "")
            put("port", serverPort)
        }
        val url = URL("http://$host:$port/api/pair")
        val response = postJson(url, body, null, PAIR_TIMEOUT_MS.toInt())
        if (!response.optBoolean("accepted", false)) return null
        val token = response.optString("token")
        val targetId = response.optString("id")
        if (token.isBlank() || targetId.isBlank()) throw IOException("对方返回的信息不完整")
        val target = Paired(
            id = targetId,
            token = token,
            name = response.optString("name").ifBlank { host },
            platform = response.optString("platform"),
            host = host,
            port = response.optInt("port", port).takeIf { it in 1..65535 } ?: port,
        )
        synchronized(lock) {
            paired[target.id] = target
            savePairedLocked()
            publishPeersLocked()
        }
        return target
    }

    fun respondPair(accept: Boolean) {
        val pending = synchronized(lock) {
            val current = pendingPair
            pendingPair = null
            current
        } ?: return
        _pairRequest.value = null
        pending.deferred.complete(accept)
    }

    private fun handlePair(session: IHTTPSession): Response {
        if (session.method != NanoHTTPD.Method.POST) {
            return errorResponse(Response.Status.METHOD_NOT_ALLOWED, "仅支持 POST")
        }
        val body = readSmallJson(session) ?: return errorResponse(Response.Status.BAD_REQUEST, "请求内容无效")
        val requesterId = body.optString("id").trim()
        if (requesterId.isBlank() || requesterId == Store.deviceId()) {
            return pairRejected("无效设备")
        }
        if (!uiVisible) {
            return pairRejected("对方没有打开浮读")
        }
        val name = body.optString("name").ifBlank { "未知设备" }
        val platform = body.optString("platform")
        val host = session.remoteIpAddress?.takeIf { it.isNotBlank() }
            ?: body.optString("host").ifBlank { "" }
        val port = body.optInt("port", HTTP_PORT).takeIf { it in 1..65535 } ?: HTTP_PORT
        val token = randomToken()
        val deferred = CompletableDeferred<Boolean>()
        val request = PendingPair(requesterId, name, platform, host, port, token, deferred)
        val busy = synchronized(lock) {
            if (pendingPair != null) {
                true
            } else {
                pendingPair = request
                _pairRequest.value = PairRequestInfo(requesterId, name, platform)
                false
            }
        }
        if (busy) return pairRejected("已有配对请求待确认")
        val accepted = runBlocking {
            withTimeoutOrNull(PAIR_TIMEOUT_MS) { deferred.await() }
        } ?: false
        synchronized(lock) {
            if (pendingPair === request) {
                pendingPair = null
                _pairRequest.value = null
            }
            if (accepted) {
                paired[requesterId] = Paired(requesterId, token, name, platform, host, port)
                savePairedLocked()
                publishPeersLocked()
            }
        }
        return if (accepted) {
            jsonResponse(
                Response.Status.OK,
                JSONObject().apply {
                    put("accepted", true)
                    put("token", token)
                    put("id", Store.deviceId())
                    put("name", deviceName())
                    put("platform", "android")
                    put("port", serverPort)
                }
            )
        } else {
            pairRejected("已拒绝或超时")
        }
    }

    private fun pairRejected(reason: String): Response =
        jsonResponse(
            Response.Status.OK,
            JSONObject().apply {
                put("accepted", false)
                put("error", reason)
            }
        )

    private fun randomToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun loadPairedLocked() {
        try {
            val raw = prefs?.getString(KEY_PAIRED, null) ?: return
            val jo = JSONObject(raw)
            val keys = jo.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val obj = jo.optJSONObject(id) ?: continue
                val token = obj.optString("token")
                if (token.isBlank()) continue
                paired[id] = Paired(
                    id = id,
                    token = token,
                    name = obj.optString("name").ifBlank { "设备" },
                    platform = obj.optString("platform"),
                    host = obj.optString("host"),
                    port = obj.optInt("port", HTTP_PORT),
                )
            }
        } catch (err: Exception) {
            Log.w(TAG, "读取配对记录失败", err)
        }
    }

    private fun savePairedLocked() {
        try {
            val jo = JSONObject()
            for (p in paired.values) {
                jo.put(
                    p.id,
                    JSONObject().apply {
                        put("token", p.token)
                        put("name", p.name)
                        put("platform", p.platform)
                        put("host", p.host)
                        put("port", p.port)
                    }
                )
            }
            prefs?.edit()?.putString(KEY_PAIRED, jo.toString())?.apply()
        } catch (_: Exception) {
        }
    }

    /* ---------------- 发送文件 ---------------- */

    fun clearTransfer() {
        _transfer.value = null
    }

    fun sendFiles(peerId: String, fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        val ctx = appContext ?: return
        scope.launch {
            val target = synchronized(lock) {
                val p = paired[peerId] ?: return@synchronized null
                val d = discovered[peerId]
                SendTarget(
                    id = p.id,
                    name = d?.name ?: p.name,
                    host = d?.host ?: p.host,
                    port = d?.port ?: p.port,
                    token = p.token,
                )
            }
            if (target == null) {
                mainHandler.post { ctx.toast("请先配对这台设备") }
                return@launch
            }
            if (target.host.isBlank()) {
                mainHandler.post { ctx.toast("找不到设备地址，请等待对方出现在附近设备中") }
                return@launch
            }
            for (id in fileIds) {
                val doc = Store.fileSync(id) ?: continue
                val file = File(Store.libraryDir, doc.storedName)
                if (!file.exists()) {
                    mainHandler.post { ctx.toast("文件不存在：${doc.name}") }
                    continue
                }
                _transfer.value = TransferStatus(target.name, doc.name, "send", 0f, false)
                try {
                    val uploadId = prepareUpload(target, doc)
                    uploadFile(target, file, uploadId) { fraction ->
                        _transfer.value = TransferStatus(target.name, doc.name, "send", fraction, false)
                    }
                    _transfer.value = TransferStatus(target.name, doc.name, "send", 1f, true)
                    mainHandler.post { ctx.toast("已发送：${doc.name}") }
                } catch (err: Exception) {
                    val message = err.message ?: "发送失败"
                    _transfer.value = TransferStatus(target.name, doc.name, "send", 0f, true, message)
                    mainHandler.post { ctx.toast("发送失败：$message") }
                }
            }
        }
    }

    private fun prepareUpload(target: SendTarget, doc: DocFile): String {
        val body = JSONObject().apply {
            put("from", Store.deviceId())
            put("name", doc.name)
            put("ext", doc.ext)
            put("size", doc.size)
            if (!doc.sha256.isNullOrBlank()) put("sha256", doc.sha256)
            if (!doc.progress.isNullOrBlank()) put("progress", doc.progress)
            if (!doc.notes.isNullOrBlank()) put("notes", doc.notes)
            if (!doc.annotations.isNullOrBlank()) put("annotations", doc.annotations)
        }
        val response = postJson(
            URL("http://${target.host}:${target.port}/api/prepare"),
            body,
            target.token,
            20000,
        )
        val uploadId = response.optString("uploadId")
        if (uploadId.isBlank()) throw IOException("对方没有返回上传编号")
        return uploadId
    }

    private fun uploadFile(target: SendTarget, file: File, uploadId: String, onProgress: (Float) -> Unit) {
        val length = file.length()
        val conn = (URL("http://${target.host}:${target.port}/api/upload?uploadId=$uploadId").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 30 * 60 * 1000
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/octet-stream")
            setRequestProperty("X-FloatRead-Token", target.token)
            setRequestProperty("X-FloatRead-From", Store.deviceId())
            setFixedLengthStreamingMode(length)
        }
        try {
            conn.outputStream.use { out ->
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(128 * 1024)
                    var sent = 0L
                    var lastUpdate = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        sent += read
                        if (length > 0 && (sent - lastUpdate > 512 * 1024 || sent == length)) {
                            lastUpdate = sent
                            onProgress((sent.toFloat() / length.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    out.flush()
                }
            }
            val code = conn.responseCode
            val text = readResponse(conn)
            if (code !in 200..299) throw IOException(parseError(text, "HTTP $code"))
        } finally {
            conn.disconnect()
        }
    }

    /* ---------------- 接收文件 ---------------- */

    private fun handlePrepare(session: IHTTPSession): Response {
        if (session.method != NanoHTTPD.Method.POST) {
            return errorResponse(Response.Status.METHOD_NOT_ALLOWED, "仅支持 POST")
        }
        val from = header(session, "x-floatread-from")
        val token = header(session, "x-floatread-token")
        if (!tokenValid(from, token)) return unauthorized()
        val body = readSmallJson(session) ?: return errorResponse(Response.Status.BAD_REQUEST, "请求内容无效")
        val name = body.optString("name").trim()
        if (name.isBlank()) return errorResponse(Response.Status.BAD_REQUEST, "缺少文件名")
        val uploadId = UUID.randomUUID().toString()
        val pending = PendingUpload(
            fromId = from ?: "",
            name = name,
            ext = body.optString("ext"),
            size = body.optLong("size", 0L),
            sha256 = if (body.has("sha256") && !body.isNull("sha256")) body.optString("sha256") else null,
            progress = if (body.has("progress") && !body.isNull("progress")) body.optString("progress") else null,
            notes = if (body.has("notes") && !body.isNull("notes")) body.optString("notes") else null,
            annotations = if (body.has("annotations") && !body.isNull("annotations")) body.optString("annotations") else null,
        )
        synchronized(lock) {
            uploads[uploadId] = pending
        }
        return jsonResponse(
            Response.Status.OK,
            JSONObject().apply {
                put("ok", true)
                put("uploadId", uploadId)
            }
        )
    }

    private fun handleUpload(session: IHTTPSession, uri: Uri): Response {
        if (session.method != NanoHTTPD.Method.POST) {
            return errorResponse(Response.Status.METHOD_NOT_ALLOWED, "仅支持 POST")
        }
        val from = header(session, "x-floatread-from")
        val token = header(session, "x-floatread-token")
        if (!tokenValid(from, token)) return unauthorized()
        val uploadId = uri.getQueryParameter("uploadId") ?: return errorResponse(Response.Status.BAD_REQUEST, "缺少上传编号")
        val pending = synchronized(lock) { uploads[uploadId] }
        if (pending == null || pending.fromId != from) {
            return errorResponse(Response.Status.NOT_FOUND, "上传任务不存在")
        }
        val ctx = appContext ?: return errorResponse(Response.Status.INTERNAL_ERROR, "服务未就绪")
        val contentLength = header(session, "content-length")?.toLongOrNull()
        if (contentLength == null || contentLength < 0) {
            return errorResponse(Response.Status.BAD_REQUEST, "缺少文件大小")
        }
        val temp = File(ctx.cacheDir, "floatread_in_$uploadId.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val peerName = peerName(pending.fromId)
        _transfer.value = TransferStatus(peerName, pending.name, "receive", 0f, false)
        var response: Response? = null
        try {
            temp.parentFile?.mkdirs()
            var received = 0L
            FileOutputStream(temp).use { out ->
                val input = session.inputStream
                val buffer = ByteArray(128 * 1024)
                var lastUpdate = 0L
                while (received < contentLength) {
                    val want = minOf(buffer.size.toLong(), contentLength - received).toInt()
                    val read = input.read(buffer, 0, want)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    received += read
                    if (contentLength > 0 && (received - lastUpdate > 512 * 1024 || received == contentLength)) {
                        lastUpdate = received
                        _transfer.value = TransferStatus(
                            peerName,
                            pending.name,
                            "receive",
                            (received.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f),
                            false,
                        )
                    }
                }
            }
            if (received != contentLength) throw IOException("文件接收不完整")
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!pending.sha256.isNullOrBlank() && !pending.sha256.equals(sha, ignoreCase = true)) {
                throw IOException("文件校验失败")
            }
            val displayName = if (pending.ext.isNotBlank() && !pending.name.contains('.')) {
                pending.name + "." + pending.ext
            } else {
                pending.name
            }
            val imported = FileInputStream(temp).use { input ->
                Store.importStreamBlocking(input, displayName, null)
            }
            Store.mergeReceivedBlocking(imported.id, pending.progress, pending.notes, pending.annotations)
            Store.refresh()
            _transfer.value = TransferStatus(peerName, pending.name, "receive", 1f, true)
            response = jsonResponse(
                Response.Status.OK,
                JSONObject().apply {
                    put("ok", true)
                    put("id", imported.id)
                    put("name", imported.name)
                }
            )
            mainHandler.post {
                ctx.toast("已收到：${pending.name}")
                notifyReceived(ctx, pending.name)
            }
        } catch (err: Exception) {
            Log.e(TAG, "接收文件失败", err)
            val message = err.message ?: "接收失败"
            _transfer.value = TransferStatus(peerName, pending.name, "receive", 0f, true, message)
            response = errorResponse(Response.Status.INTERNAL_ERROR, message)
            mainHandler.post { ctx.toast("接收失败：$message") }
        } finally {
            temp.delete()
            synchronized(lock) { uploads.remove(uploadId) }
        }
        return response ?: errorResponse(Response.Status.INTERNAL_ERROR, "未知错误")
    }

    private fun peerName(peerId: String): String {
        synchronized(lock) {
            return paired[peerId]?.name ?: discovered[peerId]?.name ?: "附近设备"
        }
    }

    private fun notifyReceived(context: Context, fileName: String) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_TRANSFER,
                        "文件传输",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_TRANSFER)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("浮读 · 收到文件")
                .setContentText(fileName)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, 3001, intent, flags))
                .build()
            manager.notify(fileName.hashCode(), notification)
        } catch (_: Exception) {
        }
    }

    /* ---------------- 通用网络工具 ---------------- */

    private fun tokenValid(from: String?, token: String?): Boolean {
        if (from.isNullOrBlank() || token.isNullOrBlank()) return false
        synchronized(lock) {
            return paired[from]?.token == token
        }
    }

    private fun postJson(url: URL, payload: JSONObject, token: String?, timeoutMs: Int): JSONObject {
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = timeoutMs
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (token != null) {
                setRequestProperty("X-FloatRead-Token", token)
                setRequestProperty("X-FloatRead-From", Store.deviceId())
            }
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val text = readResponse(conn)
            if (code !in 200..299) throw IOException(parseError(text, "HTTP $code"))
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val stream = try {
            conn.inputStream
        } catch (_: Exception) {
            try { conn.errorStream } catch (_: Exception) { null }
        }
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    private fun parseError(text: String, fallback: String): String {
        if (text.isBlank()) return fallback
        return try {
            val jo = JSONObject(text)
            jo.optString("error").ifBlank { fallback }
        } catch (_: Exception) {
            text.take(120).ifBlank { fallback }
        }
    }

    private fun header(session: IHTTPSession, name: String): String? {
        val headers = session.headers ?: return null
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) return value
        }
        return null
    }

    private fun readSmallJson(session: IHTTPSession): JSONObject? {
        return try {
            val length = header(session, "content-length")?.toLongOrNull() ?: return null
            if (length <= 0 || length > 2 * 1024 * 1024) return null
            val data = ByteArray(length.toInt())
            val input = session.inputStream
            var offset = 0
            while (offset < data.size) {
                val read = input.read(data, offset, data.size - offset)
                if (read <= 0) break
                offset += read
            }
            if (offset != data.size) return null
            JSONObject(String(data, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    private fun jsonResponse(status: Response.IStatus, json: JSONObject): Response {
        val response = NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", json.toString())
        if (status.requestStatus != 200) response.closeConnection(true)
        return response
    }

    private fun errorResponse(status: Response.IStatus, message: String): Response {
        val response = NanoHTTPD.newFixedLengthResponse(
            status,
            "application/json; charset=utf-8",
            JSONObject().apply {
                put("ok", false)
                put("error", message)
            }.toString()
        )
        response.closeConnection(true)
        return response
    }

    private fun unauthorized(): Response = errorResponse(Response.Status.FORBIDDEN, "未配对或令牌无效")

    private fun handleInfo(): Response =
        jsonResponse(
            Response.Status.OK,
            JSONObject().apply {
                put("app", "floatread")
                put("version", 1)
                put("id", Store.deviceId())
                put("name", deviceName())
                put("platform", "android")
                put("port", serverPort)
            }
        )

    private class HttpServer(private val owner: SyncManager, port: Int) : NanoHTTPD(port) {
        override fun serve(session: IHTTPSession): Response {
            val uri = Uri.parse(session.uri)
            val path = uri.path ?: ""
            return try {
                when (path) {
                    "/api/info" -> owner.handleInfo()
                    "/api/pair" -> owner.handlePair(session)
                    "/api/prepare" -> owner.handlePrepare(session)
                    "/api/upload" -> owner.handleUpload(session, uri)
                    else -> owner.errorResponse(Response.Status.NOT_FOUND, "未知接口")
                }
            } catch (err: Exception) {
                Log.e(TAG, "HTTP 处理失败: $path", err)
                owner.errorResponse(Response.Status.INTERNAL_ERROR, err.message ?: "服务器错误")
            }
        }
    }
}

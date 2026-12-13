package com.tabletalk.app.network

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.tabletalk.app.audio.MultiSenderJitterMixer
import com.tabletalk.app.audio.RemoteJitterBuffer
import com.tabletalk.app.audio.SharedTableCodec
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.RelayConnectionStatus
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.StreamCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class QrCodeMatrix(
    val size: Int,
    val modules: BooleanArray,
) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

/**
 * Generates platform-pure QR module matrices offline via ZXing for Shared Table room invite links.
 */
object QrCodeGenerator {
    fun encodeMatrix(content: String): QrCodeMatrix {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 1, 1, hints)
        val size = matrix.width
        val modules = BooleanArray(size * size)
        for (y in 0 until size) {
            val row = y * size
            for (x in 0 until size) {
                modules[row + x] = matrix.get(x, y)
            }
        }
        return QrCodeMatrix(size = size, modules = modules)
    }
}

/**
 * OkHttp WebSocket client implementing the TableTone Shared Table protocol (`/ws-table`):
 * - JSON signaling (`room:create`, `room:join`, `room:leave`, `host:settings`, `participant:update`, `ping`/`pong`)
 * - Binary 0xA1 (16-bit PCM) and 0xA2 (4-bit IMA-ADPCM) audio frames with 64 KB backpressure guard
 * - 4 s RTT heartbeat and 1.8 s auto-reconnect while active in a room
 */
class SharedTableClient(
    private val jitterBuffer: RemoteJitterBuffer,
    private val localSampleRateProvider: () -> Int,
) : VoipSignalingTransport {
    private val multiSenderMixer = MultiSenderJitterMixer()
    private val multiMixScratch = FloatArray(1024)
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .build()

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var pingFuture: ScheduledFuture<*>? = null
    private var reconnectFuture: ScheduledFuture<*>? = null

    private val _uiState = MutableStateFlow(SharedTableUiState())
    val uiState: StateFlow<SharedTableUiState> = _uiState.asStateFlow()

    private var webSocket: WebSocket? = null
    private val encoderState = SharedTableCodec.EncoderState()
    private val broadcastAccum = FloatArray(1024)
    private var broadcastAccumCount = 0

    private var activeServerOrigin: String = "https://tabletone.ai.studio"
    private var pendingAction: (() -> Unit)? = null
    private var currentJoinRoomCode: String? = null
    private var currentParticipantName: String = "Table Guest"
    private var currentHeadphoneLabel: String = "Headphones"
    private var currentJoinRole: PeerRole = PeerRole.PLAYER
    private var shouldStayConnected: Boolean = false

    @Volatile
    var voipSignalingListener: VoipSignalingListener? = null

    fun release() {
        leaveRoom()
        scheduler.shutdownNow()
        client.dispatcher.executorService.shutdown()
    }

    fun hostTable(
        serverOrigin: String,
        hostName: String,
        headphoneLabel: String,
        settings: DspSettings,
    ) {
        shouldStayConnected = true
        currentJoinRoomCode = null
        currentParticipantName = hostName.ifBlank { "Table Host" }
        currentHeadphoneLabel = headphoneLabel
        pendingAction = {
            sendJson(
                TableJsonObj()
                    .put("type", "room:create")
                    .put("hostName", currentParticipantName)
                    .put("headphoneLabel", currentHeadphoneLabel)
                    .put("lowLatencyMode", settings.processingMode != ProcessingMode.DEEP_DENOISE)
                    .put("processingMode", settings.processingMode.wireValue)
                    .put("audioFidelityMode", settings.fidelityMode.wireValue)
                    .put("streamCodec", settings.streamCodec.wireValue),
            )
        }
        connectOrReuse(serverOrigin)
    }

    fun joinTable(
        serverOrigin: String,
        roomCode: String,
        guestName: String,
        headphoneLabel: String,
        peerRole: PeerRole = PeerRole.PLAYER,
    ) {
        val cleanCode = roomCode.trim().uppercase()
        if (cleanCode.length != 4) {
            _uiState.value = _uiState.value.copy(statusError = "Enter a 4-character table room code.")
            return
        }
        shouldStayConnected = true
        currentJoinRoomCode = cleanCode
        currentJoinRole = peerRole
        currentParticipantName = guestName.ifBlank { if (peerRole == PeerRole.MAP_CAM) "Map Cam" else "Table Guest" }
        currentHeadphoneLabel = headphoneLabel
        pendingAction = {
            sendJson(
                TableJsonObj()
                    .put("type", "room:join")
                    .put("roomCode", cleanCode)
                    .put("name", currentParticipantName)
                    .put("headphoneLabel", currentHeadphoneLabel)
                    .put("peerRole", currentJoinRole.wireValue),
            )
        }
        connectOrReuse(serverOrigin)
    }

    fun joinAsMapCam(
        serverOrigin: String,
        roomCode: String,
        camName: String = "Map Cam",
    ) {
        joinTable(
            serverOrigin = serverOrigin,
            roomCode = roomCode,
            guestName = camName,
            headphoneLabel = "Dedicated Map Cam",
            peerRole = PeerRole.MAP_CAM,
        )
    }

    fun leaveRoom(closeRoom: Boolean = false) {
        shouldStayConnected = false
        pendingAction = null
        currentJoinRoomCode = null
        currentJoinRole = PeerRole.PLAYER
        broadcastAccumCount = 0
        jitterBuffer.clear()
        multiSenderMixer.clear()
        sendJson(TableJsonObj().put("type", "room:leave").put("closeRoom", closeRoom))
        closeSocket()
        _uiState.value = SharedTableUiState(connectionStatus = RelayConnectionStatus.READY)
        voipSignalingListener?.onRoomClosed()
    }

    fun setListenerMuted(muted: Boolean) {
        _uiState.value = _uiState.value.copy(isListenerMuted = muted)
        if (muted) jitterBuffer.clear()
        sendJson(
            TableJsonObj()
                .put("type", "participant:update")
                .put("isMuted", muted),
        )
    }

    fun updateHostSettings(settings: DspSettings, streamingActive: Boolean) {
        if (!_uiState.value.isHost || _uiState.value.room == null) return
        sendJson(
            TableJsonObj()
                .put("type", "host:settings")
                .put("lowLatencyMode", settings.processingMode != ProcessingMode.DEEP_DENOISE)
                .put("processingMode", settings.processingMode.wireValue)
                .put("audioFidelityMode", settings.fidelityMode.wireValue)
                .put("streamCodec", settings.streamCodec.wireValue)
                .put("streamingActive", streamingActive),
        )
    }

    fun updateHeadphoneLabel(label: String) {
        currentHeadphoneLabel = label
        if (_uiState.value.room != null) {
            sendJson(
                TableJsonObj()
                    .put("type", "participant:update")
                    .put("headphoneLabel", label),
            )
        }
    }

    override fun sendOffer(targetPeerId: String, sdp: SessionDescription) {
        sendJson(
            TableJsonObj()
                .put("type", "rtc:offer")
                .put("targetPeerId", targetPeerId)
                .put(
                    "sdp",
                    TableJsonObj()
                        .put("type", sdp.type.wireValue)
                        .put("sdp", sdp.sdp),
                ),
        )
    }

    override fun sendAnswer(targetPeerId: String, sdp: SessionDescription) {
        sendJson(
            TableJsonObj()
                .put("type", "rtc:answer")
                .put("targetPeerId", targetPeerId)
                .put(
                    "sdp",
                    TableJsonObj()
                        .put("type", sdp.type.wireValue)
                        .put("sdp", sdp.sdp),
                ),
        )
    }

    override fun sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec) {
        sendJson(
            TableJsonObj()
                .put("type", "rtc:ice")
                .put("targetPeerId", targetPeerId)
                .put(
                    "candidate",
                    TableJsonObj()
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                        .put("candidate", candidate.candidate),
                ),
        )
    }

    override fun sendPeerRole(role: PeerRole, targetPeerId: String?) {
        val obj = TableJsonObj()
            .put("type", "peer:role")
            .put("peerRole", role.wireValue)
        if (!targetPeerId.isNullOrBlank()) {
            obj.put("targetPeerId", targetPeerId)
        }
        sendJson(obj)
    }

    override fun sendRoomPermissions(permissions: RoomPermissions) {
        sendJson(
            TableJsonObj()
                .put("type", "room:permissions")
                .put("allowPlayersToDraw", permissions.allowPlayersToDraw),
        )
    }

    override fun sendParticipantVoiceState(
        voipJoined: Boolean,
        audioMuted: Boolean,
        videoEnabled: Boolean,
    ) {
        if (_uiState.value.room == null) return
        sendJson(
            TableJsonObj()
                .put("type", "participant:update")
                .put("voipJoined", voipJoined)
                .put("audioMuted", audioMuted)
                .put("videoEnabled", videoEnabled),
        )
    }

    override fun sendMapCamSharing(sharing: Boolean) {
        if (_uiState.value.room == null) return
        sendJson(
            TableJsonObj()
                .put("type", "participant:update")
                .put("mapCamSharing", sharing),
        )
    }

    /**
     * Buffers mono processed audio from the host mic and sends 256-sample (~5.3 ms) packets
     * over the WebSocket with 64 KB backpressure protection.
     */
    fun broadcastMonoSamples(
        samples: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        codec: StreamCodec,
        lowLatencyFlag: Boolean,
    ) {
        val state = _uiState.value
        val ws = webSocket ?: return
        if (!state.isHost || state.room == null) return
        if (ws.queueSize() >= 65536L) return

        var offset = 0
        while (offset < frameCount) {
            val space = 256 - broadcastAccumCount
            val toCopy = minOf(space, frameCount - offset)
            System.arraycopy(samples, offset, broadcastAccum, broadcastAccumCount, toCopy)
            broadcastAccumCount += toCopy
            offset += toCopy

            if (broadcastAccumCount == 256) {
                val packet = SharedTableCodec.encodeFrame(
                    codec = codec,
                    samples = broadcastAccum,
                    frameCount = 256,
                    sampleRate = sampleRate,
                    state = encoderState,
                    lowLatencyFlag = lowLatencyFlag,
                )
                ws.send(packet.toByteString())
                broadcastAccumCount = 0
            }
        }
    }

    private fun connectOrReuse(serverOrigin: String) {
        activeServerOrigin = serverOrigin.trim().ifBlank { "https://tabletone.ai.studio" }
        val ws = webSocket
        if (ws != null && _uiState.value.connectionStatus == RelayConnectionStatus.CONNECTED) {
            pendingAction?.invoke()
            pendingAction = null
            return
        }
        closeSocket()
        val wsUrl = toWsUrl(activeServerOrigin)
        _uiState.value = _uiState.value.copy(
            connectionStatus = RelayConnectionStatus.CONNECTING,
            statusError = null,
        )

        val req = Request.Builder().url(wsUrl).build()
        webSocket = client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    _uiState.value = _uiState.value.copy(
                        connectionStatus = RelayConnectionStatus.CONNECTED,
                        statusError = null,
                    )
                    startPingLoop()
                    pendingAction?.invoke()
                    pendingAction = null
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleJsonMessage(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val state = _uiState.value
                    if (state.isHost || state.isListenerMuted) return
                    val decoded = SharedTableCodec.decode(bytes.toByteArray()) ?: return
                    val targetRate = localSampleRateProvider()
                    if (decoded.senderSlot == 0) {
                        val jitterTarget = if (decoded.lowLatencyFlag) 8f else 32f
                        jitterBuffer.pushPacket(
                            samples = decoded.samples,
                            sourceRate = decoded.sampleRate,
                            targetRate = targetRate,
                            targetJitterMs = jitterTarget,
                        )
                    } else {
                        multiSenderMixer.pushPacket(decoded, targetRate)
                        val popped = multiSenderMixer.popMixedBlock(multiMixScratch, minOf(multiMixScratch.size, decoded.samples.size))
                        if (popped > 0) {
                            jitterBuffer.pushPacket(
                                samples = if (popped == multiMixScratch.size) multiMixScratch else multiMixScratch.copyOf(popped),
                                sourceRate = targetRate,
                                targetRate = targetRate,
                                targetJitterMs = 8f,
                            )
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    handleDisconnect(null)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    handleDisconnect(t.message ?: "Unable to reach Shared Table relay.")
                }
            },
        )
    }

    private fun handleDisconnect(errorMessage: String?) {
        pingFuture?.cancel(false)
        webSocket = null
        _uiState.value = _uiState.value.copy(
            connectionStatus = if (errorMessage != null) RelayConnectionStatus.ERROR else RelayConnectionStatus.DISCONNECTED,
            statusError = errorMessage,
        )
        if (shouldStayConnected) {
            reconnectFuture?.cancel(false)
            reconnectFuture = scheduler.schedule(
                {
                    if (shouldStayConnected) {
                        val code = _uiState.value.room?.roomCode ?: currentJoinRoomCode
                        if (code != null && !_uiState.value.isHost) {
                            pendingAction = {
                                sendJson(
                                    TableJsonObj()
                                        .put("type", "room:join")
                                        .put("roomCode", code)
                                        .put("name", currentParticipantName)
                                        .put("headphoneLabel", currentHeadphoneLabel)
                                        .put("peerRole", currentJoinRole.wireValue),
                                )
                            }
                        }
                        connectOrReuse(activeServerOrigin)
                    }
                },
                1800,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    internal fun handleJsonMessageForTest(raw: String) = handleJsonMessage(raw)

    private fun handleJsonMessage(raw: String) {
        runCatching {
            val json = TableJsonObj.parseObject(raw)
            when (json.optString("type")) {
                "welcome" -> {
                    val clientId = json.optString("clientId")
                    val iceList = parseIceServers(json.optArr("iceServers"))
                    _uiState.value = _uiState.value.copy(
                        myClientId = clientId,
                        iceServers = iceList,
                    )
                    voipSignalingListener?.onIceServersUpdated(iceList)
                }
                "pong" -> {
                    val sentTs = json.optLong("clientTs", 0L)
                    if (sentTs > 0L) {
                        val rtt = (System.currentTimeMillis() - sentTs).toInt().coerceIn(1, 9999)
                        _uiState.value = _uiState.value.copy(rttMs = rtt)
                        sendJson(
                            TableJsonObj()
                                .put("type", "participant:update")
                                .put("rttMs", rtt),
                        )
                    }
                }
                "room:state" -> {
                    val roomObj = json.optObj("room") ?: return
                    val partsArr = roomObj.optArr("participants")
                    val participants = buildList {
                        if (partsArr != null) {
                            for (i in 0 until partsArr.length()) {
                                val p = partsArr.getObj(i)
                                val legacyRole = p.optString("role", "listener")
                                val peerRole = if (p.has("peerRole") && !p.isNull("peerRole")) {
                                    PeerRole.fromWire(p.optString("peerRole"))
                                } else {
                                    if (legacyRole == "host") PeerRole.GM else PeerRole.PLAYER
                                }
                                val muted = p.optBoolean("isMuted", false)
                                add(
                                    SharedTableParticipant(
                                        id = p.optString("id"),
                                        name = p.optString("name", "Guest"),
                                        role = legacyRole,
                                        headphoneLabel = p.optString("headphoneLabel", "Headphones"),
                                        isMuted = muted,
                                        rttMs = if (p.has("rttMs") && !p.isNull("rttMs")) p.optInt("rttMs") else null,
                                        peerRole = peerRole,
                                        voipJoined = p.optBoolean("voipJoined", false),
                                        audioMuted = p.optBoolean("audioMuted", muted),
                                        videoEnabled = p.optBoolean("videoEnabled", false),
                                    ),
                                )
                            }
                        }
                    }
                    val permObj = roomObj.optObj("permissions")
                    val permissions = RoomPermissions(
                        allowPlayersToDraw = permObj?.optBoolean("allowPlayersToDraw", false) ?: false,
                    )
                    val room = SharedTableRoomState(
                        roomCode = roomObj.optString("roomCode"),
                        hostId = roomObj.optString("hostId"),
                        hostName = roomObj.optString("hostName"),
                        streamCodec = StreamCodec.fromWire(roomObj.optString("streamCodec")),
                        processingMode = ProcessingMode.fromWire(roomObj.optString("processingMode")),
                        fidelityMode = AudioFidelityMode.fromWire(roomObj.optString("audioFidelityMode")),
                        streamingActive = roomObj.optBoolean("streamingActive", false),
                        participants = participants,
                        maxVoipPeers = roomObj.optInt("maxVoipPeers", 6),
                        voipEnabled = roomObj.optBoolean("voipEnabled", true),
                        permissions = permissions,
                        mapCamPeerId = if (roomObj.has("mapCamPeerId") && !roomObj.isNull("mapCamPeerId")) {
                            roomObj.optString("mapCamPeerId")
                        } else null,
                    )
                    val myId = _uiState.value.myClientId
                    val isHost = myId != null && myId == room.hostId
                    _uiState.value = _uiState.value.copy(
                        room = room,
                        isHost = isHost,
                        statusError = null,
                    )
                    voipSignalingListener?.onRoomState(myId, room)
                }
                "peer:left" -> {
                    val peerId = json.optString("peerId")
                    if (peerId.isNotEmpty()) {
                        voipSignalingListener?.onPeerLeft(peerId)
                    }
                }
                "rtc:offer" -> {
                    val fromPeerId = json.optString("fromPeerId")
                    val sdpObj = json.optObj("sdp") ?: return
                    if (fromPeerId.isNotEmpty()) {
                        voipSignalingListener?.onOfferReceived(
                            fromPeerId = fromPeerId,
                            sdp = SessionDescription(
                                type = SdpType.fromWire(sdpObj.optString("type", "offer")),
                                sdp = sdpObj.optString("sdp"),
                            ),
                        )
                    }
                }
                "rtc:answer" -> {
                    val fromPeerId = json.optString("fromPeerId")
                    val sdpObj = json.optObj("sdp") ?: return
                    if (fromPeerId.isNotEmpty()) {
                        voipSignalingListener?.onAnswerReceived(
                            fromPeerId = fromPeerId,
                            sdp = SessionDescription(
                                type = SdpType.fromWire(sdpObj.optString("type", "answer")),
                                sdp = sdpObj.optString("sdp"),
                            ),
                        )
                    }
                }
                "rtc:ice" -> {
                    val fromPeerId = json.optString("fromPeerId")
                    val cObj = json.optObj("candidate") ?: return
                    if (fromPeerId.isNotEmpty()) {
                        voipSignalingListener?.onIceCandidateReceived(
                            fromPeerId = fromPeerId,
                            candidate = IceCandidateSpec(
                                sdpMid = cObj.optString("sdpMid", "0"),
                                sdpMLineIndex = cObj.optInt("sdpMLineIndex", 0),
                                candidate = cObj.optString("candidate"),
                            ),
                        )
                    }
                }
                "room:error" -> {
                    val msg = json.optString("message", "Shared Table error")
                    _uiState.value = _uiState.value.copy(statusError = msg)
                }
                "room:closed" -> {
                    val reason = json.optString("reason", "Host ended the Shared Table session.")
                    shouldStayConnected = false
                    jitterBuffer.clear()
                    _uiState.value = SharedTableUiState(
                        connectionStatus = RelayConnectionStatus.READY,
                        statusError = reason,
                        iceServers = _uiState.value.iceServers,
                    )
                    voipSignalingListener?.onRoomClosed()
                }
            }
        }
    }

    private fun parseIceServers(arr: TableJsonArr?): List<IceServerSpec> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = runCatching { arr.getObj(i) }.getOrNull() ?: continue
                val urlsArr = item.optArr("urls")
                val urls = buildList {
                    if (urlsArr != null) {
                        for (j in 0 until urlsArr.length()) {
                            val u = urlsArr.getRaw(j)?.toString()?.trim()
                            if (!u.isNullOrEmpty()) add(u)
                        }
                    } else if (item.has("url") && !item.isNull("url")) {
                        val u = item.optString("url").trim()
                        if (u.isNotEmpty()) add(u)
                    }
                }
                if (urls.isNotEmpty()) {
                    add(
                        IceServerSpec(
                            urls = urls,
                            username = if (item.has("username") && !item.isNull("username")) {
                                item.optString("username")
                            } else null,
                            credential = if (item.has("credential") && !item.isNull("credential")) {
                                item.optString("credential")
                            } else null,
                        ),
                    )
                }
            }
        }
    }

    private fun startPingLoop() {
        pingFuture?.cancel(false)
        pingFuture = scheduler.scheduleAtFixedRate(
            {
                sendJson(
                    TableJsonObj()
                        .put("type", "ping")
                        .put("clientTs", System.currentTimeMillis()),
                )
            },
            4000,
            4000,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun sendJson(obj: TableJsonObj) {
        webSocket?.send(obj.toJsonString())
    }

    private fun closeSocket() {
        pingFuture?.cancel(false)
        reconnectFuture?.cancel(false)
        webSocket?.close(1000, "Client closing")
        webSocket = null
    }

    private fun toWsUrl(origin: String): String {
        val trimmed = origin.trimEnd('/')
        val base = when {
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            trimmed.startsWith("wss://") || trimmed.startsWith("ws://") -> trimmed
            else -> "wss://$trimmed"
        }
        return "$base/ws-table"
    }
}

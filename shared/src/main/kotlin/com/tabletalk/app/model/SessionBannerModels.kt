package com.tabletalk.app.model

enum class SessionBannerKind {
    INFO,
    SUCCESS,
    WARNING,
}

data class SessionBannerEvent(
    val id: Long,
    val message: String,
    val kind: SessionBannerKind = SessionBannerKind.INFO,
)

/**
 * Computes concise in-room notification events (player joins/leaves, Map Cam switches,
 * GM drawing permission changes) while suppressing the initial room-entry snapshot.
 */
class SessionEventDiffer {
    private var lastRoomCode: String? = null
    private var lastParticipantNames: Map<String, String> = emptyMap()
    private var lastMapCamPeerId: String? = null
    private var lastAllowPlayersToDraw: Boolean? = null
    private var nextId: Long = 1L

    fun diff(room: SharedTableRoomState?, myClientId: String?): List<SessionBannerEvent> {
        if (room == null) {
            reset()
            return emptyList()
        }

        val currentNames = room.participants.associate { it.id to it.name }
        if (lastRoomCode != room.roomCode) {
            lastRoomCode = room.roomCode
            lastParticipantNames = currentNames
            lastMapCamPeerId = room.mapCamPeerId
            lastAllowPlayersToDraw = room.permissions.allowPlayersToDraw
            return emptyList()
        }

        val events = ArrayList<SessionBannerEvent>()

        for (p in room.participants) {
            if (p.id != myClientId && p.id !in lastParticipantNames) {
                events.add(
                    SessionBannerEvent(
                        id = nextId++,
                        message = "${p.name} joined the room",
                        kind = SessionBannerKind.INFO,
                    ),
                )
            }
        }

        for ((prevId, prevName) in lastParticipantNames) {
            if (prevId != myClientId && prevId !in currentNames) {
                events.add(
                    SessionBannerEvent(
                        id = nextId++,
                        message = "$prevName left the room",
                        kind = SessionBannerKind.INFO,
                    ),
                )
            }
        }

        if (room.mapCamPeerId != lastMapCamPeerId) {
            val newCamId = room.mapCamPeerId
            val camEvent = when {
                newCamId == null -> SessionBannerEvent(
                    id = nextId++,
                    message = "Map Cam sharing stopped",
                    kind = SessionBannerKind.INFO,
                )
                newCamId == myClientId -> SessionBannerEvent(
                    id = nextId++,
                    message = "You are now sharing Map Cam",
                    kind = SessionBannerKind.SUCCESS,
                )
                else -> {
                    val broadcasterName = currentNames[newCamId]
                        ?: lastParticipantNames[newCamId]
                        ?: "Table Map Cam"
                    SessionBannerEvent(
                        id = nextId++,
                        message = "$broadcasterName started sharing Map Cam",
                        kind = SessionBannerKind.SUCCESS,
                    )
                }
            }
            events.add(camEvent)
        }

        if (lastAllowPlayersToDraw != null && room.permissions.allowPlayersToDraw != lastAllowPlayersToDraw) {
            events.add(
                if (room.permissions.allowPlayersToDraw) {
                    SessionBannerEvent(
                        id = nextId++,
                        message = "GM unlocked battlemap drawing for players",
                        kind = SessionBannerKind.SUCCESS,
                    )
                } else {
                    SessionBannerEvent(
                        id = nextId++,
                        message = "GM locked battlemap drawing to host only",
                        kind = SessionBannerKind.WARNING,
                    )
                },
            )
        }

        lastParticipantNames = currentNames
        lastMapCamPeerId = room.mapCamPeerId
        lastAllowPlayersToDraw = room.permissions.allowPlayersToDraw
        return events
    }

    fun reset() {
        lastRoomCode = null
        lastParticipantNames = emptyMap()
        lastMapCamPeerId = null
        lastAllowPlayersToDraw = null
    }
}

package com.lans.chat.core.domain

enum class RoomRole { HOST, GUEST }

/** 房间状态（`Open` 一词已被拆掉，避免与对端状态混淆）。 */
enum class RoomState {
    /** 房主已开启监听。 */
    HOSTING,

    /** 客户端正在连出。 */
    JOINING,

    /** 客户端已加入。 */
    JOINED,

    CLOSED,
}

/** 一次准入请求：房主侧从握手帧解出来。 */
data class AdmissionCandidate(
    val peerId: PeerId,
    val nickname: Nickname,
    val protocolVersion: Int,
)

/**
 * 房间聚合（BC1 会话）。
 *
 * 只负责「谁可以进来」：角色、状态、准入名册。连接是否活着是 [Peer] 的事，
 * 两者靠事件对齐，不共享事务（见 docs/ddd/03-聚合与交互.md）。
 *
 * 不变量：I1 角色唯一且不可切换、I2 关闭后不再准入、I3 编号唯一且不超上限、
 * I4 密钥句柄在本房间内恒定。
 */
class Room private constructor(
    val id: RoomId,
    val role: RoomRole,
    val maxPeers: Int,
    val supportedVersions: IntRange,
    /** 密钥句柄（不是密钥本身）：口令变更 = 关闭并重开房间，所以它永不变（I4）。 */
    val sessionKeyId: String,
    initialState: RoomState,
) {
    var state: RoomState = initialState
        private set

    private val admitted = LinkedHashSet<PeerId>()

    val admittedPeers: Set<PeerId> get() = admitted.toSet()
    val admittedCount: Int get() = admitted.size
    val isClosed: Boolean get() = state == RoomState.CLOSED

    fun admit(candidate: AdmissionCandidate, now: Long): Outcome<PeerId> {
        CanAdmitPeer.reject(this, candidate)?.let { return rejected(it) }
        admitted += candidate.peerId
        return ok(
            candidate.peerId,
            PeerAdmitted(id, candidate.peerId, candidate.nickname, now),
        )
    }

    fun remove(peerId: PeerId, cause: CloseCause, now: Long): Outcome<Unit> {
        if (!admitted.remove(peerId)) return rejected(Rejection.PEER_NOT_FOUND)
        return ok(Unit, PeerRemoved(peerId, cause, now))
    }

    /** 客户端侧：握手成功，`Joining → Joined`。 */
    fun onHandshakeSucceeded(now: Long): Outcome<Unit> {
        if (role != RoomRole.GUEST) return rejected(Rejection.PEER_NOT_READY)
        if (state != RoomState.JOINING) return rejected(Rejection.PEER_NOT_READY)
        state = RoomState.JOINED
        return ok(Unit)
    }

    fun close(now: Long): Outcome<Unit> {
        if (isClosed) return rejected(Rejection.ROOM_CLOSED)
        val wasHosting = role == RoomRole.HOST
        state = RoomState.CLOSED
        admitted.clear()
        val events = if (wasHosting) listOf(RoomClosed(id, maxPeers, now)) else emptyList()
        return Outcome.Ok(Unit, events)
    }

    companion object {
        fun openAsHost(
            id: RoomId,
            nickname: Nickname,
            maxPeers: Int,
            sessionKeyId: String,
            supportedVersions: IntRange = 3..3,
            now: Long = 0,
        ): Outcome<Room> {
            if (maxPeers < 1) return rejected(Rejection.ROOM_FULL)
            val room = Room(id, RoomRole.HOST, maxPeers, supportedVersions, sessionKeyId, RoomState.HOSTING)
            return ok(room, RoomOpened(id, nickname, now))
        }

        fun joinAsGuest(
            id: RoomId,
            sessionKeyId: String,
            maxPeers: Int = 8,
            supportedVersions: IntRange = 3..3,
        ): Outcome<Room> =
            ok(Room(id, RoomRole.GUEST, maxPeers, supportedVersions, sessionKeyId, RoomState.JOINING))
    }
}

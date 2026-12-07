package com.lans.chat.core.domain

enum class PeerState {
    HANDSHAKING,
    READY,
    CLOSING,
    CLOSED,
}

sealed interface ProbeResult {
    data object Alive : ProbeResult
    data class TimedOut(val silentForMs: Long) : ProbeResult
}

/**
 * 对端聚合：一条连接的存活状态机。
 *
 * 不变量：I5 状态单向推进、I6 三个心跳周期无入站即判死、I7 流号分配后不复用。
 * 时间一律由 [Clock] 注入，测试可推进。
 */
class Peer private constructor(
    val id: PeerId,
    val nickname: Nickname,
    val heartbeatIntervalMs: Long,
    initialState: PeerState,
    initialLastInboundAt: Long,
) {
    var state: PeerState = initialState
        private set

    var lastInboundAt: Long = initialLastInboundAt
        private set

    /** 单调递增，所以同一对端上流号天然不会复用（I7）。 */
    private var nextStreamId: Int = StreamIdSpace.FIRST_TRANSFER

    private var lastProbeAt: Long = initialLastInboundAt

    fun markReady(now: Long): Outcome<Unit> {
        if (state != PeerState.HANDSHAKING) return rejected(Rejection.PEER_NOT_READY)
        state = PeerState.READY
        lastInboundAt = now
        return ok(Unit, PeerJoined(id, now))
    }

    /** 收到任何入站帧都算续命（心跳、文本、分片都一样）。 */
    fun onInbound(now: Long): Outcome<Unit> {
        if (state == PeerState.CLOSED) return rejected(Rejection.PEER_CLOSED)
        if (now > lastInboundAt) lastInboundAt = now
        return ok(Unit)
    }

    fun allocateStream(now: Long): Outcome<Int> {
        if (state == PeerState.CLOSED) return rejected(Rejection.PEER_CLOSED)
        if (state != PeerState.READY) return rejected(Rejection.PEER_NOT_READY)
        val stream = nextStreamId++
        return ok(stream, StreamAllocated(id, stream, now))
    }

    fun probe(now: Long): Outcome<ProbeResult> {
        if (state != PeerState.READY) return ok(ProbeResult.Alive)
        lastProbeAt = now
        val silentFor = now - lastInboundAt
        if (silentFor < heartbeatIntervalMs * TIMEOUT_INTERVALS) {
            return ok(ProbeResult.Alive)
        }
        state = PeerState.CLOSED
        return ok(
            ProbeResult.TimedOut(silentFor),
            PeerTimedOut(id, silentFor, now),
            PeerClosed(id, CloseCause.TIMED_OUT, now),
        )
    }

    fun close(cause: CloseCause, now: Long): Outcome<Unit> {
        if (state == PeerState.CLOSED) return rejected(Rejection.PEER_CLOSED)
        state = PeerState.CLOSED
        return ok(Unit, PeerClosed(id, cause, now))
    }

    val timedOutSilenceMs: Long get() = heartbeatIntervalMs * TIMEOUT_INTERVALS

    companion object {
        const val TIMEOUT_INTERVALS = 3L

        fun admit(
            id: PeerId,
            nickname: Nickname,
            heartbeatIntervalMs: Long = 30_000,
            now: Long = 0,
        ): Outcome<Peer> {
            if (heartbeatIntervalMs <= 0) return rejected(Rejection.PEER_NOT_READY)
            return ok(
                Peer(id, nickname, heartbeatIntervalMs, PeerState.HANDSHAKING, now),
            )
        }
    }
}

/** 流号空间：0 控制流、1 文本流、2 起为传输流。 */
object StreamIdSpace {
    const val CONTROL = 0
    const val TEXT = 1
    const val FIRST_TRANSFER = 2
}

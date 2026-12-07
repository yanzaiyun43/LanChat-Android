package com.lans.chat.core.domain

/** 对端关闭的原因，取代老代码里散落的布尔标志。 */
enum class CloseCause {
    LEFT,
    TIMED_OUT,
    KICKED,
    RESOURCE_EXHAUSTED,
    ROOM_CLOSED,
}

enum class AbortReason {
    DIGEST_MISMATCH,
    INSUFFICIENT_SPACE,
    PEER_GONE,
    CANCELLED,
    IO_ERROR,
}

/** 命令被拒绝的原因。业务分支只看原因，不看字符串。 */
enum class Rejection {
    ROOM_ALREADY_OPEN,
    ALREADY_IN_ROOM,
    ROOM_CLOSED,
    ROOM_FULL,
    DUPLICATE_PEER,
    PEER_NOT_FOUND,
    UNSUPPORTED_VERSION,
    PEER_NOT_READY,
    PEER_CLOSED,
    TRANSFER_NOT_OFFERED,
    TRANSFER_NOT_RECEIVING,
    TRANSFER_ALREADY_FINISHED,
    CHUNK_OUT_OF_RANGE,
    CHUNK_ALREADY_VERIFIED,
    CHUNK_DIGEST_MISMATCH,
    TRANSFER_INCOMPLETE,
    CHECKPOINT_WRITE_FAILED,
    MESSAGE_EMPTY,
    MESSAGE_TOO_LONG,
    INVALID_FILE,
    INVALID_CHUNK_SIZE,
}

/** 命令结果：成功带事件，失败带原因（不抛异常，避免把业务拒绝当成崩溃）。 */
sealed interface Outcome<out T> {
    data class Ok<T>(val value: T, val events: List<DomainEvent> = emptyList()) : Outcome<T>
    data class Rejected(val reason: Rejection) : Outcome<Nothing>
}

fun <T> ok(value: T, vararg events: DomainEvent): Outcome<T> = Outcome.Ok(value, events.toList())

fun rejected(reason: Rejection): Outcome<Nothing> = Outcome.Rejected(reason)

/** 领域事件：全部过去时，只表达「已经发生的事实」。 */
sealed interface DomainEvent {
    val at: Long
}

data class RoomOpened(
    val roomId: RoomId,
    val nickname: Nickname,
    override val at: Long,
) : DomainEvent

data class RoomClosed(
    val roomId: RoomId,
    val maxPeers: Int,
    override val at: Long,
) : DomainEvent

data class PeerAdmitted(
    val roomId: RoomId,
    val peerId: PeerId,
    val nickname: Nickname,
    override val at: Long,
) : DomainEvent

data class PeerRemoved(
    val peerId: PeerId,
    val cause: CloseCause,
    override val at: Long,
) : DomainEvent

data class PeerJoined(
    val peerId: PeerId,
    override val at: Long,
) : DomainEvent

data class PeerTimedOut(
    val peerId: PeerId,
    val silentForMs: Long,
    override val at: Long,
) : DomainEvent

data class PeerClosed(
    val peerId: PeerId,
    val cause: CloseCause,
    override val at: Long,
) : DomainEvent

data class StreamAllocated(
    val peerId: PeerId,
    val streamId: Int,
    override val at: Long,
) : DomainEvent

data class TransferProposed(
    val transferId: TransferId,
    val peerId: PeerId,
    val fileName: String,
    val totalBytes: Long,
    val totalChunks: Int,
    override val at: Long,
) : DomainEvent

data class TransferAccepted(
    val transferId: TransferId,
    val fromChunk: Int,
    override val at: Long,
) : DomainEvent

data class ChunkVerified(
    val transferId: TransferId,
    val index: Int,
    val prefix: Int,
    override val at: Long,
) : DomainEvent

data class CheckpointSaved(
    val transferId: TransferId,
    val prefix: Int,
    override val at: Long,
) : DomainEvent

data class GapDetected(
    val transferId: TransferId,
    val missing: List<Int>,
    override val at: Long,
) : DomainEvent

data class TransferCompleted(
    val transferId: TransferId,
    val fileName: String,
    val digest: Digest,
    override val at: Long,
) : DomainEvent

data class TransferAborted(
    val transferId: TransferId,
    val reason: AbortReason,
    override val at: Long,
) : DomainEvent

data class MessageAccepted(
    val messageId: MessageId,
    val senderId: PeerId?,
    override val at: Long,
) : DomainEvent

data class MessageHostReceived(
    val messageId: MessageId,
    override val at: Long,
) : DomainEvent

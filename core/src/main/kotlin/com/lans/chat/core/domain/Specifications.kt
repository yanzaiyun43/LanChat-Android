package com.lans.chat.core.domain

/**
 * 谓词型规则集中在这里，避免在命令入口、界面按钮、测试三处各写一遍然后漂移。
 */

/** 准入规则：房间开着、编号没占用、人数没满、协议版本受支持。 */
object CanAdmitPeer {

    fun reject(room: Room, candidate: AdmissionCandidate): Rejection? = when {
        room.isClosed -> Rejection.ROOM_CLOSED
        candidate.peerId in room.admittedPeers -> Rejection.DUPLICATE_PEER
        room.admittedCount >= room.maxPeers -> Rejection.ROOM_FULL
        candidate.protocolVersion !in room.supportedVersions -> Rejection.UNSUPPORTED_VERSION
        else -> null
    }
}

/** 分片规则：传输在接收中、序号合法、该片尚未校验。 */
object IsChunkAcceptable {

    fun reject(transfer: Transfer, index: Int): Rejection? = when {
        transfer.state != TransferState.RECEIVING -> Rejection.TRANSFER_NOT_RECEIVING
        index !in 0 until transfer.totalChunks -> Rejection.CHUNK_OUT_OF_RANGE
        transfer.isVerified(index) -> Rejection.CHUNK_ALREADY_VERIFIED
        else -> null
    }
}

/**
 * 完成规则：所有分片都已校验。
 *
 * 整文件摘要的比较不在这里：它需要重组后的摘要，属于 [Transfer.complete] 的入参。
 */
object IsTransferComplete {

    fun holds(transfer: Transfer): Boolean = transfer.missingIndices().isEmpty()
}

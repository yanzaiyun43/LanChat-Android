package com.lans.chat.core.application

import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.Rejection
import com.lans.chat.core.domain.Room
import com.lans.chat.core.domain.RoomId
import com.lans.chat.core.domain.rejected

/**
 * 同一时刻只允许一个活动房间。
 *
 * 「重复开房被拒」是跨实例的规则，放不进 Room 聚合（它不知道别的房间是否存在），
 * 所以由这个应用服务承担（R1-S2）。
 */
class RoomRegistry {

    private var current: Room? = null

    fun currentRoom(): Room? = current

    fun openAsHost(
        id: RoomId,
        nickname: Nickname,
        maxPeers: Int,
        sessionKeyId: String,
        now: Long = 0,
    ): Outcome<Room> {
        activeRoom()?.let { return rejected(Rejection.ROOM_ALREADY_OPEN) }
        val result = Room.openAsHost(id, nickname, maxPeers, sessionKeyId, now = now)
        if (result is Outcome.Ok) current = result.value
        return result
    }

    fun joinAsGuest(
        id: RoomId,
        sessionKeyId: String,
        now: Long = 0,
    ): Outcome<Room> {
        activeRoom()?.let { return rejected(Rejection.ALREADY_IN_ROOM) }
        val result = Room.joinAsGuest(id, sessionKeyId)
        if (result is Outcome.Ok) current = result.value
        return result
    }

    fun close(now: Long): Outcome<Unit> {
        val room = current ?: return rejected(Rejection.ROOM_CLOSED)
        val result = room.close(now)
        current = null
        return result
    }

    private fun activeRoom(): Room? = current?.takeUnless { it.isClosed }
}

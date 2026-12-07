package com.lans.chat.core.domain

import com.lans.chat.core.application.RoomRegistry
import com.lans.chat.core.events
import com.lans.chat.core.rejection
import com.lans.chat.core.value
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 对应 specs/sessioning/admission/spec.md 的 R1–R3。 */
class RoomTest {

    private val roomId = RoomId("room-001")
    private val alice = Nickname("小明")

    private fun host(maxPeers: Int = 4): Room =
        Room.openAsHost(roomId, alice, maxPeers, sessionKeyId = "key-1", now = 0).value()

    private fun candidate(id: Int, version: Int = 3, name: String = "用户$id") =
        AdmissionCandidate(PeerId(id), Nickname(name), version)

    // ---------- R1 开房 ----------

    @Test
    fun `R1-S1 开启房间成功`() {
        val outcome = Room.openAsHost(roomId, alice, 4, sessionKeyId = "key-1", now = 100)
        val room = outcome.value()

        assertEquals(RoomRole.HOST, room.role)
        assertEquals(RoomState.HOSTING, room.state)
        assertFalse(room.isClosed)

        val opened = assertIs<RoomOpened>(outcome.events().single())
        assertEquals(roomId, opened.roomId)
        assertEquals(alice, opened.nickname)
        assertEquals(100, opened.at)
    }

    @Test
    fun `R1-S2 已有活动房间时重复开房被拒`() {
        val registry = RoomRegistry()
        registry.openAsHost(roomId, alice, maxPeers = 4, sessionKeyId = "key-1").value()

        val second = registry.openAsHost(RoomId("room-002"), alice, 4, "key-2")

        assertEquals(Rejection.ROOM_ALREADY_OPEN, second.rejection())
    }

    @Test
    fun `R1-S2 关闭后可以重新开房`() {
        val registry = RoomRegistry()
        registry.openAsHost(roomId, alice, 4, "key-1").value()
        registry.close(now = 10).value()

        val again = registry.openAsHost(RoomId("room-002"), alice, 4, "key-2")
        assertEquals(RoomId("room-002"), again.value().id)
    }

    // ---------- R2 准入 ----------

    @Test
    fun `R2-S1 空房间接受第一个对端`() {
        val room = host()
        val outcome = room.admit(candidate(1), now = 10)

        assertEquals(PeerId(1), outcome.value())
        assertTrue(room.admittedPeers.contains(PeerId(1)))
        assertEquals(1, room.admittedCount)
        assertIs<PeerAdmitted>(outcome.events().single())
    }

    @Test
    fun `R2-S2 人数已满拒绝准入`() {
        val room = host(maxPeers = 4)
        (1..4).forEach { id -> room.admit(candidate(id), 0).value() }
        assertEquals(4, room.admittedCount)

        val overflow = room.admit(candidate(5), 0)

        assertEquals(Rejection.ROOM_FULL, overflow.rejection())
        assertEquals(4, room.admittedCount)
        assertFalse(room.admittedPeers.contains(PeerId(5)))
    }

    @Test
    fun `R2-S3 房间已关闭拒绝准入`() {
        val room = host()
        room.close(now = 5).value()

        val outcome = room.admit(candidate(1), 6)

        assertEquals(Rejection.ROOM_CLOSED, outcome.rejection())
        assertEquals(0, room.admittedCount)
    }

    @Test
    fun `R2-S4 协议版本不受支持时拒绝准入`() {
        val room = host()
        val outcome = room.admit(candidate(1, version = 2), 0)

        assertEquals(Rejection.UNSUPPORTED_VERSION, outcome.rejection())
        assertEquals(0, room.admittedCount)
    }

    @Test
    fun `同一编号重复准入被拒`() {
        val room = host()
        room.admit(candidate(1), 0).value()

        assertEquals(Rejection.DUPLICATE_PEER, room.admit(candidate(1, name = "冒名"), 1).rejection())
    }

    // ---------- R3 移除 ----------

    @Test
    fun `R3-S1 房主踢出对端并释放名额`() {
        val room = host(maxPeers = 2)
        room.admit(candidate(1), 0).value()
        room.admit(candidate(2), 0).value()

        val outcome = room.remove(PeerId(1), CloseCause.KICKED, now = 20)

        assertIs<PeerRemoved>(outcome.events().single())
        assertEquals(1, room.admittedCount)
        assertFalse(room.admittedPeers.contains(PeerId(1)))
    }

    @Test
    fun `R3-S2 对端离开后名额可再次使用`() {
        val room = host(maxPeers = 2)
        room.admit(candidate(1), 0).value()
        room.admit(candidate(2), 0).value()

        room.remove(PeerId(1), CloseCause.LEFT, 10).value()
        val rejoin = room.admit(candidate(3), 11)

        assertEquals(PeerId(3), rejoin.value())
        assertEquals(2, room.admittedCount)
    }

    @Test
    fun `移除不存在的对端被拒`() {
        val room = host()
        assertEquals(Rejection.PEER_NOT_FOUND, room.remove(PeerId(9), CloseCause.KICKED, 0).rejection())
    }

    // ---------- I1 / I4 ----------

    @Test
    fun `角色在房间生命周期内不可切换`() {
        val room = host()
        assertEquals(RoomRole.HOST, room.role)
        room.admit(candidate(1), 0).value()
        assertEquals(RoomRole.HOST, room.role)
    }

    @Test
    fun `密钥句柄在房间生命周期内恒定`() {
        val room = host()
        val before = room.sessionKeyId
        room.admit(candidate(1), 0).value()
        room.admit(candidate(2), 0).value()
        room.remove(PeerId(1), CloseCause.LEFT, 1).value()

        assertEquals(before, room.sessionKeyId, "口令变更必须走重开房间，不能热换")
    }
}

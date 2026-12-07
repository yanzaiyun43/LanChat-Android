package com.lans.chat.core.domain

import com.lans.chat.core.events
import com.lans.chat.core.rejection
import com.lans.chat.core.value
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 对应 specs/sessioning/liveness/spec.md 的 R4–R5。 */
class PeerTest {

    private val interval = 500L

    private fun readyPeer(clock: Clock, id: Int = 1): Peer {
        val peer = Peer.admit(PeerId(id), Nickname("用户$id"), heartbeatIntervalMs = interval, now = clock.now()).value()
        peer.markReady(clock.now()).value()
        return peer
    }

    // ---------- R4 存活判定 ----------

    @Test
    fun `R4-S1 三个周期无入站即判死`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)

        clock.advanceBy(Peer.TIMEOUT_INTERVALS * interval)
        val outcome = peer.probe(clock.now())
        val result = outcome.value()

        val timedOut = assertIs<ProbeResult.TimedOut>(result)
        assertEquals(1500, timedOut.silentForMs)
        assertEquals(PeerState.CLOSED, peer.state)

        val events = outcome.events()
        val timeout = assertIs<PeerTimedOut>(events[0])
        assertEquals(1500, timeout.silentForMs)
        val closed = assertIs<PeerClosed>(events[1])
        assertEquals(CloseCause.TIMED_OUT, closed.cause)
    }

    @Test
    fun `R4-S2 周期性入站使对端存活`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)

        repeat(5) {
            clock.advanceBy(400)
            peer.onInbound(clock.now()).value()
        }
        clock.advanceBy(100)

        val result = peer.probe(clock.now()).value()

        assertIs<ProbeResult.Alive>(result)
        assertEquals(PeerState.READY, peer.state)
    }

    @Test
    fun `R4-S3 判死后不再分配流号`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)
        val first = peer.allocateStream(clock.now()).value()
        val second = peer.allocateStream(clock.now()).value()
        assertEquals(2, first)
        assertEquals(3, second)

        clock.advanceBy(Peer.TIMEOUT_INTERVALS * interval)
        peer.probe(clock.now()).value()

        assertEquals(Rejection.PEER_CLOSED, peer.allocateStream(clock.now()).rejection())
    }

    @Test
    fun `R4-S4 关闭后迟到帧不改变状态`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)
        peer.close(CloseCause.LEFT, clock.now()).value()

        val outcome = peer.onInbound(clock.now())

        assertEquals(Rejection.PEER_CLOSED, outcome.rejection())
        assertEquals(PeerState.CLOSED, peer.state)
    }

    @Test
    fun `状态不能从关闭回退到就绪`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)
        peer.close(CloseCause.KICKED, clock.now()).value()

        assertEquals(Rejection.PEER_NOT_READY, peer.markReady(clock.now()).rejection())
    }

    // ---------- R5 流号 ----------

    @Test
    fun `R5-S1 连续申请得到不同流号`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)

        val allocated = (1..5).map { peer.allocateStream(clock.now()).value() }

        assertEquals(allocated.size, allocated.toSet().size, "流号不得重复：$allocated")
        assertEquals(listOf(2, 3, 4, 5, 6), allocated)
    }

    @Test
    fun `R5-S2 控制流与文本流号被保留`() {
        val clock = FakeClock(0)
        val peer = readyPeer(clock)

        val stream = peer.allocateStream(clock.now()).value()

        assertTrue(stream != StreamIdSpace.CONTROL)
        assertTrue(stream != StreamIdSpace.TEXT)
        assertEquals(StreamIdSpace.FIRST_TRANSFER, stream)
    }

    @Test
    fun `握手完成前不能分配流号`() {
        val peer = Peer.admit(PeerId(1), Nickname("小红"), heartbeatIntervalMs = interval, now = 0).value()

        assertEquals(Rejection.PEER_NOT_READY, peer.allocateStream(0).rejection())
    }
}

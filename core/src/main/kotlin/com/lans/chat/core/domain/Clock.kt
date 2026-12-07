package com.lans.chat.core.domain

/** 固定时长的时钟端口：超时判定一律用它，不读墙钟（ADR-02）。 */
fun interface Clock {
    /** 单调递增的毫秒数。 */
    fun now(): Long
}

/** 生产实现：`nanoTime` 不受系统改时间影响。 */
object SystemMonotonicClock : Clock {
    override fun now(): Long = System.nanoTime() / 1_000_000
}

/** 测试用可推进时钟。 */
class FakeClock(private var current: Long = 0) : Clock {
    override fun now(): Long = current

    fun advanceBy(millis: Long) {
        require(millis >= 0) { "只能向前推进" }
        current += millis
    }

    fun setTo(value: Long) {
        require(value >= current) { "只能向前推进" }
        current = value
    }
}

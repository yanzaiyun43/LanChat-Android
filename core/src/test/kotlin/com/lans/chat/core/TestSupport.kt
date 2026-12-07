package com.lans.chat.core

import com.lans.chat.core.domain.DomainEvent
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.Rejection

/** 测试辅助：把 Outcome 拆成值、事件、拒绝原因，让断言读起来像规格。 */
fun <T> Outcome<T>.value(): T = when (this) {
    is Outcome.Ok -> value
    is Outcome.Rejected -> throw AssertionError("期望成功，实际被拒绝：$reason")
}

fun <T> Outcome<T>.events(): List<DomainEvent> = when (this) {
    is Outcome.Ok -> events
    is Outcome.Rejected -> throw AssertionError("期望成功，实际被拒绝：$reason")
}

fun Outcome<*>.rejection(): Rejection = when (this) {
    is Outcome.Rejected -> reason
    is Outcome.Ok -> throw AssertionError("期望被拒绝，实际成功：$value")
}

fun Outcome<*>.isRejected(): Boolean = this is Outcome.Rejected

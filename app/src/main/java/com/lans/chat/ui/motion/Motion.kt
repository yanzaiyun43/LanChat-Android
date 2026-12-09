package com.lans.chat.ui.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale

/**
 * 全应用统一的动效参数。
 *
 * 「僵」通常不是因为没有动画，而是每一处各写各的时长和曲线：
 * 页签瞬间换色、气泡凭空出现、进度条一格一格跳，同一屏里节奏互相打架。
 * 这里只保留三档时长和三条曲线，所有组件都从这里取，节奏才对得上。
 */
object Motion {

    /** 手指级反馈：按下缩放、颜色切换、图标替换。 */
    const val Fast = 140

    /** 状态切换：气泡入场、字段出现、页签滑块。 */
    const val Base = 240

    /** 整页进出。 */
    const val Slow = 380

    /** 起步快、收尾长：元素「落到」目标位置，用于入场。 */
    val Decelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** 起步慢、收尾快：元素「抽离」当前位置，用于退场。 */
    val Accelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** 两端都缓：强调位移，用于页签滑块、呼吸灯这类「跟随」动作。 */
    val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /**
     * 轻微回弹，用于气泡、胶囊这类有实体感的小块。
     * 阻尼比压到 0.82：刚够看出「落下去」，再多就成了弹球。
     */
    val Gentle: SpringSpec<Float> = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)

    /** 更紧的回弹，用于按钮按下：形变幅度小，必须收得快，否则像粘手。 */
    val Snappy: SpringSpec<Float> = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium)

    /** 位移类弹簧（Dp 等）。 */
    fun <T> glide(): SpringSpec<T> = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
}

/**
 * 按下时轻微缩小。
 *
 * 只做 4.5% 的缩放：目的是让手指感到「按到了」，
 * 不是把按钮做成游戏道具——缩得越多，越像卡顿。
 */
@Composable
fun Modifier.pressScale(
    source: InteractionSource,
    pressedScale: Float = 0.955f,
): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = Motion.Snappy,
        label = "pressScale",
    )
    return this.scale(scale)
}

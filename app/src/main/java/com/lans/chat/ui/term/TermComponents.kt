package com.lans.chat.ui.term

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.lans.chat.ui.motion.pressScale

/**
 * 终端风格的基础构件。
 *
 * 全应用只出现三种视觉元素：方角细描边、等宽字、反白块。
 * 圆角统一 2.dp——只为避免抗锯齿把直角画成黑边，不是「圆角设计」。
 */
val TermCorner = 2.dp

/** 终端里能用的三种强调色。 */
enum class TermTone { Primary, Secondary, Muted }

@Composable
fun TermTone.color(enabled: Boolean = true): Color {
    if (!enabled) return MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    return when (this) {
        TermTone.Primary -> MaterialTheme.colorScheme.primary
        TermTone.Secondary -> MaterialTheme.colorScheme.secondary
        TermTone.Muted -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

/**
 * 主操作：`[ 开 房 ]`。
 *
 * 没有填充、没有阴影：终端里的按钮就是一个框。
 * 启用时框是绿的，禁用时框变灰且文字一起变灰——状态差异只靠颜色深浅表达。
 */
@Composable
fun TermButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    tone: TermTone = TermTone.Primary,
) {
    val interaction = MutableInteractionSource()
    val accent = tone.color(enabled)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction, pressedScale = 0.985f)
            .border(1.dp, accent, RoundedCornerShape(TermCorner))
            .background(accent.copy(alpha = if (enabled) 0.12f else 0f))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("[ $label ]", style = MaterialTheme.typography.labelLarge, color = accent)
    }
}

/** 次要动作：没有框，只有一行可点的字。 */
@Composable
fun TermGhostButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = MutableInteractionSource()
    Box(
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.97f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 分段选择：选中项反白（绿底深色字），终端里最典型的 toggle 形态。 */
@Composable
fun TermSegmented(
    left: String,
    right: String,
    leftSelected: Boolean,
    onSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(TermCorner)),
    ) {
        SegmentCell(left, leftSelected, Modifier.weight(1f)) { onSelect(true) }
        Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
        SegmentCell(right, !leftSelected, Modifier.weight(1f)) { onSelect(false) }
    }
}

@Composable
private fun RowScope.SegmentCell(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clickable(interactionSource = MutableInteractionSource(), indication = null, onClick = onClick)
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 带 `▸` 提示符的字段行：`nick  ▸ 用户318`。
 *
 * 不用 Material 的 OutlinedTextField：它自带圆角、浮动标签和一圈内边距，
 * 放进这套界面像贴了张便利贴。这里只有一条下划线。
 */
@Composable
fun TermField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    suffix: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(76.dp),
            )
            Text(
                "▸",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 8.dp),
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                singleLine = true,
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                placeholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            )
                        }
                        inner()
                    }
                },
            )
            suffix?.invoke(this)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 76.dp)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outline),
        )
    }
}

/** 只读信息行：`ip    ▸ 192.168.1.5:9876`。 */
@Composable
fun TermInfoRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(76.dp),
        )
        Text(
            "▸",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, modifier = Modifier.weight(1f))
    }
}

/** 被细框围住的内容块。 */
@Composable
fun TermPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(TermCorner))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        content = content,
    )
}

/**
 * 提示行，只用两种前缀：`#` 是说明，`!` 是警告。
 *
 * 不引入图标：这套界面里出现一个 Material 图标就会显得像别处搬来的。
 */
@Composable
fun TermNote(
    text: String,
    modifier: Modifier = Modifier,
    tone: TermTone = TermTone.Muted,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (tone == TermTone.Secondary) "!" else "#",
            style = MaterialTheme.typography.labelSmall,
            color = tone.color(),
        )
        Text(text, style = MaterialTheme.typography.labelSmall, color = tone.color())
    }
}

/** 实心进度条，等价于 `[████░░░░]`，不带圆角与渐变。 */
@Composable
fun TermProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(modifier.fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(clamped).height(4.dp).background(color))
    }
}
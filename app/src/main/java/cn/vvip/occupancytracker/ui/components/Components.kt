package cn.vvip.occupancytracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.vvip.occupancytracker.ui.theme.AppColors
import cn.vvip.occupancytracker.ui.theme.Level

enum class ButtonKind { PRIMARY, SECONDARY, DANGER }

private val ButtonShape = RoundedCornerShape(10.dp)
private val PanelShape = RoundedCornerShape(14.dp)

/**
 * 适配遥控器 / 键盘 / 鼠标的按钮：获得焦点时显示醒目的白色粗边框与高亮底色，
 * 方向键可在按钮间移动，确认键触发点击。
 */
@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.SECONDARY,
    enabled: Boolean = true,
    height: Dp = 60.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val base = when (kind) {
        ButtonKind.PRIMARY -> AppColors.Ok
        ButtonKind.SECONDARY -> AppColors.PanelRaised
        ButtonKind.DANGER -> Color(0xFF5A2326)
    }
    val content = when (kind) {
        ButtonKind.PRIMARY -> Color(0xFF06210F)
        else -> AppColors.TextPrimary
    }
    Box(
        modifier = modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(ButtonShape)
            .background(if (focused && kind != ButtonKind.PRIMARY) Color(0xFF34495C) else base)
            .border(if (focused) 4.dp else 1.dp, if (focused) AppColors.Focus else AppColors.Border, ButtonShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = content, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 带状态色圆点的状态标签。 */
@Composable
fun StatusChip(text: String, level: Level, modifier: Modifier = Modifier, fontSize: Int = 24) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(level.color.copy(alpha = 0.16f))
            .padding(horizontal = 18.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(level.color))
        Spacer(Modifier.width(10.dp))
        Text(text, color = level.color, fontSize = fontSize.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 信息面板。 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .clip(PanelShape)
            .background(AppColors.Panel)
            .border(1.dp, AppColors.Border, PanelShape)
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = AppColors.TextSecondary, fontSize = 24.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                trailing?.invoke()
            }
            Spacer(Modifier.height(6.dp))
        }
        content()
    }
}

/** “标签 + 值”信息行，值过长时省略。 */
@Composable
fun InfoRow(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = AppColors.TextPrimary) {
    Row(modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = AppColors.TextSecondary, fontSize = 22.sp, modifier = Modifier.width(150.dp), maxLines = 1)
        Text(
            value, color = valueColor, fontSize = 24.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
    }
}

/** 配置表单输入框：大字号，焦点时边框高亮，错误信息显示在下方。 */
@Composable
fun TvTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    placeholder: String = "",
    password: Boolean = false,
    revealPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    tag: String? = null,
) {
    val focusManager = LocalFocusManager.current
    // 内部保留光标位置，用于判断光标是否已到文本边界；外部值变化时光标放到末尾。
    var fieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (fieldValue.text != value) fieldValue = TextFieldValue(value, TextRange(value.length))
    Column(modifier) {
        OutlinedTextField(
            value = fieldValue,
            onValueChange = {
                fieldValue = it
                if (it.text != value) onValueChange(it.text)
            },
            modifier = Modifier
                .fillMaxWidth()
                // 单行输入框默认会吞掉方向键，遥控器将无法离开输入框：
                // 上/下直接移动焦点；左/右在光标到达文本边界后移动焦点。
                .onPreviewKeyEvent { event ->
                    val selection = fieldValue.selection
                    val direction = when (event.key) {
                        Key.DirectionDown -> FocusDirection.Down
                        Key.DirectionUp -> FocusDirection.Up
                        Key.DirectionRight ->
                            if (selection.collapsed && selection.end == fieldValue.text.length) FocusDirection.Right else null
                        Key.DirectionLeft ->
                            if (selection.collapsed && selection.start == 0) FocusDirection.Left else null
                        else -> null
                    }
                    if (direction == null) {
                        false
                    } else {
                        if (event.type == KeyEventType.KeyDown) focusManager.moveFocus(direction)
                        true
                    }
                }
                .then(if (tag != null) Modifier.testTag(tag) else Modifier),
            label = { Text(label, fontSize = 20.sp) },
            placeholder = { Text(placeholder, fontSize = 24.sp, color = AppColors.Neutral) },
            singleLine = true,
            isError = error != null,
            textStyle = TextStyle(fontSize = 26.sp, color = AppColors.TextPrimary),
            visualTransformation = if (password && !revealPassword) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else keyboardType,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AppColors.Focus,
                unfocusedBorderColor = AppColors.Border,
                focusedLabelColor = AppColors.Focus,
                unfocusedLabelColor = AppColors.TextSecondary,
                cursorColor = AppColors.Accent,
                focusedContainerColor = AppColors.PanelRaised,
                unfocusedContainerColor = AppColors.Panel,
                errorContainerColor = AppColors.Panel,
            ),
        )
        if (error != null) {
            Text(error, color = AppColors.Error, fontSize = 20.sp, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
        }
    }
}

/** 单选分段按钮组（如码流类型）。 */
@Composable
fun <T> SegmentedSelector(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        options.forEach { (value, label) ->
            TvButton(
                text = if (value == selected) "● $label" else label,
                onClick = { onSelect(value) },
                kind = if (value == selected) ButtonKind.PRIMARY else ButtonKind.SECONDARY,
                height = 54.dp,
            )
        }
    }
}

/** 操作结果提示条。 */
@Composable
fun ResultBanner(text: String, level: Level, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(level.color.copy(alpha = 0.14f))
            .border(1.dp, level.color.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(level.color))
        Spacer(Modifier.width(14.dp))
        Text(text, color = AppColors.TextPrimary, fontSize = 24.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

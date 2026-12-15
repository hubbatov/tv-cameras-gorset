package dev.rikhubbatov.tvcameras.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Короткая подпись камеры: срезает общий адрес объекта, чтобы в мелкой
 * плитке было видно именно место («Калитка правая», «куполка-4-3»).
 *
 * `"Скворцова-Степанова ул., д. 15 [Калитка правая]"` → `"Калитка правая"`.
 */
internal fun cameraShortName(
    name: String,
    objectName: String,
): String {
    // Скобки: «… д. 15 [Калитка правая]» → «Калитка правая».
    val open = name.indexOf('[')
    val close = name.lastIndexOf(']')
    if (open >= 0 && close > open) {
        val inner = name.substring(open + 1, close).trim()
        if (inner.isNotBlank()) return inner
    }

    // Портал пишет адрес по-разному: «Скворцова-Степанова ул., д. 15»
    // и «Скворцова Степанова, 15». Сопоставляем слова по порядку,
    // разделители между ними могут быть любыми.
    val words = objectName.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return name.trim()

    var pos = 0
    for (word in words) {
        val index = name.indexOf(word, pos, ignoreCase = true)
        if (index < 0) return name.trim()
        pos = index + word.length
    }

    val label =
        name
            .substring(pos)
            .trimStart(' ', ',', '.', '-', '—', ':', ';')
            .trim()
    return label.ifBlank { name.trim() }
}

/**
 * Кнопка-«пилюля», рассчитанная на управление пультом:
 * получает фокус по D-pad, показывает рамку и меняет фон.
 */
@Composable
internal fun FocusPill(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)

    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color =
            when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                focused -> Color.White
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        modifier =
            modifier
                .clip(shape)
                .background(
                    if (focused && enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color(0xFF20202A)
                    },
                ).border(
                    width = 2.dp,
                    color = if (focused && enabled) MaterialTheme.colorScheme.primary else Color(0xFF2E2E3A),
                    shape = shape,
                ).onFocusChanged { focused = it.isFocused && enabled }
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

/**
 * Круглая кнопка-иконка для шапки (например, «Настройки»).
 * Фокус подсвечивается так же, как у [FocusPill].
 */
@Composable
internal fun IconPill(
    iconRes: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }

    Box(
        modifier =
            modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(
                    if (focused) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color(0xFF20202A)
                    },
                ).border(
                    width = 2.dp,
                    color = if (focused) MaterialTheme.colorScheme.primary else Color(0xFF2E2E3A),
                    shape = CircleShape,
                ).onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = if (focused) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Нажатие OK на пульте и касание: короткое — [onClick], удержание — [onLongClick].
 *
 * Compose `combinedClickable` не умеет long click с клавиатуры, поэтому
 * клавиши (OK/Enter) считаем сами: по KeyDown запускаем таймер, по KeyUp
 * смотрим, успел ли он сработать.
 */
@Composable
internal fun Modifier.tvPressable(
    holdMs: Long = 650L,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    var holdJob by remember { mutableStateOf<Job?>(null) }
    var longClickFired by remember { mutableStateOf(false) }

    return this
        .focusable()
        .onPreviewKeyEvent { event ->
            val isCenter =
                event.key == Key.DirectionCenter ||
                    event.key == Key.Enter ||
                    event.key == Key.NumPadEnter
            if (!isCenter) return@onPreviewKeyEvent false

            when (event.type) {
                KeyEventType.KeyDown -> {
                    if (holdJob == null) {
                        longClickFired = false
                        holdJob =
                            scope.launch {
                                delay(holdMs)
                                longClickFired = true
                                onLongClick()
                            }
                    }
                    true
                }

                KeyEventType.KeyUp -> {
                    val fired = longClickFired
                    holdJob?.cancel()
                    holdJob = null
                    if (!fired) onClick()
                    true
                }

                else -> {
                    false
                }
            }
        }.pointerInput(Unit) {
            detectTapGestures(
                onTap = { onClick() },
                onLongPress = { onLongClick() },
            )
        }
}

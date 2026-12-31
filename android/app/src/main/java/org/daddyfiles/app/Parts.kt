package org.daddyfiles.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the screens of the phone and of the PC have in common. */
@Composable
fun Entry(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, onDone: () -> Unit) = BasicTextField(
    value, onChange, modifier.semantics { contentDescription = hint }, singleLine = true, textStyle = TextStyle(c.text, 16.sp), cursorBrush = SolidColor(c.green),
    keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onDone = { onDone() }),
) { inner ->
    Box(Modifier.clip(RoundedCornerShape(14.dp)).background(c.body).border(1.dp, c.line, RoundedCornerShape(14.dp)).heightIn(min = 48.dp).padding(horizontal = 14.dp), Alignment.CenterStart) {
        if (value.isEmpty()) Say(hint, size = 16.sp, color = c.dim)
        inner()
    }
}

@Composable
fun Ring(part: Float, speed: Long, below: String) = Box(Modifier.size(236.dp).semantics { contentDescription = "${(part * 100).toInt()}% done" }, Alignment.Center) {
    val (soft, green) = c.soft to c.green
    Canvas(Modifier.fillMaxSize()) {
        val w = 16.dp.toPx()
        val (at, s) = Offset(w / 2, w / 2) to Size(size.width - w, size.height - w)
        drawArc(soft, 0f, 360f, false, at, s, style = Stroke(w))
        if (part > 0) drawArc(green, -90f, 360 * part, false, at, s, style = Stroke(w, cap = StrokeCap.Round))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val fast = speed >= 1_000_000 || speed == 0L
        Say(if (fast) "${(speed + 500_000) / 1_000_000}" else "${speed / 1000}", size = 68.sp, weight = FontWeight.Bold, figures = true)
        Strong(if (fast) "MB/s" else "KB/s", size = 17.sp, color = c.green)
        Hint(below, Modifier.padding(top = 4.dp))
    }
}

fun Transfer.left(): String = when {
    state == "asking" -> "Getting ready"
    state == "checking" -> if (done > 0) "Checking what is here" else "Getting ready"
    state == "paused" -> "Paused"
    state == "reconnecting" -> "Reconnecting"
    // It is allowed here, but the other one has not begun: perhaps somebody still compares the numbers there.
    state == "moving" && done == 0L && speed == 0L -> "Waiting for $name"
    speed > 0 -> "${(part * 100).toInt()}%, ${duration((total - done) / speed.toDouble())} left"
    else -> "${(part * 100).toInt()}%"
}

@Composable
fun Progress(part: Float) = Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(c.soft)) { Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(c.green)) }

@Composable
fun Code(code: String) = Say("${code.take(3)} ${code.drop(3)}", Modifier.semantics { contentDescription = code.toList().joinToString(" ") }, 44.sp, c.green, FontWeight.Bold)

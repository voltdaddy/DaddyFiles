package org.daddyfiles.app

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.delay

/** When a finger was last on the screen. Work that can wait is done while nobody would notice. */
object Touches {
    var last = SystemClock.uptimeMillis()
    val calm get() = SystemClock.uptimeMillis() - last > 450
}

private class Move<T>(at: T) {
    var now by mutableStateOf(at)
    var old by mutableStateOf<T?>(null)
    val part = Animatable(1f)
}

/**
 * Pages that stay once they are made, one of them in front. Making a page takes several frames, moving one takes none:
 * so each is made while nobody touches anything. Changing over only moves two finished pages.
 *
 * `after`: how long to wait before the first of the others is made. `slide`: how far they move, in parts of the width.
 */
@Composable
fun <T : Any> Kept(all: List<T>, at: T, modifier: Modifier, after: Long, slide: Float, ready: (T) -> Boolean, page: @Composable (T, Boolean) -> Unit) {
    val made = remember { mutableStateListOf(at) }
    if (at !in made) made += at
    val move = remember { Move(at) }
    val may by rememberUpdatedState(ready)
    LaunchedEffect(at) {
        if (move.now == at) return@LaunchedEffect
        move.part.snapTo(0f)
        move.old = move.now
        move.now = at
        move.part.animateTo(1f, tween(230, easing = Settling))
        move.old = null
    }
    LaunchedEffect(Unit) {
        delay(after)
        for (k in all) {
            if (k in made) continue
            while (!Touches.calm || !may(k)) delay(120)
            if (k !in made) made += k
            delay(180)
        }
    }
    Box(modifier.clipToBounds()) {
        for (k in all) if (k in made) key(k) {
            Box(Modifier.fillMaxSize().layout { m, limits ->
                val p = m.measure(limits)
                layout(p.width, p.height) {
                    val here = move.now == k
                    // The others are not placed: neither drawn, nor touched, nor read out.
                    if (here || move.old == k) p.placeWithLayer(0, 0, if (here) 1f else 0f) {
                        val v = move.part.value
                        val way = (move.old?.let { if (all.indexOf(move.now) > all.indexOf(it)) 1 else -1 } ?: 0) * p.width * slide
                        translationX = if (here) (1 - v) * way else -v * way
                        // Without sliding the old one stays whole below, so that nothing shines through.
                        alpha = if (here) (v * 1.5f).coerceAtMost(1f) else if (slide == 0f) 1f else (1 - v * 1.7f).coerceAtLeast(0f)
                    }
                }
            }) { page(k, k == at) }
        }
    }
}

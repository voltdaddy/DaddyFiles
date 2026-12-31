package org.daddyfiles.app

import android.content.Context
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.Text
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Kind { Picture, Video, Sound, Info }

private val pictures = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "bmp")
private val videos = setOf("mp4", "mkv", "webm", "3gp", "mov", "m4v", "ts", "avi")
private val sounds = setOf("mp3", "m4a", "flac", "wav", "ogg", "opus", "aac", "amr")

/** Where a file belongs, by its ending. */
fun categoryOf(name: String): Category = name.substringAfterLast('.', "").lowercase().let { if (it in pictures) Category.Photos else if (it in videos) Category.Videos else if (it in sounds) Category.Music else if (it == "apk") Category.Apps else Category.Files }

private fun Item.kind(): Kind = when (category) {
    Category.Photos -> Kind.Picture
    Category.Videos -> Kind.Video
    Category.Music -> Kind.Sound
    Category.Files -> name.substringAfterLast('.', "").lowercase().let { if (it in pictures) Kind.Picture else if (it in videos) Kind.Video else if (it in sounds) Kind.Sound else Kind.Info }
    else -> Kind.Info
}

/** Pictures and videos, wherever they are listed. */
val Item.pictured get() = !folder && kind().let { it == Kind.Picture || it == Kind.Video }

private fun Item.source(): Uri = uri ?: Uri.fromFile(File(path))

private val Round = FontFamily(Font(R.font.figtree_regular, FontWeight.Normal), Font(R.font.figtree_medium, FontWeight.Medium), Font(R.font.figtree_bold, FontWeight.Bold))

/** Lettering as in a messenger: round, tight, a bold name and quiet grey below. */
@Composable
private fun Chat(text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp, color: Color = Color.Unspecified, weight: FontWeight = FontWeight.Normal, lines: Int = 1, align: TextAlign? = null, figures: Boolean = false) = Text(
    text, modifier, if (color == Color.Unspecified) ink else color, fontSize = size, lineHeight = size * 1.28f, fontWeight = weight, letterSpacing = (-0.01).em, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align,
    style = TextStyle(fontFamily = Round, fontFeatureSettings = if (figures) "tnum" else null),
)

private val ink: Color @Composable get() = if (c.dark) Color(0xFFE4E6EB) else Color(0xFF080809)
private val quiet: Color @Composable get() = if (c.dark) Color(0xFFB0B3B8) else Color(0xFF65686C)
private val paper: Color @Composable get() = if (c.dark) Color(0xFF242526) else Color.White

/**
 * A look at one thing, in a card over the list. Pictures and videos can be turned like pages.
 * It grows out of the place that was touched (`from`, in pixels) and goes back into it.
 */
@Composable
fun Preview(items: List<Item>, first: Item, from: Offset, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    // 0 is away, 1 is there. One value moves everything, in the drawing layer only.
    val open = remember { Animatable(0f) }
    LaunchedEffect(Unit) { open.animateTo(1f, spring(0.8f, 340f)) }
    var closing by remember { mutableStateOf(false) }
    fun close() {
        if (closing) return
        closing = true
        scope.launch {
            open.animateTo(0f, tween(230, easing = FastOutSlowInEasing))
            onClose()
        }
    }
    BackHandler { close() }
    val pages = remember(first.id) { if (first.kind() == Kind.Picture || first.kind() == Kind.Video) items.filter { !it.folder && it.kind() == first.kind() } else listOf(first) }
    val pager = rememberPagerState(pages.indexOfFirst { it.id == first.id }.coerceAtLeast(0)) { pages.size }
    val at = pages[pager.currentPage.coerceIn(pages.indices)]
    // Only the page that has come to rest can be enlarged, and the next one begins small again.
    // Between the finger and the glide after it the pager rests for a moment too. A player that is made just then makes the glide stumble.
    var live by remember { mutableIntStateOf(pager.currentPage) }
    LaunchedEffect(pager.isScrollInProgress) {
        if (pager.isScrollInProgress) return@LaunchedEffect
        delay(90)
        live = pager.currentPage
    }
    val zoom = remember(live) { Zoom(scope) }
    BoxWithConstraints(
        Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.72f * open.value.coerceIn(0f, 1f)) }.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close the preview") { close() },
        Alignment.Center,
    ) {
        // Changes when the pages rest: a new blur in the middle of the glide would make it stumble.
        Glow(pages[live.coerceIn(pages.indices)]) { open.value }
        // The card is as tall as what it shows, and changes softly from one to the next.
        val shapes = remember { mutableStateMapOf<String, Float>() }
        val wide = minOf(maxWidth - 32.dp, 480.dp)
        val tall by animateDpAsState(if (zoom.on) maxHeight * 0.6f else (wide / (shapes[at.id] ?: 1f)).coerceIn(170.dp, maxHeight * 0.6f), spring(0.9f, Spring.StiffnessMediumLow), label = "tall")
        Column(
            Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().graphicsLayer {
                val v = open.value
                val s = 0.16f + 0.84f * v
                alpha = (v * 2.6f).coerceIn(0f, 1f)
                scaleX = s
                scaleY = s
                translationX = (from.x - maxWidth.toPx() / 2) * (1 - v)
                translationY = (from.y - maxHeight.toPx() / 2) * (1 - v)
                shadowElevation = 28.dp.toPx() * v.coerceIn(0f, 1f)
                shape = RoundedCornerShape(30.dp)
                clip = true
            }.background(paper).clickable(remember { MutableInteractionSource() }, null) {},
        ) {
            Box(Modifier.fillMaxWidth()) {
                HorizontalPager(pager, Modifier.fillMaxWidth(), beyondViewportPageCount = 1, key = { pages[it].id }) { page ->
                    val item = pages[page]
                    val z = zoom.takeIf { page == live }
                    z?.shape = shapes[item.id] ?: 0f
                    when (item.kind()) {
                        Kind.Picture -> Box(Modifier.fillMaxWidth().height(tall).background(Color(0xFF0B0B0C)).zooms(z, true), Alignment.Center) { Picture(item, z) { shapes[item.id] = it } }
                        Kind.Video -> Box(Modifier.fillMaxWidth().height(tall).background(Color.Black).zooms(z, false), Alignment.Center) {
                            if (page == live && !closing) Playing(item, true, z) { shapes[item.id] = it } else {
                                Poster(item) { shapes[item.id] = it }
                                // The same as when it plays, so that nothing appears or goes when it begins.
                                Times(0L, item.seconds * 1000L, Modifier.align(Alignment.BottomCenter)) {}
                            }
                        }
                        Kind.Sound -> if (!closing) Playing(item, false)
                        Kind.Info -> Details(item)
                    }
                }
                if (pages.size > 1) Box(Modifier.align(Alignment.TopStart).padding(12.dp).clip(CircleShape).background(Color(0x8C000000)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Chat("${pager.currentPage + 1} of ${pages.size}", size = 13.sp, color = Color.White, weight = FontWeight.Medium, figures = true)
                }
                Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(38.dp).clip(CircleShape).background(Color(0x8C000000)).clickable(role = Role.Button) { close() }.semantics { contentDescription = "Close" }, Alignment.Center) { Sign(Icons.Close, 18.dp, Color.White) }
            }
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 15.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Thumbnail(at, Modifier.size(46.dp), 23.dp, 19)
                Column(Modifier.weight(1f)) {
                    Chat(at.name, size = 17.sp, weight = FontWeight.Bold)
                    Chat(listOfNotNull(size(at.size).takeIf { at.size > 0 }, clock(at.seconds).takeIf { at.seconds > 0 }, at.note.ifEmpty { null }, dayName(at.modified).takeIf { at.modified > 0 && at.category != Category.Contacts }).joinToString(" · "), Modifier.padding(top = 1.dp), 14.sp, quiet)
                }
                Choose(at.id in Model.chosen) {
                    touch.performHapticFeedback(HapticFeedbackType.LongPress)
                    Model.toggle(at)
                }
            }
        }
    }
}

/** The black button. It gives way under the finger, and the tick jumps in. */
@Composable
private fun Choose(on: Boolean, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val held by press.collectIsPressedAsState()
    val give by animateFloatAsState(if (held) 0.92f else 1f, spring(0.45f, Spring.StiffnessMedium), label = "press")
    val tick by animateFloatAsState(if (on) 1f else 0f, spring(0.5f, Spring.StiffnessMediumLow), label = "tick")
    Row(
        Modifier.graphicsLayer { scaleX = give; scaleY = give }.clip(CircleShape).background(Color.Black).border(1.dp, if (c.dark) Color(0xFF4A4B4D) else Color.Black, CircleShape)
            .clickable(press, null, role = Role.Checkbox, onClick = onClick).semantics { selected = on }.height(44.dp).padding(horizontal = 18.dp).animateContentSize(spring(0.8f, Spring.StiffnessMedium)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tick > 0.01f) Box(Modifier.padding(end = 6.dp).graphicsLayer { scaleX = tick; scaleY = tick; rotationZ = -40 * (1 - tick) }) { Sign(Icons.Check, 17.dp, Color.White) }
        Chat(if (on) "Selected" else "Select", size = 15.sp, color = Color.White, weight = FontWeight.Bold)
    }
}

/** The thing itself, large and blurred, behind its card. */
@Composable
private fun Glow(item: Item, there: () -> Float) {
    // Older phones cannot blur quickly. They keep the plain dark ground.
    if (Build.VERSION.SDK_INT < 31) return
    val context = LocalContext.current
    val small by produceState(Library.ready(item), item.id) { value = withContext(Dispatchers.IO) { Library.picture(context, item) } }
    Crossfade(small, animationSpec = tween(420), label = "glow") { b ->
        if (b != null) Image(
            remember(b) { b.asImageBitmap() }, null,
            Modifier.fillMaxSize().graphicsLayer { alpha = 0.42f * there().coerceIn(0f, 1f); scaleX = 1.25f; scaleY = 1.25f }.blur(64.dp, BlurredEdgeTreatment.Unbounded),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun Poster(item: Item, fits: (Float) -> Boolean = { true }, onShape: (Float) -> Unit = {}) {
    val context = LocalContext.current
    val small by produceState(Library.ready(item), item.id) { if (value == null) value = withContext(Dispatchers.IO) { Library.picture(context, item) } }
    val seen = small?.takeIf { fits(it.width.toFloat() / it.height) }
    LaunchedEffect(seen) { seen?.let { onShape(it.width.toFloat() / it.height) } }
    seen?.let { Image(remember(it) { it.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
}

/** More than the card can show at first, and less than what the graphics of some phones cannot hold. */
private const val SHARP = 1800
private const val FINE = 4096

private fun alike(a: Float, b: Float) = a / b in 0.92f..1.09f

/** First what is there already, then sharp, and when it is enlarged as fine as it is. */
@Composable
private fun Picture(item: Item, zoom: Zoom?, onShape: (Float) -> Unit) {
    val context = LocalContext.current
    // How the picture really is: the beginning of the file tells it long before all of it is read. Zero when it cannot be read.
    var real by remember(item.id) { mutableStateOf<Size?>(null) }
    val sharp by produceState<Bitmap?>(null, item.id) {
        value = withContext(Dispatchers.IO) { decode(context, item, SHARP) { real = it } }
        val made = value ?: return@produceState run { if (real == null) real = Size.Zero }
        // The small picture lies the other way, so it is from before the photo was turned. Everywhere else it is wrong as well.
        val shape = made.width.toFloat() / made.height
        // The beginning of some files says it the other way round. What was read is right.
        real?.let { if (it != Size.Zero && !alike(it.width / it.height, shape)) real = Size(it.height, it.width) }
        if (Library.ready(item)?.let { alike(it.width.toFloat() / it.height, shape) } == false) withContext(Dispatchers.IO) { decode(context, item, 320) {} }?.let { Library.renew(item, it) }
    }
    val seen = remember(item.id) { Animatable(0f) }
    LaunchedEffect(sharp != null) { if (sharp != null) seen.animateTo(1f, tween(180)) }
    LaunchedEffect(real) { real?.let { if (it != Size.Zero) onShape(it.width / it.height) } }
    LaunchedEffect(sharp) { sharp?.let { onShape(it.width.toFloat() / it.height) } }
    // Only below the sharp one until that is there, and only if it is the same picture the same way up.
    val r = real
    if (r != null && seen.value < 1f) Poster(item, { r == Size.Zero || alike(it, r.width / r.height) }) { if (r == Size.Zero) onShape(it) }
    val near = zoom?.on == true && r != null && r.maxDimension > SHARP
    val fine by produceState<Bitmap?>(null, item.id, near) { if (near && value == null) value = withContext(Dispatchers.IO) { decode(context, item, FINE) {} } }
    (fine ?: sharp)?.let { b -> Image(remember(b) { b.asImageBitmap() }, item.name, Modifier.fillMaxSize().follows(zoom).graphicsLayer { alpha = seen.value }, contentScale = ContentScale.Fit) }
}

private fun decode(context: Context, item: Item, largest: Int, onSize: (Size) -> Unit): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(if (item.uri != null) ImageDecoder.createSource(context.contentResolver, item.uri) else ImageDecoder.createSource(File(item.path))) { decoder, info, _ ->
        // Never larger than the card can show: a photo of 200 megapixels would fill the memory.
        val most = maxOf(info.size.width, info.size.height)
        onSize(Size(info.size.width.toFloat(), info.size.height.toFloat()))
        if (most > largest) decoder.setTargetSize((info.size.width * largest.toLong() / most).toInt().coerceAtLeast(1), (info.size.height * largest.toLong() / most).toInt().coerceAtLeast(1))
    }
}.getOrNull()

@Composable
private fun Playing(item: Item, video: Boolean, zoom: Zoom? = null, onShape: (Float) -> Unit = {}) {
    val context = LocalContext.current
    var shape by remember { mutableFloatStateOf(0f) }
    var running by remember { mutableStateOf(false) }
    // Paused by a touch or at its end, and not only waiting for the first picture.
    var resting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    var length by remember { mutableLongStateOf(item.seconds * 1000L) }
    var at by remember { mutableLongStateOf(0L) }
    val player = remember(item.id) {
        ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true)
            // Other music stops for it, and goes on afterwards.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(if (video) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .build().apply {
                addListener(object : Player.Listener {
                    override fun onVideoSizeChanged(size: VideoSize) {
                        if (size.width > 0 && size.height > 0) {
                            shape = size.width * size.pixelWidthHeightRatio / size.height
                            onShape(shape)
                        }
                    }
                    override fun onRenderedFirstFrame() {
                        shown = true
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        running = isPlaying
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY && duration > 0) length = duration
                    }
                    override fun onEvents(player: Player, events: Player.Events) {
                        resting = !player.playWhenReady || player.playbackState == Player.STATE_ENDED
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        problem = true
                    }
                })
                setMediaItem(MediaItem.fromUri(item.source()))
                prepare()
                playWhenReady = true
            }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    LaunchedEffect(player, running) {
        while (running) {
            at = player.currentPosition
            delay(80)
        }
        at = player.currentPosition
    }
    fun press() {
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    if (problem) {
        Column(Modifier.fillMaxWidth().padding(28.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Disc(if (video) Icons[Category.Videos] else Icons[Category.Music], 72.dp)
            Chat("This phone cannot play this file. It can still be sent.", color = if (video) Color.White else quiet, align = TextAlign.Center, lines = 3)
        }
        return
    }
    if (video) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = if (running) "Pause" else "Play") { press() }, Alignment.Center) {
            // There from the start: without a surface the decoder does not begin, and only a decoder that has begun tells the shape.
            BoxWithConstraints(Modifier.fillMaxSize().follows(zoom), Alignment.Center) {
                val wide = shape > maxWidth / maxHeight
                AndroidView({ TextureView(it).also(player::setVideoTextureView) }, if (shape <= 0) Modifier.fillMaxSize() else (if (wide) Modifier.fillMaxWidth() else Modifier.fillMaxHeight()).aspectRatio(shape, !wide))
            }
            // The first picture comes before the player has its shape, stretched over everything. So all of it stays covered until both are there.
            var covered by remember { mutableStateOf(true) }
            LaunchedEffect(shown) {
                if (!shown) return@LaunchedEffect
                repeat(2) { withFrameNanos {} }
                covered = false
            }
            // The small picture is from somewhere in the middle, so it gives way softly to the beginning.
            AnimatedVisibility(covered, enter = EnterTransition.None, exit = fadeOut(tween(180))) { Box(Modifier.fillMaxSize().background(Color.Black)) { Poster(item) } }
            // Most videos begin at once. A circle that is there for a blink looks like a fault.
            var slow by remember { mutableStateOf(false) }
            LaunchedEffect(running, resting) {
                slow = false
                if (running || resting) return@LaunchedEffect
                delay(700)
                slow = true
            }
            AnimatedVisibility(!running && (resting || slow), enter = fadeIn(tween(120)), exit = fadeOut(tween(120))) { Box(Modifier.size(68.dp).clip(CircleShape).background(Color(0x99000000)), Alignment.Center) {
                if (!resting && slow) CircularProgressIndicator(Modifier.size(30.dp), Color.White, 3.dp) else Sign(Icons.Play, 34.dp, Color.White, "Play")
            } }
            Times(at, length, Modifier.align(Alignment.BottomCenter)) { player.seekTo(it); at = it }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 30.dp, bottom = 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            val turn = remember { Animatable(0f) }
            LaunchedEffect(running) { while (running) turn.animateTo(turn.value + 360f, tween(9000, easing = LinearEasing)) }
            Box(Modifier.size(206.dp).graphicsLayer { rotationZ = turn.value % 360 }.clip(CircleShape).background(Color(0xFF111112)), Alignment.Center) {
                // The grooves, and a glint that shows the turning.
                Canvas(Modifier.fillMaxSize()) {
                    for (i in 0..5) drawCircle(Color.White.copy(alpha = 0.07f), size.minDimension / 2 * (0.62f + i * 0.066f), style = Stroke(1.dp.toPx()))
                    drawArc(Color.White.copy(alpha = 0.10f), 18f, 34f, true)
                    drawArc(Color.White.copy(alpha = 0.10f), 198f, 34f, true)
                }
                Box(Modifier.size(112.dp).clip(CircleShape).background(c.soft), Alignment.Center) {
                    Sign(Icons[Category.Music], 46.dp, c.softInk)
                    Poster(item)
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Chat(clock((at / 1000).toInt()), size = 13.sp, color = quiet, figures = true)
                Seek(at, length, Modifier.weight(1f), c.green, c.soft) { player.seekTo(it); at = it }
                Chat(clock((length / 1000).toInt()), size = 13.sp, color = quiet, figures = true)
            }
            Box(Modifier.size(64.dp).clip(CircleShape).background(c.green).clickable(role = Role.Button) { press() }, Alignment.Center) { Sign(if (running) Icons.Pause else Icons.Play, 30.dp, c.onGreen, if (running) "Pause" else "Play") }
        }
    }
}

/** How far a video is, at its lower edge. */
@Composable
private fun Times(at: Long, length: Long, modifier: Modifier, onSeek: (Long) -> Unit) = Row(modifier.fillMaxWidth().background(Color(0x80000000)).padding(horizontal = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    Chat(clock((at / 1000).toInt()), size = 12.sp, color = Color.White, figures = true)
    Seek(at, length, Modifier.weight(1f), Color.White, Color(0x55FFFFFF), onSeek)
    Chat(clock((length / 1000).toInt()), size = 12.sp, color = Color.White, figures = true)
}

/** Where the playing is. Touch or drag to go elsewhere. */
@Composable
private fun Seek(at: Long, length: Long, modifier: Modifier, ink: Color, rest: Color, onSeek: (Long) -> Unit) {
    var dragged by remember { mutableFloatStateOf(-1f) }
    val part = if (dragged >= 0) dragged else if (length > 0) (at.toFloat() / length).coerceIn(0f, 1f) else 0f
    Box(
        modifier.height(44.dp).semantics { contentDescription = "Position" }
            .pointerInput(length) { detectTapGestures { onSeek((it.x / size.width * length).toLong()) } }
            .pointerInput(length) {
                detectHorizontalDragGestures(
                    onDragStart = { dragged = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        onSeek((dragged * length).toLong())
                        dragged = -1f
                    },
                    onDragCancel = { dragged = -1f },
                ) { change, _ ->
                    change.consume()
                    dragged = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            }
            .drawBehind {
                val h = 4.dp.toPx()
                val y = (size.height - h) / 2
                drawRoundRect(rest, Offset(0f, y), Size(size.width, h), CornerRadius(h))
                drawRoundRect(ink, Offset(0f, y), Size(size.width * part, h), CornerRadius(h))
                drawCircle(ink, (if (dragged >= 0) 9.dp else 6.5.dp).toPx(), Offset(size.width * part, size.height / 2))
            },
    )
}

/** For things that cannot be looked at or played. */
@Composable
private fun Details(item: Item) {
    val context = LocalContext.current
    val lines by produceState(emptyList<Pair<String, String>>(), item.id) { value = withContext(Dispatchers.IO) { runCatching { Library.details(context, item) }.getOrDefault(emptyList()) } }
    Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, top = 34.dp, bottom = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Thumbnail(item, Modifier.size(108.dp), if (item.category == Category.Contacts) 54.dp else 26.dp, 46)
        lines.forEach { (what, value) ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
                Chat(what, size = 15.sp, color = quiet)
                Chat(value, Modifier.weight(1f), 15.sp, weight = FontWeight.Medium, align = TextAlign.End, lines = 3)
            }
        }
        // What cannot be shown here, another app on the phone may show.
        if (item.category == Category.Files) Box(
            Modifier.padding(vertical = 4.dp).clip(CircleShape).background(if (c.dark) Color(0xFF3A3B3C) else Color(0xFFE4E6EB)).clickable(role = Role.Button) { openFile(context, File(item.path)) }.height(42.dp).padding(horizontal = 26.dp),
            Alignment.Center,
        ) { Chat("Open", weight = FontWeight.Bold) }
    }
}

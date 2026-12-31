package org.daddyfiles.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * What the code on the screen of a receiving phone says: who it is, and the way there. With `network` it is at the same
 * time an ordinary Wi-Fi code, so the camera app of any phone can use it to join. What is ours stands behind that, in a
 * field that others pass over. Without a network it only gives the address on the same Wi-Fi.
 */
data class Invite(val id: String, val name: String, val network: String = "", val password: String = "", val megahertz: Int = 0, val address: String = "") {
    fun text(): String {
        val own = "DF:${clean("$id,${if (network.isEmpty()) address else "$megahertz"},$name")};;"
        return if (network.isEmpty()) own else "WIFI:T:WPA;S:${clean(network)};P:${clean(password)};$own"
    }

    companion object {
        private fun clean(s: String) = s.replace(Regex("""([\\;":])"""), """\\$1""")

        /** `null` for every other code in the world. */
        fun read(text: String): Invite? {
            val fields = HashMap<String, String>()
            val now = StringBuilder()
            var key: String? = null
            var i = if (text.startsWith("WIFI:")) 5 else 0
            while (i < text.length) {
                val ch = text[i++]
                when {
                    ch == '\\' && i < text.length -> now.append(text[i++])
                    ch == ':' && key == null -> { key = now.toString(); now.clear() }
                    ch == ';' -> { key?.let { fields.putIfAbsent(it, now.toString()) }; key = null; now.clear() }
                    else -> now.append(ch)
                }
            }
            val own = fields["DF"]?.split(",", limit = 3)?.takeIf { it.size == 3 } ?: return null
            if (!Regex("[0-9a-f]{64}").matches(own[0])) return null
            val name = own[2].filter { !it.isISOControl() }.trim().take(40).ifEmpty { return null }
            val network = fields["S"].orEmpty()
            if (network.isEmpty()) return if (Regex("""\d{1,3}(\.\d{1,3}){3}(:\d{1,5})?""").matches(own[1])) Invite(own[0], name, address = own[1]) else null
            val password = fields["P"].orEmpty()
            // Only into a network that DaddyFiles made.
            if (!network.startsWith(Near.DIRECT) || password.length !in 8..63) return null
            return Invite(own[0], name, network, password, own[1].toIntOrNull()?.takeIf { it in 2400..7200 } ?: 0)
        }
    }
}

/** The sign at the top right of the pages for sending and receiving, beside the word USB and as tall as that. */
@Composable
fun ScanButton(onClick: () -> Unit) = Box(Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).size(44.dp), Alignment.Center) {
    Box(Modifier.clip(CircleShape).background(Color(0x2EFFFFFF)).size(35.dp), Alignment.Center) { Sign(Icons.Scan, 21.dp, Color.White, "Scanner") }
}

/** A code as dots, dark on white in every theme, because cameras expect it so. */
@Composable
fun Dots(text: String, wide: Dp, name: String) {
    val rows by produceState(emptyList<String>(), text) {
        value = withContext(Dispatchers.IO) { runCatching { Core.ask("qr", "text" to text).getJSONArray("rows").let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList()) }
    }
    if (rows.isEmpty()) return
    Canvas(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(16.dp).size(wide).semantics { contentDescription = name }) {
        val n = rows.size
        // Whole dots, so that no thin lines show between them.
        val dot = kotlin.math.floor(size.width / n)
        val edge = kotlin.math.floor((size.width - dot * n) / 2)
        rows.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on == '#') drawRect(Color(0xFF0B2B19), Offset(edge + x * dot, edge + y * dot), androidx.compose.ui.geometry.Size(dot, dot)) } }
    }
}

// ---- Receiving: the code of this phone ---------------------------------------

/** Nothing but the code. Whoever scans it is connected, and need not look for this phone among the others. */
@Composable
fun ShowCode(onBack: () -> Unit) = Column(Modifier.fillMaxSize().background(c.body)) {
    val app = LocalContext.current.applicationContext as Application
    DisposableEffect(Unit) {
        Reach.receive(app, true)
        onDispose { Reach.receive(app, false) }
    }
    val need = rememberNeed()
    val s = Direct.state
    TopBar("Scanner", Icons.Back, "Back", onBack)
    Page(last = true) {
        Missing(need)
        val invite = if (Model.id.isEmpty()) null else if (s is Direct.On) Invite(Model.id, Model.name, s.network, s.password, s.megahertz) else if (s is Direct.Failed && Model.addresses.isNotEmpty()) Invite(Model.id, Model.name, address = Model.addresses[0]) else null
        Column(Modifier.fillMaxWidth().padding(top = 26.dp), Arrangement.spacedBy(22.dp), Alignment.CenterHorizontally) {
            Box(Modifier.clip(RoundedCornerShape(26.dp)).background(Color.White).padding(6.dp).size(302.dp), Alignment.Center) {
                if (invite != null) Dots(invite.text(), 270.dp, "Code of this phone")
                else if (need == null && s !is Direct.Failed) Waiting()
                else Sign(Icons.NoLink, 72.dp, Color(0xFF9AA8A0))
            }
            Column(Modifier.widthIn(max = 400.dp).padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Strong(Model.name, size = 21.sp, align = TextAlign.Center)
                Say(
                    if (invite == null && s is Direct.Failed) s.why else if (invite != null && invite.network.isEmpty()) "Works on the same Wi-Fi. On the other phone press Send, then the scanner at the top." else "On the other phone press Send, then the scanner at the top, and point it at this code.",
                    color = c.dim, align = TextAlign.Center,
                )
            }
        }
    }
}

// ---- Sending: the camera -------------------------------------------------------

/** Looks for the code of a receiving phone and sends the chosen files there at once. */
@Composable
fun Scan(onBack: () -> Unit, onSent: () -> Unit) {
    val context = LocalContext.current
    val touch = LocalHapticFeedback.current
    var may by remember { mutableStateOf(granted(context, Manifest.permission.CAMERA)) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        may = it
        refused = !it
    }
    LaunchedEffect(Unit) {
        // When the page has arrived, not while it is still moving.
        delay(260)
        if (!may) ask.launch(Manifest.permission.CAMERA)
    }
    var awake by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        awake = true
        may = granted(context, Manifest.permission.CAMERA)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { awake = false }

    var got by remember { mutableStateOf<Invite?>(null) }
    var strange by remember { mutableStateOf(0) }
    val step = Reach.step
    fun take(text: String) {
        if (got != null) return
        val invite = Invite.read(text)
        if (invite == null || invite.id == Model.id) {
            strange++
            return
        }
        got = invite
        touch.performHapticFeedback(HapticFeedbackType.LongPress)
        Model.sendScanned(invite, onSent)
    }
    // When it came to nothing, the camera looks again.
    LaunchedEffect(got, step) {
        if (got != null && step == null) {
            delay(7000)
            got = null
        }
    }
    LaunchedEffect(strange) {
        delay(2500)
        strange = 0
    }
    DisposableEffect(Unit) { onDispose { if (Reach.step is Reach.Failed) Reach.cancel() } }
    BackHandler(step is Reach.Going) {
        Reach.cancel()
        got = null
    }

    Column(Modifier.fillMaxSize().background(c.body)) {
        TopBar("Scanner", Icons.Back, "Back", { if (step is Reach.Going) Reach.cancel(); onBack() })
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(if (may) Color.Black else c.body), Alignment.Center) {
            if (!may) Column(Modifier.padding(28.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                Disc(Icons.Scan, 84.dp)
                Strong("Allow the camera", size = 21.sp, align = TextAlign.Center)
                Say("It only looks for the code on the other phone. Nothing is recorded.", color = c.dim, align = TextAlign.Center)
                Pill(if (refused) "Open settings" else "Allow", Modifier.padding(top = 10.dp).widthIn(min = 180.dp), true) {
                    if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) else ask.launch(Manifest.permission.CAMERA)
                }
            } else {
                if (awake) Camera(got == null, ::take)
                Frame(got != null)
                Column(Modifier.align(Alignment.BottomCenter).padding(24.dp).clip(RoundedCornerShape(16.dp)).background(Color(0x99000000)).padding(18.dp, 11.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Say(if (got != null) "Found ${got!!.name}" else if (strange > 0) "This is not a code of DaddyFiles" else "On the other phone press Receive, then the scanner at the top", color = Color.White, align = TextAlign.Center)
                }
            }
        }
        Steps()
        if (step != null) BottomBar {
            Pill(if (step is Reach.Going) "Cancel" else "Scan again", Modifier.weight(1f), step is Reach.Failed, tall = 54.dp) {
                Reach.cancel()
                got = null
            }
        }
    }
}

/** Where to hold the code. The world around it is a little darker. */
@Composable
private fun Frame(found: Boolean) {
    val run by rememberInfiniteTransition(label = "scan").animateFloat(0f, 1f, infiniteRepeatable(tween(1900), RepeatMode.Reverse), label = "line")
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(size.width * 0.72f, size.height * 0.66f)
        val r = Rect(Offset((size.width - side) / 2, (size.height - side) / 2 - 18.dp.toPx()), androidx.compose.ui.geometry.Size(side, side))
        val round = CornerRadius(26.dp.toPx())
        drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, size)); addRoundRect(RoundRect(r, round)) }, Color(0x8C000000))
        val ink = if (found) Color(0xFF5CCB8A) else Color.White
        // Only the four corners of the frame.
        val whole = Path().apply { addRoundRect(RoundRect(r, round)) }
        val arm = 46.dp.toPx()
        val w = 4.dp.toPx()
        for (x in 0..1) for (y in 0..1) {
            val (a, b) = (if (x == 0) r.left - w else r.right - arm) to (if (y == 0) r.top - w else r.bottom - arm)
            clipRect(a, b, a + arm + w, b + arm + w) { drawPath(whole, ink, style = Stroke(w)) }
        }
        if (!found) {
            val y = r.top + 18.dp.toPx() + (r.height - 36.dp.toPx()) * run
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xFF5CCB8A), Color.Transparent), r.left, r.right), Offset(r.left + 12.dp.toPx(), y), androidx.compose.ui.geometry.Size(side - 24.dp.toPx(), 2.5.dp.toPx()))
        }
    }
}

@Composable
private fun Camera(looking: Boolean, onText: (String) -> Unit) {
    val context = LocalContext.current
    val tell by rememberUpdatedState(onText)
    val eye = remember { Eye(context) { tell(it) } }
    LaunchedEffect(looking) { if (looking) eye.look() else eye.rest() }
    DisposableEffect(Unit) { onDispose { eye.end() } }
    AndroidView({ TextureView(it).also(eye::on) }, Modifier.fillMaxSize())
}

/** The camera at the back. Each picture goes to the Rust side, which finds the code in it, and is gone after that. */
@SuppressLint("MissingPermission") // The page asks for it before this is made.
private class Eye(private val context: Context, private val onText: (String) -> Unit) {
    private val thread = HandlerThread("camera").apply { start() }
    private val hand = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var view: TextureView? = null
    private var size = Size(1280, 720)

    // Only on the thread of the camera.
    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null
    private var opening = false
    @Volatile private var wanted = false
    @Volatile private var ended = false

    fun on(v: TextureView) {
        view = v
        v.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                fit()
                hand.post(::open)
            }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = fit()
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
        }
    }

    fun look() {
        wanted = true
        hand.post(::open)
    }

    /** The last picture stays on the screen. */
    fun rest() {
        wanted = false
        hand.post(::close)
    }

    fun end() {
        ended = true
        wanted = false
        hand.post {
            close()
            thread.quitSafely()
        }
    }

    private fun close() {
        runCatching { camera?.close() }
        camera = null
        runCatching { reader?.close() }
        reader = null
    }

    private fun open() {
        if (!wanted || ended || opening || camera != null) return
        val texture = view?.surfaceTexture ?: return
        val manager = context.getSystemService(CameraManager::class.java)
        runCatching {
            val id = manager.cameraIdList.let { all -> all.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: all.first() }
            val about = manager.getCameraCharacteristics(id)
            val sizes = about.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.let { m -> m.getOutputSizes(ImageFormat.YUV_420_888).toSet() intersect m.getOutputSizes(SurfaceTexture::class.java).toSet() }
            // Enough for a code at arm's length, and small enough to look at many pictures a second.
            size = sizes.minByOrNull { abs(it.width * it.height - 1280 * 720) } ?: size
            texture.setDefaultBufferSize(size.width, size.height)
            main.post(::fit)
            opening = true
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    opening = false
                    if (!wanted || ended) return c.close()
                    camera = c
                    runCatching { begin(c, Surface(texture), about) }.onFailure { failed(it) }
                }
                override fun onDisconnected(c: CameraDevice) {
                    opening = false
                    close()
                }
                override fun onError(c: CameraDevice, error: Int) {
                    opening = false
                    close()
                    failed(IllegalStateException("camera error $error"))
                }
            }, hand)
        }.onFailure {
            opening = false
            failed(it)
        }
    }

    private fun failed(why: Throwable) {
        Log.w("DaddyFiles", "camera: $why")
        if (!ended) main.post { Model.note = "The camera cannot be used now. Another app may have it." }
    }

    private fun begin(c: CameraDevice, screen: Surface, about: CameraCharacteristics) {
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
        reader = r
        r.setOnImageAvailableListener({ from ->
            // Whatever came while the last one was looked at is passed over.
            val picture = runCatching { from.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val text = picture.use { p -> if (wanted) p.planes[0].let { Core.scan(it.buffer, p.width, p.height, it.rowStride) } else null }
            if (text != null) main.post { if (wanted) onText(text) }
        }, hand)
        val outputs = listOf(screen, r.surface)
        c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs.map(::OutputConfiguration), { hand.post(it) }, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (camera != c) return
                runCatching {
                    val request = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    outputs.forEach(request::addTarget)
                    val sharp = about.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    if (sharp?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    s.setRepeatingRequest(request.build(), null, hand)
                }.onFailure(::failed)
            }
            override fun onConfigureFailed(s: CameraCaptureSession) = failed(IllegalStateException("not configured"))
        }))
    }

    /** Fills the page without stretching. The camera lies on its side in every phone. */
    private fun fit() {
        val v = view ?: return
        val (w, h) = v.width.toFloat() to v.height.toFloat()
        if (w <= 0 || h <= 0) return
        val turn = v.display?.rotation ?: Surface.ROTATION_0
        val (wide, tall) = size.height.toFloat() to size.width.toFloat()
        val m = Matrix()
        if (turn == Surface.ROTATION_90 || turn == Surface.ROTATION_270) {
            val place = RectF(0f, 0f, wide, tall).apply { offset(w / 2 - centerX(), h / 2 - centerY()) }
            m.setRectToRect(RectF(0f, 0f, w, h), place, Matrix.ScaleToFit.FILL)
            val s = maxOf(h / wide, w / tall)
            m.postScale(s, s, w / 2, h / 2)
            m.postRotate(90f * (turn - 2), w / 2, h / 2)
        } else {
            val s = maxOf(w / wide, h / tall)
            m.setScale(wide * s / w, tall * s / h, w / 2, h / 2)
            if (turn == Surface.ROTATION_180) m.postRotate(180f, w / 2, h / 2)
        }
        v.setTransform(m)
    }
}

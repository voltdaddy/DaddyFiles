package org.daddyfiles.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Brings a newer version of this app from GitHub, when the user asks for it. The core decides what is genuine. */
object Update {
    sealed interface State
    data object Idle : State
    data object Looking : State
    data object Newest : State
    data class Found(val version: String, val notes: List<String>, val size: Long, val name: String, val sha256: String) : State
    /** Android wants a yes in its settings, once, before an app may bring its own update. */
    data object Asking : State
    data class Coming(val part: Float) : State
    /** Android does the rest, and may ask the user. */
    data object Installing : State
    data class Failed(val why: String) : State

    var state by mutableStateOf<State>(Idle)

    private val scope = MainScope()
    private var found: Found? = null

    fun look() {
        if (state is Looking || state is Coming || state is Installing) return
        state = Looking
        scope.launch {
            state = try {
                val u = withContext(Dispatchers.IO) { Core.ask("update", "text" to text("update.json"), "signature" to text("update.sig"), "have" to BuildConfig.VERSION_NAME) }.optJSONObject("update")
                found = u?.let(::read)
                found ?: Newest
            } catch (e: Exception) {
                Failed(reason(e))
            }
        }
    }

    fun read(u: JSONObject): Found {
        val file = u.getJSONObject("android")
        return Found(u.getString("version"), u.getJSONArray("notes").let { n -> List(n.length()) { n.getString(it) } }, file.getLong("size"), file.getString("name"), file.getString("sha256"))
    }

    fun take(app: Application) {
        val u = found ?: return
        if (state is Coming || state is Installing) return
        if (Model.active.isNotEmpty()) {
            Model.note = "Files are on their way. Update when they are over."
            return
        }
        // Asked for before anything is fetched: Android gives up an update whose question it could not ask.
        if (!app.packageManager.canRequestPackageInstalls()) {
            state = Asking
            val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(page) }.onFailure { state = Failed("Allow DaddyFiles to install apps in the settings of this phone, then try again.") }
            return
        }
        state = Coming(0f)
        scope.launch {
            val file = File(app.cacheDir, "update.apk")
            try {
                withContext(Dispatchers.IO) { fetch(u, file) }
                state = Installing
                withContext(Dispatchers.IO) { install(app, file) }
            } catch (e: Exception) {
                state = Failed(reason(e))
            } finally {
                file.delete()
            }
        }
    }

    /** The app is in front again. With the yes it goes on by itself, without one it can be tried again. */
    fun back(app: Application) {
        if (state !is Asking) return
        state = found ?: Idle
        if (app.packageManager.canRequestPackageInstalls()) take(app)
    }

    /** The user said no to Android. */
    fun refused() {
        state = found ?: Idle
    }

    private fun reason(e: Exception) = when (e) {
        is CoreError -> e.message.orEmpty()
        is FileNotFoundException -> "There is no release on GitHub yet."
        is IOException -> "GitHub cannot be reached. Is this phone on the internet?"
        else -> e.message ?: "The update did not work."
    }

    private fun open(name: String) = (URL("${BuildConfig.UPDATES}/$name").openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        useCaches = false
    }

    private fun text(name: String): String {
        val c = open(name)
        try {
            return c.inputStream.use { it.readNBytes(64 * 1024) }.toString(Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    /** Only a file that is exactly what the signed list says. Android itself then refuses one that has another key. */
    private fun fetch(u: Found, to: File) {
        val c = open(u.name)
        val hash = MessageDigest.getInstance("SHA-256")
        var done = 0L
        try {
            c.inputStream.use { from ->
                to.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val n = from.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > u.size) throw CoreError("The file is not the right one, so it is not installed.")
                        hash.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        val part = done.toFloat() / u.size
                        if (part - ((state as? Coming)?.part ?: 0f) > 0.01f) state = Coming(part)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (done != u.size || !hex(hash.digest()).equals(u.sha256, true)) throw CoreError("The file did not arrive whole, so it is not installed. Try again.")
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun install(app: Application, file: File) {
        val installer = app.packageManager.packageInstaller
        val how = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            // The first time Android asks. Once this app was installed by itself, it need not ask again.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(how)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            s.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags).intentSender)
        }
    }
}

/** Hears from Android how the installing goes, and afterwards that this app is the new one. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) return ready(context)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                runCatching { context.startActivity(ask!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { Update.state = Update.Failed("Android does not show its question for installing. Try again.") }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            PackageInstaller.STATUS_FAILURE_ABORTED -> Update.refused()
            else -> Update.state = Update.Failed(
                when (status) {
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "There is not enough space on this phone."
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This phone does not take the update. Uninstall DaddyFiles once, then install the new one from GitHub."
                    else -> "Android did not install it: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "no reason given"}"
                },
            )
        }
    }

    /** Android ends an app that it replaces, and lets it not open itself again. */
    private fun ready(context: Context) {
        val m = context.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            m.notify(77, android.app.Notification.Builder(context, "updates").setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("DaddyFiles ${BuildConfig.VERSION_NAME} is installed").setContentText("Touch to open it.").setContentIntent(open).setAutoCancel(true).build())
        }
    }
}

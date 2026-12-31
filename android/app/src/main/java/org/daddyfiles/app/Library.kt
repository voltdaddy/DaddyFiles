package org.daddyfiles.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.ContactsContract
import android.provider.MediaStore
import android.system.Os
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.graphics.drawable.toBitmap
import java.io.File

fun Category.permissions(): List<String> = when (this) {
    Category.Apps, Category.Files -> emptyList()
    Category.Contacts -> listOf(Manifest.permission.READ_CONTACTS)
    else -> if (Build.VERSION.SDK_INT < 33) listOf(Manifest.permission.READ_EXTERNAL_STORAGE) else when (this) {
        Category.Photos -> listOf(Manifest.permission.READ_MEDIA_IMAGES)
        Category.Videos -> listOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> listOf(Manifest.permission.READ_MEDIA_AUDIO)
    }
}

/** Whether the things of this kind may be shown. */
fun Category.allowed(context: Context): Boolean = when (this) {
    Category.Apps -> true
    Category.Files -> if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    Category.Contacts -> granted(context, Manifest.permission.READ_CONTACTS)
    // With access to all files the lists are complete as well.
    else -> (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) || permissions().all { granted(context, it) }
}

fun granted(context: Context, permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

/** Something that can be chosen. */
data class Item(
    val id: String, val category: Category, val name: String, val size: Long, val modified: Long, val seconds: Int = 0,
    val path: String = "", val uri: Uri? = null, val folder: Boolean = false, val note: String = "", val parts: List<String> = emptyList(),
    /** Only for what a search has found: the folder that it lies in. */
    val place: String = "",
)

object Library {
    val root: File = Environment.getExternalStorageDirectory()

    fun load(context: Context, category: Category, folder: File): List<Item> = when (category) {
        Category.Apps -> apps(context, false)
        Category.Photos -> media(context, category, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), false)
        Category.Videos -> media(context, category, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
        Category.Music -> media(context, category, MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
        Category.Files -> files(folder)
        Category.Contacts -> contacts(context)
    }

    @Suppress("DEPRECATION") // The path is what the Rust side reads. It is allowed for media, also without access to all files.
    private fun media(context: Context, category: Category, from: Uri, timed: Boolean): List<Item> {
        val columns = listOfNotNull(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DURATION.takeIf { timed })
        val out = ArrayList<Item>()
        context.contentResolver.query(from, columns.toTypedArray(), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(4) ?: continue
                val id = c.getLong(0)
                out += Item("$category$id", category, c.getString(1) ?: File(path).name, c.getLong(2), c.getLong(3) * 1000, if (timed) (c.getLong(5) / 1000).toInt() else 0, path, ContentUris.withAppendedId(from, id))
            }
        }
        return out
    }

    private fun ApplicationInfo.system() = flags and ApplicationInfo.FLAG_SYSTEM != 0

    /** Quick, because no names are read. */
    fun countSystemApps(context: Context): Int = context.packageManager.getInstalledApplications(0).count { it.system() }

    /** Those that the user installed, or those that came with the phone. */
    fun apps(context: Context, system: Boolean): List<Item> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0).filter { it.system() == system }.map { a ->
            val name = a.loadLabel(pm).toString()
            // Newer apps come in several parts. All of them are needed to install it again.
            val parts = listOf(a.publicSourceDir) + a.splitPublicSourceDirs.orEmpty()
            val updated = runCatching { pm.getPackageInfo(a.packageName, 0).lastUpdateTime }.getOrDefault(0)
            Item("app" + a.packageName, Category.Apps, name, parts.sumOf { File(it).length() }, updated, path = a.packageName, parts = parts, note = if (parts.size > 1) "${parts.size} parts" else "")
        }
    }

    private fun files(folder: File): List<Item> = folder.listFiles().orEmpty().filter { !it.name.startsWith(".") }.map { f ->
        val inside = if (f.isDirectory) f.list()?.count { !it.startsWith(".") } ?: 0 else 0
        Item("file" + f.path, Category.Files, f.name, if (f.isDirectory) 0 else f.length(), f.lastModified(), path = f.path, folder = f.isDirectory, note = if (f.isDirectory) plural(inside, "item") else "")
    }

    /** Reads the names of all files, so that a search answers at once. New files since the last time are found after this. */
    fun lookThrough() {
        Core.ask("search_look", "folder" to root.path)
    }

    /** What fits these words anywhere on the phone, the best first, and how many there are in all. */
    fun search(words: String): Pair<List<Item>, Int> {
        val got = Core.ask("search", "folder" to root.path, "words" to words, "most" to 1000)
        return got.getJSONArray("hits").objects().map { h ->
            val (path, folder) = h.getString("path") to h.getBoolean("folder")
            val around = File(path).parentFile?.toRelativeString(root).orEmpty().split('/').filter { it.isNotEmpty() }
            Item("file$path", Category.Files, h.getString("name"), h.getLong("size"), h.getLong("modified"), path = path, folder = folder, note = if (folder) plural(h.getInt("inside"), "item") else "", place = if (around.isEmpty()) "Phone" else around.takeLast(2).joinToString("/"))
        } to got.getInt("count")
    }

    /**
     * What arrived in a folder. A received file keeps the date it had on the other device, so the time of its arrival
     * is taken from when it got its name here.
     */
    fun received(folder: File, word: String): List<Item> = found(folder, word.trim()).map { f ->
        val arrived = runCatching { Os.stat(f.path).st_ctime * 1000 }.getOrDefault(f.lastModified())
        val inside = if (f.isDirectory) f.list()?.count { !it.startsWith(".") } ?: 0 else 0
        Item("got" + f.path, if (f.isDirectory) Category.Files else categoryOf(f.name), f.name, if (f.isDirectory) 0 else f.length(), arrived, path = f.path, folder = f.isDirectory, note = if (f.isDirectory) plural(inside, "item") else "")
    }

    /** What is in a folder, or with a word whatever has it in its name, also further inside. */
    private fun found(folder: File, word: String): List<File> =
        if (word.isEmpty()) folder.listFiles().orEmpty().filter { !it.name.startsWith(".") }
        else folder.walkTopDown().onEnter { it == folder || !it.name.startsWith(".") }.filter { it != folder && !it.name.startsWith(".") && it.name.contains(word, true) }.take(3000).toList()

    private fun contacts(context: Context): List<Item> {
        val c = ContactsContract.Contacts._ID
        val out = ArrayList<Item>()
        val columns = arrayOf(c, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.LOOKUP_KEY, ContactsContract.Contacts.HAS_PHONE_NUMBER, ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP)
        context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, columns, null, null, null)?.use { q ->
            while (q.moveToNext()) {
                val name = q.getString(1) ?: continue
                out += Item("contact" + q.getLong(0), Category.Contacts, name, 0, q.getLong(4), uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, q.getString(2)), note = if (q.getInt(3) > 0) "Has a phone number" else "No phone number")
            }
        }
        return out
    }

    /** All chosen contacts in one file that every phone can read. */
    fun cards(context: Context, contacts: List<Item>): File {
        val folder = File(context.filesDir, "outbox/${System.currentTimeMillis()}").apply { mkdirs() }
        val file = File(folder, if (contacts.size == 1) contacts[0].name.map { if (it in "/\\:*?\"<>|") '_' else it }.joinToString("") + ".vcf" else "${contacts.size} contacts.vcf")
        file.outputStream().use { out ->
            for (c in contacts) context.contentResolver.openInputStream(c.uri!!)?.use { it.copyTo(out) } ?: throw CoreError("${c.name} cannot be read")
        }
        return file
    }

    /** What there is to say about something that cannot be shown. */
    fun details(context: Context, item: Item): List<Pair<String, String>> = when (item.category) {
        Category.Apps -> {
            val p = context.packageManager.getPackageInfo(item.path, 0)
            listOf("Version" to (p.versionName ?: "Unknown"), "Package" to item.path, "Size" to size(item.size) + if (item.parts.size > 1) ", ${item.parts.size} parts" else "", "Updated" to dayName(p.lastUpdateTime))
        }
        Category.Contacts -> context.contentResolver.openInputStream(item.uri!!)?.bufferedReader()?.use { it.readLines() }.orEmpty().mapNotNull { line ->
            val value = line.substringAfter(':', "").trim()
            if (value.isEmpty()) null else if (line.startsWith("TEL")) "Phone" to value else if (line.startsWith("EMAIL")) "Email" to value else null
        }.distinct()
        else -> listOf("Folder" to (File(item.path).parentFile?.toRelativeString(root)?.ifEmpty { "Phone" } ?: ""), "Size" to size(item.size), "Changed" to dayName(item.modified))
    }

    fun tidyOutbox(context: Context) {
        val old = System.currentTimeMillis() - 14L * 24 * 3600 * 1000
        File(context.filesDir, "outbox").listFiles().orEmpty().filter { (it.name.toLongOrNull() ?: 0) < old }.forEach { it.deleteRecursively() }
    }

    // ---- Pictures ------------------------------------------------------

    private val pictures = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun ready(item: Item): Bitmap? = pictures.get(item.id)

    /** Those whose small picture was made anew. */
    val renewed = mutableStateMapOf<String, Int>()

    /** Android keeps small pictures, now and then also of how a photo lay before it was turned. */
    fun renew(item: Item, small: Bitmap) {
        pictures.put(item.id, small)
        renewed[item.id] = (renewed[item.id] ?: 0) + 1
    }

    fun picture(context: Context, item: Item): Bitmap? = ready(item) ?: runCatching {
        when (item.category) {
            // An app that is only a file yet has its picture inside.
            Category.Apps -> (if (!item.path.startsWith("/")) context.packageManager.getApplicationIcon(item.path) else context.packageManager.getPackageArchiveInfo(item.path, 0)?.applicationInfo?.let { a ->
                a.sourceDir = item.path
                a.publicSourceDir = item.path
                a.loadIcon(context.packageManager)
            })?.toBitmap(144, 144)
            Category.Photos, Category.Videos, Category.Music -> if (item.uri == null) File(item.path).let { f ->
                if (item.category == Category.Photos) ThumbnailUtils.createImageThumbnail(f, Size(320, 320), null) else if (item.category == Category.Videos) ThumbnailUtils.createVideoThumbnail(f, Size(320, 320), null) else ThumbnailUtils.createAudioThumbnail(f, Size(320, 320), null)
            } else context.contentResolver.loadThumbnail(item.uri!!, Size(320, 320), null)
            else -> null
        }
    }.getOrNull()?.also { pictures.put(item.id, it) }
}


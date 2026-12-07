package com.photos.shatheitguy.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.photos.shatheitguy.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val LocalStore = staticCompositionLocalOf<PhotosStore> { error("No store") }
val LocalNav = staticCompositionLocalOf<Nav> { error("No nav") }
val LocalActions = staticCompositionLocalOf<MediaActions> { error("No actions") }

sealed interface Route {
    data class Album(val ref: AlbumRef) : Route
    data class Viewer(val ref: AlbumRef, val startId: Long) : Route
    data class Story(val memory: Memory) : Route
    data class Editor(val media: Media) : Route
    data class Player(val items: List<Media>, val start: Int) : Route
    data object AllAlbums : Route
    data class Settings(val about: Boolean = false) : Route
}

class NavEntry(val id: Int, val route: Route, val instant: Boolean = false) {
    var closing by mutableStateOf(false)
}

class Nav(private val scope: CoroutineScope) {
    val stack = mutableStateListOf<NavEntry>()
    private var nextId = 0
    val canPop: Boolean get() = stack.any { !it.closing }

    /** [instant] shows the screen straight away, without the opening animation. */
    fun push(route: Route, instant: Boolean = false) {
        stack.add(NavEntry(nextId++, route, instant))
    }

    fun pop() {
        val e = stack.lastOrNull { !it.closing } ?: return
        e.closing = true
        scope.launch {
            delay(240)
            stack.remove(e)
        }
    }
}

class MediaActions(
    private val ctx: Context,
    private val store: PhotosStore,
    private val launchSender: (IntentSender) -> Unit,
    private val launchUnlock: (Intent) -> Unit,
) {
    var onUnlocked: (() -> Unit)? = null
    var unlocked = false

    /** Runs when Android's permission prompt (write / move) comes back approved. */
    var afterSender: (() -> Unit)? = null
    private val io = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    private fun say(msg: String) = android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()

    private fun count(items: List<Media>) = when {
        items.size == 1 -> if (items[0].isVideo) "1 video" else "1 photo"
        items.all { it.isVideo } -> "${items.size} videos"
        items.none { it.isVideo } -> "${items.size} photos"
        else -> "${items.size} items"
    }

    /** Starts a job as a Live Update (a chip in the status bar). */
    private fun live(chip: String, full: String): Boolean { LiveUpdate.working(ctx, chip, full); return true }

    /** Ends a job: clears the Live Update and says how it went. */
    @Suppress("UNUSED_PARAMETER")
    private fun finish(job: Boolean, ok: Boolean, short: String, full: String, failed: String) {
        LiveUpdate.done(ctx)
        say(if (ok) full else failed)
    }

    fun duplicate(items: List<Media>) {
        if (items.isEmpty()) return
        val job = live("Duplicating", "Duplicating ${count(items)}")
        io.launch {
            val n = items.groupBy { it.relPath }.entries.sumOf { (rel, list) -> store.copyTo(list, rel.ifBlank { "Pictures/" }) }
            store.requestReload()
            finish(job, n > 0, "Duplicated", "Duplicated ${count(items)}", "Couldn't duplicate")
        }
    }

    fun copyTo(items: List<Media>, relPath: String, album: String) {
        if (items.isEmpty()) return
        val job = live("Copying", "Copying ${count(items)} to $album")
        io.launch {
            val n = store.copyTo(items, relPath)
            store.requestReload()
            finish(job, n > 0, "Copied", "Copied to $album", "Couldn't copy")
        }
    }

    fun moveTo(items: List<Media>, relPath: String, album: String) {
        if (items.isEmpty()) return
        val go = {
            val job = live("Moving", "Moving ${count(items)} to $album")
            io.launch {
                val n = store.moveNow(items, relPath)
                store.requestReload()
                finish(job, n > 0, "Moved", "Moved to $album", "Couldn't move")
            }
            Unit
        }
        val sender = runCatching { store.writeRequest(items) }.getOrNull()
        if (sender == null) { go(); return }
        perform {
            afterSender = go
            launchSender(sender)
        }
    }

    /** An iOS-style confirmation card waiting for an answer. */
    class Confirm(val message: String, val button: String, val destructive: Boolean, val run: () -> Unit)
    var confirm by mutableStateOf<Confirm?>(null)

    /** Shown once: offers media management so Android stops asking "Allow" on every delete. */
    var askAccess by mutableStateOf<(() -> Unit)?>(null)
    private var waitingForAccess: (() -> Unit)? = null
    private var askedThisSession = false

    fun canManageMedia(): Boolean = Build.VERSION.SDK_INT >= 31 && android.provider.MediaStore.canManageMedia(ctx)

    fun openMediaAccess() {
        if (Build.VERSION.SDK_INT < 31) return
        runCatching {
            ctx.startActivity(
                Intent(android.provider.Settings.ACTION_REQUEST_MANAGE_MEDIA, android.net.Uri.fromParts("package", ctx.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** Runs a delete or recover; the first time, offers media management so there's no extra Android prompt. */
    private fun perform(run: () -> Unit) {
        if (Build.VERSION.SDK_INT < 31 || canManageMedia() || askedThisSession) return run()
        askedThisSession = true
        askAccess = run
    }

    fun accessTurnOn() {
        waitingForAccess = askAccess
        askAccess = null
        openMediaAccess()
    }

    fun accessNotNow() {
        val r = askAccess
        askAccess = null
        r?.invoke()
    }

    /** Back from Settings: finish the delete that was waiting. */
    fun resumed() {
        val r = waitingForAccess ?: return
        waitingForAccess = null
        r()
    }

    private fun noun(items: List<Media>): String = when {
        items.size > 1 -> "${items.size} Items"
        items[0].isVideo -> "Video"
        else -> "Photo"
    }

    /** Photos are shared without location and camera details unless that's turned off in Settings. */
    fun share(items: List<Media>) {
        if (items.isEmpty()) return
        val clean = AppPrefs.get(ctx).flag(PrefKeys.CleanShare, true)
        if (!clean || items.none { canClean(it) }) return shareUris(items, items.map { it.uri })
        io.launch {
            val uris = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val dir = java.io.File(ctx.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
                items.mapIndexed { i, m ->
                    if (!canClean(m)) return@mapIndexed m.uri
                    runCatching {
                        val out = ImageTools.clean(ctx, m.uri, m.mime, m.name.substringAfterLast('.', "").lowercase())
                        val base = m.name.substringBeforeLast('.').ifBlank { "Photo" }
                        val f = java.io.File(java.io.File(dir, i.toString()).apply { mkdirs() }, "$base.${out.format.ext}")
                        f.writeBytes(out.bytes)
                        androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".updates", f)
                    }.getOrDefault(m.uri)
                }
            }
            shareUris(items, uris)
        }
    }

    fun canClean(m: Media) = !m.isVideo && ImageTools.supports(m.mime, m.name.substringAfterLast('.', "").lowercase())

    private fun shareUris(items: List<Media>, uris: List<android.net.Uri>) {
        val intent = if (items.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = if (uris[0] != items[0].uri) "image/*" else items[0].mime.ifBlank { if (items[0].isVideo) "video/*" else "image/*" }
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = when {
                    items.all { it.isVideo } -> "video/*"
                    items.none { it.isVideo } -> "image/*"
                    else -> "*/*"
                }
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            ctx.startActivity(Intent.createChooser(intent, null))
        } catch (_: Exception) {
        }
    }

    /** Removes metadata from the photo itself. HEIC can't be rewritten as HEIC, so a clean JPG copy is saved instead. */
    fun removeMetadata(m: Media, then: () -> Unit = {}) {
        val ext = m.name.substringAfterLast('.', "").lowercase()
        val inPlace = ImageTools.formatOf(m.mime, ext) != null
        val go = {
            io.launch {
                val out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { ImageTools.clean(ctx, m.uri, m.mime, ext) }.getOrNull()
                }
                val ok = when {
                    out == null -> false
                    inPlace -> store.overwrite(m, out.bytes)
                    else -> store.saveImageNear(m, out.bytes, m.name.substringBeforeLast('.') + "." + out.format.ext, out.format.mime) >= 0
                }
                store.requestReload()
                say(if (!ok) "Couldn't remove the metadata" else if (inPlace) "Metadata removed" else "Saved a copy without metadata")
                if (ok) then()
            }
            Unit
        }
        if (!inPlace) { go(); return }
        val sender = runCatching { store.writeRequest(listOf(m)) }.getOrNull()
        if (sender == null) { go(); return }
        perform {
            afterSender = go
            launchSender(sender)
        }
    }

    /** Compress, resize or convert: saves a new picture next to the original. */
    fun exportImage(m: Media, format: ImageTools.Format, quality: Int, longEdge: Int?, suffix: String) {
        val job = live("Saving", "Saving ${m.name.substringBeforeLast('.')}")
        io.launch {
            say("Saving…")
            val out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { ImageTools.export(ctx, m.uri, format, quality, longEdge) }.getOrNull()
            }
            val base = m.name.substringBeforeLast('.').ifBlank { "IMG" }
            val name = if (suffix.isEmpty()) "$base.${format.ext}" else "$base ($suffix).${format.ext}"
            val size = if (out == null) -1L else store.saveImageNear(m, out.bytes, name, format.mime)
            store.requestReload()
            finish(job, size >= 0, "Saved", "Saved · ${Fmt.size(m.size)} → ${Fmt.size(size)}", "Couldn't save the image")
        }
    }

    fun trash(items: List<Media>, then: () -> Unit = {}) {
        if (items.isEmpty()) return
        val msg = if (items.size == 1) "This ${noun(items).lowercase()} will be deleted from the library. It will be in Recently Deleted for 30 days."
        else "These items will be deleted from the library. They will be in Recently Deleted for 30 days."
        confirm = Confirm(msg, "Delete ${noun(items)}", true) { then(); perform { trashNow(items) } }
    }

    /** Keeps the first photo of each set and moves the other copies to Recently Deleted. */
    fun merge(groups: List<List<Media>>) {
        val extra = groups.flatMap { it.drop(1) }
        if (extra.isEmpty()) return
        val copies = if (extra.size == 1) "1 copy" else "${extra.size} copies"
        val msg = if (groups.size == 1) "One photo will be kept and the other $copies will be moved to Recently Deleted."
        else "One photo from each of the ${groups.size} sets will be kept and the other $copies will be moved to Recently Deleted."
        confirm = Confirm(msg, if (extra.size == 1) "Delete 1 Copy" else "Delete ${extra.size} Copies", true) { perform { trashNow(extra) } }
    }

    private fun trashNow(items: List<Media>) {
        try {
            val sender = if (Build.VERSION.SDK_INT >= 30) store.trashRequest(items, true) else store.deleteRequest(items)
            if (sender != null) launchSender(sender) else store.requestReload()
        } catch (_: Exception) {
        }
    }

    fun restore(items: List<Media>, then: () -> Unit = {}) {
        if (items.isEmpty()) return
        if (items.size == 1) { then(); perform { restoreNow(items) }; return }
        confirm = Confirm("These items will be recovered to your library.", "Recover ${noun(items)}", false) { then(); perform { restoreNow(items) } }
    }

    private fun restoreNow(items: List<Media>) {
        try {
            store.trashRequest(items, false)?.let(launchSender)
        } catch (_: Exception) {
        }
    }

    fun deleteForever(items: List<Media>, then: () -> Unit = {}) {
        if (items.isEmpty()) return
        val msg = if (items.size == 1) "This ${noun(items).lowercase()} will be deleted. This action can't be undone."
        else "These ${items.size} items will be deleted. This action can't be undone."
        confirm = Confirm(msg, "Delete ${noun(items)}", true) { then(); perform { deleteNow(items) } }
    }

    private fun deleteNow(items: List<Media>) {
        try {
            val sender = store.deleteRequest(items)
            if (sender != null) launchSender(sender) else store.requestReload()
        } catch (_: Exception) {
        }
    }

    fun unlock(then: () -> Unit) {
        if (unlocked || !AppPrefs.get(ctx).flag(PrefKeys.Passcode, true)) return then()
        val km = ctx.getSystemService(KeyguardManager::class.java)
        if (km == null || !km.isDeviceSecure) {
            unlocked = true
            then()
            return
        }
        @Suppress("DEPRECATION")
        val intent = km.createConfirmDeviceCredentialIntent("Photos", "Unlock to view this album")
        if (intent == null) {
            then()
            return
        }
        onUnlocked = then
        launchUnlock(intent)
    }
}

@Composable
fun rememberMediaActions(store: PhotosStore): MediaActions {
    val ctx = LocalContext.current
    val holder = remember { arrayOfNulls<MediaActions>(1) }
    val senderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val a = holder[0]
        val then = a?.afterSender
        a?.afterSender = null
        if (r.resultCode == Activity.RESULT_OK) then?.invoke()
        store.requestReload()
    }
    val unlockLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val a = holder[0]
        if (r.resultCode == Activity.RESULT_OK && a != null) {
            a.unlocked = true
            a.onUnlocked?.invoke()
        }
        a?.onUnlocked = null
    }
    return remember {
        MediaActions(
            ctx, store,
            launchSender = { senderLauncher.launch(IntentSenderRequest.Builder(it).build()) },
            launchUnlock = { unlockLauncher.launch(it) },
        ).also { holder[0] = it }
    }
}

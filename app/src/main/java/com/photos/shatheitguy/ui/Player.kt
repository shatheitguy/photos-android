package com.photos.shatheitguy.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.photos.shatheitguy.data.Media
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How the picture fills the screen. */
enum class VideoFit(val label: String) { Fit("Fit"), Fill("Crop"), Stretch("Stretch"), Original("100%"), R169("16:9"), R43("4:3") }

private val Speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f)

/** One subtitle line. */
private class Cue(val start: Long, val end: Long, val text: String)

/** Reads an .srt file: numbered blocks of "00:00:01,000 --> 00:00:03,500" and text. */
private fun parseSrt(text: String): List<Cue> {
    val out = ArrayList<Cue>()
    val time = Regex("""(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*(\d+):(\d+):(\d+)[,.](\d+)""")
    for (block in text.replace("\r", "").split(Regex("\n\\s*\n"))) {
        val lines = block.trim().lines()
        val i = lines.indexOfFirst { time.containsMatchIn(it) }
        if (i < 0) continue
        val g = time.find(lines[i])!!.groupValues
        fun ms(h: String, m: String, s: String, f: String) =
            h.toLong() * 3_600_000 + m.toLong() * 60_000 + s.toLong() * 1000 + f.padEnd(3, '0').take(3).toLong()
        val body = lines.drop(i + 1).joinToString("\n").replace(Regex("<[^>]+>"), "").trim()
        if (body.isNotEmpty()) out += Cue(ms(g[1], g[2], g[3], g[4]), ms(g[5], g[6], g[7], g[8]), body)
    }
    return out.sortedBy { it.start }
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun clock(ms: Long): String = Fmt.duration(ms.coerceAtLeast(0))

/**
 * Full-screen video player in the style of the big Android players: top bar, quick actions, a large timeline,
 * and gestures (left side brightness, right side volume, swipe sideways to seek, double-tap to skip,
 * hold for 2× speed, pinch to zoom). Plays [items] in order starting at [start].
 */
@Composable
fun VideoPlayerScreen(items: List<Media>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val act = remember { ctx.activity() }
    val scope = rememberCoroutineScope()
    val audio = remember { ctx.getSystemService(AudioManager::class.java) }
    val prefs = remember { ctx.getSharedPreferences("player", Context.MODE_PRIVATE) }
    val videos = items
    var index by remember { mutableIntStateOf(start.coerceIn(0, max(0, videos.lastIndex))) }
    val media = videos.getOrNull(index) ?: run { onClose(); return }

    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(media.duration) }
    var videoSize by remember { mutableStateOf(IntSize(media.width, media.height)) }
    var playing by remember { mutableStateOf(true) }
    var seeking by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var holdFast by remember { mutableStateOf(false) }
    var fit by remember { mutableStateOf(VideoFit.entries.getOrElse(prefs.getInt("fit", 0)) { VideoFit.Fit }) }
    var repeat by remember { mutableStateOf(prefs.getBoolean("repeat", false)) }
    var muted by remember { mutableStateOf(false) }
    var landscapeLock by remember { mutableStateOf<Boolean?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var hint by remember { mutableStateOf<String?>(null) }
    var hintJob by remember { mutableStateOf<Job?>(null) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var cues by remember { mutableStateOf<List<Cue>>(emptyList()) }
    var subSize by remember { mutableFloatStateOf(prefs.getFloat("subSize", 18f)) }
    var subLift by remember { mutableFloatStateOf(prefs.getFloat("subLift", 0f)) }
    var brightness by remember { mutableFloatStateOf(-1f) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun flash(text: String) {
        hint = text
        hintJob?.cancel()
        hintJob = scope.launch { delay(900); hint = null }
    }

    fun applySpeed(p: ExoPlayer?, s: Float) {
        runCatching { p?.setPlaybackSpeed(s) }
    }

    /** Exact seek, for taps, skips and the end of a drag. */
    fun seekTo(ms: Long) {
        val t = ms.coerceIn(0, max(0, dur))
        pos = t
        runCatching { player?.setSeekParameters(SeekParameters.EXACT); player?.seekTo(t) }
    }

    /** Quick seek to the nearest key frame, for live scrubbing. */
    fun scrubTo(ms: Long) {
        runCatching { player?.setSeekParameters(SeekParameters.CLOSEST_SYNC); player?.seekTo(ms.coerceAtLeast(0)) }
    }

    // Full screen: hide the status and navigation bars while the player is open.
    DisposableEffect(Unit) {
        val w = act?.window
        val ctl = w?.let { WindowCompat.getInsetsController(it, it.decorView) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        w?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            ctl?.show(WindowInsetsCompat.Type.systemBars())
            w?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            w?.attributes = w?.attributes?.apply { screenBrightness = -1f }
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // A new player for each video; remembers where you stopped so it carries on from there next time.
    DisposableEffect(media.id, surface) {
        val s = surface
        if (s == null) return@DisposableEffect onDispose { }
        errorText = null
        val mp = ExoPlayer.Builder(ctx).build()
        var resumed = false
        runCatching {
            mp.setVideoSurface(s)
            mp.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(v: VideoSize) {
                    if (v.width > 0 && v.height > 0) {
                        // Pixel aspect ratio and rotation are already in the frame the surface gets.
                        val w = (v.width * v.pixelWidthHeightRatio).roundToInt()
                        videoSize = if (v.unappliedRotationDegrees % 180 != 0) IntSize(v.height, w) else IntSize(w, v.height)
                    }
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) {
                        dur = mp.duration.takeIf { it > 0 } ?: dur
                        if (!resumed) {
                            resumed = true
                            val resume = prefs.getLong("pos_${media.id}", 0L)
                            if (resume in 5_000 until dur - 5_000) mp.seekTo(resume)
                        }
                    }
                    if (state == Player.STATE_ENDED) {
                        prefs.edit().remove("pos_${media.id}").apply()
                        if (!repeat && index < videos.lastIndex) index++ else { playing = false; controls = true }
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    errorText = "This video can't be played on this phone."
                }
            })
            mp.setMediaItem(MediaItem.fromUri(media.uri))
            mp.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            mp.volume = if (muted) 0f else 1f
            if (speed != 1f) mp.setPlaybackSpeed(speed)
            mp.playWhenReady = true
            mp.prepare()
            player = mp
        }.onFailure { errorText = "This video can't be played on this phone." }
        onDispose {
            runCatching {
                val p = mp.currentPosition
                if (p > 5_000 && p < mp.duration - 5_000) prefs.edit().putLong("pos_${media.id}", p).apply()
            }
            runCatching { mp.release() }
            if (player === mp) player = null
            pos = 0; zoom = 1f; pan = Offset.Zero
            cues = emptyList()
        }
    }

    LaunchedEffect(player) {
        val mp = player ?: return@LaunchedEffect
        while (true) {
            runCatching {
                if (!seeking) pos = mp.currentPosition
                playing = mp.isPlaying
            }
            delay(120)
        }
    }

    // Controls fade away while playing, like other players.
    LaunchedEffect(controls, playing, seeking, sheet) {
        if (controls && playing && !seeking && sheet == null) {
            delay(3500)
            controls = false
        }
    }

    val pickSub = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            cues = parseSrt(text)
            flash(if (cues.isEmpty()) "No subtitles found in that file" else "Subtitles on")
        }.onFailure { flash("Couldn't read the subtitles") }
    }

    BackHandler {
        when {
            sheet != null -> sheet = null
            locked -> flash("Tap the lock to unlock")
            else -> onClose()
        }
    }

    fun togglePlay() {
        val mp = player ?: return
        runCatching {
            if (mp.isPlaying) mp.pause() else {
                if (mp.playbackState == Player.STATE_ENDED) mp.seekTo(0)
                mp.play()
            }
            playing = mp.playWhenReady
        }
    }

    val maxVol = remember { audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15 }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onSizeChanged { boxSize = it }
            // Taps: show/hide controls, double-tap sides to skip 10 s or the middle to pause, hold for 2× speed.
            .pointerInput(locked) {
                detectTapGestures(
                    onTap = { controls = !controls },
                    onDoubleTap = { p ->
                        if (locked) return@detectTapGestures
                        val third = size.width / 3f
                        when {
                            p.x < third -> { seekTo(pos - 10_000); flash("−10 s") }
                            p.x > third * 2 -> { seekTo(pos + 10_000); flash("+10 s") }
                            else -> togglePlay()
                        }
                    },
                    onPress = {
                        if (locked) return@detectTapGestures
                        val job = scope.launch {
                            delay(550)
                            if (player?.isPlaying == true) {
                                holdFast = true
                                applySpeed(player, 2f)
                            }
                        }
                        tryAwaitRelease()
                        job.cancel()
                        if (holdFast) {
                            holdFast = false
                            applySpeed(player, speed)
                        }
                    },
                )
            }
            // Drags: sideways seeks; up/down on the left is brightness, on the right volume; two fingers zoom.
            .pointerInput(locked) {
                if (locked) return@pointerInput
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var mode = 0 // 0 undecided, 1 seek, 2 brightness, 3 volume, 4 zoom
                    var total = Offset.Zero
                    val startPos = pos
                    var target = pos
                    val startVol = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
                    val startBright = act?.window?.attributes?.screenBrightness?.takeIf { it >= 0f }
                        ?: (runCatching { android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f))
                    do {
                        val ev = awaitPointerEvent()
                        val fingers = ev.changes.count { it.pressed }
                        if (fingers >= 2 && mode != 1) mode = 4
                        when (mode) {
                            4 -> {
                                val z = ev.calculateZoom()
                                zoom = (zoom * z).coerceIn(1f, 6f)
                                val limitX = boxSize.width * (zoom - 1f) / 2f
                                val limitY = boxSize.height * (zoom - 1f) / 2f
                                val p = pan + ev.calculatePan()
                                pan = Offset(p.x.coerceIn(-limitX, limitX), p.y.coerceIn(-limitY, limitY))
                                if (zoom <= 1.02f) { zoom = 1f; pan = Offset.Zero }
                                flash("${(zoom * 100).roundToInt()}%")
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            0 -> {
                                total += ev.calculatePan()
                                if (abs(total.x) > slop * 1.5f && abs(total.x) > abs(total.y)) { mode = 1; seeking = true }
                                else if (abs(total.y) > slop * 1.5f) mode = if (down.position.x < size.width / 2f) 2 else 3
                            }
                            1 -> {
                                total += ev.calculatePan()
                                val perPx = (max(dur, 60_000L) / max(1, size.width)).coerceIn(20L, 400L)
                                target = (startPos + (total.x * perPx).toLong()).coerceIn(0, dur)
                                pos = target
                                scrubTo(target)
                                val d = target - startPos
                                hint = "${if (d >= 0) "+" else "−"}${clock(abs(d))}\n${clock(target)} / ${clock(dur)}"
                                ev.changes.forEach { it.consume() }
                            }
                            2 -> {
                                total += ev.calculatePan()
                                val b = (startBright - total.y / (size.height * 0.8f)).coerceIn(0.01f, 1f)
                                brightness = b
                                act?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = b } }
                                hint = "Brightness ${(b * 100).roundToInt()}%"
                                ev.changes.forEach { it.consume() }
                            }
                            3 -> {
                                total += ev.calculatePan()
                                val v = (startVol - total.y / (size.height * 0.8f) * maxVol).roundToInt().coerceIn(0, maxVol)
                                runCatching { audio?.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
                                hint = "Volume ${v * 100 / max(1, maxVol)}%"
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (mode == 1) { seekTo(target); seeking = false }
                    if (mode in 1..3) {
                        hintJob?.cancel()
                        hintJob = scope.launch { delay(500); hint = null }
                    }
                }
            },
    ) {
        // The picture, sized by the chosen fit, then zoomed and panned.
        val vw = videoSize.width.takeIf { it > 0 } ?: 16
        val vh = videoSize.height.takeIf { it > 0 } ?: 9
        val ratio = when (fit) {
            VideoFit.R169 -> 16f / 9f
            VideoFit.R43 -> 4f / 3f
            else -> vw.toFloat() / vh
        }
        val bw = boxSize.width.toFloat().coerceAtLeast(1f)
        val bh = boxSize.height.toFloat().coerceAtLeast(1f)
        val (w, h) = when (fit) {
            VideoFit.Stretch -> bw to bh
            VideoFit.Fill -> if (bw / bh > ratio) bw to bw / ratio else bh * ratio to bh
            VideoFit.Original -> vw.toFloat() to vh.toFloat()
            else -> if (bw / bh > ratio) bh * ratio to bh else bw to bw / ratio
        }
        val density = androidx.compose.ui.platform.LocalDensity.current
        AndroidView(
            factory = { c ->
                TextureView(c).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surface = Surface(st) }
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            runCatching { player?.setVideoSurface(null) }
                            surface?.release()
                            surface = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.align(Alignment.Center)
                .requiredSize(with(density) { w.toDp() }, with(density) { h.toDp() })
                .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
        )

        // Subtitles: drag up or down to move them.
        val cue = cues.firstOrNull { pos in it.start..it.end }
        if (cue != null) {
            Text(
                cue.text, color = Color.White, fontSize = subSize.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                lineHeight = (subSize * 1.25f).sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = (64f + subLift).dp, start = 40.dp, end = 40.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.45f))
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(onDragEnd = { prefs.edit().putFloat("subLift", subLift).apply() }) { ch, dy ->
                            ch.consume()
                            subLift = (subLift - dy / density.density).coerceIn(-40f, 400f)
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        errorText?.let {
            Text(it, color = Color.White, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
        }

        // Centre hint: seek amount, brightness, volume, zoom, 2×.
        val shownHint = if (holdFast) "2× ▶▶" else hint
        if (shownHint != null) {
            Text(
                shownHint, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                modifier = Modifier.align(if (holdFast) Alignment.TopCenter else Alignment.Center)
                    .padding(top = if (holdFast) 40.dp else 0.dp)
                    .clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }

        if (locked) {
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterStart)) {
                PlayerRound(PIcons.lock, Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp), active = true) {
                    locked = false
                    flash("Unlocked")
                }
            }
        } else {
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    // Top: back, title, subtitles, audio, more.
                    Column(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlayerIcon(IosIcons.ChevronLeft) { onClose() }
                            Text(
                                media.name.substringBeforeLast('.'), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                            )
                            PlayerIcon(PIcons.subtitles, tint = if (cues.isNotEmpty()) systemAccent() else Color.White) { sheet = "subs" }
                            PlayerIcon(if (muted) PIcons.mute else PIcons.sound) {
                                muted = !muted
                                runCatching { player?.volume = if (muted) 0f else 1f }
                                flash(if (muted) "Muted" else "Sound on")
                            }
                            PlayerIcon(IosIcons.More) { sheet = "more" }
                        }
                        // Quick actions.
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp, start = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PlayerRound(label = if (speed == 1f) "1×" else "${fmtSpeed(speed)}×", active = speed != 1f) { sheet = "speed" }
                            PlayerRound(PIcons.rotate) {
                                landscapeLock = !(landscapeLock ?: (boxSize.width > boxSize.height))
                                act?.requestedOrientation = if (landscapeLock == true) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                            }
                            PlayerRound(PIcons.repeat, active = repeat) {
                                repeat = !repeat
                                prefs.edit().putBoolean("repeat", repeat).apply()
                                runCatching { player?.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF }
                                flash(if (repeat) "Repeat on" else "Repeat off")
                            }
                            PlayerRound(PIcons.camera) {
                                // The current frame at the video's full resolution, saved to Photos.
                                val at = pos
                                flash("Saving frame…")
                                scope.launch {
                                    val ok = saveFrame(ctx, media, at)
                                    flash(if (ok) "Frame saved to Photos" else "Couldn't save the frame")
                                }
                            }
                        }
                    }

                    // Middle: previous, back 10 s, play/pause, forward 10 s, next.
                    Row(
                        Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(26.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerIcon(PIcons.prev, size = 30.dp, enabled = index > 0) { if (index > 0) index-- }
                        PlayerIcon(PIcons.back10, size = 30.dp) { seekTo(pos - 10_000); flash("−10 s") }
                        Box(
                            Modifier.size(68.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).tap { togglePlay() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(if (playing) PIcons.pause else IosIcons.Play, null, tint = Color.White, modifier = Modifier.size(34.dp))
                        }
                        PlayerIcon(PIcons.fwd10, size = 30.dp) { seekTo(pos + 10_000); flash("+10 s") }
                        PlayerIcon(PIcons.next, size = 30.dp, enabled = index < videos.lastIndex) { if (index < videos.lastIndex) index++ }
                    }

                    // Bottom: time, timeline, lock and fit.
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 18.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(clock(pos), color = Color.White, fontSize = 13.sp, modifier = Modifier.width(56.dp))
                            SeekBar(
                                fraction = if (dur > 0) pos.toFloat() / dur else 0f,
                                color = systemAccent(),
                                onSeek = { f ->
                                    seeking = true
                                    pos = (f * dur).toLong()
                                    scrubTo(pos)
                                },
                                onDone = { seekTo(pos); seeking = false },
                                modifier = Modifier.weight(1f),
                            )
                            Text(clock(dur), color = Color.White, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(56.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PlayerIcon(PIcons.lock) { locked = true; controls = true; flash("Locked") }
                            Spacer(Modifier.weight(1f))
                            Text("${index + 1} / ${videos.size}", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                            Spacer(Modifier.weight(1f))
                            PlayerIcon(PIcons.fit) {
                                fit = VideoFit.entries[(fit.ordinal + 1) % VideoFit.entries.size]
                                zoom = 1f; pan = Offset.Zero
                                prefs.edit().putInt("fit", fit.ordinal).apply()
                                flash(fit.label)
                            }
                        }
                    }
                }
            }
        }

        // Option sheets.
        val s = sheet
        if (s != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).tap { sheet = null })
            // Landscape: a panel on the right. Portrait: a sheet from the bottom.
            val wideScreen = boxSize.width > boxSize.height
            Column(
                (if (wideScreen) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(320.dp)
                    .background(Color(0xF21C1C1E))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.62f)
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(Color(0xF21C1C1E))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                when (s) {
                    "speed" -> {
                        SheetTitle("Playback Speed")
                        Speeds.forEach { v ->
                            SheetRow("${fmtSpeed(v)}×", checked = v == speed) {
                                speed = v
                                applySpeed(player, v)
                                sheet = null
                                flash("${fmtSpeed(v)}×")
                            }
                        }
                    }
                    "subs" -> {
                        SheetTitle("Subtitles")
                        SheetRow("Open Subtitle File…") { pickSub.launch(arrayOf("application/x-subrip", "text/*", "*/*")) }
                        if (cues.isNotEmpty()) SheetRow("Turn Off Subtitles") { cues = emptyList(); sheet = null }
                        Text("Text Size", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
                        Slider(
                            value = subSize, onValueChange = { subSize = it; prefs.edit().putFloat("subSize", it).apply() },
                            valueRange = 12f..36f,
                            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = systemAccent()),
                        )
                        SheetRow("Reset Position") { subLift = 0f; prefs.edit().putFloat("subLift", 0f).apply() }
                        Text("Drag the subtitles up or down to move them.", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                    }
                    else -> {
                        SheetTitle("Video")
                        InfoLine("Name", media.name)
                        InfoLine("Resolution", "${videoSize.width} × ${videoSize.height}")
                        InfoLine("Length", clock(dur))
                        InfoLine("Size", Fmt.size(media.size))
                        if (media.relPath.isNotBlank()) InfoLine("Folder", media.relPath.trimEnd('/'))
                        Spacer(Modifier.height(10.dp))
                        SheetRow("Share") {
                            sheet = null
                            val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType(media.mime.ifBlank { "video/*" })
                                .putExtra(android.content.Intent.EXTRA_STREAM, media.uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            runCatching { ctx.startActivity(android.content.Intent.createChooser(i, null)) }
                        }
                        SheetRow("Open With…") {
                            sheet = null
                            runCatching { player?.pause() }
                            val i = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(media.uri, media.mime.ifBlank { "video/*" })
                                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            runCatching { ctx.startActivity(android.content.Intent.createChooser(i, null)) }
                        }
                    }
                }
            }
        }
    }
}

private fun fmtSpeed(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString().trimEnd('0')

/** Finds the player's TextureView in the window, for frame capture. */
private fun findTexture(act: Activity?): TextureView? {
    fun walk(v: android.view.View): TextureView? {
        if (v is TextureView) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
        return null
    }
    return act?.window?.decorView?.let { walk(it) }
}

private suspend fun saveFrame(ctx: Context, m: Media, atMs: Long): Boolean =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val bmp = android.media.MediaMetadataRetriever().run {
                try {
                    setDataSource(ctx, m.uri)
                    getFrameAtTime(atMs * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
                } finally { release() }
            } ?: return@runCatching false
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "${m.name.substringBeforeLast('.')}_frame_${System.currentTimeMillis() % 100000}.jpg")
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/Screenshots")
            }
            val r = ctx.contentResolver
            val uri = r.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
            r.openOutputStream(uri)!!.use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
            com.photos.shatheitguy.data.PhotosStore.get(ctx).requestReload()
            true
        }.getOrDefault(false)
    }

@Composable
private fun PlayerIcon(icon: ImageVector, size: androidx.compose.ui.unit.Dp = 24.dp, tint: Color = Color.White, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(size + 20.dp).clip(CircleShape).tap(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (enabled) tint else tint.copy(alpha = 0.3f), modifier = Modifier.size(size))
    }
}

@Composable
private fun PlayerRound(icon: ImageVector? = null, modifier: Modifier = Modifier, label: String? = null, active: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.size(44.dp).clip(CircleShape).background(if (active) systemAccent() else Color.White.copy(alpha = 0.18f)).tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        else Text(label.orEmpty(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SheetTitle(t: String) {
    Text(t, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 10.dp))
}

@Composable
private fun SheetRow(t: String, checked: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).tap(onClick = onClick).padding(horizontal = 6.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t, color = if (checked) systemAccent() else Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (checked) Text("✓", color = systemAccent(), fontSize = 16.sp)
    }
}

/** Player icons, drawn as simple outlines. */
private object PIcons {
    private fun icon(name: String, vararg strokes: String, fills: List<String> = emptyList()): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            strokes.forEach {
                addPath(PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round)
            }
            fills.forEach { addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.White)) }
        }.build()

    val pause = icon("pause", fills = listOf("M7 5 h3.5 v14 h-3.5 Z", "M13.5 5 h3.5 v14 h-3.5 Z"))
    val prev = icon("prev", fills = listOf("M6 5 h2.2 v14 h-2.2 Z", "M19 5 L9.5 12 L19 19 Z"))
    val next = icon("next", fills = listOf("M15.8 5 h2.2 v14 h-2.2 Z", "M5 5 L14.5 12 L5 19 Z"))
    val back10 = icon("back10", "M5 12 a7 7 0 1 0 2.1 -5", "M4.5 3.5 v4 h4", fills = listOf())
    val fwd10 = icon("fwd10", "M19 12 a7 7 0 1 1 -2.1 -5", "M19.5 3.5 v4 h-4", fills = listOf())
    val lock = icon("lock", "M6 11 h12 v9 h-12 Z", "M8.5 11 V8 a3.5 3.5 0 0 1 7 0 V11")
    val rotate = icon("rotate", "M4 9 h11 v11 h-11 Z", "M15 4 a5 5 0 0 1 5 5", "M18.5 7.5 L20 9 L21.5 7.5")
    val repeat = icon("repeat", "M5 10 V8 h12 l-2.5 -2.5", "M19 14 v2 H7 l2.5 2.5")
    val fit = icon("fit", "M3 7 V4 h3", "M18 4 h3 v3", "M21 17 v3 h-3", "M6 20 H3 v-3", "M7 8 h10 v8 h-10 Z")
    val camera = icon("camera", "M3 8 h4 l1.5 -2 h7 L17 8 h4 v11 H3 Z", "M12 10 a3.5 3.5 0 1 1 0 7 a3.5 3.5 0 1 1 0 -7")
    val subtitles = icon("subs", "M3 5 h18 v14 H3 Z", "M6 13 h5 M13 13 h5 M6 16 h8")
    val sound = icon("sound", "M11 5 L6.5 9 H3 v6 h3.5 L11 19 Z", "M15 9 a4 4 0 0 1 0 6", "M17.5 6.5 a7.5 7.5 0 0 1 0 11", fills = listOf())
    val mute = icon("mute", "M11 5 L6.5 9 H3 v6 h3.5 L11 19 Z", "M15 9 L21 15", "M21 9 L15 15")
}

/** The timeline: a rounded bar in the phone's accent colour with a round handle. Tap or drag to seek. */
@Composable
private fun SeekBar(fraction: Float, color: Color, onSeek: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    var dragging by remember { mutableStateOf(false) }
    val seek by rememberUpdatedState(onSeek)
    val done by rememberUpdatedState(onDone)
    androidx.compose.foundation.Canvas(
        modifier.height(40.dp)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { o -> seek((o.x / size.width).coerceIn(0f, 1f)); done() })
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = true; seek((o.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = { dragging = false; done() },
                    onDragCancel = { dragging = false; done() },
                ) { ch, _ ->
                    ch.consume()
                    seek((ch.position.x / size.width).coerceIn(0f, 1f))
                }
            },
    ) {
        val f = fraction.coerceIn(0f, 1f)
        val h = (if (dragging) 6.dp else 4.dp).toPx()
        val y = size.height / 2f
        val r = h / 2f
        drawRoundRect(Color.White.copy(alpha = 0.3f), topLeft = Offset(0f, y - r), size = androidx.compose.ui.geometry.Size(size.width, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
        drawRoundRect(color, topLeft = Offset(0f, y - r), size = androidx.compose.ui.geometry.Size(size.width * f, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
        drawCircle(Color.White, radius = (if (dragging) 9.dp else 7.dp).toPx(), center = Offset(size.width * f, y))
    }
}

@Composable
private fun InfoLine(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(k, color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp, modifier = Modifier.width(96.dp))
        Text(v, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}

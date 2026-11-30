package com.iwankurnia.files.feature.viewer

import android.app.Application
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SwipeVertical
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.ui.PILL_HEIGHT
import com.iwankurnia.files.core.ui.formatDuration
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.vault.VaultCopyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

/** One subtitle file next to the video, ready for the player. */
internal data class SubtitleFile(val name: String, val uri: Uri, val language: String?, val vtt: Boolean)

/**
 * Video (Video.dc.html): our own controls over Media3, phone and network files (the NAS streams
 * with seeking), subtitles found next to the video, picture in picture, turn sideways, lock, and
 * brightness / volume swipes. Always dark, like the design.
 */
@Composable
fun VideoScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: VideoVm = viewModel(key = "video:$loc") { VideoVm(app, runCatching { decodeLoc(loc) }.getOrNull()) }
    VaultCopyGuard(nav, vm.loc)
    val dark = remember(context) { runCatching { dynamicDarkColorScheme(context) }.getOrNull() }
    if (dark != null) {
        MaterialTheme(colorScheme = dark, typography = MaterialTheme.typography) { VideoContent(nav, vm) }
    } else {
        VideoContent(nav, vm)
    }
}

private enum class SwipeKind { BRIGHTNESS, VOLUME }

@OptIn(UnstableApi::class)
@Composable
private fun VideoContent(nav: NavController, vm: VideoVm) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val activity = remember(context) { context.findActivity() as? ComponentActivity }
    val view = LocalView.current
    val config = LocalConfiguration.current

    val close = dropUnlessResumed { nav.popBackStack() }
    var controls by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var inPip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var swipe by remember { mutableStateOf<Pair<SwipeKind, Float>?>(null) }

    // Picture in picture: hide our controls while the window is small.
    DisposableEffect(activity) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { inPip = it.isInPictureInPictureMode }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    // Pause when the app goes away (including closing the picture-in-picture window).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) vm.player.pause() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    // Orientation and brightness go back to what they were when the video closes.
    DisposableEffect(activity) {
        val original = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose {
            activity?.requestedOrientation = original
            activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
            activity?.window?.let { w -> WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
    // Keep the screen on while playing.
    DisposableEffect(vm.playing) {
        view.keepScreenOn = vm.playing
        onDispose { view.keepScreenOn = false }
    }
    // Full screen while the controls are hidden.
    LaunchedEffect(controls, inPip) {
        val w = activity?.window ?: return@LaunchedEffect
        val c = WindowCompat.getInsetsController(w, view)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (controls && !inPip) c.show(WindowInsetsCompat.Type.systemBars()) else c.hide(WindowInsetsCompat.Type.systemBars())
    }
    // Controls fade after a few seconds of playing.
    LaunchedEffect(controls, vm.playing, poke, locked) {
        if (controls && vm.playing && dragging == null) {
            delay(3500)
            controls = false
        }
    }
    LaunchedEffect(vm) {
        while (true) {
            position = vm.player.currentPosition.coerceAtLeast(0)
            duration = vm.player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
            delay(250)
        }
    }

    fun enterPip() {
        val a = activity ?: return
        val ratio = vm.videoSize.let { s ->
            if (s.width > 0 && s.height > 0) {
                val r = s.width.toFloat() / s.height
                when {
                    r > 2.39f -> Rational(239, 100)
                    r < 0.42f -> Rational(100, 239)
                    else -> Rational(s.width, s.height)
                }
            } else Rational(16, 9)
        }
        runCatching { a.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build()) }
    }

    fun turn() {
        val a = activity ?: return
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        a.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    setKeepContentOnPlayerReset(true)
                    player = vm.player
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        // Taps and the brightness / volume swipes.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(locked) {
                    detectTapGestures(onTap = {
                        controls = !controls
                        poke++
                    })
                }
                .pointerInput(locked) {
                    if (locked) return@pointerInput
                    var kind = SwipeKind.VOLUME
                    var value = 0f
                    detectVerticalDragGestures(
                        onDragStart = { at ->
                            kind = if (at.x < size.width / 2f) SwipeKind.BRIGHTNESS else SwipeKind.VOLUME
                            value = if (kind == SwipeKind.BRIGHTNESS) currentBrightness(activity) else currentVolume(context)
                            swipe = kind to value
                        },
                        onDragEnd = { swipe = null },
                        onDragCancel = { swipe = null },
                        onVerticalDrag = { change, dy ->
                            change.consume()
                            value = (value - dy / (size.height * 0.7f)).coerceIn(0f, 1f)
                            if (kind == SwipeKind.BRIGHTNESS) setBrightness(activity, value) else setVolume(context, value)
                            swipe = kind to value
                        },
                    )
                },
        )

        swipe?.let { (kind, v) ->
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 72.dp)
                    .clip(CircleShape)
                    .background(glass())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(if (kind == SwipeKind.BRIGHTNESS) Icons.Rounded.BrightnessMedium else Icons.AutoMirrored.Rounded.VolumeUp, null, tint = cs.onSurface, modifier = Modifier.size(20.dp))
                Text("${(v * 100).toInt()}%", color = cs.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, style = tnum)
            }
        }

        vm.error?.let {
            Text(
                it, color = cs.onSurface, textAlign = TextAlign.Center, fontSize = 15.sp,
                modifier = Modifier.align(Alignment.Center).padding(32.dp).clip(CircleShape).background(glass()).padding(horizontal = 18.dp, vertical = 12.dp),
            )
        }

        if (!inPip) {
            AnimatedVisibility(visible = controls && !locked, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    // Top
                    Row(
                        Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 12.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassCircle(Icons.AutoMirrored.Rounded.ArrowBack, "Close", onClick = close)
                        // The name in a pill, so it reads over a bright video as well as the black band.
                        Box(Modifier.weight(1f)) { TitlePill(vm.name, vm.subtitleLine()) }
                        GlassCircle(Icons.Rounded.PictureInPictureAlt, "Picture in picture") { enterPip() }
                        GlassCircle(Icons.Rounded.ScreenRotation, "Turn sideways") { turn(); poke++ }
                    }
                    // Centre
                    Row(
                        Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        GlassCircle(Icons.Rounded.Replay10, "Back 10 seconds", size = 64) { vm.player.seekBack10(); poke++ }
                        Surface(
                            onClick = { if (vm.playing) vm.player.pause() else vm.play(); poke++ },
                            shape = CircleShape, color = cs.primary, contentColor = cs.onPrimary,
                            modifier = Modifier.size(80.dp).semantics { contentDescription = if (vm.playing) "Pause" else "Play" },
                        ) {
                            Box(contentAlignment = Alignment.Center) { Icon(if (vm.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(38.dp)) }
                        }
                        GlassCircle(Icons.Rounded.Forward10, "Forward 10 seconds", size = 64) { vm.player.seekForward10(); poke++ }
                    }
                    // Bottom
                    Column(
                        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 28.dp).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val fraction = dragging ?: if (duration > 0) position.toFloat() / duration else 0f
                            Slider(
                                value = fraction.coerceIn(0f, 1f),
                                onValueChange = { dragging = it; poke++ },
                                onValueChangeFinished = {
                                    dragging?.let { f -> if (duration > 0) vm.player.seekTo((f * duration).toLong()) }
                                    dragging = null
                                },
                                colors = SliderDefaults.colors(thumbColor = cs.primary, activeTrackColor = cs.primary, inactiveTrackColor = cs.surfaceContainerHighest),
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Position" },
                            )
                            Row(Modifier.fillMaxWidth()) {
                                val shown = dragging?.let { (it * duration).toLong() } ?: position
                                Text(formatDuration(shown), fontSize = 12.sp, color = cs.onSurfaceVariant, style = tnum, modifier = Modifier.weight(1f))
                                Text(if (duration > 0) formatDuration(duration) else "", fontSize = 12.sp, color = cs.onSurfaceVariant, style = tnum)
                            }
                        }
                        // The chips are one group, so they sit in the middle (and scroll if they don't fit).
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val sub = vm.subtitleIndex
                            VideoChip(
                                text = if (vm.subtitles.isEmpty()) "No subtitles" else if (sub < 0) "Subtitles off" else vm.subtitles[sub].name,
                                icon = Icons.Rounded.ClosedCaption,
                                on = sub >= 0,
                                enabled = vm.subtitles.isNotEmpty(),
                                toggle = true,
                            ) { vm.nextSubtitle(); poke++ }
                            VideoChip(Speeds.label(Speeds.video[vm.speedIndex])) { vm.nextSpeed(); poke++ }
                            if (vm.audioTracks.size > 1) {
                                VideoChip("Audio: ${vm.audioLabel()}") { vm.nextAudio(); poke++ }
                            }
                            VideoChip("Lock", icon = Icons.Rounded.Lock, description = "Lock the screen so taps do nothing") {
                                locked = true
                                controls = true
                                poke++
                            }
                        }
                        }
                        // One short line: the long sentence wrapped onto the black band below the video.
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.SwipeVertical, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                            Text(
                                "Left side: brightness · Right side: volume",
                                fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { contentDescription = "Slide up or down on the left side for brightness, on the right side for volume" },
                            )
                        }
                    }
                }
            }
            // Locked: only the lock chip, and only a long press on it unlocks.
            AnimatedVisibility(
                visible = locked && controls, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp),
            ) {
                Surface(
                    shape = CircleShape, color = cs.primaryContainer, contentColor = cs.onPrimaryContainer,
                    modifier = Modifier
                        .height(PILL_HEIGHT)
                        .clip(CircleShape)
                        .combinedClickable(onClick = { poke++ }, onLongClick = { locked = false; controls = true; poke++ })
                        .semantics { role = Role.Button; contentDescription = "Locked. Press and hold to unlock." },
                ) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp))
                        Text("Locked · hold to unlock", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassCircle(icon: ImageVector, description: String, size: Int = ViewerButton.value.toInt(), onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = glass(), contentColor = cs.onSurface, modifier = Modifier.size(size.dp).semantics { contentDescription = description }) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(if (size > 50) 28.dp else 22.dp)) }
    }
}

@Composable
private fun VideoChip(
    text: String,
    icon: ImageVector? = null,
    on: Boolean = false,
    enabled: Boolean = true,
    toggle: Boolean = false,
    description: String? = null,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (on) cs.primaryContainer else glass(),
        contentColor = if (on) cs.onPrimaryContainer else cs.onSurface.copy(alpha = if (enabled) 1f else 0.5f),
        modifier = Modifier.height(40.dp).semantics {
            if (toggle) role = Role.Switch
            if (description != null) contentDescription = description
        },
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(18.dp))
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

private fun currentBrightness(activity: ComponentActivity?): Float {
    val w = activity?.window ?: return 0.5f
    val b = w.attributes.screenBrightness
    if (b >= 0f) return b
    return runCatching { Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
}

private fun setBrightness(activity: ComponentActivity?, v: Float) {
    val w = activity?.window ?: return
    w.attributes = w.attributes.apply { screenBrightness = v.coerceIn(0.01f, 1f) }
}

private fun currentVolume(context: Context): Float {
    val am = context.getSystemService(AudioManager::class.java) ?: return 0.5f
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
}

private fun setVolume(context: Context, v: Float) {
    val am = context.getSystemService(AudioManager::class.java) ?: return
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, (v * max).toInt().coerceIn(0, max), 0) }
}

@OptIn(UnstableApi::class)
internal class VideoVm(app: Application, val loc: Loc?) : AndroidViewModel(app) {
    val player: ExoPlayer = newPlayer(app, music = false)
    val name: String = loc?.name.orEmpty()
    var playing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var videoSize by mutableStateOf(VideoSize.UNKNOWN)
        private set
    var subtitles by mutableStateOf<List<SubtitleFile>>(emptyList())
        private set
    var subtitleIndex by mutableIntStateOf(-1)
        private set
    var speedIndex by mutableIntStateOf(0)
        private set
    var audioTracks by mutableStateOf<List<Tracks.Group>>(emptyList())
        private set
    var audioIndex by mutableIntStateOf(0)
        private set
    private var folder by mutableStateOf("")
    private var speed by mutableFloatStateOf(1f)

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                videoSize = size
            }

            override fun onTracksChanged(tracks: Tracks) {
                val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                audioTracks = audio
                audioIndex = audio.indexOfFirst { it.isSelected }.coerceAtLeast(0)
            }

            override fun onPlayerError(e: PlaybackException) {
                error = playbackMessage(e)
            }
        })
        if (loc == null) {
            error = "This video can't be opened."
        } else {
            viewModelScope.launch { start(loc) }
        }
    }

    private suspend fun start(l: Loc) {
        val app = getApplication<Application>()
        folder = withContext(Dispatchers.IO) { l.parent()?.let { FileOps.placeName(app, it) }.orEmpty() }
        val subs = withTimeoutOrNull(6_000) { withContext(Dispatchers.IO) { findSubtitles(l) } }.orEmpty()
        subtitles = subs
        subtitleIndex = if (subs.isEmpty()) -1 else 0
        val configs = subs.mapIndexed { i, s ->
            MediaItem.SubtitleConfiguration.Builder(s.uri)
                .setMimeType(if (s.vtt) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
                .setLanguage(s.language)
                .setLabel(s.name)
                .setId("sub:$i")
                .setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        player.setMediaItem(mediaItemOf(l).buildUpon().setSubtitleConfigurations(configs).build())
        player.prepare()
        player.play()
    }

    private suspend fun findSubtitles(l: Loc): List<SubtitleFile> {
        val parent = l.parent() ?: return emptyList()
        val entries = runCatching { Sources.of(parent).list(parent.path) }.getOrDefault(emptyList()).filter { !it.isDir }
        val found = SubtitleMatch.siblings(l.name, entries.map { it.name })
        val app = getApplication<Application>()
        return found.mapNotNull { f ->
            val sibling = parent.child(f.name)
            val file = when (sibling) {
                is LocalLoc -> File(sibling.path)
                is NetLoc -> runCatching { NetCache.fileFor(app, sibling) }.getOrNull()
            } ?: return@mapNotNull null
            SubtitleFile(f.name, Uri.fromFile(file), f.language, f.isVtt)
        }
    }

    fun subtitleLine(): String {
        val h = Resolution.label(videoSize.width, videoSize.height)
        val where = when (loc) {
            is NetLoc -> "Streaming from ${NetworkCatalog.name(loc.locationId) ?: "the network"}"
            else -> folder
        }
        return listOfNotNull(where.ifEmpty { null }, h).joinToString(" · ")
    }

    fun play() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    /** Off → first file → next … → off. */
    fun nextSubtitle() {
        if (subtitles.isEmpty()) return
        val next = if (subtitleIndex + 1 >= subtitles.size) -1 else subtitleIndex + 1
        subtitleIndex = next
        val p = player.trackSelectionParameters.buildUpon()
        if (next < 0) {
            p.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            p.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            val label = subtitles[next].name
            val group = player.currentTracks.groups.firstOrNull { g ->
                g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.getTrackFormat(it).label == label || g.getTrackFormat(it).id?.endsWith("sub:$next") == true }
            }
            if (group != null) {
                p.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
            } else {
                subtitles[next].language?.let { p.setPreferredTextLanguage(it) }
            }
        }
        player.trackSelectionParameters = p.build()
    }

    fun nextSpeed() {
        speedIndex = (speedIndex + 1) % Speeds.video.size
        speed = Speeds.video[speedIndex]
        player.setPlaybackSpeed(speed)
    }

    fun audioLabel(): String {
        val g = audioTracks.getOrNull(audioIndex) ?: return "1"
        val f = g.getTrackFormat(0)
        return f.label?.takeIf { it.isNotBlank() }
            ?: f.language?.takeIf { it.isNotBlank() && it != "und" }?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.UK).ifBlank { it } }
            ?: "Track ${audioIndex + 1}"
    }

    fun nextAudio() {
        if (audioTracks.size < 2) return
        val next = (audioIndex + 1) % audioTracks.size
        val g = audioTracks[next]
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0))
            .build()
        audioIndex = next
    }

    override fun onCleared() {
        player.release()
    }
}

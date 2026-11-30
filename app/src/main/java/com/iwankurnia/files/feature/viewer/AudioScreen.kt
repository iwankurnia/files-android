package com.iwankurnia.files.feature.viewer

import android.app.Application
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.SideEffect
import android.view.WindowManager
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ModalBottomSheet
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.ChoicePill
import com.iwankurnia.files.core.ui.Cookie9
import com.iwankurnia.files.core.ui.LocalKindColors
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatDuration
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.NameRules
import com.iwankurnia.files.feature.vault.VaultCopyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Cover art is decoded at about this size (the sheet shows it at 190 dp). */
private const val ART_PX = 512

/** A player for phone and network files: our data source, audio focus, pause on headphones out. */
@OptIn(UnstableApi::class)
internal fun newPlayer(context: Context, music: Boolean): ExoPlayer =
    ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(LocAwareDataSource.Factory(context)))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (music) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

internal fun mediaItemOf(loc: Loc): MediaItem = MediaItem.Builder().setUri(LocUris.of(loc)).setMediaId(loc.encode()).build()

internal fun playbackMessage(e: PlaybackException): String = when (e.errorCode) {
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    -> "This phone can't play this kind of file. Try another app."
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    -> "Lost the connection to the network location. Check you're on the same Wi-Fi."
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "The file is no longer there."
    else -> "Couldn't play it: ${e.message ?: "unknown problem"}."
}

/**
 * Audio (Audio.dc.html): a bottom sheet over the screen it was opened from, which stays visible
 * behind it. Drag it down, tap outside or press Back to close. Plays while it is open and stops
 * when it closes; there is no background playback service in 1.0.
 *
 * The route is a navigation dialog so the folder underneath stays composed; that dialog is only a
 * holder (no dim of its own), and the sheet brings the scrim, the slide and the drag.
 */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: AudioVm = viewModel(key = "audio:$loc") { AudioVm(app, runCatching { decodeLoc(loc) }.getOrNull()) }
    VaultCopyGuard(nav, vm.start)
    val cs = MaterialTheme.colorScheme
    val tone = LocalKindColors.current.of(FileKind.AUDIO, cs)
    val close = dropUnlessResumed { nav.popBackStack() }
    // No background playback in 1.0: pause when Files goes away, like the video player.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) vm.player.pause() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(vm) {
        while (true) {
            position = vm.player.currentPosition.coerceAtLeast(0)
            duration = vm.player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
            delay(250)
        }
    }

    val holder = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        holder?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        holder?.setDimAmount(0f)
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = sheet,
        containerColor = Color.Transparent,
        contentColor = cs.onSurface,
        tonalElevation = 0.dp,
        shape = RectangleShape,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(8.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(34.dp))
                .background(cs.surfaceContainerLow)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(cs.outline.copy(alpha = 0.6f)))
            Box(Modifier.size(190.dp).clip(Cookie9).background(tone.container), contentAlignment = Alignment.Center) {
                val art = vm.art
                if (art != null) {
                    Image(art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Icon(Icons.Rounded.MusicNote, null, tint = tone.content, modifier = Modifier.size(72.dp))
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(vm.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = cs.onSurface, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(vm.meta, fontSize = 14.sp, color = cs.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                vm.error?.let { Text(it, fontSize = 13.sp, color = cs.error, textAlign = TextAlign.Center) }
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val fraction = dragging ?: if (duration > 0) position.toFloat() / duration else 0f
                Slider(
                    value = fraction.coerceIn(0f, 1f),
                    onValueChange = { dragging = it },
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                RoundIconButton(Icons.Rounded.Replay10, "Back 10 seconds", { vm.player.seekBack10() }, size = 56.dp)
                Surface(
                    onClick = { if (vm.playing) vm.player.pause() else vm.play() },
                    shape = CircleShape, color = cs.primary, contentColor = cs.onPrimary,
                    modifier = Modifier.size(84.dp).semantics { contentDescription = if (vm.playing) "Pause" else "Play" },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (vm.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(40.dp))
                    }
                }
                RoundIconButton(Icons.Rounded.Forward10, "Forward 10 seconds", { vm.player.seekForward10() }, size = 56.dp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                if (vm.folderHasMore) {
                    ChoicePill("Play the rest of ${vm.folder}", vm.restQueued, { vm.toggleRest() }, Modifier.weight(1f, fill = false))
                }
                ChoicePill(Speeds.label(Speeds.audio[vm.speedIndex]), false, { vm.nextSpeed() })
            }
        }
    }
}

internal fun Player.seekBack10() = seekTo((currentPosition - 10_000).coerceAtLeast(0))

internal fun Player.seekForward10() {
    val d = duration
    seekTo(if (d != C.TIME_UNSET && d > 0) (currentPosition + 10_000).coerceAtMost(d) else currentPosition + 10_000)
}

internal class AudioVm(app: Application, val start: Loc?) : AndroidViewModel(app) {
    val player: ExoPlayer = newPlayer(app, music = true)
    var playing by mutableStateOf(false)
        private set
    var title by mutableStateOf(start?.name?.let { NameRules.splitExtension(it).first }.orEmpty())
        private set
    var meta by mutableStateOf("")
        private set
    var art by mutableStateOf<ImageBitmap?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var folder by mutableStateOf("")
        private set
    var restQueued by mutableStateOf(false)
        private set
    var folderHasMore by mutableStateOf(false)
        private set
    var speedIndex by mutableStateOf(0)
        private set

    private var current: Loc? = start
    private var folderAudio: List<Pair<Loc, Long>> = emptyList()
    private val sizes = HashMap<Loc, Long>()
    private var speed by mutableFloatStateOf(1f)

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val l = mediaItem?.mediaId?.let { runCatching { decodeLoc(it) }.getOrNull() } ?: return
                if (l != current) {
                    current = l
                    showMeta(l)
                }
            }

            override fun onMediaMetadataChanged(m: MediaMetadata) {
                m.title?.toString()?.takeIf { it.isNotBlank() }?.let { title = it }
                val d = m.artworkData ?: return
                if (art != null) return
                val forLoc = current
                // Cover art can be several megapixels: decode it small, off the main thread.
                viewModelScope.launch {
                    val a = withContext(Dispatchers.Default) { decodeArt(d) }
                    if (a != null && art == null && current == forLoc) art = a
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                error = playbackMessage(e)
            }
        })
        if (start == null) {
            error = "This file can't be opened."
        } else {
            player.setMediaItem(mediaItemOf(start))
            player.prepare()
            player.play()
            showMeta(start)
            viewModelScope.launch { loadFolder(start) }
        }
    }

    fun play() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    private fun showMeta(l: Loc) {
        title = NameRules.splitExtension(l.name).first
        art = null
        viewModelScope.launch {
            val app = getApplication<Application>()
            val folderName = withContext(Dispatchers.IO) { l.parent()?.let { FileOps.placeName(app, it) }.orEmpty() }
            folder = folderName
            val size = sizes[l] ?: withContext(Dispatchers.IO) { runCatching { Sources.of(l).stat(l.path)?.size }.getOrNull() } ?: -1L
            meta = listOf(l.name, folderName, if (size >= 0) formatBytes(size) else null).filter { !it.isNullOrEmpty() }.joinToString(" · ")
            if (l is LocalLoc) {
                val (t, a) = withContext(Dispatchers.IO) { readTags(l.path) }
                if (current == l) {
                    if (!t.isNullOrBlank()) title = t
                    if (a != null) art = a
                }
            }
        }
    }

    private fun readTags(path: String): Pair<String?, ImageBitmap?> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val pic = r.embeddedPicture?.let { decodeArt(it) }
            t to pic
        } catch (_: Exception) {
            null to null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Cover art at about the size it is shown (190 dp), not the full picture. */
    private fun decodeArt(bytes: ByteArray): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = MediaLogic.sampleSize(bounds.outWidth, bounds.outHeight, ART_PX) }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }.getOrNull()

    private suspend fun loadFolder(l: Loc) {
        val parent = l.parent() ?: return
        val showHidden = runCatching { SettingsStore.get(getApplication()).showHidden }.getOrDefault(false)
        folderAudio = withContext(Dispatchers.IO) {
            runCatching {
                Sources.of(parent).list(parent.path)
                    .filter { !it.isDir && it.kind == FileKind.AUDIO && (showHidden || !it.hidden || it.loc == l) }
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                    .map { it.loc to it.size }
            }.getOrDefault(emptyList())
        }
        folderAudio.forEach { (loc, size) -> sizes[loc] = size }
        folderHasMore = restAfter(l).isNotEmpty()
    }

    private fun restAfter(l: Loc): List<Loc> {
        val i = folderAudio.indexOfFirst { it.first == l }
        return if (i < 0) emptyList() else folderAudio.drop(i + 1).map { it.first }
    }

    /** Queues the folder's other audio files after this one (by name), or takes them off again. */
    fun toggleRest() {
        val l = current ?: return
        if (!restQueued) {
            val rest = restAfter(l)
            if (rest.isEmpty()) return
            // Anything queued before (and already played past) is dropped first.
            if (player.mediaItemCount > player.currentMediaItemIndex + 1) {
                player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount)
            }
            player.addMediaItems(rest.map(::mediaItemOf))
            restQueued = true
        } else {
            if (player.mediaItemCount > player.currentMediaItemIndex + 1) {
                player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount)
            }
            restQueued = false
        }
    }

    fun nextSpeed() {
        speedIndex = (speedIndex + 1) % Speeds.audio.size
        speed = Speeds.audio[speedIndex]
        player.setPlaybackSpeed(speed)
    }

    override fun onCleared() {
        player.release()
    }
}

package com.kevshupp.kevmusicplayer.ui.share

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.kevshupp.kevmusicplayer.data.share.SongShare
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrackSearch
import com.kevshupp.kevmusicplayer.ui.theme.KevMusicPlayerTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

private fun t(es: String, en: String) = if (Locale.getDefault().language == "es") es else en

private val CLIP_LENGTHS_SEC = listOf(15, 30, 45, 60)

/**
 * Otra app (el Diario) pide una canción y un fragmento. Devuelve `deezerId`, `title`, `artist`, `coverUrl`,
 * `startMs` y `endMs`; el audio no viaja: se pide después a [com.kevshupp.kevmusicplayer.data.share.SongShareProvider].
 */
class ClipPickerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            KevMusicPlayerTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ClipPickerScreen(onCancel = { finish() }, onPicked = ::deliver)
                }
            }
        }
    }

    private fun deliver(track: DeezerTrack, startMs: Long, endMs: Long) {
        setResult(
            RESULT_OK,
            Intent()
                .putExtra("deezerId", track.id)
                .putExtra("title", track.title)
                .putExtra("artist", track.artist)
                .putExtra("coverUrl", track.coverXl.ifBlank { track.coverSmall })
                .putExtra("startMs", startMs)
                .putExtra("endMs", endMs)
        )
        finish()
    }
}

@Composable
private fun ClipPickerScreen(onCancel: () -> Unit, onPicked: (DeezerTrack, Long, Long) -> Unit) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<DeezerTrack>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<DeezerTrack?>(null) }

    LaunchedEffect(query) {
        message = null
        if (query.isBlank()) {
            results = emptyList()
            return@LaunchedEffect
        }
        delay(600)
        try {
            results = DeezerTrackSearch.search(query)
            if (results.isEmpty()) message = t("Sin resultados", "No results")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = t("No se pudo buscar. Revisa la conexión.", "Search failed. Check your connection.")
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = t("Dedicar una canción", "Dedicate a song"),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) { Text(t("Cancelar", "Cancel")) }
        }
        val track = selected
        if (track == null) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(t("Canción o artista", "Song or artist")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            message?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
            LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp)) {
                items(results, key = { it.id }) { item -> TrackRow(item) { selected = item } }
            }
        } else {
            BackHandler { selected = null }
            // Con scroll: en pantallas chicas o apaisadas el botón final sigue alcanzable
            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                TrackRow(track) {}
                ClipSelector(track, onBack = { selected = null }, onPicked = onPicked)
            }
        }
    }
}

@Composable
private fun TrackRow(track: DeezerTrack, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(model = track.coverSmall, contentDescription = null, modifier = Modifier.size(48.dp))
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${track.artist} • ${clock(track.durationSec * 1000L)}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ColumnScope.ClipSelector(track: DeezerTrack, onBack: () -> Unit, onPicked: (DeezerTrack, Long, Long) -> Unit) {
    val context = LocalContext.current
    var attempt by remember(track.id) { mutableIntStateOf(0) }
    var player by remember(track.id) { mutableStateOf<MediaPlayer?>(null) }
    var error by remember(track.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(track.id, attempt) {
        error = null
        try {
            val uri = SongShare.resolve(context, track.id)
            player = withContext(Dispatchers.IO) { createPlayer(context, uri) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: t("No se pudo conseguir la canción", "Could not get the song")
        }
    }

    val ready = player
    DisposableEffect(ready) { onDispose { ready?.release() } }

    when {
        error != null -> {
            Text(error!!, color = MaterialTheme.colorScheme.error)
            Row {
                Button(onClick = { attempt++ }) { Text(t("Reintentar", "Retry")) }
                TextButton(onClick = onBack) { Text(t("Elegir otra", "Pick another")) }
            }
        }
        ready == null -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
            Text(t("Consiguiendo la canción…", "Getting the song…"))
        }
        else -> FragmentControls(ready, track, onPicked)
    }
}

@Composable
private fun ColumnScope.FragmentControls(player: MediaPlayer, track: DeezerTrack, onPicked: (DeezerTrack, Long, Long) -> Unit) {
    val context = LocalContext.current
    val duration = remember(player) { player.duration.toLong().coerceAtLeast(1000L) }
    var lengthSec by remember(player) { mutableIntStateOf(30) }
    var start by remember(player) { mutableFloatStateOf(0f) }
    var playing by remember(player) { mutableStateOf(false) }
    var position by remember(player) { mutableLongStateOf(0L) }

    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val focus = remember {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setOnAudioFocusChangeListener { if (it < 0) playing = false }
            .build()
    }

    val maxStart = (duration - lengthSec * 1000L).coerceAtLeast(0L)
    val startMs = start.toLong().coerceIn(0L, maxStart)
    val endMs = (startMs + lengthSec * 1000L).coerceAtMost(duration)

    LaunchedEffect(player, playing) {
        if (!playing) {
            runCatching { if (player.isPlaying) player.pause() }
            audioManager.abandonAudioFocusRequest(focus)
            return@LaunchedEffect
        }
        audioManager.requestAudioFocus(focus)
        player.seekTo(start.toLong().coerceIn(0L, maxStart), MediaPlayer.SEEK_CLOSEST)
        player.start()
        val end = start.toLong().coerceIn(0L, maxStart) + lengthSec * 1000L
        // Solo mientras suena la vista previa
        while (player.isPlaying && player.currentPosition < end) {
            position = player.currentPosition.toLong()
            delay(100)
        }
        playing = false
    }
    DisposableEffect(player) { onDispose { audioManager.abandonAudioFocusRequest(focus) } }

    Text(t("Fragmento", "Clip"), modifier = Modifier.padding(top = 16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CLIP_LENGTHS_SEC.forEach { sec ->
            FilterChip(selected = lengthSec == sec, onClick = { playing = false; lengthSec = sec }, label = { Text("${sec}s") })
        }
    }
    Slider(
        value = startMs.toFloat(),
        onValueChange = { playing = false; start = it },
        valueRange = 0f..maxStart.toFloat().coerceAtLeast(1f)
    )
    Text("${clock(startMs)} – ${clock(endMs)}" + if (playing) "   ▶ ${clock(position)}" else "")
    OutlinedButton(onClick = { playing = !playing }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(if (playing) t("Detener", "Stop") else t("Escuchar fragmento", "Play clip"))
    }
    Spacer(modifier = Modifier.height(24.dp))
    Button(onClick = { onPicked(track, startMs, endMs) }, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Text(t("Usar este fragmento", "Use this clip"))
    }
}

private fun createPlayer(context: Context, uri: Uri): MediaPlayer = MediaPlayer().apply {
    try {
        setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        )
        setDataSource(context, uri)
        prepare()
    } catch (e: Exception) {
        release()
        throw e
    }
}

private fun clock(ms: Long): String = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

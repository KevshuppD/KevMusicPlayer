package com.kevshupp.kevmusicplayer.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.net.Uri
import com.kevshupp.kevmusicplayer.R
import com.kevshupp.kevmusicplayer.data.LyricLine
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput

private val audioFileInfoCache = android.util.LruCache<String, Pair<String, String>>(150)

fun getAudioFileInfo(context: android.content.Context, uriString: String?): Pair<String, String> {
    if (uriString.isNullOrEmpty()) return Pair("MP3", "320 kbps")
    val cached = audioFileInfoCache.get(uriString)
    if (cached != null) return cached

    var extension = "MP3"
    var bitrate = "320 kbps"
    try {
        val uri = Uri.parse(uriString)
        context.contentResolver.query(uri, arrayOf(android.provider.MediaStore.Audio.Media.DATA), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val dataIndex = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DATA)
                if (dataIndex != -1) {
                    val path = cursor.getString(dataIndex)
                    if (!path.isNullOrEmpty()) {
                        extension = path.substringAfterLast('.', "mp3").uppercase()
                    }
                }
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
    
    val retriever = android.media.MediaMetadataRetriever()
    try {
        val uri = Uri.parse(uriString)
        retriever.setDataSource(context, uri)
        val bitrateStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)
        if (!bitrateStr.isNullOrEmpty()) {
            val bitrateKbps = bitrateStr.toInt() / 1000
            bitrate = "$bitrateKbps kbps"
        }
    } catch (e: Exception) {
        e.printStackTrace()
    } finally {
        try {
            retriever.release()
        } catch (ex: Exception) {
            ex.printStackTrace()
        }
    }
    
    val result = Pair(extension, bitrate)
    audioFileInfoCache.put(uriString, result)
    return result
}

data class DetailedAudioFileInfo(
    val title: String,
    val album: String,
    val artist: String,
    val location: String,
    val type: String,
    val bitrate: String,
    val size: String
)

fun getDetailedAudioFileInfo(context: android.content.Context, uriString: String?): DetailedAudioFileInfo {
    var title = "Unknown Title"
    var album = "Unknown Album"
    var artist = "Unknown Artist"
    var location = "Unknown Location"
    var type = "MP3"
    var bitrate = "320 kbps"
    var size = "Unknown Size"

    if (uriString.isNullOrEmpty()) {
        return DetailedAudioFileInfo(title, album, artist, location, type, bitrate, size)
    }

    try {
        val uri = Uri.parse(uriString)
        context.contentResolver.query(
            uri,
            arrayOf(
                android.provider.MediaStore.Audio.Media.TITLE,
                android.provider.MediaStore.Audio.Media.ALBUM,
                android.provider.MediaStore.Audio.Media.ARTIST,
                android.provider.MediaStore.Audio.Media.DATA,
                android.provider.MediaStore.Audio.Media.SIZE
            ),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val titleIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.TITLE)
                val albumIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.ALBUM)
                val artistIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.ARTIST)
                val dataIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DATA)
                val sizeIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.SIZE)

                if (titleIdx != -1) title = cursor.getString(titleIdx) ?: "Unknown Title"
                if (albumIdx != -1) album = cursor.getString(albumIdx) ?: "Unknown Album"
                if (artistIdx != -1) artist = cursor.getString(artistIdx) ?: "Unknown Artist"
                if (dataIdx != -1) {
                    val path = cursor.getString(dataIdx)
                    if (!path.isNullOrEmpty()) {
                        location = path
                        type = path.substringAfterLast('.', "mp3").uppercase()
                        
                        val file = java.io.File(path)
                        if (file.exists()) {
                            val bytes = file.length()
                            size = formatFileSize(bytes)
                        }
                    }
                }
                if (size == "Unknown Size" && sizeIdx != -1) {
                    val bytes = cursor.getLong(sizeIdx)
                    if (bytes > 0) {
                        size = formatFileSize(bytes)
                    }
                }
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }

    val retriever = android.media.MediaMetadataRetriever()
    try {
        val uri = Uri.parse(uriString)
        retriever.setDataSource(context, uri)
        val bitrateStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)
        if (!bitrateStr.isNullOrEmpty()) {
            val bitrateKbps = bitrateStr.toInt() / 1000
            bitrate = "$bitrateKbps kbps"
        }
        if (title == "Unknown Title") {
            title = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE) ?: "Unknown Title"
        }
        if (album == "Unknown Album") {
            album = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "Unknown Album"
        }
        if (artist == "Unknown Artist") {
            artist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Unknown Artist"
        }
    } catch (e: Exception) {
        e.printStackTrace()
    } finally {
        try {
            retriever.release()
        } catch (ex: Exception) {
            ex.printStackTrace()
        }
    }

    return DetailedAudioFileInfo(title, album, artist, location, type, bitrate, size)
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
    return String.format(java.util.Locale.US, "%.2f %s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
}


@Composable
fun ScrollingLyricsView(
    lyricLines: List<LyricLine>,
    positionMs: Long,
    songTitle: String = "",
    songArtist: String = "",
    translatedLines: Map<Long, String>? = null,
    isTranslating: Boolean = false,
    onTranslateClick: () -> Unit = {},
    onTranslateLongClick: () -> Unit = {},
    onLineClick: (Long) -> Unit,
    onEditClick: () -> Unit,
    onSearchOnlineClick: () -> Unit,
    isSearchingOnline: Boolean,
    isInstrumental: Boolean = false,
    onMarkInstrumentalClick: () -> Unit = {},
    onSwipeLeft: () -> Unit = {},
    onSwipeRight: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val listState = remember(songTitle + songArtist) { LazyListState() }
    val context = LocalContext.current
    val systemLang = remember { context.resources.configuration.locales[0].language }
    val getLocalized = { es: String, en: String ->
        if (systemLang == "es") es else en
    }
    
    val activeIndex = remember(lyricLines, positionMs) {
        lyricLines.indexOfLast { positionMs >= it.timeMs }.coerceAtLeast(0)
    }

    val disableAnimations = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current
    LaunchedEffect(activeIndex) {
        if (lyricLines.isNotEmpty() && activeIndex >= 0) {
            if (disableAnimations) {
                listState.scrollToItem(activeIndex)
            } else {
                listState.animateScrollToItem(activeIndex)
            }
        }
    }

    var totalDragX by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(32.dp))
            .background(Color.Black.copy(alpha = 0.75f))
            .pointerInput(songTitle + songArtist) {
                detectHorizontalDragGestures(
                    onDragStart = { totalDragX = 0f },
                    onDragEnd = {
                        if (totalDragX < -90f) {
                            onSwipeLeft()
                        } else if (totalDragX > 90f) {
                            onSwipeRight()
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        totalDragX += dragAmount
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        if (lyricLines.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(24.dp)
            ) {
                if (isSearchingOnline) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = getLocalized("Cargando letras...", "Loading lyrics..."),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                } else if (isInstrumental) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(64.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = getLocalized("Pista Instrumental", "Instrumental Track"),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = getLocalized("Esta canción ha sido marcada como instrumental (sin letra).", "This song has been marked as instrumental (no lyrics)."),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(
                        onClick = onSearchOnlineClick,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(getLocalized("Buscar Letras de nuevo", "Search Lyrics Again"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                } else {
                    Icon(
                        imageVector = Icons.Rounded.InterpreterMode,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(54.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.no_lyrics),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = onSearchOnlineClick,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.find_lyrics), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }

                        OutlinedButton(
                            onClick = onMarkInstrumentalClick,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.3f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(getLocalized("Marcar como Instrumental", "Mark as Instrumental"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 150.dp, bottom = 300.dp, start = 24.dp, end = 24.dp),
                verticalArrangement = Arrangement.spacedBy(28.dp)
            ) {
                itemsIndexed(
                    items = lyricLines,
                    key = { index, line -> "${line.timeMs}_$index" },
                    contentType = { _, _ -> "lyric_line" }
                ) { index, line ->
                    val isActive = index == activeIndex
                    val translatedText = translatedLines?.get(line.timeMs)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onLineClick(line.timeMs) }
                            .graphicsLayer {
                                val distance = Math.abs(index - activeIndex)
                                alpha = if (isActive) 1f else (0.4f - (distance * 0.05f)).coerceAtLeast(0.1f)
                                scaleX = if (isActive) 1.05f else 1f
                                scaleY = if (isActive) 1.05f else 1f
                            },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = line.text,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Bold,
                            color = if (isActive) MaterialTheme.colorScheme.primary else Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (translatedText != null && !translatedText.trim().equals(line.text.trim(), ignoreCase = true)) {
                            Text(
                                text = translatedText,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.5f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 4.dp).fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // Buttons Layer (Floating)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (isTranslating) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = Color.Black,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                if (translatedLines != null) MaterialTheme.colorScheme.primary 
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            )
                            .combinedClickable(
                                onClick = onTranslateClick,
                                onLongClick = onTranslateLongClick
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Translate,
                            contentDescription = stringResource(R.string.translate_lyrics),
                            tint = if (translatedLines != null) Color.Black else Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onEditClick,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Edit Lyrics",
                        tint = Color.White
                    )
                }

                IconButton(
                    onClick = onSearchOnlineClick,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = "Search Online",
                        tint = Color.White
                    )
                }
            }
        }

        // Song Title and Artist Header overlay (drawn on top of everything inside the Box)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(
                    // Opaque behind the text (lyrics used to show through the artist line); fades only in the last stretch
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.97f),
                        0.75f to Color.Black.copy(alpha = 0.95f),
                        1f to Color.Transparent
                    )
                )
                .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = songTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = songArtist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private val HANGUL_REGEX = Regex("[\\uAC00-\\uD7A3\\u1100-\\u11FF\\u3130-\\u318F]")
private val KANA_REGEX = Regex("[\\u3040-\\u309F\\u30A0-\\u30FF]")
private val NON_LATIN_WORD_REGEX = Regex("[^a-záéíóúüñâêîôûàèìòùçãõ]")

fun detectLanguage(text: String): String {
    // 1. Instant check for Korean Hangul characters
    if (text.contains(HANGUL_REGEX)) {
        return "ko"
    }
    // 2. Instant check for Japanese characters (Hiragana and Katakana)
    if (text.contains(KANA_REGEX)) {
        return "ja"
    }

    val words = text.lowercase(java.util.Locale.ROOT)
        .split(NON_LATIN_WORD_REGEX)
        .filter { it.isNotBlank() }
    
    val esWords = setOf("el", "la", "los", "las", "un", "una", "y", "en", "que", "de", "con", "por", "para", "como", "me", "te", "se", "lo", "mi", "tu")
    val enWords = setOf("the", "and", "of", "to", "a", "in", "is", "you", "that", "it", "he", "was", "for", "on", "are", "as", "with", "his", "they", "i", "your", "my", "me")
    val frWords = setOf("le", "la", "les", "et", "en", "un", "une", "des", "que", "qui", "dans", "pour", "par", "avec", "je", "tu", "il", "elle", "nous", "vous", "ils", "elles", "est", "sont")
    val ptWords = setOf("o", "a", "os", "as", "e", "em", "um", "uma", "que", "com", "por", "para", "como", "eu", "tu", "ele", "ela", "nós", "vós", "eles", "elas", "é", "são")
    
    var esScore = 0
    var enScore = 0
    var frScore = 0
    var ptScore = 0
    
    words.forEach { word ->
        if (esWords.contains(word)) esScore++
        if (enWords.contains(word)) enScore++
        if (frWords.contains(word)) frScore++
        if (ptWords.contains(word)) ptScore++
    }
    
    val max = maxOf(esScore, enScore, frScore, ptScore)
    return when {
        max == 0 -> "en" // Default to english if no words match
        max == esScore -> "es"
        max == enScore -> "en"
        max == frScore -> "fr"
        max == ptScore -> "pt"
        else -> "en"
    }
}

@Composable
fun FFTVisualizer(
    fftData: FloatArray,
    hasAudioPermission: Boolean,
    audioSessionId: Int,
    waveColor: Color,
    modifier: Modifier = Modifier
) {
    val barWidth = 6.dp
    val barSpacing = 4.dp
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val count = fftData.size
        val totalWidth = (barWidth.toPx() * count) + (barSpacing.toPx() * (count - 1))
        val startX = (size.width - totalWidth) / 2

        for (i in 0 until count) {
            val rawVal = fftData.getOrElse(i) { 0f }
            val value = if (hasAudioPermission && audioSessionId != 0) {
                (rawVal * 2.5f).coerceIn(2f, 150f)
            } else {
                rawVal.coerceIn(2f, 150f)
            }

            val barHeight = (value / 150f) * size.height
            val x = startX + i * (barWidth.toPx() + barSpacing.toPx())
            val y = (size.height - barHeight) / 2

            drawRoundRect(
                color = waveColor.copy(alpha = 0.85f),
                topLeft = androidx.compose.ui.geometry.Offset(x, y),
                size = androidx.compose.ui.geometry.Size(barWidth.toPx(), barHeight.coerceAtLeast(4f)),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth.toPx() / 2)
            )
        }
    }
}

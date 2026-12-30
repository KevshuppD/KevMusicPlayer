package com.kevshupp.kevmusicplayer.playback

import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import com.kevshupp.kevmusicplayer.data.alarm.AlarmActivity
import com.kevshupp.kevmusicplayer.data.alarm.MusicAlarm
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.kevshupp.kevmusicplayer.R
import com.kevshupp.kevmusicplayer.data.AppDatabase
import com.kevshupp.kevmusicplayer.data.PreferenceConstants
import com.kevshupp.kevmusicplayer.data.TelemetryLogger
import com.kevshupp.kevmusicplayer.playback.managers.AudioEffectsManager
import com.kevshupp.kevmusicplayer.playback.managers.AudioFocusHelper
import com.kevshupp.kevmusicplayer.playback.managers.VolumeFadeHelper
import com.kevshupp.kevmusicplayer.playback.managers.WidgetStateHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.pow

@Suppress("DEPRECATION")
class PlaybackService : MediaLibraryService() {
    private var mediaLibrarySession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + TelemetryLogger.getExceptionHandler("PlaybackService_Scope"))
    private var playWhenRestored = false
    private var isRestoring = false
    private var missingFileStreak = 0
    private var skipToNextWhenRestored = false
    private var skipToPrevWhenRestored = false
    private var playerListener: Player.Listener? = null

    private var currentReplayGainFactor: Float = 1f

    private val audioFocusHelper: AudioFocusHelper by lazy {
        AudioFocusHelper(
            context = this,
            playerProvider = { mediaLibrarySession?.player as? ExoPlayer },
            getReplayGainFactor = { currentReplayGainFactor },
            isFadingIn = { volumeFadeHelper.isFadingIn }
        )
    }

    private val audioEffectsManager by lazy {
        AudioEffectsManager(this)
    }

    private val widgetStateHelper by lazy {
        WidgetStateHelper(this, serviceScope)
    }

    private var remoteControlServer: com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer? = null
    private var cloudDevices: com.kevshupp.kevmusicplayer.data.cloud.CloudDevices? = null

    private val volumeFadeHelper: VolumeFadeHelper by lazy {
        VolumeFadeHelper(
            context = this,
            scope = serviceScope,
            getReplayGainFactor = { currentReplayGainFactor * audioFocusHelper.duckFactor }
        )
    }

    companion object {
        const val CHANNEL_ID = "playback_channel"
        private const val MAX_MISSING_FILE_STREAK = 10

        /** Reproducciones ya guardadas en Room (id, fecha): el ViewModel solo las refleja en memoria. */
        val playCounted = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Long, Long>>(extraBufferCapacity = 32)
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannelIfNeeded()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                30_000,  // minBufferMs (30s)
                90_000,  // maxBufferMs (90s)
                2_000,   // bufferForPlaybackMs (2.0s)
                4_000    // bufferForPlaybackAfterRebufferMs (4.0s)
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }.setEnableAudioTrackPlaybackParams(true)

        val settingsPrefs = PreferenceConstants.getSettingsPrefs(this)
        val pauseOnNoisy = settingsPrefs.getBoolean(PreferenceConstants.KEY_PAUSE_ON_HEADPHONE_UNPLUG, true)
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setMp3ExtractorFlags(
                Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING or Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING
            )
            .setAdtsExtractorFlags(
                AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING
            )

        // Canciones bajo demanda (kmpremote://deezer/<id>): el cargador espera a que el bot entregue el archivo
        val appContext = applicationContext
        val dataSourceFactory = androidx.media3.datasource.ResolvingDataSource.Factory(
            androidx.media3.datasource.DefaultDataSource.Factory(this)
        ) { spec ->
            val deezerId = OnDemandTracks.deezerIdOf(spec.uri) ?: return@Factory spec
            val file = kotlinx.coroutines.runBlocking { OnDemandTracks.ensureFile(appContext, deezerId) }
            spec.withUri(Uri.fromFile(file))
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                false // handle audio focus manually
            )
            .setHandleAudioBecomingNoisy(pauseOnNoisy)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        // Salida de audio elegida en Dispositivos (altavoz, Bluetooth, cable)
        com.kevshupp.kevmusicplayer.data.AudioOutputs.start(this)
        com.kevshupp.kevmusicplayer.data.AudioOutputs.applyPreferred = { device -> player.setPreferredAudioDevice(device) }
        com.kevshupp.kevmusicplayer.data.AudioOutputs.reapply()

        serviceScope.launch {
            restorePlaybackState(player)
        }

        volumeFadeHelper.startFadeCheckLoop(player)

        val eqPrefs = PreferenceConstants.getEqualizerPrefs(this)
        eqPrefs.registerOnSharedPreferenceChangeListener(eqPrefsListener)
        settingsPrefs.registerOnSharedPreferenceChangeListener(settingsPrefsListener)

        playerListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val title = mediaItem?.mediaMetadata?.title?.toString() ?: ""
                val artist = mediaItem?.mediaMetadata?.artist?.toString() ?: ""
                val uriString = mediaItem?.requestMetadata?.mediaUri?.toString()

                TelemetryLogger.logInfo(
                    this@PlaybackService,
                    "Playback_Transition",
                    "Transition to: $title - $artist, uri: $uriString, reason: $reason, activeSessionId: ${player.audioSessionId}, volume: ${player.volume}"
                )

                widgetStateHelper.updateWidgetState(title, artist, player.isPlaying, uriString)
                applyReplayGain(mediaItem)

                val sessionId = player.audioSessionId
                if (sessionId != 0 && audioEffectsManager.currentAudioSessionId != sessionId) {
                    TelemetryLogger.logInfo(
                        this@PlaybackService,
                        "Playback_Transition",
                        "Setting up audio effects on transition for session $sessionId"
                    )
                    audioEffectsManager.setupAudioEffects(sessionId)
                }

                onTrackChangedForStats(player, mediaItem, reason)
                prefetchOnDemand(player)

                savePlaybackState(player)
                checkNotificationUpToDate(player)
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                val title = mediaMetadata.title?.toString() ?: ""
                val artist = mediaMetadata.artist?.toString() ?: ""
                val uriString = player.currentMediaItem?.requestMetadata?.mediaUri?.toString()
                Log.d("WidgetDebug", "Metadata loaded: $title - $artist, uri: $uriString")
                widgetStateHelper.updateWidgetState(title, artist, player.isPlaying, uriString)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val title = player.currentMediaItem?.mediaMetadata?.title?.toString() ?: ""
                val artist = player.currentMediaItem?.mediaMetadata?.artist?.toString() ?: ""
                val uriString = player.currentMediaItem?.requestMetadata?.mediaUri?.toString()

                TelemetryLogger.logInfo(
                    this@PlaybackService,
                    "Playback_State",
                    "Is playing changed to $isPlaying for: $title - $artist, volume: ${player.volume}"
                )

                widgetStateHelper.updateWidgetState(title, artist, isPlaying, uriString)

                if (isPlaying) commitPendingPlay(player)

                if (isPlaying) {
                    audioFocusHelper.requestAudioFocus()
                    volumeFadeHelper.startFadeCheckLoop(player)
                    volumeFadeHelper.startPlaybackWatchdogLoop(player)
                } else {
                    // En pausa no hay nada que vigilar: no se despierta el procesador cada pocos segundos
                    volumeFadeHelper.stopPlaybackWatchdogLoop()
                }
                savePlaybackState(player)
            }

            override fun onPlaybackStateChanged(state: Int) {
                val stateStr = when (state) {
                    Player.STATE_IDLE -> "STATE_IDLE"
                    Player.STATE_BUFFERING -> "STATE_BUFFERING"
                    Player.STATE_READY -> "STATE_READY"
                    Player.STATE_ENDED -> "STATE_ENDED"
                    else -> "UNKNOWN ($state)"
                }
                if (state == Player.STATE_READY) missingFileStreak = 0
                TelemetryLogger.logInfo(
                    this@PlaybackService,
                    "Playback_StateChanged",
                    "Playback state -> $stateStr | isPlaying=${player.isPlaying}, playWhenReady=${player.playWhenReady}, suppressionReason=${player.playbackSuppressionReason}, pos=${player.currentPosition}"
                )
                savePlaybackState(player)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && alarmRinging) {
                    alarmRinging = false
                    com.kevshupp.kevmusicplayer.data.remote.PcRemote.localOnly = false
                    AlarmActivity.dismiss(this@PlaybackService)
                    player.setAudioAttributes(audioAttributes(C.USAGE_MEDIA), false)
                    player.repeatMode = Player.REPEAT_MODE_OFF
                }
                val reasonStr = when (reason) {
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "USER_REQUEST"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "AUDIO_BECOMING_NOISY"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_MEDIA_ITEM"
                    else -> "REASON_$reason"
                }
                TelemetryLogger.logInfo(
                    this@PlaybackService,
                    "Playback_PlayWhenReady",
                    "playWhenReady -> $playWhenReady (reason: $reasonStr) | isPlaying=${player.isPlaying}, pos=${player.currentPosition}"
                )
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                val reasonStr = when (reason) {
                    Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> "AUTO_TRANSITION"
                    Player.DISCONTINUITY_REASON_SEEK -> "SEEK"
                    Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT -> "SEEK_ADJUSTMENT"
                    Player.DISCONTINUITY_REASON_SKIP -> "SKIP"
                    Player.DISCONTINUITY_REASON_REMOVE -> "REMOVE"
                    Player.DISCONTINUITY_REASON_INTERNAL -> "INTERNAL"
                    else -> "REASON_$reason"
                }
                TelemetryLogger.logInfo(
                    this@PlaybackService,
                    "Playback_Discontinuity",
                    "Position discontinuity ($reasonStr): from ${oldPosition.positionMs}ms to ${newPosition.positionMs}ms"
                )
                // El bucle del crossfade duerme hasta acercarse al final: tras un salto manual de posición recalcula
                if (reason == Player.DISCONTINUITY_REASON_SEEK && player.isPlaying) {
                    volumeFadeHelper.startFadeCheckLoop(player)
                }
                savePlaybackState(player)
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                savePlaybackState(player)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                // Queue edits (add, remove, reorder) don't fire any of the other callbacks
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    savePlaybackState(player)
                    prefetchOnDemand(player)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId != 0) {
                    TelemetryLogger.logInfo(
                        this@PlaybackService,
                        "Playback_AudioSession",
                        "Audio session ID changed to: $audioSessionId (current stored session: ${audioEffectsManager.currentAudioSessionId})"
                    )
                    audioEffectsManager.setupAudioEffects(audioSessionId)
                    val prefs = PreferenceConstants.getPlaybackPrefs(this@PlaybackService)
                    prefs.edit().putInt(PreferenceConstants.KEY_AUDIO_SESSION_ID, audioSessionId).apply()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e("PlaybackService", "ExoPlayer error: ${error.message}", error)
                TelemetryLogger.logError(
                    this@PlaybackService,
                    "ExoPlayer_Error",
                    "ErrorCodeName: ${error.errorCodeName}, ErrorCode: ${error.errorCode}",
                    error
                )

                val locale = resources.configuration.locales[0]
                val targetLang = locale.language
                val songTitle = player.currentMediaItem?.mediaMetadata?.title?.toString() ?: ""
                val msg = if (targetLang == "es") {
                    if (songTitle.isNotEmpty()) "No se pudo reproducir: $songTitle" else "Error al reproducir la pista"
                } else {
                    if (songTitle.isNotEmpty()) "Could not play: $songTitle" else "Error playing track"
                }

                serviceScope.launch(Dispatchers.Main) {
                    val isAudioSinkIssue = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED

                    if (isAudioSinkIssue) {
                        try {
                            val currentPos = player.currentPosition
                            player.prepare()
                            player.seekTo(currentPos)
                            player.play()
                            return@launch
                        } catch (e: Exception) {
                            Log.w("PlaybackService", "Soft recovery failed, skipping to next track: ${e.message}")
                        }
                    }

                    if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) {
                        // The file is gone (moved, deleted, or MediaStore re-indexed the card with new ids):
                        // drop it from the queue so it is not retried, and warn once instead of once per song
                        missingFileStreak++
                        val deadIndex = player.currentMediaItemIndex
                        if (deadIndex in 0 until player.mediaItemCount) {
                            player.removeMediaItem(deadIndex)
                        }
                        if (missingFileStreak == 1) {
                            Toast.makeText(this@PlaybackService, msg, Toast.LENGTH_LONG).show()
                        }
                        if (player.mediaItemCount > 0 && missingFileStreak < MAX_MISSING_FILE_STREAK) {
                            player.prepare()
                            player.play()
                        } else {
                            val staleMsg = if (targetLang == "es") {
                                "Las canciones de la cola ya no existen. Vuelve a escanear la biblioteca."
                            } else {
                                "The queued songs no longer exist. Rescan your library."
                            }
                            Toast.makeText(this@PlaybackService, staleMsg, Toast.LENGTH_LONG).show()
                            player.pause()
                        }
                        return@launch
                    }

                    val isOnDemand = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(OnDemandTracks::isRemoteId) == true
                    val reason = generateSequence(error.cause) { it.cause }.firstOrNull { it is java.io.IOException }?.message
                    Toast.makeText(
                        this@PlaybackService,
                        if (isOnDemand && reason != null) "$msg ($reason)" else msg,
                        Toast.LENGTH_LONG
                    ).show()
                    if (player.hasNextMediaItem()) {
                        player.seekToNextMediaItem()
                        player.prepare()
                        player.play()
                    }
                }
            }
        }
        player.addListener(playerListener!!)
        serviceScope.launch {
            OnDemandTracks.savedToLibrary.collect { (deezerId, localId) -> swapToLocal(player, deezerId, localId) }
        }

        val analyticsListener = object : AnalyticsListener {
            override fun onAudioSinkError(
                eventTime: AnalyticsListener.EventTime,
                audioSinkError: Exception
            ) {
                TelemetryLogger.logError(
                    this@PlaybackService,
                    "Playback_AudioSinkError",
                    "AudioSink rendering error: ${audioSinkError.localizedMessage}. Attempting soft recovery...",
                    audioSinkError
                )

                serviceScope.launch(Dispatchers.Main) {
                    try {
                        if (player.isPlaying || player.playWhenReady) {
                            val currentPos = player.currentPosition
                            player.prepare()
                            player.seekTo(currentPos)
                            player.play()
                        }
                    } catch (e: Exception) {
                        Log.w("PlaybackService", "Failed AudioSink auto-recovery: ${e.message}")
                    }
                }
            }

            override fun onAudioCodecError(
                eventTime: AnalyticsListener.EventTime,
                audioCodecError: Exception
            ) {
                TelemetryLogger.logError(
                    this@PlaybackService,
                    "Playback_AudioCodecError",
                    "AudioCodec error: ${audioCodecError.localizedMessage}",
                    audioCodecError
                )
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long
            ) {
                TelemetryLogger.logError(
                    this@PlaybackService,
                    "Playback_AudioUnderrun",
                    "Audio underrun detected: bufferSize=$bufferSize, bufferSizeMs=$bufferSizeMs, elapsedSinceLastFeedMs=$elapsedSinceLastFeedMs"
                )
                if ((elapsedSinceLastFeedMs > bufferSizeMs + 100L || elapsedSinceLastFeedMs > 1500L) && (player.isPlaying || player.playWhenReady)) {
                    TelemetryLogger.logWarn(
                        this@PlaybackService,
                        "Playback_AudioUnderrun",
                        "AudioSink starved ($elapsedSinceLastFeedMs ms elapsed > $bufferSizeMs ms buffer). Auto-recovering ExoPlayer pipeline..."
                    )
                    serviceScope.launch(Dispatchers.Main) {
                        try {
                            val currentPos = player.currentPosition
                            player.seekTo(currentPos)
                            player.prepare()
                            player.play()
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }
        }
        player.addAnalyticsListener(analyticsListener)

        val callback = object : MediaLibrarySession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo
            ): MediaSession.ConnectionResult {
                val connectionResult = super.onConnect(session, controller)
                val sessionCommands = connectionResult.availableSessionCommands.buildUpon()
                sessionCommands.add(SessionCommand("ACTION_SKIP_NEXT", android.os.Bundle.EMPTY))
                sessionCommands.add(SessionCommand("ACTION_SKIP_PREV", android.os.Bundle.EMPTY))

                val sessionPlayer = session.player
                val title = sessionPlayer.currentMediaItem?.mediaMetadata?.title?.toString() ?: ""
                val artist = sessionPlayer.currentMediaItem?.mediaMetadata?.artist?.toString() ?: ""
                val uriString = sessionPlayer.currentMediaItem?.requestMetadata?.mediaUri?.toString()
                this@PlaybackService.widgetStateHelper.updateWidgetState(title, artist, sessionPlayer.isPlaying, uriString)

                return MediaSession.ConnectionResult.accept(
                    sessionCommands.build(),
                    connectionResult.availablePlayerCommands
                )
            }

            /** Sonando en un PC: siguiente, anterior y reproducir de la notificación, los auriculares o el widget van allí. */
            @Deprecated("Deprecated in Java")
            override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
                val pc = com.kevshupp.kevmusicplayer.data.remote.PcRemote
                val fromOutside = controller.packageName != packageName || session.isMediaNotificationController(controller)
                val sent = when (playerCommand) {
                    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> pc.interceptSkip(true)
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> pc.interceptSkip(false)
                    Player.COMMAND_PLAY_PAUSE -> fromOutside && pc.interceptToggle()
                    else -> false
                }
                return if (sent) SessionResult.RESULT_INFO_SKIPPED else SessionResult.RESULT_SUCCESS
            }

            override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
                if (session.isMediaNotificationController(controller)) {
                    TelemetryLogger.logWarn(this@PlaybackService, "Playback_Notification", "Media notification controller disconnected")
                }
            }

            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val rootItem = MediaItem.Builder()
                    .setMediaId("ROOT_ID")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setTitle(getString(R.string.app_name))
                            .build()
                    )
                    .build()
                return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
            }

            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): ListenableFuture<MutableList<MediaItem>> {
                val updatedItems = mediaItems.map { item ->
                    val resolvedUri = item.requestMetadata.mediaUri
                        ?: item.localConfiguration?.uri
                        ?: Uri.parse("content://media/external/audio/media/${item.mediaId}")
                    item.buildUpon()
                        .setUri(resolvedUri)
                        .setMediaMetadata(item.mediaMetadata)
                        .setRequestMetadata(item.requestMetadata)
                        .build()
                }.toMutableList()
                return Futures.immediateFuture(updatedItems)
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: android.os.Bundle
            ): ListenableFuture<SessionResult> {
                val exoplayer = session.player as? ExoPlayer
                if (exoplayer != null) {
                    when (customCommand.customAction) {
                        "ACTION_SKIP_NEXT" -> {
                            if (!com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptSkip(true)) volumeFadeHelper.performManualSkip(exoplayer, next = true)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        "ACTION_SKIP_PREV" -> {
                            if (!com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptSkip(false)) volumeFadeHelper.performManualSkip(exoplayer, next = false)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
        }

        val intent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = intent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        com.kevshupp.kevmusicplayer.data.cast.CastController.bindPlayer(this, player)
        com.kevshupp.kevmusicplayer.data.remote.PcRemote.bindPlayer(player)
        com.kevshupp.kevmusicplayer.data.remote.PcRemote.findSong = { title, artist -> cloudDevices?.find(title, artist) }
        com.kevshupp.kevmusicplayer.data.cast.CastController.onRepeated = {
            pendingPlayId = player.currentMediaItem?.mediaId
            commitPendingPlay(player)
        }
        // Al empezar o terminar una transmisión se recalcula la notificación para entrar o salir del primer plano
        serviceScope.launch(Dispatchers.Main) {
            var wasCasting = false
            com.kevshupp.kevmusicplayer.data.cast.CastController.state.collect { st ->
                val casting = st.device != null
                // Una canción elegida en pausa que arranca directamente en la TV no pasa por onIsPlayingChanged
                if (casting && !wasCasting) {
                    commitPendingPlay(player)
                    // Con la cola restaurada sin preparar (IDLE), Media3 quita la notificación y el primer plano
                    if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
                }
                if (casting != wasCasting) {
                    wasCasting = casting
                    runCatching { triggerNotificationUpdate() }
                }
            }
        }
        // Al conectar o irse un PC o un invitado se entra o sale del primer plano
        serviceScope.launch(Dispatchers.Main) {
            kotlinx.coroutines.flow.combine(
                com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.handoffTargets,
                com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.connectedClients,
                com.kevshupp.kevmusicplayer.data.together.TogetherController.state
            ) { _, _, _ -> hasRemoteControllers() }
                .distinctUntilChanged()
                .drop(1)
                .collect { runCatching { triggerNotificationUpdate() } }
        }
        val sessionBuilder = MediaLibrarySession.Builder(this, player, callback)
        if (pendingIntent != null) {
            sessionBuilder.setSessionActivity(pendingIntent)
        }
        mediaLibrarySession = sessionBuilder.build()
        updateRemoteControlServer()
        // Ver y controlar la reproducción desde otros dispositivos con la misma cuenta, sin conexión directa
        cloudDevices = com.kevshupp.kevmusicplayer.data.cloud.CloudDevices(
            this,
            serviceScope,
            playerProvider = { mediaLibrarySession?.player },
            onSkip = { next ->
                (mediaLibrarySession?.player as? ExoPlayer)?.let { volumeFadeHelper.performManualSkip(it, next = next) }
            }
        ).also { it.start() }

        val defaultNotificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.playback_notification_channel_name)
            .build()
        // Envuelve el proveedor para saber qué canción mostró la notificación por última vez
        // (ver checkNotificationUpToDate)
        setMediaNotificationProvider(object : MediaNotification.Provider by defaultNotificationProvider {
            override fun createNotification(
                mediaSession: MediaSession,
                mediaButtonPreferences: com.google.common.collect.ImmutableList<androidx.media3.session.CommandButton>,
                actionFactory: MediaNotification.ActionFactory,
                onNotificationChangedCallback: MediaNotification.Provider.Callback
            ): MediaNotification {
                lastNotifiedMediaId = mediaSession.player.currentMediaItem?.mediaId
                // La carátula llega después por este callback; también hay que repostearla a mano
                // si el sistema ignora startForeground (ver onUpdateNotification)
                val callback = MediaNotification.Provider.Callback { updated ->
                    lastMediaNotification = updated
                    // Media3 publica este aviso tardío sin pasar por onUpdateNotification: en pausa saldría del
                    // primer plano aunque haga falta (ver keepForeground). Se rehace por el camino normal
                    if (keepForeground()) {
                        mainHandler.post { runCatching { triggerNotificationUpdate() } }
                    } else {
                        onNotificationChangedCallback.onNotificationChanged(updated)
                        repostNotificationIfRestricted()
                    }
                }
                return defaultNotificationProvider.createNotification(
                    mediaSession, mediaButtonPreferences, actionFactory, callback
                ).also { lastMediaNotification = it }
            }
        })

        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(bluetoothReceiver, filter)
        }

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, null)
    }

    private var saveStateJob: kotlinx.coroutines.Job? = null

    @Volatile private var lastNotifiedMediaId: String? = null
    private var notificationCheckJob: kotlinx.coroutines.Job? = null

    /**
     * La notificación la genera Media3 por su cuenta; se observó que podía quedarse en una canción
     * anterior mientras la app mostraba la correcta. Tras cada cambio de pista se comprueba que la
     * notificación ya se reconstruyó con la canción actual y, si no, se fuerza y se registra.
     */
    private fun checkNotificationUpToDate(player: Player) {
        notificationCheckJob?.cancel()
        notificationCheckJob = serviceScope.launch {
            kotlinx.coroutines.delay(2500)
            val currentId = player.currentMediaItem?.mediaId ?: return@launch
            if (!player.isPlaying || currentId == lastNotifiedMediaId) return@launch
            TelemetryLogger.logWarn(
                this@PlaybackService,
                "Playback_Notification",
                "Notification stale: shows $lastNotifiedMediaId, playing $currentId (isPlaying=${player.isPlaying}). Forcing update"
            )
            try { triggerNotificationUpdate() } catch (e: Exception) { e.printStackTrace() }
        }
    }

    // The service is the only writer of the queue/position keys (it is alive in foreground and background).
    // The shuffle flag belongs to the ViewModel, which owns the app's own shuffle mode.
    private fun savePlaybackState(player: Player) {
        saveStateJob?.cancel()
        saveStateJob = serviceScope.launch {
            kotlinx.coroutines.delay(300) // Debounce bursts of player events into a single write
            val currentItem = player.currentMediaItem
            val id = currentItem?.mediaId?.toLongOrNull() ?: -1L
            if (id == -1L) return@launch
            val position = player.currentPosition
            val activeIndex = player.currentMediaItemIndex

            val mediaIds = ArrayList<String>(player.mediaItemCount)
            for (i in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(i)
                mediaIds.add(item.mediaId)
            }

            withContext(Dispatchers.IO) {
                val mediaIdsString = mediaIds.joinToString(",")
                PreferenceConstants.getPlaybackPrefs(this@PlaybackService).edit()
                    .putLong(PreferenceConstants.KEY_LAST_SONG_ID, id)
                    .putLong(PreferenceConstants.KEY_LAST_POSITION, position)
                    .putInt(PreferenceConstants.KEY_LAST_ACTIVE_INDEX, activeIndex)
                    .putString(PreferenceConstants.KEY_LAST_QUEUE_IDS, mediaIdsString)
                    .apply()
            }
        }
    }

    private suspend fun restorePlaybackState(player: Player) {
        if (isRestoring || player.mediaItemCount > 0) return
        isRestoring = true
        try {
            val prefs = PreferenceConstants.getPlaybackPrefs(this)
            // The saved shuffle flag is the app's own mode: the queue was already stored in shuffled order,
            // so ExoPlayer's shuffle must stay off or the order would be scrambled a second time
            player.shuffleModeEnabled = false

            val lastSongId = prefs.getLong(PreferenceConstants.KEY_LAST_SONG_ID, -1L)
            val lastPosition = prefs.getLong(PreferenceConstants.KEY_LAST_POSITION, 0L)
            val lastActiveIndex = prefs.getInt(PreferenceConstants.KEY_LAST_ACTIVE_INDEX, 0)
            val lastQueueIdsString = prefs.getString(PreferenceConstants.KEY_LAST_QUEUE_IDS, null)

            val (mediaItems, targetIndex, targetPosition) = withContext(Dispatchers.IO) {
                val database = AppDatabase.getDatabase(this@PlaybackService)
                val audioDao = database.audioDao()
                // Lyrics are not needed to rebuild the queue
                val localAudioFiles = audioDao.getAllAudioFilesLightweight()
                val songsMap = localAudioFiles.associateBy { it.id }

                val items = mutableListOf<MediaItem>()
                var computedIndex = lastActiveIndex
                var computedPosition = lastPosition

                if (lastSongId != -1L) {
                    if (!lastQueueIdsString.isNullOrEmpty()) {
                        val idStrings = lastQueueIdsString.split(",")
                        idStrings.forEach { idStr ->
                            val idLong = idStr.toLongOrNull()
                            if (idLong != null) {
                                val song = songsMap[idLong] ?: OnDemandTracks.audioFileFor(this@PlaybackService, idLong)
                                if (song != null) {
                                    val trackUri = Uri.parse(song.uriString)
                                    val mediaItem = MediaItem.Builder()
                                        .setMediaId(song.id.toString())
                                        .setUri(trackUri)
                                        .setRequestMetadata(
                                            MediaItem.RequestMetadata.Builder()
                                                .setMediaUri(trackUri)
                                                .build()
                                        )
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle(song.title)
                                                .setArtist(song.artist)
                                                .setAlbumTitle(song.album)
                                                .setIsPlayable(true)
                                                .setIsBrowsable(false)
                                                .build()
                                        )
                                        .build()
                                    items.add(mediaItem)
                                }
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        val song = songsMap[lastSongId]
                        if (song != null) {
                            val trackUri = Uri.parse(song.uriString)
                            val mediaItem = MediaItem.Builder()
                                .setMediaId(song.id.toString())
                                .setUri(trackUri)
                                .setRequestMetadata(
                                    MediaItem.RequestMetadata.Builder()
                                        .setMediaUri(trackUri)
                                        .build()
                                        )
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle(song.title)
                                        .setArtist(song.artist)
                                        .setAlbumTitle(song.album)
                                        .setIsPlayable(true)
                                        .setIsBrowsable(false)
                                        .build()
                                )
                                .build()
                            items.add(mediaItem)
                            computedIndex = 0
                        }
                    }
                }

                if (items.isEmpty() && localAudioFiles.isNotEmpty()) {
                    // Same cap the app uses for its queues, to avoid IPC TransactionTooLargeException
                    val queueLimit = PreferenceConstants.getSettingsPrefs(this@PlaybackService)
                        .getInt("ipc_queue_limit", 1500).coerceIn(100, 1500)
                    val shuffledFiles = localAudioFiles.shuffled().take(queueLimit)
                    shuffledFiles.forEach { song ->
                        val trackUri = Uri.parse(song.uriString)
                        val mediaItem = MediaItem.Builder()
                            .setMediaId(song.id.toString())
                            .setUri(trackUri)
                            .setRequestMetadata(
                                MediaItem.RequestMetadata.Builder()
                                    .setMediaUri(trackUri)
                                    .build()
                            )
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(song.title)
                                    .setArtist(song.artist)
                                    .setAlbumTitle(song.album)
                                    .setIsPlayable(true)
                                    .setIsBrowsable(false)
                                    .build()
                            )
                            .build()
                        items.add(mediaItem)
                    }
                    computedIndex = 0
                    computedPosition = 0L
                }

                Triple(items, computedIndex, computedPosition)
            }

            if (mediaItems.isNotEmpty() && player.mediaItemCount == 0) {
                player.setMediaItems(mediaItems)
                val safeIndex = targetIndex.coerceIn(0, mediaItems.size - 1)
                player.seekTo(safeIndex, targetPosition)
                player.prepare()

                if (skipToNextWhenRestored) {
                    skipToNextWhenRestored = false
                    if (player.hasNextMediaItem()) {
                        player.seekToNextMediaItem()
                    }
                } else if (skipToPrevWhenRestored) {
                    skipToPrevWhenRestored = false
                    if (player.hasPreviousMediaItem()) {
                        player.seekToPreviousMediaItem()
                    }
                }

                if (playWhenRestored) {
                    player.play()
                    playWhenRestored = false
                }
            }
        } finally {
            isRestoring = false
        }
    }

    private fun createNotificationChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (notificationManager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.playback_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
                notificationManager.createNotificationChannel(channel)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            MusicAlarm.ACTION_RING -> ringAlarm()
            AlarmActivity.ACTION_STOP, AlarmActivity.ACTION_SNOOZE -> {
                if (intent.action == AlarmActivity.ACTION_SNOOZE) MusicAlarm.snooze(this)
                mediaLibrarySession?.player?.pause()
                AlarmActivity.dismiss(this)
            }
        }
        return START_STICKY
    }

    private var alarmJob: kotlinx.coroutines.Job? = null
    private var alarmRinging = false

    /**
     * Despertador: suena por el volumen de alarma (altavoz aunque haya audífonos, y pasa "No molestar" si
     * las alarmas están permitidas), subiendo durante un minuto. Al pausar vuelve a ser audio normal.
     */
    private fun ringAlarm() {
        val player = mediaLibrarySession?.player as? ExoPlayer ?: return
        // Android exige ponerse en primer plano en segundos; Media3 sustituye este aviso al empezar a sonar
        startForeground(
            androidx.media3.session.DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            android.app.Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
                .setContentTitle("KevMusic")
                .build(),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
        alarmJob?.cancel()
        alarmJob = serviceScope.launch {
            val config = MusicAlarm.load(this@PlaybackService)
            val songs = withContext(Dispatchers.IO) {
                val all = AppDatabase.getDatabase(this@PlaybackService).audioDao().getAllAudioFilesLightweight()
                val ids = config.playlist?.let { name ->
                    getSharedPreferences("playlists_prefs", MODE_PRIVATE).getString("playlist_$name", "").orEmpty()
                        .split(",").mapNotNull { it.toLongOrNull() }.toHashSet()
                }
                // Solo archivos del teléfono (sin red); una lista vacía o borrada no deja la alarma muda
                (ids?.let { wanted -> all.filter { it.id in wanted } }?.takeIf { it.isNotEmpty() } ?: all).shuffled().take(100)
            }
            if (songs.isEmpty()) {
                TelemetryLogger.logWarn(this@PlaybackService, "Alarm", "No hay canciones para la alarma")
                stopForeground(STOP_FOREGROUND_REMOVE)
                return@launch
            }
            com.kevshupp.kevmusicplayer.data.cast.CastController.takeIf { it.isCasting }?.disconnect()

            val audio = getSystemService(android.media.AudioManager::class.java)
            val stream = android.media.AudioManager.STREAM_ALARM
            val target = (audio.getStreamMaxVolume(stream) * config.volume).toInt().coerceAtLeast(1)
            audio.setStreamVolume(stream, 1, 0)
            player.setAudioAttributes(audioAttributes(C.USAGE_ALARM), false)
            alarmRinging = true
            com.kevshupp.kevmusicplayer.data.remote.PcRemote.localOnly = true
            AlarmActivity.show(this@PlaybackService)
            player.setMediaItems(songs.map { song ->
                val uri = Uri.parse(song.uriString)
                MediaItem.Builder()
                    .setMediaId(song.id.toString())
                    .setUri(uri)
                    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
                            .setIsPlayable(true).setIsBrowsable(false)
                            .build()
                    )
                    .build()
            })
            player.repeatMode = Player.REPEAT_MODE_ALL
            player.prepare()
            player.play()
            for (step in 2..target) {
                kotlinx.coroutines.delay(60_000L / target)
                if (!alarmRinging) break
                audio.setStreamVolume(stream, step, 0)
            }
        }
    }

    private fun audioAttributes(usage: Int) =
        AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(usage).build()

    /**
     * Android 17 silencia sin error el audio que arranca en segundo plano si no hay un servicio en primer plano
     * iniciado con la app visible o por el usuario, y el aviso de Bluetooth no sirve para iniciarlo. Con la
     * autoreanudación activada se conserva ese primer plano en pausa (Media3 lo suelta a los 10 min).
     */
    private fun keepForegroundForBluetooth(): Boolean =
        Build.VERSION.SDK_INT >= 37 &&
            PreferenceConstants.getSettingsPrefs(this)
                .getBoolean(PreferenceConstants.KEY_BLUETOOTH_RESUME_ENABLED, false) &&
            (mediaLibrarySession?.player?.mediaItemCount ?: 0) > 0

    private fun isInForeground() = foregroundServiceType != android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        // Transmitiendo, el reproductor local está en pausa: quitar la app de recientes no debe cortar la TV
        if (com.kevshupp.kevmusicplayer.data.cast.CastController.isCasting) return
        // Con autoreanudación, quitar la app de recientes en pausa tampoco para el servicio
        if (keepForegroundForBluetooth() && isInForeground()) return
        if (player != null && (player.isPlaying || player.playWhenReady)) {
            return
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaLibrarySession

    /**
     * Con la batería de la app en "Restringida", Android rechaza startForeground() desde segundo plano
     * ("not allowed due to bg restriction") y Media3, que publica la notificación con esa llamada, la dejaba
     * congelada en la canción anterior. En ese caso se publica como notificación normal.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) = onUpdateNotificationInner(
        session,
        // Transmitiendo (DLNA/Chromecast) el reproductor local está en pausa, pero el servicio debe seguir en primer plano:
        // si no, Android congela el sondeo de la TV y el servidor de audio y la transmisión se corta en segundo plano
        startInForegroundRequired || keepForeground()
    )

    /** Motivos para seguir en primer plano aunque el reproductor local esté en pausa. */
    private fun keepForeground(): Boolean =
        com.kevshupp.kevmusicplayer.data.cast.CastController.isCasting ||
            // Solo si ya está en primer plano o la app está visible: desde segundo plano no daría permiso de audio
            ((keepForegroundForBluetooth() || hasRemoteControllers()) && (isInForeground() || isAppVisible()))

    /**
     * Un PC de KevMusic Connect o el otro teléfono de Escuchar juntos. Android 17 ignora sin error el play y
     * el volumen que llegan sin servicio en primer plano, y Media3 lo suelta a los 10 min en pausa.
     */
    private fun hasRemoteControllers(): Boolean =
        Build.VERSION.SDK_INT >= 37 && (
            com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.handoffTargets.value.isNotEmpty() ||
                com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.connectedClients.value.isNotEmpty() ||
                com.kevshupp.kevmusicplayer.data.together.TogetherController.state.value.phase ==
                    com.kevshupp.kevmusicplayer.data.together.TogetherController.Phase.CONNECTED
            )

    private fun onUpdateNotificationInner(session: MediaSession, startInForegroundRequired: Boolean) {
        val restricted = com.kevshupp.kevmusicplayer.data.BackgroundRestriction.isRestricted(this)
        if (restricted && startInForegroundRequired && !loggedBackgroundRestriction) {
            loggedBackgroundRestriction = true
            TelemetryLogger.logWarn(this, "Playback_Notification", "App is background-restricted: posting the notification without startForeground")
        }
        // Con startInForegroundRequired = false Media3 publica la notificación y además llama a
        // stopForeground(): el servicio deja de estar en primer plano y el lowmemorykiller lo mata
        // en segundo plano. Mientras la app está visible startForeground sí se permite, y una vez
        // en primer plano el sistema ignora los startForeground posteriores sin quitárselo, así
        // que se pide igualmente y la notificación se actualiza con notify().
        if (restricted && startInForegroundRequired && (isInForeground() || isAppVisible())) {
            super.onUpdateNotification(session, true)
            repostNotificationIfRestricted()
            return
        }
        super.onUpdateNotification(session, startInForegroundRequired && !restricted)
    }

    private fun isAppVisible(): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    @Volatile private var lastMediaNotification: MediaNotification? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun repostNotificationIfRestricted() {
        mainHandler.post {
            val notification = lastMediaNotification ?: return@post
            if (!com.kevshupp.kevmusicplayer.data.BackgroundRestriction.isRestricted(this)) return@post
            if (foregroundServiceType == android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE) return@post
            try {
                getSystemService(NotificationManager::class.java)
                    .notify(notification.notificationId, notification.notification)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Pide al bot por adelantado las 2 próximas canciones bajo demanda de la cola. */
    private fun prefetchOnDemand(player: Player) {
        val start = player.currentMediaItemIndex
        if (start < 0) return
        val ids = (start until minOf(start + 3, player.mediaItemCount))
            .mapNotNull { player.getMediaItemAt(it).mediaId.toLongOrNull()?.takeIf(OnDemandTracks::isRemoteId) }
            .map(OnDemandTracks::deezerIdOf)
        if (ids.isEmpty()) return
        val (local, remote) = ids.partition { OnDemandTracks.localIdFor(this, it) != null }
        local.forEach { swapToLocal(player, it, OnDemandTracks.localIdFor(this, it)!!) }
        if (remote.isNotEmpty()) OnDemandTracks.prefetch(this, remote)
    }

    /** Cambia en la cola la canción remota por la local ya descargada, sin perder la posición. */
    private fun swapToLocal(player: Player, deezerId: Long, localId: Long) {
        serviceScope.launch {
            val song = withContext(Dispatchers.IO) {
                AppDatabase.getDatabase(this@PlaybackService).audioDao().getAudioFileById(localId)
            } ?: return@launch
            val remoteMediaId = (-deezerId).toString()
            // Ya contada como remota: no volver a contarla al cambiarla por la local
            val playbackPrefs = getSharedPreferences("playback_prefs", MODE_PRIVATE)
            if (playbackPrefs.getString("last_counted_media_id", null) == remoteMediaId) {
                playbackPrefs.edit().putString("last_counted_media_id", localId.toString()).apply()
            }
            for (i in 0 until player.mediaItemCount) {
                if (player.getMediaItemAt(i).mediaId != remoteMediaId) continue
                val uri = Uri.parse(song.uriString)
                val item = MediaItem.Builder()
                    .setMediaId(song.id.toString())
                    .setUri(uri)
                    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
                            .setIsPlayable(true).setIsBrowsable(false)
                            .build()
                    )
                    .build()
                if (i == player.currentMediaItemIndex) {
                    val position = player.currentPosition
                    player.replaceMediaItem(i, item)
                    if (player.currentMediaItemIndex == i) player.seekTo(i, position)
                } else {
                    player.replaceMediaItem(i, item)
                }
            }
        }
    }

    // Reproducción pendiente de contar: se fija al cambiar de pista y se cuenta cuando de verdad suena.
    private var pendingPlayId: String? = null

    /**
     * Decide si el cambio de pista es una reproducción nueva. Restaurar la cola (setMediaItems + seekTo)
     * produce una transición SEEK hacia la canción en pausa: antes contaba +1 en cada arranque del servicio.
     * Ahora la canción ya contada (`last_counted_media_id`, persistido) solo vuelve a contar al repetirse
     * o al terminar la anterior y empezar sola.
     */
    private fun onTrackChangedForStats(player: Player, mediaItem: MediaItem?, reason: Int) {
        // Las remotas (id negativo) también cuentan: ver commitPendingPlay
        val id = mediaItem?.mediaId?.takeIf { (it.toLongOrNull() ?: 0L) != 0L }
        if (id == null) { pendingPlayId = null; return }
        val lastCounted = getSharedPreferences("playback_prefs", MODE_PRIVATE).getString("last_counted_media_id", null)
        val isNewPlay = id != lastCounted ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        pendingPlayId = if (isNewPlay) id else null
        // Transmitiendo, el reproductor local sigue a la TV en pausa: cuenta lo que suena allá
        if (player.isPlaying || com.kevshupp.kevmusicplayer.data.cast.CastController.isCasting) commitPendingPlay(player)
    }

    private fun commitPendingPlay(player: Player) {
        val id = pendingPlayId ?: return
        if (player.currentMediaItem?.mediaId != id) return
        pendingPlayId = null
        val mediaId = id.toLongOrNull() ?: return
        getSharedPreferences("playback_prefs", MODE_PRIVATE).edit().putString("last_counted_media_id", id).apply()
        val now = System.currentTimeMillis()
        // Bajo demanda: si ya está descargada cuenta para la local; si no, va a la nube (por artista y título,
        // así el otro teléfono y la futura descarga la ven) y queda pendiente hasta que tenga fila en Room
        var songId = mediaId
        if (OnDemandTracks.isRemoteId(mediaId)) {
            val deezerId = OnDemandTracks.deezerIdOf(mediaId)
            val localId = OnDemandTracks.localIdFor(this, deezerId)
            if (localId == null) {
                OnDemandTracks.addPendingPlay(this, deezerId, now)
                playCounted.tryEmit(mediaId to now)
                OnDemandTracks.audioFileFor(this, mediaId)?.let {
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.recordPlay(this, it, now)
                }
                return
            }
            songId = localId
        }
        serviceScope.launch(Dispatchers.IO) {
            try {
                val database = AppDatabase.getDatabase(this@PlaybackService)
                database.audioDao().incrementPlayCount(songId, now)
                playCounted.tryEmit(songId to now)
                // Después de Room: el oyente de la nube encuentra la cuenta local ya sumada
                database.audioDao().getAudioFileById(songId)?.let {
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.recordPlay(this@PlaybackService, it, now)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private var loggedBackgroundRestriction = false

    override fun onDestroy() {
        com.kevshupp.kevmusicplayer.data.AudioOutputs.applyPreferred = null
        mediaLibrarySession?.player?.let { player ->
            try {
                val prefs = PreferenceConstants.getPlaybackPrefs(this)
                val currentItem = player.currentMediaItem
                val id = currentItem?.mediaId?.toLongOrNull() ?: -1L
                val position = player.currentPosition
                val activeIndex = player.currentMediaItemIndex

                val mediaIds = ArrayList<String>(player.mediaItemCount)
                for (i in 0 until player.mediaItemCount) {
                    val item = player.getMediaItemAt(i)
                    mediaIds.add(item.mediaId)
                }

                val editor = prefs.edit()
                if (id != -1L) {
                    val mediaIdsString = mediaIds.joinToString(",")
                    editor.putLong(PreferenceConstants.KEY_LAST_SONG_ID, id)
                        .putLong(PreferenceConstants.KEY_LAST_POSITION, position)
                        .putInt(PreferenceConstants.KEY_LAST_ACTIVE_INDEX, activeIndex)
                        .putString(PreferenceConstants.KEY_LAST_QUEUE_IDS, mediaIdsString)
                }
                editor.commit()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        notificationCheckJob?.cancel()
        remoteControlServer?.stop()
        remoteControlServer = null
        cloudDevices?.stop()
        cloudDevices = null
        serviceScope.cancel()

        val eqPrefs = PreferenceConstants.getEqualizerPrefs(this)
        eqPrefs.unregisterOnSharedPreferenceChangeListener(eqPrefsListener)
        val settingsPrefs = PreferenceConstants.getSettingsPrefs(this)
        settingsPrefs.unregisterOnSharedPreferenceChangeListener(settingsPrefsListener)

        playerListener?.let {
            mediaLibrarySession?.player?.removeListener(it)
        }

        volumeFadeHelper.cancelAll()

        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null

        audioEffectsManager.releaseEffects()

        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        super.onDestroy()
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED) {
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (device != null) {
                    val settingsPrefs = PreferenceConstants.getSettingsPrefs(context)
                    val isEnabled = settingsPrefs.getBoolean(PreferenceConstants.KEY_BLUETOOTH_RESUME_ENABLED, false)
                    if (isEnabled) {
                        val resumeAll = settingsPrefs.getBoolean(PreferenceConstants.KEY_BLUETOOTH_RESUME_ALL, true)
                        val allowedDevices = settingsPrefs.getStringSet(PreferenceConstants.KEY_BLUETOOTH_RESUME_DEVICES, emptySet()) ?: emptySet()

                        val deviceName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                device.name
                            } else null
                        } else {
                            device.name
                        }
                        val deviceAddress = device.address

                        val isAllowed = resumeAll ||
                                (deviceName != null && allowedDevices.contains(deviceName)) ||
                                (deviceAddress != null && allowedDevices.contains(deviceAddress))

                        if (isAllowed) {
                            if (Build.VERSION.SDK_INT >= 37 && !isInForeground()) {
                                TelemetryLogger.logWarn(context, "Playback_Bluetooth", "Service is not in the foreground: Android will block audio")
                            }
                            serviceScope.launch {
                                kotlinx.coroutines.delay(1500L)
                                mediaLibrarySession?.player?.play()
                            }
                        }
                    }
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val devNames = addedDevices?.map { "${it.productName ?: "Device"} (type=${it.type})" }?.joinToString(", ") ?: "none"
            TelemetryLogger.logInfo(
                this@PlaybackService,
                "Playback_AudioDevice",
                "Audio devices added: $devNames"
            )
            triggerAudioEffectsRecreation()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val devNames = removedDevices?.map { "${it.productName ?: "Device"} (type=${it.type})" }?.joinToString(", ") ?: "none"
            TelemetryLogger.logInfo(
                this@PlaybackService,
                "Playback_AudioDevice",
                "Audio devices removed: $devNames"
            )
            triggerAudioEffectsRecreation()
        }
    }

    private fun triggerAudioEffectsRecreation() {
        val player = mediaLibrarySession?.player as? ExoPlayer
        val sessionId = player?.audioSessionId ?: 0
        if (sessionId != 0) {
            Log.d("PlaybackService", "Audio routing changed for session: $sessionId")
            audioEffectsManager.setupAudioEffects(sessionId)
        }
    }

    private val eqPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        val player = mediaLibrarySession?.player as? ExoPlayer
        val audioSessionId = player?.audioSessionId ?: 0
        if (audioSessionId != 0) {
            audioEffectsManager.setupAudioEffects(audioSessionId)
        }
    }

    private val settingsPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PreferenceConstants.KEY_NORMALIZE_SOUND) {
            val player = mediaLibrarySession?.player as? ExoPlayer
            val audioSessionId = player?.audioSessionId ?: 0
            if (audioSessionId != 0) {
                audioEffectsManager.setupAudioEffects(audioSessionId)
            }
            applyReplayGain(player?.currentMediaItem)
        } else if (key == PreferenceConstants.KEY_PAUSE_ON_HEADPHONE_UNPLUG) {
            val player = mediaLibrarySession?.player as? ExoPlayer
            val settingsPrefs = PreferenceConstants.getSettingsPrefs(this)
            val pauseOnNoisy = settingsPrefs.getBoolean(PreferenceConstants.KEY_PAUSE_ON_HEADPHONE_UNPLUG, true)
            player?.setHandleAudioBecomingNoisy(pauseOnNoisy)
        } else if (key == com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.KEY_ENABLED) {
            updateRemoteControlServer()
        } else if (key == PreferenceConstants.KEY_CROSSFADE_DURATION) {
            val player = mediaLibrarySession?.player as? ExoPlayer
            if (player != null) {
                volumeFadeHelper.startFadeCheckLoop(player)
            }
        }
    }

    /** Arranca o para el servidor de KevMusic Desktop según `settings_prefs/remote_enabled`. */
    private fun updateRemoteControlServer() {
        val enabled = com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.isEnabled(this)
        if (enabled && remoteControlServer == null) {
            remoteControlServer = com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer(
                this,
                serviceScope,
                playerProvider = { mediaLibrarySession?.player },
                onSkip = { next ->
                    val player = mediaLibrarySession?.player as? ExoPlayer
                    if (player != null) volumeFadeHelper.performManualSkip(player, next = next)
                }
            ).also { it.start() }
        } else if (!enabled && remoteControlServer != null) {
            remoteControlServer?.stop()
            remoteControlServer = null
        }
    }

    private fun applyReplayGain(mediaItem: MediaItem?) {
        val songIdStr = mediaItem?.mediaId
        if (songIdStr == null) {
            currentReplayGainFactor = 1f
            val player = mediaLibrarySession?.player as? ExoPlayer
            player?.volume = 1f
            return
        }
        val songId = songIdStr.toLongOrNull()
        if (songId == null) {
            currentReplayGainFactor = 1f
            val player = mediaLibrarySession?.player as? ExoPlayer
            player?.volume = 1f
            return
        }

        serviceScope.launch(Dispatchers.IO) {
            val database = AppDatabase.getDatabase(this@PlaybackService)
            val song = database.audioDao().getAudioFileById(songId)
            var gain = song?.replayGain

            val settingsPrefs = PreferenceConstants.getSettingsPrefs(this@PlaybackService)
            val normalizeEnabled = settingsPrefs.getBoolean(PreferenceConstants.KEY_NORMALIZE_SOUND, false)

            if (normalizeEnabled) {
                if (gain == null && song != null) {
                    try {
                        val path = getPhysicalPath(this@PlaybackService, song.id, song.uriString)
                        if (!path.isNullOrBlank()) {
                            val file = File(path)
                            if (file.exists() && file.isFile) {
                                try {
                                    org.jaudiotagger.tag.TagOptionSingleton.getInstance().setAndroid(true)
                                } catch (t: Throwable) {}
                                val audioFile = safeReadAudioFile(file)
                                val tag = audioFile.tag
                                if (tag != null) {
                                    var gainStr = tag.getFirst("REPLAYGAIN_TRACK_GAIN")
                                    if (gainStr.isNullOrEmpty()) gainStr = tag.getFirst("replaygain_track_gain")
                                    if (gainStr.isNullOrEmpty()) gainStr = tag.getFirst("REPLAYGAIN_ALBUM_GAIN")
                                    if (gainStr.isNullOrEmpty()) gainStr = tag.getFirst("replaygain_album_gain")
                                    if (gainStr.isNullOrEmpty()) gainStr = tag.getFirst("LOUDNESS")
                                    if (gainStr.isNullOrEmpty()) gainStr = tag.getFirst("loudness")
                                    if (!gainStr.isNullOrEmpty()) {
                                        val cleanGain = gainStr.replace("dB", "").trim()
                                        gain = cleanGain.toFloatOrNull()
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        TelemetryLogger.logError(
                            this@PlaybackService,
                            "ReplayGain_Read",
                            "Failed to read/resolve ReplayGain for songId ${song.id}",
                            e
                        )
                    }

                    try {
                        val finalGain = gain ?: 0f
                        database.audioDao().updateReplayGain(song.id, finalGain)
                        gain = finalGain
                    } catch (e: Exception) {
                        e.printStackTrace()
                        TelemetryLogger.logError(
                            this@PlaybackService,
                            "ReplayGain_DB_Update",
                            "Failed to save ReplayGain to DB for songId ${song.id}",
                            e
                        )
                    }
                }

                if (gain != null && gain != 0f) {
                    val rawFactor = 10.0.pow(gain.toDouble() / 20.0).toFloat()
                    currentReplayGainFactor = rawFactor.coerceIn(0.15f, 1.0f)
                    TelemetryLogger.logInfo(
                        this@PlaybackService,
                        "ReplayGain",
                        "Resolved ReplayGain: $gain dB -> Factor: $currentReplayGainFactor for song: ${song?.title}"
                    )
                } else {
                    currentReplayGainFactor = 1f
                    TelemetryLogger.logInfo(
                        this@PlaybackService,
                        "ReplayGain",
                        "No ReplayGain found for song: ${song?.title}, defaulting factor to 1.0"
                    )
                }
            } else {
                currentReplayGainFactor = 1f
            }

            withContext(Dispatchers.Main) {
                val player = mediaLibrarySession?.player as? ExoPlayer
                if (player != null && !volumeFadeHelper.isFadingIn) {
                    player.volume = currentReplayGainFactor
                    TelemetryLogger.logInfo(
                        this@PlaybackService,
                        "ReplayGain",
                        "Applied ReplayGain volume factor $currentReplayGainFactor to ExoPlayer"
                    )
                }
            }
        }
    }
}

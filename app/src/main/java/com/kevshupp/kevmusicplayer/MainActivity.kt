package com.kevshupp.kevmusicplayer

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.app.LocaleManager
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.navigation3.ui.NavDisplay
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel
import com.kevshupp.kevmusicplayer.ui.screens.LibraryScreen
import com.kevshupp.kevmusicplayer.ui.screens.HomeScreen
import com.kevshupp.kevmusicplayer.ui.screens.PlayerScreen
import com.kevshupp.kevmusicplayer.ui.screens.warmAlbumArt
import com.kevshupp.kevmusicplayer.ui.screens.SettingsScreen
import com.kevshupp.kevmusicplayer.ui.theme.KevMusicPlayerTheme
import kotlinx.serialization.Serializable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import android.app.Activity
import com.kevshupp.kevmusicplayer.ui.screens.settings.getPhysicalPathFromTreeUri

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.kevshupp.kevmusicplayer.ui.theme.UiScale.wrap(newBase))
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val up = event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
        val down = event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
        if ((up || down) && com.kevshupp.kevmusicplayer.data.cast.CastController.isCasting) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) com.kevshupp.kevmusicplayer.data.cast.CastController.adjustVolume(up)
            return true
        }
        // Sonando en un PC: los botones suben y bajan el volumen de allí
        val pc = com.kevshupp.kevmusicplayer.data.remote.PcRemote
        if ((up || down) && pc.volume() >= 0) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) pc.adjustVolume(up)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private val refreshRateListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == "refresh_rate") {
            runOnUiThread {
                applyRefreshRate(prefs.getString("refresh_rate", "120") ?: "120")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

                // Apply saved language preference before composing UI
        val settingsPrefs = getSharedPreferences("settings_prefs", MODE_PRIVATE)
        val languageTag = settingsPrefs.getString("language", "es") ?: "es"
        val localeManager = getSystemService(LocaleManager::class.java)
        localeManager?.applicationLocales = LocaleList.forLanguageTags(languageTag)

        // Apply initial refresh rate
        applyRefreshRate(settingsPrefs.getString("refresh_rate", "120") ?: "120")
        settingsPrefs.registerOnSharedPreferenceChangeListener(refreshRateListener)

        // Initialize Cloud Auth state
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.init(this)

        handleLaunchIntent(intent)

        setContent {
            KevMusicPlayerTheme {
                androidx.compose.foundation.layout.Box {
                    AppNavigation()
                    com.kevshupp.kevmusicplayer.ui.screens.dialogs.CastVolumeIndicator()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
    }

    /** El widget de videos abre la app directamente en "Mis videos". */
    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_CLIPS) openClipHistoryRequest.value = true
        if (intent?.action == Intent.ACTION_VIEW && intent.data?.scheme == "kevmusic") {
            com.kevshupp.kevmusicplayer.data.social.Friends.pendingCode.value =
                com.kevshupp.kevmusicplayer.data.social.Friends.parseCode(intent.data.toString())
        }
        if (intent?.action == ACTION_OPEN_TOOL) openToolRequest.value = intent.getStringExtra("tool")
    }

    companion object {
        const val ACTION_OPEN_CLIPS = "com.kevshupp.kevmusicplayer.OPEN_CLIPS"
        val openClipHistoryRequest = kotlinx.coroutines.flow.MutableStateFlow(false)

        /** Una tarea en segundo plano terminó y su aviso abre su diálogo en Ajustes: «missing_covers», «normalize», «integrity» o «recover». */
        const val ACTION_OPEN_TOOL = "com.kevshupp.kevmusicplayer.OPEN_TOOL"
        val openToolRequest = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        fun openToolIntent(context: android.content.Context, tool: String) =
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_TOOL).putExtra("tool", tool).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private fun applyRefreshRate(rate: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val window = this.window
                val params = window.attributes
                val display = this.display
                if (display != null) {
                    val supportedModes = display.supportedModes
                    val targetMode = when (rate) {
                        "60" -> supportedModes.minByOrNull { Math.abs(it.refreshRate - 60f) }
                        "90" -> supportedModes.minByOrNull { Math.abs(it.refreshRate - 90f) }
                        else -> supportedModes.maxByOrNull { it.refreshRate }
                    }
                    if (targetMode != null) {
                        params.preferredDisplayModeId = targetMode.modeId
                        window.attributes = params
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // El icono a juego con el tema se cambia al salir (ver LauncherIcon)
        com.kevshupp.kevmusicplayer.data.LauncherIcon.apply(applicationContext)
    }

    override fun onDestroy() {
        super.onDestroy()
        val settingsPrefs = getSharedPreferences("settings_prefs", MODE_PRIVATE)
        settingsPrefs.unregisterOnSharedPreferenceChangeListener(refreshRateListener)
    }
}

@Serializable
sealed interface Screen : NavKey {
    @Serializable
    data object PermissionRequest : Screen
    @Serializable
    data object Home : Screen
    @Serializable
    data object Library : Screen
    @Serializable
    data object Search : Screen
    @Serializable
    data class Player(val fileId: Long) : Screen
    @Serializable
    data object Settings : Screen
    /** Vistazo a Inicio desde Ajustes (para probar temas y tamaños); «Volver» regresa a la misma sección. */
    @Serializable
    data object HomePreview : Screen
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun AppNavigation() {
    val context = LocalContext.current
    val settingsPrefs = remember { context.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE) }
    val initialScreen = remember(context) {
        if (checkInitialPermissions(context)) Screen.Home else Screen.PermissionRequest
    }
    val backStack = rememberNavBackStack(initialScreen as NavKey)
    val viewModel: MediaBrowserViewModel = viewModel()
    val scope = rememberCoroutineScope()
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>()

    val switchToTab: (Screen) -> Unit = { newScreen ->
        if (backStack.lastOrNull() != newScreen) {
            val homeOrLibIndex = backStack.indexOfFirst { it is Screen.Home || it is Screen.Library || it is Screen.Search }
            if (homeOrLibIndex != -1) {
                (backStack as MutableList<NavKey>)[homeOrLibIndex] = newScreen as NavKey
                while (backStack.size > homeOrLibIndex + 1) {
                    backStack.removeAt(backStack.size - 1)
                }
            } else {
                backStack.clear()
                backStack.add(newScreen as NavKey)
            }
        }
    }

    BackgroundRestrictionWarning()

    // Con el control desde el PC activado, sin el permiso de red local (Android 17) el PC no llega al teléfono
    com.kevshupp.kevmusicplayer.ui.screens.dialogs.RequestLocalNetwork(
        initialScreen == Screen.Home && settingsPrefs.getBoolean("remote_enabled", false)
    )

    val friendCode by com.kevshupp.kevmusicplayer.data.social.Friends.pendingCode.collectAsState()
    friendCode?.let { code ->
        val cloudUser by viewModel.cloudUser.collectAsState()
        com.kevshupp.kevmusicplayer.ui.screens.dialogs.FriendsDialog(cloudUser, code) {
            com.kevshupp.kevmusicplayer.data.social.Friends.pendingCode.value = null
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    if (checkInitialPermissions(context) && !settingsPrefs.getBoolean("is_first_run", true)) {
                        viewModel.connect()
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    viewModel.triggerAutoSync(debounceMs = 0L, trigger = com.kevshupp.kevmusicplayer.data.cloud.AutoSyncTrigger.ON_EXIT)
                    val activity = context.findActivity()
                    if (activity == null || !activity.isChangingConfigurations) {
                        viewModel.disconnect()
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.triggerAutoSync(debounceMs = 0L, trigger = com.kevshupp.kevmusicplayer.data.cloud.AutoSyncTrigger.ON_EXIT)
            val activity = context.findActivity()
            if (activity == null || !activity.isChangingConfigurations) {
                viewModel.disconnect()
            }
        }
    }

    val disableAnimations = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current

    Box(modifier = Modifier.fillMaxSize()) {
        NavDisplay(
            backStack = backStack,
            sceneStrategy = listDetailStrategy,
            transitionSpec = {
                if (disableAnimations) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    androidx.compose.animation.fadeIn(
                        animationSpec = androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    ) togetherWith androidx.compose.animation.fadeOut(
                        animationSpec = androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
                }
            },
            popTransitionSpec = {
                if (disableAnimations) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    androidx.compose.animation.fadeIn(
                        animationSpec = androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    ) togetherWith androidx.compose.animation.fadeOut(
                        animationSpec = androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
                }
            },
            onBack = { 
                if (backStack.size > 1) {
                    backStack.removeAt(backStack.size - 1)
                }
            },
            entryProvider = entryProvider {
                entry<Screen.PermissionRequest> {
                    PermissionRequestScreen(
                        onPermissionsGranted = {
                            backStack.clear()
                            backStack.add(Screen.Home)
                            if (!settingsPrefs.getBoolean("is_first_run", true)) {
                                viewModel.connect()
                            }
                        }
                    )
                }
                entry<Screen.Home>(
                    metadata = ListDetailSceneStrategy.listPane(
                        detailPlaceholder = {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Select a song to start playing")
                            }
                        }
                    )
                ) {
                    val playFromHome = { file: com.kevshupp.kevmusicplayer.data.AudioFile, customQueue: List<com.kevshupp.kevmusicplayer.data.AudioFile>? ->
                        viewModel.playFile(file, customQueue)
                        if (backStack.none { it is Screen.Player && it.fileId == file.id }) {
                            backStack.add(Screen.Player(file.id))
                        }
                    }
                    val shuffleFromHome = { list: List<com.kevshupp.kevmusicplayer.data.AudioFile>?, startSong: com.kevshupp.kevmusicplayer.data.AudioFile? ->
                        // Primero la carátula de la canción elegida (ver warmAlbumArt), después a sonar
                        val first = startSong ?: (list ?: viewModel.localAudioFiles).randomOrNull()
                        if (first != null) scope.launch {
                            warmAlbumArt(context, first.id)
                            val startedSong = viewModel.shuffleAll(list, first)
                            if (startedSong != null && backStack.none { it is Screen.Player && it.fileId == startedSong.id }) {
                                backStack.add(Screen.Player(startedSong.id))
                            }
                        }
                    }
                    HomeScreen(
                        audioFiles = viewModel.localAudioFiles,
                        player = viewModel.browser.value,
                        onFileClick = playFromHome,
                        onShuffleClick = shuffleFromHome,
                        onMiniPlayerClick = {
                            val currentId = viewModel.browser.value?.currentMediaItem?.mediaId?.toLongOrNull() ?: 0L
                            if (backStack.none { it is Screen.Player && it.fileId == currentId }) {
                                backStack.add(Screen.Player(currentId))
                            }
                        },
                        onSettingsClick = {
                            backStack.add(Screen.Settings)
                        },
                        onNavigateToLibrary = {
                            switchToTab(Screen.Library)
                        },
                        onNavigateToSearch = {
                            switchToTab(Screen.Search)
                        },
                        viewModel = viewModel,
                        isActive = backStack.lastOrNull() == Screen.Home
                    )
                    viewModel.homePlaylist.value?.let { name ->
                        LibraryScreen(
                            audioFiles = viewModel.localAudioFiles,
                            player = viewModel.browser.value,
                            onFileClick = playFromHome,
                            onShuffleClick = shuffleFromHome,
                            onMiniPlayerClick = {
                                val currentId = viewModel.browser.value?.currentMediaItem?.mediaId?.toLongOrNull() ?: 0L
                                if (backStack.none { it is Screen.Player && it.fileId == currentId }) {
                                    backStack.add(Screen.Player(currentId))
                                }
                            },
                            onSettingsClick = {},
                            onNavigateToHome = {},
                            onNavigateToSearch = { switchToTab(Screen.Search) },
                            onNavigateToLibrary = { switchToTab(Screen.Library) },
                            enabledTabs = viewModel.enabledTabs.value,
                            sortBy = viewModel.sortBy.value,
                            viewModel = viewModel,
                            panelPlaylist = name,
                            onPanelClosed = { viewModel.homePlaylist.value = null }
                        )
                    }
                }
                entry<Screen.Library>(
                    metadata = ListDetailSceneStrategy.listPane(
                        detailPlaceholder = {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Select a song to start playing")
                            }
                        }
                    )
                ) {
                    LibraryScreen(
                        audioFiles = viewModel.localAudioFiles,
                        player = viewModel.browser.value,
                        onFileClick = { file, customQueue ->
                            viewModel.playFile(file, customQueue)
                            // In adaptive layout, adding Player to backstack shows it in detail pane
                            if (backStack.none { it is Screen.Player && it.fileId == file.id }) {
                                backStack.add(Screen.Player(file.id))
                            }
                        },
                        onShuffleClick = { list, startSong ->
                            // Primero la carátula de la canción elegida (ver warmAlbumArt), después a sonar
                            val first = startSong ?: (list ?: viewModel.localAudioFiles).randomOrNull()
                            if (first != null) scope.launch {
                                warmAlbumArt(context, first.id)
                                val startedSong = viewModel.shuffleAll(list, first)
                                if (startedSong != null && backStack.none { it is Screen.Player && it.fileId == startedSong.id }) {
                                    backStack.add(Screen.Player(startedSong.id))
                                }
                            }
                        },
                        onMiniPlayerClick = {
                            val currentId = viewModel.browser.value?.currentMediaItem?.mediaId?.toLongOrNull() ?: 0L
                            if (backStack.none { it is Screen.Player && it.fileId == currentId }) {
                                backStack.add(Screen.Player(currentId))
                            }
                        },
                        onSettingsClick = {
                            backStack.add(Screen.Settings)
                        },
                        onNavigateToHome = {
                            switchToTab(Screen.Home)
                        },
                        onNavigateToSearch = {
                            switchToTab(Screen.Search)
                        },
                        enabledTabs = viewModel.enabledTabs.value,
                        sortBy = viewModel.sortBy.value,
                        viewModel = viewModel,
                        isActive = backStack.lastOrNull() == Screen.Library
                    )
                }
                entry<Screen.Search>(
                    metadata = ListDetailSceneStrategy.listPane(
                        detailPlaceholder = {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Select a song to start playing")
                            }
                        }
                    )
                ) {
                    com.kevshupp.kevmusicplayer.ui.screens.SearchScreen(
                        audioFiles = viewModel.localAudioFiles,
                        player = viewModel.browser.value,
                        viewModel = viewModel,
                        onFileClick = { file, customQueue ->
                            viewModel.playFile(file, customQueue)
                            if (backStack.none { it is Screen.Player && it.fileId == file.id }) {
                                backStack.add(Screen.Player(file.id))
                            }
                        },
                        onMiniPlayerClick = {
                            val currentId = viewModel.browser.value?.currentMediaItem?.mediaId?.toLongOrNull() ?: 0L
                            if (backStack.none { it is Screen.Player && it.fileId == currentId }) {
                                backStack.add(Screen.Player(currentId))
                            }
                        },
                        onOpenLibrary = { type, name ->
                            viewModel.requestedTab.value = type + "s"
                            viewModel.requestedSubViewType.value = type
                            viewModel.requestedSubViewName.value = name
                            viewModel.returnToSearchOnDetailBack.value = true
                            viewModel.returnToHomeScreenOnDetailBack.value = false
                            viewModel.returnToPlayerOnDetailBack.value = false
                            switchToTab(Screen.Library)
                        },
                        onTabSelected = { tab ->
                            if (tab == "home") switchToTab(Screen.Home)
                            else if (tab == "library") switchToTab(Screen.Library)
                        },
                        isActive = backStack.lastOrNull() == Screen.Search
                    )
                }
                entry<Screen.Settings> {
                    SettingsScreen(
                        enabledTabs = viewModel.enabledTabs.value,
                        onEnabledTabsChanged = { viewModel.updateEnabledTabs(it) },
                        sortBy = viewModel.sortBy.value,
                        onSortByChanged = { viewModel.updateSortBy(it) },
                        onRescan = { viewModel.scanFiles(isManual = true) },
                        onBack = {
                            if (backStack.size > 1) {
                                backStack.removeAt(backStack.size - 1)
                            }
                        },
                        onPreviewHome = { backStack.add(Screen.HomePreview) },
                        viewModel = viewModel
                    )
                }
                entry<Screen.HomePreview> {
                    val back: () -> Unit = { if (backStack.lastOrNull() == Screen.HomePreview) backStack.removeAt(backStack.size - 1) }
                    Box(Modifier.fillMaxSize()) {
                        // Solo para mirar: tocar canciones o pestañas no hace nada
                        HomeScreen(
                            audioFiles = viewModel.localAudioFiles,
                            player = viewModel.browser.value,
                            onFileClick = { _, _ -> },
                            onShuffleClick = { _, _ -> },
                            onMiniPlayerClick = {},
                            onSettingsClick = back,
                            onNavigateToLibrary = {},
                            onNavigateToSearch = {},
                            viewModel = viewModel,
                            isActive = false
                        )
                        val es = context.resources.configuration.locales[0].language == "es"
                        androidx.compose.material3.Card(
                            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(8.dp).fillMaxWidth()
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                com.kevshupp.kevmusicplayer.ui.screens.settings.SizeOptions(settingsPrefs) { spanish, english -> if (es) spanish else english }
                                androidx.compose.material3.Button(onClick = back, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (es) "Listo, volver a Ajustes" else "Done, back to Settings")
                                }
                            }
                        }
                    }
                }
                entry<Screen.Player>(
                    metadata = ListDetailSceneStrategy.detailPane()
                ) {
                    PlayerScreen(
                        player = viewModel.browser.value,
                        viewModel = viewModel,
                        onBack = {
                            if (backStack.size > 1) {
                                backStack.removeAt(backStack.size - 1)
                            }
                        },
                        onNavigateToArtist = { artistName ->
                            viewModel.requestedTab.value = "Artists"
                            viewModel.requestedSubViewType.value = "Artist"
                            viewModel.returnToPlayerOnDetailBack.value = true
                            viewModel.returnToSearchOnDetailBack.value = false
                            viewModel.returnToHomeScreenOnDetailBack.value = false
                            viewModel.requestedSubViewName.value = artistName
                            if (backStack.lastOrNull() is Screen.Player) {
                                backStack.removeAt(backStack.size - 1)
                            }
                            switchToTab(Screen.Library)
                        },
                        onNavigateToAlbum = { albumName ->
                            viewModel.requestedTab.value = "Albums"
                            viewModel.requestedSubViewType.value = "Album"
                            viewModel.returnToPlayerOnDetailBack.value = true
                            viewModel.returnToSearchOnDetailBack.value = false
                            viewModel.returnToHomeScreenOnDetailBack.value = false
                            viewModel.requestedSubViewName.value = albumName
                            if (backStack.lastOrNull() is Screen.Player) {
                                backStack.removeAt(backStack.size - 1)
                            }
                            switchToTab(Screen.Library)
                        }
                    )
                }
            }
        )

        // "Mis videos" pedido desde el widget
        val openTool by MainActivity.openToolRequest.collectAsState()
        LaunchedEffect(openTool) {
            if (openTool != null && backStack.lastOrNull() != Screen.Settings) backStack.add(Screen.Settings)
        }
        val openClips by MainActivity.openClipHistoryRequest.collectAsState()
        com.kevshupp.kevmusicplayer.ui.screens.dialogs.ClipHistoryHost(
            viewModel = viewModel,
            show = openClips,
            onDismiss = { MainActivity.openClipHistoryRequest.value = false }
        )

        var isFirstRun by remember { mutableStateOf(settingsPrefs.getBoolean("is_first_run", true)) }
        val permissionsGranted = checkInitialPermissions(context)
        val hasMainScreen = backStack.any { it is Screen.Library || it is Screen.Home || it is Screen.Search }
        val showOnboarding = isFirstRun && permissionsGranted && hasMainScreen

        if (showOnboarding) {
            OnboardingFlow(
                onDismiss = { 
                    settingsPrefs.edit().putBoolean("is_first_run", false).apply()
                    isFirstRun = false
                    viewModel.connect()
                },
                viewModel = viewModel,
                settingsPrefs = settingsPrefs
            )
        }

        var updateInfo by remember { mutableStateOf<com.kevshupp.kevmusicplayer.data.UpdateInfo?>(null) }
        var downloadProgress by remember { mutableStateOf<Float?>(null) }
        var showUpdateDialog by remember { mutableStateOf(false) }

        val startUpdateDownload: (com.kevshupp.kevmusicplayer.data.UpdateInfo) -> Unit = { info ->
            downloadProgress = 0f
            scope.launch {
                val targetFile = java.io.File(context.cacheDir, "KevMusicPlayer-update.apk")
                val success = com.kevshupp.kevmusicplayer.data.AppUpdater.downloadApk(
                    context = context,
                    downloadUrl = info.downloadUrl,
                    targetFile = targetFile
                ) { progress ->
                    downloadProgress = progress
                }
                if (success) {
                    showUpdateDialog = false
                    downloadProgress = null
                    com.kevshupp.kevmusicplayer.data.AppUpdater.installApk(context, targetFile)
                } else {
                    downloadProgress = null
                    android.widget.Toast.makeText(
                        context,
                        "Error al descargar la actualización",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        LaunchedEffect(permissionsGranted, isFirstRun) {
            // Ajustes › Acerca de: aviso automático (por defecto sí) y descarga automática (por defecto no)
            val autoCheck = settingsPrefs.getBoolean(com.kevshupp.kevmusicplayer.data.AppUpdater.KEY_AUTO_CHECK, true)
            if (permissionsGranted && !isFirstRun && autoCheck) {
                val info = com.kevshupp.kevmusicplayer.data.AppUpdater.checkUpdate(context)
                if (info != null) {
                    updateInfo = info
                    showUpdateDialog = true
                    if (settingsPrefs.getBoolean(com.kevshupp.kevmusicplayer.data.AppUpdater.KEY_AUTO_DOWNLOAD, false)) {
                        startUpdateDownload(info)
                    }
                }
            }
        }

        if (showUpdateDialog && updateInfo != null) {
            val info = updateInfo!!
            val isDownloading = downloadProgress != null
            androidx.compose.material3.AlertDialog(
                onDismissRequest = {
                    if (!isDownloading) {
                        showUpdateDialog = false
                    }
                },
                title = {
                    Text(
                        text = "Actualización Disponible (${info.version})",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isDownloading) {
                            // The indicator re-reads its lambda after the download ends and the state is null again
                            val currentProgress = downloadProgress ?: 0f
                            Text(
                                text = "Descargando actualización... ${(currentProgress * 100).toInt()}%",
                                color = Color.White.copy(alpha = 0.7f)
                            )
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { currentProgress },
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            Text(
                                text = "¿Deseas descargar e instalar la nueva versión de Kev Music Player?",
                                color = Color.White
                            )
                            if (info.changelog.isNotBlank()) {
                                Text(
                                    text = "Novedades:",
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 14.sp
                                )
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp),
                                    colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.05f))
                                ) {
                                    androidx.compose.foundation.lazy.LazyColumn(
                                        modifier = Modifier.padding(12.dp)
                                    ) {
                                        item {
                                            Text(
                                                text = com.kevshupp.kevmusicplayer.data.AppUpdater.formatChangelog(info.changelog),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = Color.White.copy(alpha = 0.8f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (!isDownloading) {
                        Button(
                            onClick = { startUpdateDownload(info) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.Black
                            )
                        ) {
                            Text("Descargar e Instalar", fontWeight = FontWeight.Bold)
                        }
                    }
                },
                dismissButton = {
                    if (!isDownloading) {
                        TextButton(onClick = { showUpdateDialog = false }) {
                            Text("Más tarde", color = Color.White.copy(alpha = 0.6f))
                        }
                    }
                },
                containerColor = Color(0xFF161829),
                titleContentColor = Color.White,
                textContentColor = Color.White
            )
        }


    }
}

@Composable
fun PermissionRequestScreen(onPermissionsGranted: () -> Unit) {
    val context = LocalContext.current
    var permissionsGranted by remember {
        mutableStateOf(checkInitialPermissions(context))
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val standardGranted = checkStandardPermissions(context)
        if (standardGranted) {
            val manageGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.os.Environment.isExternalStorageManager()
            } else {
                true
            }
            if (manageGranted) {
                permissionsGranted = true
                onPermissionsGranted()
            } else {
                // If standard granted but manage is not, launch the Manage All Files settings screen immediately!
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = android.net.Uri.parse("package:${context.packageName}")
                        }
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        context.startActivity(intent)
                    }
                }
            }
        }
    }

    // Modern Lifecycle observer to automatically re-check permissions when returning to the app
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val granted = checkInitialPermissions(context)
                permissionsGranted = granted
                if (granted) {
                    onPermissionsGranted()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        val standardGranted = checkStandardPermissions(context)
        if (!standardGranted) {
            val permissions = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissions.add(Manifest.permission.READ_MEDIA_AUDIO)
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            launcher.launch(permissions.toTypedArray())
        } else {
            val manageGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.os.Environment.isExternalStorageManager()
            } else {
                true
            }
            if (manageGranted) {
                permissionsGranted = true
                onPermissionsGranted()
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = android.net.Uri.parse("package:${context.packageName}")
                        }
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        context.startActivity(intent)
                    }
                }
            }
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val isStandard = checkStandardPermissions(context)
            val isManage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.os.Environment.isExternalStorageManager()
            } else {
                true
            }
            if (isStandard && !isManage) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally, 
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = "Se requiere acceso a todos los archivos para poder leer y borrar canciones.", 
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Button(onClick = {
                        try {
                            val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                data = android.net.Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            context.startActivity(intent)
                        }
                    }) {
                        Text("Dar Acceso a Todos los Archivos")
                    }
                }
            } else if (permissionsGranted) {
                Text(text = "Cargando Biblioteca...", color = MaterialTheme.colorScheme.onBackground)
            } else {
                Text(
                    text = "Por favor, concede permisos de almacenamiento para acceder a tu música.", 
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(24.dp)
                )
            }
        }
    }
}

private fun checkStandardPermissions(context: android.content.Context): Boolean {
    val permissions = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        permissions.add(Manifest.permission.READ_MEDIA_AUDIO)
        permissions.add(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
    }

    return permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}

private fun checkInitialPermissions(context: android.content.Context): Boolean {
    val standard = checkStandardPermissions(context)
    val manage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        android.os.Environment.isExternalStorageManager()
    } else {
        true
    }
    return standard && manage
}

@Composable
fun OnboardingFlow(
    onDismiss: () -> Unit,
    viewModel: MediaBrowserViewModel,
    settingsPrefs: android.content.SharedPreferences
) {
    val context = LocalContext.current
    var step by remember { mutableStateOf(1) } // 1: Backup check, 2: Music library source, 3: Theme selection
    var signedInInOnboarding by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    fun finish() {
        restoring = false
        settingsPrefs.edit().putBoolean("is_first_run", false).apply()
        onDismiss()
    }
    fun restoreThenFinish() {
        restoring = true
        restoreError = null
        viewModel.restoreBackupOnFirstRun(context, onDone = { finish() }, onError = { restoreError = it })
    }
    // Signed in: after choosing the music folder the cloud copy is restored and the app starts (no theme step)
    val finishOrTheme = {
        if (signedInInOnboarding) restoreThenFinish() else step = 3
    }
    if (restoring) {
        val es = context.resources.configuration.locales[0].language == "es"
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text(if (es) "Restaurando tu copia de la nube" else "Restoring your cloud backup") },
            text = {
                val error = restoreError
                if (error == null) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text((if (es) "No se pudo restaurar: " else "Couldn't restore: ") + error)
            },
            confirmButton = {
                if (restoreError != null) androidx.compose.material3.TextButton(onClick = { restoreThenFinish() }) { Text(if (es) "Reintentar" else "Retry") }
            },
            dismissButton = {
                if (restoreError != null) androidx.compose.material3.TextButton(onClick = { finish() }) { Text(if (es) "Seguir sin copia" else "Continue without it") }
            }
        )
    }
    var selectedTheme by remember {
        mutableStateOf(settingsPrefs.getString("app_theme", "cyberpunk") ?: "cyberpunk")
    }

    // Dynamic listener to update the state when the theme changes
    val listener = remember {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "app_theme") {
                selectedTheme = prefs.getString("app_theme", "cyberpunk") ?: "cyberpunk"
            }
        }
    }
    DisposableEffect(settingsPrefs) {
        settingsPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            settingsPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    val selectBackupFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, takeFlags)
                
                settingsPrefs.edit().putString("backup_dir_uri", uri.toString()).apply()
                
                val dirFile = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, uri)
                val backupFile = dirFile?.findFile("kev_music_player_backup.json")
                if (backupFile != null) {
                    val inputStream = context.contentResolver.openInputStream(backupFile.uri)
                    if (inputStream != null) {
                        viewModel.importBackup(
                             context = context,
                             inputStream = inputStream,
                             onSuccess = {
                                 settingsPrefs.edit().putBoolean("is_first_run", false).apply()
                                 android.widget.Toast.makeText(context, "Copia de seguridad restaurada con éxito", android.widget.Toast.LENGTH_LONG).show()
                                 onDismiss()
                             },
                             onError = { error ->
                                 android.widget.Toast.makeText(context, "Error al restaurar: ${error.localizedMessage}", android.widget.Toast.LENGTH_LONG).show()
                                 step = 2
                             }
                        )
                    }
                } else {
                    android.widget.Toast.makeText(context, "No se encontró ningún archivo 'kev_music_player_backup.json' en la carpeta seleccionada.", android.widget.Toast.LENGTH_LONG).show()
                    step = 2
                }
            } catch (e: Exception) {
                e.printStackTrace()
                android.widget.Toast.makeText(context, "Error al acceder a la carpeta: ${e.localizedMessage}", android.widget.Toast.LENGTH_LONG).show()
                step = 2
            }
        }
    }

    val selectOnboardingMusicFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, takeFlags)
                
                val path = getPhysicalPathFromTreeUri(context, uri)
                if (path != null) {
                    settingsPrefs.edit().putString("music_folder_path", path).apply()
                    android.widget.Toast.makeText(context, "Biblioteca configurada en: $path", android.widget.Toast.LENGTH_SHORT).show()
                    finishOrTheme()
                } else {
                    android.widget.Toast.makeText(context, "No se pudo obtener la ruta física de la carpeta", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                android.widget.Toast.makeText(context, "Error al configurar carpeta: ${e.localizedMessage}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    var isOnboardingSigningIn by remember { mutableStateOf(false) }

    val onboardingGoogleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.data != null) {
            isOnboardingSigningIn = true
            viewModel.handleGoogleSignInResult(
                context = context,
                intent = result.data,
                onSuccess = { _ ->
                    // Real-time sync brings lists, stats and lyrics by itself: no cloud-copy lookup or dialog.
                    // Signed in, the only thing left to ask is where the local music is.
                    isOnboardingSigningIn = false
                    signedInInOnboarding = true
                    android.widget.Toast.makeText(context, "Sesión iniciada con Google.", android.widget.Toast.LENGTH_SHORT).show()
                    step = 2
                },
                onError = { error ->
                    isOnboardingSigningIn = false
                    android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_LONG).show()
                }
            )
        } else {
            isOnboardingSigningIn = false
        }
    }

    val scrollState = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        // Ambient background atmospheric glows
        Box(
            modifier = Modifier
                .size(340.dp)
                .align(Alignment.TopStart)
                .offset(x = (-120).dp, y = (-80).dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                            Color.Transparent
                        )
                    )
                )
        )
        Box(
            modifier = Modifier
                .size(320.dp)
                .align(Alignment.BottomEnd)
                .offset(x = 120.dp, y = 80.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header: Brand & Progress Step Indicators
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "KEV MUSIC PLAYER",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Progress Step Dots
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (i in 1..3) {
                        val isActive = step == i
                        val isDone = step > i
                        val widthAnim by androidx.compose.animation.core.animateDpAsState(
                            targetValue = if (isActive) 28.dp else 8.dp,
                            label = "step_dot_width"
                        )
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .width(widthAnim)
                                .clip(RoundedCornerShape(3.dp))
                                .background(
                                    when {
                                        isActive -> MaterialTheme.colorScheme.primary
                                        isDone -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
                                    }
                                )
                        )
                    }
                }
            }

            // Central Card Container with AnimatedContent transitions
            androidx.compose.animation.AnimatedContent(
                targetState = step,
                transitionSpec = {
                    (androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { it / 6 }) togetherWith
                    (androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically { -it / 6 })
                },
                modifier = Modifier.fillMaxWidth(),
                label = "onboarding_step_content"
            ) { currentStep ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                ) {
                    Column(
                        modifier = Modifier
                            .padding(22.dp)
                            .fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        when (currentStep) {
                            1 -> {
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Backup,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }

                                Text(
                                    text = "Restaura tu Música",
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Black,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )

                                Text(
                                    text = "¿Tienes una copia de seguridad previa de tus ajustes, letras y listas de reproducción?",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                    textAlign = TextAlign.Center,
                                    lineHeight = 18.sp
                                )

                                Spacer(modifier = Modifier.height(2.dp))

                                Button(
                                    onClick = { selectBackupFolderLauncher.launch(null) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    )
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            "Restaurar Archivo Local",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp
                                        )
                                    }
                                }

                                 OutlinedButton(
                                    onClick = {
                                        isOnboardingSigningIn = true
                                        val signInIntent = viewModel.getGoogleSignInIntent(context)
                                        onboardingGoogleSignInLauncher.launch(signInIntent)
                                    },
                                    enabled = !isOnboardingSigningIn,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        if (isOnboardingSigningIn) {
                                            CircularProgressIndicator(
                                                color = MaterialTheme.colorScheme.primary,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                "Iniciando sesión con Google...",
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp
                                            )
                                        } else {
                                            Icon(Icons.Rounded.AccountCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                "Sincronizar con Google (Nube)",
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp
                                            )
                                        }
                                    }
                                }

                                OutlinedButton(
                                    onClick = { step = 2 },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            "Modo Local (Empezar desde Cero)",
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }

                            2 -> {
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FolderOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }

                                Text(
                                    text = "Ubicación de Música",
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Black,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )

                                Text(
                                    text = "Elige si prefieres reproducir una carpeta específica o dejar que escaneemos todo tu dispositivo.",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                    textAlign = TextAlign.Center,
                                    lineHeight = 18.sp
                                )

                                Spacer(modifier = Modifier.height(2.dp))

                                Button(
                                    onClick = { selectOnboardingMusicFolderLauncher.launch(null) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    )
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(Icons.Rounded.FolderSpecial, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            "Elegir Carpeta Específica",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp
                                        )
                                    }
                                }

                                OutlinedButton(
                                    onClick = {
                                        settingsPrefs.edit().remove("music_folder_path").remove("extra_music_folders").apply()
                                        finishOrTheme()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f))
                                ) {
                                    Text(
                                        "Escanear Todo el Dispositivo",
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                }
                            }

                            3 -> {
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Palette,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }

                                Text(
                                    text = "Elige tu Estilo",
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Black,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )

                                Text(
                                    text = "Personaliza el aspecto visual del reproductor:",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                    textAlign = TextAlign.Center
                                )

                                val themes = listOf(
                                    Triple("cyberpunk", "Cyberpunk Rosa", Brush.horizontalGradient(listOf(Color(0xFF8A2BE2), Color(0xFFFF007F)))),
                                    Triple("cyberpunk_purpura", "Cyberpunk Púrpura", Brush.horizontalGradient(listOf(Color(0xFF0C0514), Color(0xFFD000FF)))),
                                    Triple("petrol", "Azul Petróleo", Brush.horizontalGradient(listOf(Color(0xFF005F73), Color(0xFF0A9396)))),
                                    Triple("turquoise", "Turquesa", Brush.horizontalGradient(listOf(Color(0xFF00F5D4), Color(0xFF00BBF9)))),
                                    Triple("obsidian", "Obsidiana", Brush.horizontalGradient(listOf(Color(0xFF1A1A1A), Color(0xFF0A0A0A)))),
                                    Triple("monochrome", "Blanco y Negro", Brush.horizontalGradient(listOf(Color(0xFFFFFFFF), Color(0xFF888888)))),
                                    Triple("pixel", "Pixel Retro", Brush.horizontalGradient(listOf(Color(0xFF1D2B53), Color(0xFFFF77A8), Color(0xFFFFA300))))
                                )

                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    themes.forEach { (tag, name, previewBrush) ->
                                        val isSelected = selectedTheme == tag
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(
                                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.15f)
                                                )
                                                .clickable {
                                                    selectedTheme = tag
                                                    settingsPrefs.edit().putString("app_theme", tag).apply()
                                                }
                                                .border(
                                                    width = if (isSelected) 1.5.dp else 1.dp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                                                    shape = RoundedCornerShape(14.dp)
                                                )
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp, 16.dp)
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .background(previewBrush)
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(
                                                text = name,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                fontSize = 13.sp,
                                                modifier = Modifier.weight(1f)
                                            )
                                            RadioButton(
                                                selected = isSelected,
                                                onClick = {
                                                    selectedTheme = tag
                                                    settingsPrefs.edit().putString("app_theme", tag).apply()
                                                },
                                                colors = RadioButtonDefaults.colors(
                                                    selectedColor = MaterialTheme.colorScheme.primary,
                                                    unselectedColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                                                )
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(2.dp))

                                Button(
                                    onClick = {
                                        settingsPrefs.edit().putBoolean("is_first_run", false).apply()
                                        viewModel.scanFiles(isManual = true)
                                        onDismiss()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    )
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            "¡Empezar a Escuchar!",
                                            fontWeight = FontWeight.Black,
                                            fontSize = 15.sp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Footer subtle caption
            Text(
                text = "Puedes cambiar estas opciones en cualquier momento desde Ajustes",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

}
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is android.app.Activity) return context
        context = context.baseContext
    }
    return null
}

/**
 * Avisa al abrir la app si el sistema la tiene en "Restringida" (gestor de batería de Android/Motorola):
 * en ese estado puede cerrar la música en segundo plano. Se comprueba cada vez que la app vuelve al frente,
 * porque el sistema puede cambiarlo sin que el usuario toque nada. Se muestra una vez por sesión.
 */
@Composable
private fun BackgroundRestrictionWarning() {
    val context = LocalContext.current
    var restricted by remember { mutableStateOf(false) }
    var dismissed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val shizuku = com.kevshupp.kevmusicplayer.data.ShizukuHelper
    var shizukuRunning by remember { mutableStateOf(false) }
    var fixing by remember { mutableStateOf(false) }

    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        val isRestrictedNow = com.kevshupp.kevmusicplayer.data.BackgroundRestriction.isRestricted(context)
        shizukuRunning = shizuku.isRunning()
        // Si ya se concedió Shizuku, se corrige solo y sin avisar (el gestor de Motorola vuelve a
        // restringirla en segundo plano). El aviso solo aparece si el arreglo falla: antes se mostraba
        // primero y se cerraba un instante después, al terminar Shizuku.
        val job = if (isRestrictedNow && shizukuRunning && shizuku.hasPermission()) scope.launch {
            val fixed = shizuku.removeBackgroundRestriction(context)
            com.kevshupp.kevmusicplayer.data.TelemetryLogger.logWarn(
                context, "Shizuku", if (fixed) "Background restriction was back; removed again" else "Background restriction is back and could not be removed"
            )
            restricted = !fixed
        } else {
            restricted = isRestrictedNow
            null
        }
        onPauseOrDispose { job?.cancel() }
    }

    if (restricted && !dismissed) {
        AlertDialog(
            onDismissRequest = { dismissed = true },
            title = { Text("Batería restringida") },
            text = {
                Text(
                    "Android tiene a Kev Music Player en modo \"Restringido\", aunque en Ajustes aparezca otra cosa. " +
                        "Así puede detener la música en segundo plano.\n\n" +
                        "Abre la app en Ajustes → Batería y elige \"Sin restricciones\". " +
                        "Si vuelve a pasar, desactiva la \"Batería adaptable\" del teléfono." +
                        if (shizukuRunning) "\n\nSi Ajustes ya dice \"Sin restricciones\", usa Shizuku para quitar la restricción oculta." else ""
                )
            },
            confirmButton = {
                if (shizukuRunning) {
                    TextButton(enabled = !fixing, onClick = {
                        fixing = true
                        scope.launch {
                            val ok = shizuku.requestPermission() && shizuku.removeBackgroundRestriction(context)
                            fixing = false
                            if (ok) {
                                restricted = false
                                android.widget.Toast.makeText(context, "Listo: la música ya puede seguir en segundo plano", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                android.widget.Toast.makeText(context, "Shizuku no pudo quitar la restricción", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text(if (fixing) "Arreglando..." else "Arreglar con Shizuku") }
                    return@AlertDialog
                }
                TextButton(onClick = {
                    dismissed = true
                    try {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(android.net.Uri.parse("package:${context.packageName}"))
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }) { Text("Abrir ajustes") }
            },
            dismissButton = {
                TextButton(onClick = { dismissed = true }) { Text("Ahora no") }
            }
        )
    }
}

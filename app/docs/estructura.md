# Estructura de archivos (§3)

> Parte de `app.md` (índice en `/app.md`). Árbol de `app/src/main/java/...` con la función de cada archivo. Léelo para ubicar un archivo; la tabla "Dónde tocar" de `app.md` suele bastar.

---

## 3. Estructura del Proyecto y Archivos Clave

El código fuente se encuentra estructurado modularmente en `app/src/main/java/com/kevshupp/kevmusicplayer/`:

```text
com/kevshupp/kevmusicplayer/
├── MainActivity.kt                      # Contenedor principal, flujo de Onboarding y navegación Navigation3
├── KevMusicPlayerApplication.kt         # Manejador global de fallos, ajustes de rendimiento, Coil y arranque de SoulseekManager
│
├── data/                               # Capa de Datos y Modelos
│   ├── AudioFile.kt                     # Entidad Room de canción local
│   ├── AudioDao.kt                      # DAO de Room para operaciones CRUD de biblioteca
│   ├── AppDatabase.kt                   # Base de datos SQLite Room (Versión 11)
│   ├── AudioScanner.kt                  # Escaneo inteligente de MediaStore
│   ├── CoverArtRepository.kt            # Búsqueda y descarga de carátulas en HD (Deezer API 1000x1000)
│   ├── ArtistImageHelper.kt             # Búsqueda, caché y filtrado estricto de fotos de artistas (Deezer API)
│   ├── LyricsRepository.kt              # Repositorio de letras sincronizadas (.lrc) y traducciones
│   ├── SongIdentity.kt                  # Remapeo de ids de MediaStore y archivo de canciones huérfanas
│   ├── AppUpdater.kt                    # Comprobador y descargador de actualizaciones vía GitHub Releases
│   ├── TelemetryLogger.kt               # Registro seguro de errores y telemetría local
│   ├── HttpClients.kt                   # OkHttpClient compartido (un solo pool de conexiones)
│   ├── BackgroundRestriction.kt         # Detecta si Android tiene la app en batería "Restringida"
│   ├── MusicFolders.kt                  # Carpeta principal + carpetas de música adicionales
│   ├── LibraryNormalizer.kt             # Normalizar biblioteca con Deezer (rápida/completa) y escritura de etiquetas
│   ├── HomeMixes.kt                     # Mezclas de "Hecho para ti" (artistas, géneros, Redescubre, Sin escuchar)
│   ├── PreferenceConstants.kt           # Nombres de algunas preferencias (cobertura parcial)
│   ├── LibraryImport.kt                 # Mete en la biblioteca un audio llegado del PC o de Soulseek
│   ├── LyricsTranslator.kt              # Traducción por sistema de escritura
│   ├── MetadataProviders.kt             # Deezer, MusicBrainz o LRCLIB para el editor de etiquetas
│   ├── ArtistSplitter.kt                # Separa colaboraciones en artistas reales
│   ├── LauncherIcon.kt                  # Icono de la app según el tema
│   ├── TagText.kt                       # Repara textos de etiquetas dañados
│   ├── ShizukuHelper.kt                 # Quita la restricción de batería con Shizuku
│   ├── cast/                            # CastController, CastMediaServer, CastOptionsProvider
│   ├── together/TogetherController.kt   # Escuchar juntos (Nearby + Firestore)
│   ├── soulseek/SoulseekManager.kt      # Módulo opcional de Soulseek sobre soulseek-core
│   ├── remote/
│   │   ├── PcRemote.kt                  # El teléfono como mando mientras suena el PC
│   │   ├── RemoteControlServer.kt       # Servidor HTTP + WebSocket (NanoHTTPD) para KevMusic Desktop
│   │   ├── RemoteTelegramBridge.kt      # Búsquedas y descargas de Telegram pedidas desde el PC
│   │   └── SoulseekAccount.kt           # Cuenta de Soulseek compartida con el PC
│   ├── telegram/                        # Descargas a través de un bot de Telegram (TDLib)
│   │   ├── DeezerTrackSearch.kt         # Búsqueda de canciones en api.deezer.com/search
│   │   ├── TelegramMusicClient.kt       # Sesión de usuario TDLib, login y petición del audio al bot
│   │   ├── TelegramDownloadQueue.kt     # Cola en serie, guardado en la carpeta principal y escaneo
│   │   ├── OnDemandTracks.kt            # Modo bajo demanda: canciones remotas en la cola, caché o biblioteca
│   │   ├── LibraryMatcher.kt            # "Ya está en tu biblioteca" y normalización de textos (songKey)
│   │   ├── SongRepair.kt                # Búsqueda estricta en Deezer y reparación de canciones
│   │   └── ArtistAffinity.kt            # Ordena resultados por artistas que escuchas
│   └── cloud/                           # Módulo de Autenticación y Nube
│       ├── CloudUser.kt                 # Modelo de usuario de Google/Firebase
│       ├── CloudAuthManager.kt          # Gestión de autenticación con Google Play Services
│       ├── CloudDevices.kt              # Control entre dispositivos por Realtime Database
│       ├── SongRecovery.kt              # Recuperar canciones que faltan
│       ├── CloudBackupManager.kt        # Compresión GZIP y subida/restauración en Firestore
│       ├── RealtimePlaylistSync.kt      # Listas en tiempo real
│       └── RealtimeSongSync.kt          # Reproducciones y letras en tiempo real
│
├── playback/                            # Capa de Reproducción y Servicio de Audio
│   ├── PlaybackService.kt               # MediaLibraryService en segundo plano (Media3 ExoPlayer)
│   ├── MediaBrowserViewModel.kt         # ViewModel central del reproductor y biblioteca
│   ├── AudioIOHelpers.kt                # Helpers de manipulación de archivos y ContentResolver
│   ├── SmartRules.kt                    # Reglas para listas inteligentes
│   └── managers/                        # Gestores especializados
│       ├── AudioEffectsManager.kt       # Ecualizador 5 bandas, BassBoost, Virtualizer y Loudness
│       ├── VolumeFadeHelper.kt          # Crossfade, salto manual instantáneo y vigilante de reproducción atascada
│       ├── AudioFocusHelper.kt          # Gestión de foco de audio y ducking
│       ├── QueueManager.kt              # Gestión de colas de reproducción y barajado de entropía
│       ├── PlaylistManager.kt           # Creación y persistencia de listas de reproducción
│       ├── TagEditorManager.kt          # Edición física de etiquetas ID3 y metadatos
│       ├── StorageToolsManager.kt       # Organizar, migrar, escaneo profundo y limpieza de archivos
│       ├── IntegrityCheckerManager.kt   # Verificador de integridad (truncados y huecos de ceros)
│       ├── BatchLyricsManager.kt        # Descarga y borrado masivo de letras
│       ├── WidgetStateHelper.kt         # Actualiza el widget desde el servicio
│       ├── VideoClipGenerator.kt        # Generador de videos MP4 con audio, letra sincronizada y visualizador
│       ├── ClipRenderer.kt              # Dibujo de los cuadros (plantillas, formatos, fuentes, Pixel art)
│       ├── ClipHistory.kt               # Historial de videos creados (filesDir/clips)
│       └── BackupManager.kt             # Exportación e importación de copias de seguridad locales
│
├── data/social/                         # Amigos y fusión (Friends, FriendNfc, Blend, BlendBuilder)
│
├── widget/                              # Widgets del Sistema Android
│   ├── MusicWidget.kt                   # Widget interactivo para pantalla de inicio
│   ├── MusicWidgetReceiver.kt           # Receptor de eventos de widget
│   ├── ClipsWidget.kt                   # Widget de Mis videos (con su receptor)
│   └── WidgetTheme.kt                   # Colores del tema en los widgets
│
└── ui/                                  # Capa de Presentación (Jetpack Compose)
    ├── screens/
    │   ├── HomeScreen.kt                # Pantalla principal con saludo dinámico, avatar y favoritos
    │   ├── LibraryScreen.kt             # Explorador de biblioteca (Pistas, Artistas, Álbumes, Carpetas)
    │   ├── PlayerScreen.kt              # Reproductor expandido, carrusel de vinilo, fondo y letras
    │   ├── PlayerComponents.kt          # Componentes auxiliares del reproductor
    │   ├── SettingsScreen.kt            # Panel de ajustes centralizado (Hub + Subpáginas nativas)
    │   ├── MusicInsightsScreen.kt       # KevWrapped interactivo por historias (Estilo Spotify Wrapped)
    │   ├── BottomNavBar.kt              # Barra de navegación flotante y Mini-Reproductor Glassmorphism
    │   ├── LibraryComponents.kt         # Componentes reutilizables, PlayerStateInfo y ArtistImage
    │   ├── AlbumArtLoader.kt            # Cachés y carga de carátulas, rememberAlbumArt y AlbumArtImage
    │   ├── SongMosaic.kt                # Portada 2×2 de listas y mezclas; PixelArtCovers (carátulas en pixel art)
    │   ├── OnDemandSearch.kt            # Sección "En línea · bajo demanda" de la búsqueda
    │   ├── ArtistOnlineSection.kt       # Perfil de artista en línea y álbumes de Deezer
    │   ├── dialogs/                     # Diálogos modales
    │   │   ├── AddSongsToPlaylistDialog.kt, DeleteSongDialog.kt, SaveQueueDialog.kt
    │   │   ├── FriendsDialog.kt             # Amigos: código, QR, NFC y solicitudes
    │   │   ├── LocalNetworkPermission.kt    # Permiso de red local de Android 17
    │   │   ├── ClipHistoryHost.kt, CastDialog.kt, FileOperationDialogs.kt, SoulseekDialog.kt
    │   │   ├── SongRepairComponents.kt  # Botón y estado de "volver a descargar"
    │   │   ├── ShareClipDialog.kt       # Selector y generador interactivo de fragmentos en video con letras
    │   │   ├── ClipHistoryDialog.kt     # "Mis videos": reproducir, compartir, guardar, editar y eliminar
    │   │   ├── UserProfileDialog.kt     # Perfil de usuario, cambio de foto y estado de la nube
    │   │   ├── TagEditorDialog.kt       # Editor avanzado de etiquetas de canciones
    │   │   ├── AlbumEditorDialog.kt     # Editor de álbumes y carátulas
    │   │   ├── AlbumCoverEditorDialog.kt# Selección y recorte de carátula de álbum
    │   │   ├── MissingCoverFinderDialog.kt # Descarga masiva de carátulas faltantes con Deezer
    │   │   ├── DuplicateFinderDialog.kt # Detección y limpieza de canciones duplicadas
    │   │   ├── SongIntegrityDialog.kt   # Verificación de archivos corruptos
    │   │   ├── ShortSongsDialog.kt      # Filtrado de audios de corta duración
    │   │   ├── SearchLyricsDialog.kt    # Búsqueda manual de letras en línea
    │   │   ├── SleepTimerDialog.kt      # Temporizador de apagado
    │   │   ├── AudioSpecsDialog.kt      # Especificaciones técnicas de audio (códec, bitrate, hz)
    │   │   ├── TelegramDownloadDialog.kt# Login de Telegram, búsqueda en Deezer y descargas vía bot
    │   │   └── LibraryNormalizerDialog.kt # Revisión y aplicación de "Normalizar biblioteca"
    │   └── settings/                    # Secciones modulares de configuración
    │       ├── GeneralSettingsSection.kt
    │       ├── LibrarySettingsSection.kt
    │       ├── AudioSettingsSection.kt
    │       ├── PerformanceSettingsSection.kt
    │       ├── SystemSettingsSection.kt
    │       ├── AboutSettingsSection.kt  # Licencia MIT, Privacidad Local-First y Stack Tecnológico
    │       ├── CloudSyncCard.kt         # Tarjeta de estado de sincronización en la nube
    │       ├── OnDemandSettingsCard.kt, RemoteControlSettingsCard.kt
    │       ├── SoulseekSettingsCard.kt, SoulseekAccountCard.kt
    │       └── SettingsCommon.kt        # Helpers de diseño y colores para ajustes
    └── theme/
        ├── Color.kt                     # Paletas de color (Cyberpunk, Petrol, Turquoise, Obsidian, Mono)
        ├── Theme.kt                     # Configuración de MaterialTheme y Glassmorphism
        ├── PixelPalettes.kt             # Paletas de los temas Pixel Retro
        ├── PixelIcons.kt                # Iconos en pixel art (cuadrículas) y px() para los temas Pixel Retro
        └── Type.kt                      # Tipografías del sistema
```

---

# 📱 KevMusicPlayer — App Android

Índice y mapa de la app Android (`app/`). Lo común está en `contexto.md`; el PC y su protocolo, en `desktop.md`. Este archivo se carga siempre que se trabaja en `app/`, así que es corto a propósito: **el detalle y el porqué de cada regla viven en `app/docs/*.md`, que se leen bajo demanda** (tabla "Qué leer" más abajo). Las referencias §D.6, §G.3… siguen valiendo: cada archivo conserva la numeración original en su título.

---

## Guía rápida para orientarse en el código

Mapa revisado el 02/11/2026 (v1.16.0) y retocado hasta la v1.24.1. El porqué de cada regla está en `app/docs/` (índice abajo).

### Cómo encaja todo
- **Tres dueños de estado:** `PlaybackService` (reproductor, reproducciones, cola guardada; vive sin pantalla), `MediaBrowserViewModel` (biblioteca en memoria y fachada de la UI; solo existe con la app abierta) y objetos globales en `data/` (`TelegramMusicClient`, `TelegramDownloadQueue`, `OnDemandTracks`, `SoulseekManager`, `LibraryNormalizer`, `CastController`, `ClipHistory`, `CloudAuthManager`), que sobreviven a las pantallas y publican `StateFlow`.
- **La UI nunca toca ExoPlayer:** habla con un `MediaBrowser` (`viewModel.browser`) conectado al servicio. Por eso los cambios de cola salen del ViewModel o de `QueueManager` y llegan al servicio por Media3.
- **Sin inyección de dependencias:** el ViewModel crea sus gestores a mano y les pasa lambdas. Los singletons se enlazan con él por flujos y callbacks: `PlaybackService.playCounted`, `TelegramDownloadQueue.onSongSaved`, `OnDemandTracks.savedToLibrary` y los de `RemoteControlServer` (`libraryEdits`, `lyricsChanged`, `shuffleEnabled`, `smartPlaylists`).
- **Comprobar siempre qué pasa sin ViewModel:** el servicio y el servidor del PC pueden vivir solos. Con la app cerrada no hay `scanFiles()`, ni listas inteligentes, ni edición de listas desde el PC.
- **Inicialización por orden:** los `init` y propiedades del ViewModel corren en orden de declaración y el archivo los intercala con el código; usar un gestor antes de su declaración da `NullPointerException` al abrir (ya ocurrió, §H de `desktop.md`).

### Dónde tocar según la tarea
| Tarea | Archivos |
|---|---|
| Navegación, onboarding, permisos, aviso de batería | `MainActivity.kt` (`AppNavigation`, `Screen`: PermissionRequest, Home, Library, Player, Settings) |
| Escaneo y biblioteca | `MediaBrowserViewModel.scanFiles()`, `AudioScanner`, `SongIdentity`, `MusicFolders` |
| Columna nueva de canción | `AudioFile`, `AudioDao.getAllAudioFilesLightweight` (lista las columnas a mano), `AppDatabase` + `Migration` (§D.2.1) |
| Reproducción, notificación, errores, contar reproducciones | `PlaybackService` |
| Crossfade, salto manual, vigilante de atasco | `VolumeFadeHelper` (no hay `CrossfadeManager`) |
| Foco de audio y ecualizador | `AudioFocusHelper`, `AudioEffectsManager` |
| Controlar el PC (todo control nuevo pasa por aquí) | `data/remote/PcRemote.kt`, `data/cloud/CloudDevices.kt` (`docs/nube.md`, `docs/dispositivos.md`) |
| Cola y aleatorio | `QueueManager`, `ViewModel.playFile/shuffleAll/toggleShuffle` |
| Listas e inteligentes | `PlaylistManager`, `SmartRules`, `RealtimePlaylistSync` |
| Amigos y fusión | `data/social/` (`Friends`, `Blend`, `BlendBuilder`, `FriendNfc`), `FriendsDialog.kt`, `ViewModel.followBlends` (`docs/nube.md`; reglas en `docs/firestore-amigos.rules`) |
| Carátulas | `AlbumArtLoader.kt` (`rememberAlbumArt`, `decodeAlbumArtFromSources`), `AudioIOHelpers` (`findSavedCoverFile`) |
| Escribir etiquetas o mover archivos | `AudioIOHelpers`, `TagEditorManager`, `StorageToolsManager` (leer §D.4 antes) |
| Letras | `LyricsRepository`, `LyricsTranslator`, `BatchLyricsManager`, `ViewModel.fetchLyricsForCurrentSong`, `ScrollingLyricsView` en `PlayerComponents.kt` |
| Nube | `CloudAuthManager`, `CloudBackupManager`, `BackupManager` (formato de la copia), `Realtime*Sync`, `ViewModel.triggerAutoSync` |
| Ajustes | `SettingsScreen.kt` (`activeCategory`: general, addons, audio, performance, system, library, cloud, about) + `settings/*Section.kt`; su buscador usa `SettingSearchItem` |
| Buscar (botón central de la barra inferior) | `SearchScreen.kt` (lista mezclada y orden), botón en `BottomNavBar`; artista, álbum y lista se abren en la Biblioteca (`returnToSearchOnDetailBack`). Lo que recorre toda la biblioteca (`searchData()`) va fuera del hilo principal; 10 recientes guardadas, 5 a la vista |
| Reproductor | `PlayerScreen.kt`, `PlayerComponents.kt`, `MiniPlayer` en `LibraryComponents.kt` |

### Almacenamiento
- **Room** (`kev_music_player_db`, v11, una tabla `audio_files`, sin esquema exportado). La clave es el `_id` de MediaStore; negativa = canción bajo demanda (§D.7).
- **SharedPreferences:** `settings_prefs` (ajustes), `playback_prefs` (cola y posición), `equalizer_prefs`, `playlists_prefs` (`playlist_<nombre>`), `cloud_sync_state`, `scan_prefs`, `ondemand_prefs`, `remote_prefs`, `home_mixes_prefs`, `artist_images_prefs`, `lyrics_miss_cache`, `song_key_aliases`, `song_replacements`, `backup_prefs`, `metrics_prefs`. `PreferenceConstants` cubre solo una parte: la mayoría del código usa los nombres literales, así que hay que buscar también la cadena.
- **Archivos en `filesDir`:** `orphaned_songs.json`, `normalize_state.json`, `lyrics/`, `covers/`, `clips/`, `tdlib/`, `soulseek/`, `cloud_backups/`, `telemetry_errors.log` (máx. 250 KB). **En `cacheDir`:** `album_art_thumbnails/`, `deezer_cache/`, `ondemand/`, `story_clips/`, `remote_upload/`, `image_cache/` (Coil).
- **Firestore (`users/<uid>/`):** `backups/latest`, `playlists/<sha1>`, `songs/<sha1>`, `meta/stats`. Fuera de `users/`: `together/<código>` (sesiones de Escuchar juntos a distancia, §G.3).

### Convenciones
- **Textos:** casi toda la UI usa `getLocalized("español", "inglés")` en el código, no `strings.xml`.
- **Red:** `HttpClients.shared` + `org.json`; `kotlinx.serialization` solo se usa para claves de navegación y `AudioFile`.
- **Archivos muy grandes:** `LibraryComponents.kt`, `MediaBrowserViewModel.kt`, `LibrarySettingsSection.kt`, `PlayerScreen.kt`, `LibraryScreen.kt` y `MusicInsightsScreen.kt` superan las 2000 líneas. Buscar por nombre de función en vez de leerlos enteros. `LibraryComponents.kt` también contiene `PlayerStateInfo`, no solo componentes.
- **Tests:** unitarios en `app/src/test` (lógica pura: `LibraryMatcher`, `SongIdentity`, `SmartRules`, `HomeMixes`, `SongRepair`…) y de dispositivo en `androidTest` (`AudioWriteSafetyTest`, `VideoClipSpeedTest`, `PixelScenePreviewTest`; §D.4 explica cómo lanzarlos). La UI, el servicio y la nube no tienen tests: hay que probarlos en el teléfono.

### Código sin uso (no tomarlo como patrón)
- `audioFilesPagingFlow` y las consultas de paginación del DAO: las listas no usan Paging, sino `localAudioFiles`.
- `AudioDao.getAllAudioFilesFlow`, `deleteAll` y `keepOnlyIds` no se llaman en ningún sitio.

---

---

## 2. Stack Tecnológico y Arquitectura

```mermaid
graph TD
    UI["Interfaz Jetpack Compose (Material 3 / Glassmorphism)"] <--> VM["MediaBrowserViewModel"]
    VM <--> MS["MediaBrowser / PlaybackService (Media3)"]
    MS <--> EP["ExoPlayer / Audio FX (EQ, Bass, Virt, Loudness)"]
    VM <--> DB[("Base de Datos Room (SQLite / AudioDao)")]
    VM <--> Prefs["SharedPreferences (settings, playback, equalizer)"]
    VM <--> Net["APIs REST (Deezer API / LrcLib API)"]
    VM <--> Cloud["Firebase Cloud (Auth + Firestore GZIP)"]
    VM <--> Tags["jaudiotagger / mp3agic"]
```

- **Lenguaje:** 100% Kotlin (Coroutines, Flow, StateFlow).
- **UI Framework:** Jetpack Compose con Material 3 (`androidx.compose.material3`), Compose Animation, Compose Foundation, Compose Runtime.
- **Reproducción Multimedia:** `androidx.media3` 1.10.1 (`media3-exoplayer`, `media3-session`, `media3-common`).
- **Base de Datos Local:** Android Room (`androidx.room:room-runtime`, `androidx.room:room-ktx`, KSP) en versión 11.
- **Backend y Nube:**
  - **Firebase Auth:** Autenticación con Google (`GoogleAuthProvider` + `GoogleSignInOptions`).
  - **Cloud Firestore:** Almacenamiento NoSQL de respaldos en la nube bajo `users/<userId>/backups/latest`.
  - **Google Services:** integrado vía `google-services.json`. No se usa Firebase Storage.
- **Carga y Caché de Imágenes:** Coil Compose (`io.coil-kt:coil-compose`) + `LruCache` en memoria y almacenamiento WebP en disco.
- **Manipulación de Etiquetas:** `jaudiotagger` (`net.jthink:jaudiotagger:3.0.1`) y `mp3agic` (`com.mpatric:mp3agic:0.9.1`).
- **Consumo de APIs REST:** `OkHttp 4.10.0` y `org.json` (Deezer, LrcLib, MusicBrainz).
- **Otras piezas:** TDLib (`tdl-coroutines`), NanoHTTPD (PC y Chromecast), Cast Framework + MediaRouter, Glance (widgets), Shizuku y Navigation3. Android 13+ (`minSdk` 33, `targetSdk` 37), Kotlin 2.2.10, AGP 9.2.1.

---

---

## Reglas que no se pueden romper (resumen; el detalle está en el archivo indicado)
- **Audio del usuario:** nunca truncar ni reescribir un archivo en sitio; toda escritura pasa por `replaceAudioFileSafely()` / `copyAudioVerified()` (SHA-256). Un archivo cortado no se recupera. → `reglas-nucleo.md` §D.4
- **Room:** subir la versión sin `Migration` borra letras y estadísticas (`fallbackToDestructiveMigration`). No reescribir filas con `insertAll`; usar actualizaciones por columna. → `reglas-nucleo.md` §D.2
- **`localAudioFiles` es estable:** reproducir no lo modifica; las estadísticas van en `playStatsOverrides` y solo `PlaybackService` escribe `incrementPlayCount()`. → §D.2
- **Nube:** nunca subir antes de partir de la nube (`cloud_sync_state/baseline_<uid>`). Las claves de canción son `artista|título` normalizados, no el `_id`. → `nube.md`, `reglas-nucleo.md` §D.2.1
- **Pruebas en el teléfono:** nunca `connectedAndroidTest` sin `leaveApksInstalledAfterRun=true` (desinstaló la release una vez y se perdieron sesión de Telegram y Mis videos); no `pm clear` ni desinstalar la release. → `publicacion.md`, `pruebas.md`
- **Rendimiento:** no crear `Regex(...)`, `OkHttpClient()` ni `Brush` por canción o por cuadro; no leer letras en bloque; no sondear con bucles. → `rendimiento.md`, `ajustes-herramientas.md`
- **R8:** nunca `-keep class * { ... }` (anula el shrinking). TDLib 13.0.0: no subir sin actualizar Kotlin. → `publicacion.md`, `telegram.md`
- **Textos:** `getLocalized("es", "en")` en el código; casi nada en `strings.xml`.

## Qué leer según la tarea
| Si vas a tocar… | Lee |
|---|---|
| Inicio de sesión, Firestore, copias, onboarding, amigos (`data/social/`) | `app/docs/nube.md` |
| `playback/`, Room, MediaStore, escribir etiquetas, carátulas, fotos de artistas | `app/docs/reglas-nucleo.md` |
| Ajustes, `LibraryScreen`, Normalizar, duplicados, integridad, "Hecho para ti", pixel art | `app/docs/ajustes-herramientas.md` |
| Telegram, bajo demanda, reparar canciones | `app/docs/telegram.md` |
| Canciones para las cartas del Diario (`data/share/`, `ui/share/`; las usa otra app) | `app/docs/telegram.md` |
| Wrapped, clips de video | `app/docs/wrapped-videos.md` |
| Cast/DLNA, Dispositivos, Escuchar juntos, widgets | `app/docs/dispositivos.md` |
| Soulseek en el teléfono | `app/docs/soulseek.md` |
| Temas, iconos de la app, Glassmorphism | `app/docs/estilo.md` |
| Releases, R8, Baseline Profile, CI | `app/docs/publicacion.md` |
| Medir fluidez, probar por adb, tests de dispositivo | `app/docs/pruebas.md` |
| Optimizaciones ya hechas (no deshacer) | `app/docs/rendimiento.md` |
| Árbol de archivos completo | `app/docs/estructura.md` |

# Nube y sincronización en tiempo real (§4)

> Parte de `app.md` (índice en `/app.md`). Firestore, listas y reproducciones/letras en tiempo real, reglas de "nunca subir antes de partir de la nube". Léelo al tocar `data/cloud/`, el inicio de sesión o las copias.

---

## 4. Funcionamiento de la Sincronización Automática (Cloud Sync)

La sincronización automática en la nube de **KevMusicPlayer** permite mantener listas de reproducción, letras, estadísticas y configuraciones sincronizadas entre dispositivos sin transferir archivos de audio pesados:

```mermaid
sequenceDiagram
    participant UI as Usuario / Interfaz
    participant VM as MediaBrowserViewModel
    participant BM as CloudBackupManager
    participant FS as Cloud Firestore
    participant Local as Disco Local Cache

    UI->>VM: Modifica Playlist / Favorito / Letras
    VM->>VM: triggerAutoSync(debounceMs = 4000)
    Note over VM: Espera 4s para consolidar cambios múltiples
    VM->>BM: uploadBackupToCloud(user)
    BM->>BM: Exportar JSON + Compresión GZIP + Base64
    BM->>FS: Set users/{uid}/backups/latest (SetOptions.merge)
    BM->>Local: Guardar filesDir/cloud_backups/{uid}_latest.json
    BM-->>VM: Timestamp de sincronización actualizado
```

1. **Autenticación con Google:** Mediante `CloudAuthManager`, el usuario vincula su cuenta de Google (`GoogleSignInClient` + `FirebaseAuth`), obteniendo un identificador privado `user.uid`.
2. **Debouncing Inteligente (4 segundos):** Al realizar acciones consecutivas (ej. añadir 10 canciones seguidas a una lista), `triggerAutoSync()` espera 4000 ms para agrupar todas las operaciones en una única llamada a la red.
3. **Compresión GZIP en Memoria:** Reduce el tamaño del JSON de respaldo entre un 80% y 90% antes de subirlo a Firestore, ahorrando datos móviles y batería.
4. **Almacenamiento Privado en Firestore:** Se guarda exclusivamente en la ruta `users/<userId>/backups/latest` con reglas de seguridad que impiden el acceso a otros usuarios.
5. **Redundancia y Restauración:** Si no hay conexión o se restaura el backup en un dispositivo nuevo, `restoreBackupFromCloud()` descarga el paquete, lo descomprime y reconcilia las listas con las canciones presentes en el nuevo terminal.

### Sin modos de sincronización
- Desde la v1.4 la sincronización es siempre en tiempo real: se quitaron de Perfil y de Ajustes los modos (Tiempo real / Al salir / Diario / Manual) y el interruptor "Solo con Wi-Fi". `CloudAuthManager` carga siempre `autoSyncMode = "realtime"` y `syncWifiOnly = false` aunque las preferencias guarden otro valor. Queda un interruptor "Sincronización en tiempo real" (`isAutoSyncEnabled`): apagado detiene los oyentes de Firestore y la subida automática de la copia, y solo quedan las copias manuales. El diálogo de Perfil ya no tiene "Respaldar"/"Restaurar"; la copia manual (que además lleva los ajustes, que no van en tiempo real) sigue en Ajustes › Sincronización. "Contenido a sincronizar" sigue eligiendo listas, estadísticas, letras y ajustes.

### Listas en tiempo real (`data/cloud/RealtimePlaylistSync.kt`)
- Además de la copia comprimida, las listas (normales e inteligentes) se sincronizan **en tiempo real**, un documento por lista en `users/<uid>/playlists/<sha1(nombre)>` con `name`, `songs` (claves), `smart` (config JSON de las inteligentes), `deleted` y `updatedAt`. Se activa con sesión de Google y "Listas" incluidas en la sincronización (`includePlaylists`); el ViewModel lo arranca al observar `cloudUser`.
- **Claves de canción, no `_id`:** `songKey()` = `normalize(artista)|normalizeTitle(título)` (`LibraryMatcher`), porque el `_id` de MediaStore cambia entre teléfonos. Las claves sin canción local se conservan en la nube; al aplicarlas, con canciones repetidas se mantiene el id que ya estaba en la lista.
- **Dos versiones con el mismo artista y título** (otro álbum y más de 5 s de diferencia): al añadir una, la clave es `artista|título|álbum` (`listKey`, `resolveList`, `keysToRemove`). Sin esto el "me gusta" del dúo saltaba a la versión de estudio. `songs/` (reproducciones y letras) sigue compartido entre ambas.
- **Escrituras por cambio:** crear (`set merge`), añadir (`arrayUnion`), quitar (`arrayRemove`) y borrar (lápida `deleted = true` con `songs` vacío, para que otro dispositivo no la resucite al unir). Las portadas de lista no viajan (son rutas locales). Firestore guarda los cambios sin conexión y los sube al volver la red.
- **Oyente:** `addSnapshotListener` reescribe `playlists_prefs` con lo que dice la nube y llama a `loadPlaylists()`. No aplica nada con la biblioteca vacía; tras un escaneo con cambios, `reapply()` vuelve a aplicar la última instantánea.
- **Primera vez por cuenta y dispositivo** (`cloud_sync_state/realtime_playlists_<uid>`): espera una instantánea del servidor (no de caché) y **une** las listas locales con las de la nube con `arrayUnion` (nunca borra; una lista con lápida no se sube). Después la nube manda. Restaurar una copia (local o la antigua de la nube) llama a `mergeLocalIntoCloud()`, que repite esa unión para que el oyente no sustituya las listas restauradas.

### Reproducciones y letras en tiempo real (`data/cloud/RealtimeSongSync.kt`)
- Un documento por canción en `users/<uid>/songs/<sha1(clave)>` con `key`, `artist`, `title`, `playCount`, `lastPlayed`, `lyrics`, `translatedLyrics` y `updatedAt`. Se activa con sesión de Google según `includeStats` / `includeLyrics`.
- **Reproducciones:** `PlaybackService` llama a `recordPlay()` **después** de `incrementPlayCount()` en Room, con `FieldValue.increment(1)`: las de dos teléfonos se suman. Si el servicio vive sin la pantalla, toma el uid de `FirebaseAuth`. El oyente copia `playCount` y el `lastPlayed` más reciente a Room (`setPlayStats`); ambos a cero significa reinicio. **Reiniciar estadísticas** (Wrapped) es además un evento: `resetStats()` escribe `users/<uid>/meta/stats.statsResetAt`, y cada dispositivo con una marca más nueva que `realtime_stats_reset_seen_<uid>` ejecuta el reinicio local completo (`onRemoteStatsReset` → `resetPlayStatsLocal()`: Room, `playStatsOverrides` y huérfanas). Antes solo se ponían a cero los documentos de la nube y el otro teléfono conservaba las reproducciones de canciones sin documento (salió "1 canción escuchada" tras reiniciar en el otro). La unión inicial marca la hora como ya vista, para que un teléfono nuevo no borre lo que acaba de unir.
- **Letras:** `updateSongLyrics`, `updateSongTranslatedLyrics`, `deleteSongTranslatedLyrics` y la descarga masiva llaman a `syncLyricsToCloud()`; el oyente las escribe en Room y refresca `loadedLyrics`.
- **Bajo demanda y Cast también cuentan (07/11/2026):** `onTrackChangedForStats` acepta ids negativos. En `commitPendingPlay`, una remota ya descargada cuenta para su id local; si no, va a la nube con `recordPlay` (clave artista|título) y queda en `ondemand_prefs` (`plays_<deezerId>`, `last_played_<deezerId>`), que `OnDemandTracks.applyPendingPlays()` suma a Room al guardarla en la biblioteca (solo local: la nube ya las tiene). `swapToLocal` pasa `last_counted_media_id` de la remota a la local para no contarla dos veces. Transmitiendo, el reproductor local sigue a la TV en pausa: con `CastController.isCasting` la canción se cuenta al cambiar, sin esperar a `isPlaying`.
- **Lecturas mínimas:** el oyente solo pide `updatedAt > realtime_songs_seen_<uid>` (marca en `cloud_sync_state`), para no leer toda la biblioteca en cada arranque.
- **Primera vez por cuenta y dispositivo** (`realtime_songs_<uid>`): lee la nube del servidor, sube el **máximo** entre local y nube (sumar contaría dos veces un historial restaurado de la misma copia) y las letras que falten en la nube, vuelve a leer y aplica el resultado. Restaurar una copia llama a `mergeLocalIntoCloud()`. Un `startJob` evita uniones y oyentes duplicados cuando `cloudUser` emite dos veces.
- **Comprobado** (16/10/2026): con la base de datos de la app debug borrada, el reescaneo recuperó de la nube las reproducciones (243 canciones) y las letras (259).
- **La copia comprimida de la nube no lleva letras** (07/11/2026): ya viajan por canción, y con ellas `payloadGzip` pasó del límite de 1 MiB por documento de Firestore (`INVALID_ARGUMENT ... longer than 1048487 bytes`; la copia sin letras pesaba ~500 KB). `uploadBackupToCloud()` pasa `includeLyrics` solo si el tiempo real está apagado. La copia local (archivo) sigue con letras; restaurar una sin `cached_songs` no borra las letras existentes.
- **Ajuste nuevo = añadirlo a `BackupManager.PORTABLE_KEYS`** (o a la lista fija). El 25/12/2026 faltaban 36 (icono según el tema, pixel art, vistas, módulos, clips…). La copia se sube al salir de la app si cambió algo.
- **Ajustes y ecualizador no van en tiempo real**, a propósito: muchos son propios del dispositivo (carpetas, tasa de refresco, rendimiento) y la app los lee al arrancar. Siguen en la copia comprimida.
- **Probar sin romper la base de datos:** no copiar `kev_music_player_db` al teléfono sin sus `-wal`/`-shm`; Room la toma por dañada y la recrea vacía.

---

### Control entre dispositivos (Realtime Database, `data/cloud/CloudDevices.kt` ↔ `desktop/.../CloudRemote.kt`)
- Ver y controlar la otra app sin conexión directa ni emparejar (24/12/2026; el dueño lo probó, falta lo anotado en `contexto.md`). Base `https://kevmusicplayer-default-rtdb.firebaseio.com` (us-central1; la URL está escrita en las dos apps). Reglas: solo el dueño lee y escribe `users/$uid`.
- `users/<uid>/devices/<id>`: `kind` (phone/pc), `name`, `seen` (hora del servidor; para el teléfono el PC está en línea si < 45 s sonando o < 90 s parado), `state` (con `at`), y en el teléfono `queue` (hasta 200 desde 20 antes de la actual) y `queueFrom`. `users/<uid>/commands/<id>`: mensajes con el formato del WebSocket más `at` (se descartan a los 30 s) y `from` en los del PC. Las canciones viajan por artista y título.
- En el teléfono, un PC por la nube alimenta `RemoteControlServer.pcPlayback`/`handoffTargets`; si ese PC está por la red local, manda la local. Si el teléfono ya suena, un PC que empieza no le quita el reproductor, y una pausa de más de 10 min lo suelta. Vive lo que viva `PlaybackService`: con la app cerrada por Android no responde (haría falta FCM).
- La canción del PC que no está en la cola del teléfono se añade tras la actual desde su biblioteca (`PcRemote.findSong`), sin reemplazar nada (los `seekTo` del reproductor no se reenvían: al restaurar la cola reiniciaban la canción del PC); si el teléfono no la tiene, la barra inferior muestra título y artista igualmente. **Todo lo que haga el usuario tiene que llegar al PC**: botones de la app, cola (tocar, añadir, quitar, limpiar), aleatorio, repetir, notificación/auriculares (`onPlayerCommandRequest`) y widget; al añadir un control nuevo, pasarlo por `PcRemote`. Al cerrarse, el PC borra su nodo (`shutdownHook`); si muere de golpe, el teléfono lo da por cerrado al vencer ese plazo (hora del servidor) y «Traer aquí» suelta el control sin esperar respuesta. Para ahorrar batería y datos, el teléfono no sube nada sin un PC en línea y la cola solo cuando cambia (`updateChildren`; al reconectar, entera). El despertador suena en el teléfono (`PcRemote.localOnly`). Siguiente y anterior van al PC (`pcCmd` `next`/`prev`), igual que el volumen de su reproductor (`volume`, 0–100: barra en Dispositivos y botones físicos con la app en primer plano).
- La conexión local sigue siendo necesaria para pasar archivos, borrar canciones y Telegram del teléfono.

### Onboarding con sesión de Google (25/12/2026, sin probar en un teléfono limpio)
- Al elegir la carpeta de música con sesión iniciada, `restoreBackupOnFirstRun()` restaura la copia de la nube sin preguntar (conservando la carpeta recién elegida). La consulta se intenta 3 veces; si falla se avisa con "Reintentar" / "Seguir sin copia". **Un fallo de la consulta no es "no hay copia".** Sin copia se marca `baseline_<uid>` para que la subida automática funcione.
- **Por qué:** del 11/12 al 25/12 no se restauraba nada: ajustes, tema y ecualizador no llegaban, el teléfono nunca subía su copia (sin `baseline`) y `RealtimeSongSync` se daba por unido con la biblioteca aún vacía, perdiendo reproducciones y letras. Ahora espera a tener canciones (se relanza tras el escaneo).

- **Listas y "me gusta" que se perdían (16/12/2026):** `apply()` reescribe las listas locales con la nube, así que todo cambio local tiene que llegar a ella o reconocerse. Ahora: añadir con la sincronización inactiva fuerza una unión al reactivarla; los renombrados se detectan (`song_key_seen` → `song_key_aliases`); quitar borra también las claves antiguas; `loadPlaylists()` cancela la carga anterior. Sin probar aún en el teléfono.

- **Recuperar mis canciones (21/12/2026, sin verificar en el teléfono; `data/cloud/SongRecovery.kt` + `ui/screens/settings/RecoverSongsDialog.kt`, Ajustes › Biblioteca › Herramientas › «Teléfono nuevo»):** lee `users/<uid>/songs` del servidor (artista, título, `playCount` > 0), quita las claves que ya están en `localAudioFiles`, busca cada una en Deezer (mismo título y artista normalizados; si no hay coincidencia clara no descarga otra) y la manda a `TelegramDownloadQueue.enqueue()`. Corre en `RecoveryService` (primer plano `dataSync`, notificación de progreso con «Detener»; estado en `SongRecovery.run`), no en el diálogo, así que sigue con la app cerrada. Compara también sin paréntesis/«feat.» y por artistas sueltos (los documentos de `songs/` nunca se borran y quedan con nombres viejos: salían 205 «faltantes» con 1036 canciones locales), y antes de encolar descarta lo que `LibraryMatcher` ya reconoce por álbum y duración. Solo cubre lo que se ha reproducido: la nube no tiene un catálogo de la biblioteca ni los archivos. Necesita Telegram listo.

- **Documentos de `songs/` huérfanos, temporales e ignorados (21/12/2026, sin verificar en el teléfono):** los documentos nunca se borraban y «Recuperar mis canciones» los daba por faltantes. Ahora (1) Normalizar, tras escribir, llama a `RealtimeSongSync.migrateKeys()`: el documento de cada canción renombrada pasa a su clave nueva (reproducciones: el máximo; fecha: la más reciente; letra: la que haya) y se borra el viejo; (2) `recordPlay` marca `temporary = true` si el id es negativo (bajo demanda, sin archivo) y la quita si suena la de la biblioteca; (3) un documento con `temporary` o `recoveryIgnored` no se pide, y la lista de Recuperar permite descartar filas con × o todas a la vez (`SongRecovery.ignore`); (4) se descartan las claves de `RealtimePlaylistSync.keyAliases()` (ya renombradas). Los documentos anteriores a la marca `temporary` no se pueden distinguir: hay que descartarlos a mano una vez.

---

### Amigos (1.28.0–1.28.2, 26/12/2026; `data/social/`, `ui/screens/dialogs/FriendsDialog.kt`)
- Perfil › «Amigos». Código de 8 caracteres derivado del uid (`Friends.codeFor`), QR `kevmusic://friend/<código>` (también lo abre la cámara del teléfono), escáner de Google (sin permiso de cámara) y NFC.
- **NFC:** Android Beam no existe; el teléfono con Amigos abierto emula una tarjeta (`FriendNfcService`, AID en `res/xml/friend_apdu_service.xml`) y el otro lee con «Leer por NFC». El código solo se entrega con esa pantalla abierta.
- Firestore: `friendCodes/<código>` (nombre y foto) y `friendships/<uidMenor_uidMayor>` (`pending`/`accepted`; rechazar o eliminar borra el documento). **Las reglas van en la consola**: texto en `app/docs/firestore-amigos.rules`.
- **Fusión (26/12/2026; el dueño la probó con la 1.28.1, el reparto de la 1.28.2 sin comprobar; `data/social/Blend.kt` —test `BlendTest`— y `BlendBuilder.kt`):** «Fusión con <nombre>»: se crea en Listas › Crear › Fusión eligiendo al amigo (`blend_prefs/chosen_<uid>`, por teléfono) y sale en «Hecho para ti» y en Listas; si aún no se puede armar, la tarjeta dice por qué. Cada teléfono publica `tastes/<uid>` (150 canciones entre escuchadas y «Favoritos»; solo con «Estadísticas» en la sincronización), que solo leen los amigos aceptados; nunca se lee su `users/<uid>/songs`. Al crearla se elige reparto (`BlendStyle`) y tamaño (30/50/80). Se buscan candidatas del amigo hasta completar su parte (`resolveLoose`: admite colaboraciones escritas de otra forma) y las mías entran en proporción a las suyas encontradas (antes la 1.28.1 daba listas casi todas mías). Las que no tengo suenan bajo demanda (sin Telegram se omiten). Se rehace cada día (`blend_prefs`). Son listas de solo lectura dentro de `smartPlaylists` (`PlaylistManager.setBlends`): no se guardan ni se sincronizan; «Eliminar» solo deja de mostrarla. Solo existen con la app abierta (ViewModel).

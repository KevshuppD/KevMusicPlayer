# 🎵 KevMusicPlayer — Contexto General del Proyecto

Punto de entrada de la documentación del proyecto. Lo común a todo el repositorio está aquí; el detalle de cada subapp, en su archivo:

- **[`app.md`](app.md):** índice corto de la app Android (`app/`): mapa del código, reglas que no se pueden romper y tabla "qué leer". El detalle está en `app/docs/*.md` (nube, núcleo, ajustes, Telegram, videos, dispositivos, Soulseek, estilo, publicación, pruebas, rendimiento): léelo bajo demanda.
- **[`desktop.md`](desktop.md):** KevMusic Desktop (`desktop/`): puente con el teléfono y su protocolo, Soulseek, YouTube Music, empaquetado y rendimiento en el PC.

**Antes de tocar una subapp, lee su archivo (y, en la app, el `app/docs/` que indique su tabla).** Un cambio en `data/remote/` o en el protocolo afecta a las dos: lee ambos. Cada dato va en un solo archivo.

---

## 1. Propósito y Visión General
**KevMusicPlayer** es un reproductor de audio moderno, ligero y ultrarrápido desarrollado en **Kotlin y Jetpack Compose** para Android 13+ (API 33 a 37+). Su arquitectura está diseñada bajo la filosofía **Local-First**, ofreciendo una experiencia estética, fluida y altamente configurable sin depender de servicios de streaming externos.

### Pilares Funcionales:
1. **Biblioteca Local Inteligente:** Escaneo nativo con `MediaStore` y extracción de metadatos/etiquetas (ID3v1, ID3v2, FLAC, Vorbis, MP4) vía `jaudiotagger` y `mp3agic`.
2. **Sistema de Carga de Carátulas Multi-Nivel:** Arquitectura en 5 niveles de respaldo (RAM LruCache, Disco WebP, `loadThumbnail` acelerado por hardware, `MediaMetadataRetriever` protegido e imágenes de carpeta) con cero bloqueos y protección contra envenenamiento de caché.
3. **Sincronización y Respaldo en la Nube (Google Cloud / Firebase):** Inicio de sesión con Google (`GoogleSignInClient` + `FirebaseAuth`) y almacenamiento comprimido GZIP en Firestore de listas de reproducción, letras de canciones, estadísticas y configuraciones del usuario.
4. **Reproducción y Audio DSP:** Basado en `Jetpack Media3 / ExoPlayer` (`MediaSessionService`) con soporte para reproducción en segundo plano, controles de pantalla de bloqueo, integración de notificación multimedia nativa, ecualizador gráfico de 5 bandas, refuerzo de graves (*Bass Boost*), sonido envolvente virtualizado (*Virtualizer*), normalización de volumen (*ReplayGain*) y salto manual de pista instantáneo.
5. **Letras Sincronizadas y Traducidas:** Visualización y edición en tiempo real de letras sincronizadas (.lrc) o estáticas, con integración de búsqueda automática en línea (LrcLib API) y persistencia local/nube.
6. **Mantenimiento y Diagnóstico:** Herramientas integradas para detectar canciones duplicadas por hash/metadatos, verificar integridad de archivos corruptos, filtrar audios cortos (audios de WhatsApp/tonos) y descargar carátulas faltantes en HD desde Deezer API.
7. **KevMusic Wrapped (Historias Estilo Spotify Wrapped):** Resumen estadístico interactivo a pantalla completa con barras de progreso animadas, aura sonora, hábitos de escucha, arquetipos de personalidad y póster final exportable en PNG.
8. **Personalización Estética Neo-Glow / Glassmorphism:** Temas visuales (*Cyberpunk Rosa, Cyberpunk Púrpura, Azul Petróleo, Turquesa, Obsidiana AMOLED y Monocromo*), soporte de transparencia Glassmorphism en barra de navegación y tarjetas, fondo ambiental dinámico basado en los colores de la carátula, visualizador animado (FFT) y selector de tasa de refresco a **120 Hz**.
9. **Generador y Exportador de Clips de Video (Music Story / Reel):** Renderizado acelerado por hardware (`MediaCodec` H.264 + AAC + `MediaMuxer`) para exportar fragmentos de video (9:16 vertical o 1:1 cuadrado) con música, letras sincronizadas animadas, ondas de audio y carátula con vinilo girando directamente a WhatsApp, Instagram Stories, TikTok o galería.

---

## 2. Estructura del Repositorio

- `app/`: app Android (ver `app.md`).
- `desktop/`: KevMusic Desktop, proyecto Gradle independiente (ver `desktop.md`).
- `soulseek-core/`: fuentes compartidas por ambas (abajo).
- `changelog/`: notas de cada versión. `docs/`: receptor de Chromecast. `tools/`: generador de iconos.

### Código compartido
- **Núcleo compartido (`soulseek-core/`):** el protocolo, `SoulseekClient`, `Shares`, `Upnp`, `AlbumMatcher` (genérico: `AlbumMatcher.Album<T>`, `LocalSong`) y el agrupado y orden de resultados (`SlskResults.kt`: `FolderGroup`, `folderGroups()`, `rankSources()`, `splitPlan()`) están en `soulseek-core/src/main/kotlin/com/kevshupp/soulseek/`, que compilan el PC (`kotlin.srcDir` en `desktop/build.gradle.kts`) y la app (`kotlin.srcDir` en `app/build.gradle.kts`). No es un módulo Gradle: solo una carpeta de fuentes, sin Compose ni Android (JVM pura, `org.json` lo da Android o la dependencia del PC). El cliente recibe un `SlskSettings` (en el PC lo implementa `SoulseekConfig`), la carpeta de la cola y unos `SlskLabels` con los textos que dependen de dónde corre. En el PC queda `desktop/.../soulseek/SoulseekModels.kt` (`SoulseekConfig` y `DeezerAlbums.searchAlbums`).

---

## 3. Privacidad y Licencia
- **Licencia:** Distribuido bajo la Licencia **MIT (Código Abierto)**.
- **Privacidad Local-First:** Cero recopilación o venta de datos de telemetría a terceros. Todo el catálogo de canciones reside 100% en el dispositivo del usuario.

---

## 4. Publicación (reglas comunes)
- **Solo los tags `v*` publican release** (`release.yml`). Un tag de otro nombre (p. ej. `miamor`, 11/12/2026) marca un punto del historial y no compila nada.
- **No esperar a que termine la release:** tras empujar el tag, avisar que quedó subido y terminar, sin vigilar la compilación. El dueño la vigila y avisa si pasa algo.
- **Límite de la API de GitHub:** sin sesión, `api.github.com` permite 60 consultas por hora **por IP pública**, y el PC y el teléfono comparten la del router. No vigilar las compilaciones consultando la API en bucle: el 23/10/2026 se agotó y "Buscar actualizaciones" del teléfono (`AppUpdater.checkUpdate()`, que con cualquier respuesta distinta de 200 devuelve `null`) decía que no había versión nueva durante 15 min. Para comprobar una release, una o dos consultas espaciadas, o sin la API: `git ls-remote --tags origin`, la redirección de `github.com/<repo>/releases/latest` o `github.com/<repo>/releases.atom`. **Desde la app 1.18.4 y el PC 1.8.2** los buscadores de actualizaciones (`AppUpdater.latestRelease()`, `Updater.check()`) usan `releases.atom` si la API falla, y el paquete y las notas por sus direcciones fijas; "no se pudo comprobar" ya no se muestra como "al día". El 08/11/2026 se volvió a agotar (las ~15 aperturas del PC en pruebas gastan una consulta cada una).

---

## 5. Pendientes
- **Sin probar (30/12/2026, v1.29.1):** DLNA en segundo plano sin cortes y con notificación (`app/docs/dispositivos.md`); volumen y play desde el PC tras más de 10 min en pausa; líneas `[ProcessExit]` en el log de diagnóstico; `onTimeout` de las tareas largas (6 h, difícil de provocar).
- **1.29.0 (28/12/2026), probado a medias:** en el teléfono (Android 17) el dueño confirmó la autoreanudación por Bluetooth y le gustó el fondo neutro. Sin confirmar: que Dispositivos siga el selector del sistema, las pestañas de Apariencia y sus opciones en el tema Blanco y Negro, y Wrapped con fondo neutro. KevMusic Connect (play y volumen desde el PC con el teléfono en pausa un rato) puede chocar con la misma restricción de Android 17 (`app/docs/reglas-nucleo.md`).
- **Amigos y fusión (1.28.2, 26/12/2026), probado a medias:** el dueño confirmó que funciona (amigos y fusión). Por comprobar: el reparto nuevo y las opciones al crear (la 1.28.1 daba 29 canciones, casi todas propias), el diseño de las listas a pantalla completa (también desde Inicio; no se ha visto en el teléfono), NFC, «Estamos juntos › Compartir» con el permiso de red local, y eliminar amigo o fusión. Detalle en `app/docs/nube.md`.
- **1.27.2 (25/12/2026), sin probar del todo:** tamaño de interfaz y vista previa, restaurar los ajustes nuevos de la copia, «ya la tienes» compara duración entre álbumes, «me gusta» con dos versiones, Buscar muestra primero lo propio y las temporales en caché, y el onboarding restaura la copia. Falta probar: el onboarding en un teléfono limpio. El PC necesita release para entender las claves con álbum.
- **PC 1.10.2 (24/12/2026), por verificar:** que una actualización desde la 1.10.2 conserve el icono fijado en el panel de Mint y que «Reiniciar» abra la nueva. La fluidez se midió solo desplazando Inicio.
- **1.27.0/1.27.1 y PC 1.10.0/1.10.1 (24/12/2026), sin probar a fondo:** sin probar el aviso de cierre del PC (ni el corte a los 30 s por red local); el dueño probó el control por la nube; faltan el ahorro de subidas (abrir el PC con el teléfono ya sonando debe mostrarlo al momento; cortar y volver la red), borrar la canción que suena en el PC, los controles de la notificación y el despertador con un PC sonando. **Errores conocidos:** el temporizador de apagado de Android no hace nada (nada consume `sleepTimerMinutes`), la hoja de la cola muestra la del teléfono, no la del PC, y el widget puede salir en pausa mientras suena el PC.
- **Verificar en el teléfono (cambios del 11/12/2026, commit etiquetado `miamor`, aún sin release):** onboarding con sesión de Google sin diálogo de copia (probar con `pm clear` de la debug; elige la cuenta el dueño); "Hecho para ti" rotando en la release (la release no había cambiado nunca: se desconoce si además hay datos distintos que en la debug); pestañas de la biblioteca retenidas (comprobar que cada una conserva su scroll al volver); campo de búsqueda oculto en Carpetas y Playlists; barra inferior y encabezado de letras. Detalle en `app/docs/`.
- **PC, sin verificar (24/12/2026):** iniciar sesión con Google desde el navegador, crear/editar listas y el corazón sin teléfono (que el teléfono las reciba), ▶ de un resultado de Deezer en este PC, ecualizador de oído y temporizador. **Paridad que falta:** Wrapped, normalizar/duplicados/etiquetas/carátulas, editar y buscar letras, listas inteligentes sin teléfono, crossfade y despertador.
- **PC:** `desktop/.../HomeMixes.kt` aún no rota artistas y géneros como el teléfono. **Por decidir:** si el aviso "Sonando en <PC> · Traer aquí" sobra con el botón Dispositivos.
- **Sin confirmar desde el 11/11/2026** (el código ya está en el historial, c643bcf y v1.20.0): Descargar › Telegram sin teléfono en el PC (el dueño dijo que "no descarga nada"; falta ver el estado de la cola) y que no vuelva el cierre nativo de TDLib (SIGSEGV; GTK se carga al arrancar con `Mpv.fixNumericLocale()`; si aparece un `hs_err_pid*.log` con la app abierta, revisarlo).
- **Pausa espontánea (11/12/2026):** la release se pausó sola sin foco perdido ni tecla Bluetooth (ver `app/docs/pruebas.md`). Si se repite, leer `Playback_PlayWhenReady` en el log de una debug depurable.
- **Pruebas de dispositivo inconclusas:** `VideoClipSpeedTest` y `AudioWriteSafetyTest` se saltan por `assumeTrue` en la debug vacía; para validarlos hay que completar su onboarding y darles canciones.
- **Escuchar juntos: calibrar con el micrófono (app, `data/together/TogetherController.kt`).** El reloj ya queda a ~5–20 ms; falta el retraso de salida de audio de cada teléfono (altavoz 20–80 ms, Bluetooth +150–300 ms), hoy compensado a mano con "Ajuste fino". Idea: botón "Calibrar" con ambos teléfonos juntos; cada uno emite un pitido en un instante acordado por el reloj común, el micrófono de uno graba ambos y la distancia entre pitidos se guarda en `settings_prefs/together_offset_ms`. Meta: ±10–20 ms. Usa el permiso de micrófono que ya tiene el visualizador.
- **Sin verificar de la 1.24.0/1.24.1 (15/12/2026):** en el teléfono faltan por comprobar el retraso al abrir Buscar (arreglado sin medirlo), «Ver más» de recientes (hace falta una sexta búsqueda), el menú ⋮ de Buscar, las pestañas nuevas del cuadro de Normalizar y que una segunda revisión completa ya no repita año ni *GOLDEN/Golden*. Al menos 7 canciones (KARD, *APT.*) quedaron con pista `100x` en el archivo; una revisión completa las propone.
- **Sin verificar de la 1.25.0 (16/12/2026):** en el teléfono faltan guardar una temporal desde el reproductor, el despertador sonando a su hora, los arreglos de sincronización de «Me gusta» y que DLNA cuente las escuchas.
- **Sin verificar de la 1.26.0 (21/12/2026; solo se probó la debug, no la release):**
  - **Recuperar mis canciones** (`data/cloud/SongRecovery.kt`): la lista y el descarte (×) sí se vieron; **el botón «Descargar» nunca se pulsó** (búsqueda en Deezer, cola de Telegram, notificación). Tras normalizar quedaban 79 «faltantes»: temporales viejos sin marca (hay que descartarlos una vez, ×) y títulos coreanos/japoneses de canciones que sí se tienen con título en inglés (la comprobación contra Deezer los salta al descargar, pero cuentan en el número). `OnDemandTracks.temporarySongs()` los descarta solo en este teléfono.
  - **Notificaciones de tareas largas** (`data/BackgroundTasks*.kt`, ver `app/docs/ajustes-herramientas.md`): comprobar en el teléfono cada una, que la X no las detiene y que tocar el aviso final abre el diálogo con los resultados guardados (`MainActivity.openToolRequest`). Sin conectar: escaneo normal, letras en bloque (tiene su notificación y `viewModelScope`; cerrar la app la cancela), duplicados y canciones cortas.
  - **Normalizar escribe en la nube:** `RealtimeSongSync.migrateKeys()` mueve el documento de cada canción renombrada a su clave nueva y borra el viejo. Nunca se vio ejecutarse en Firestore: revisar `users/<uid>/songs` tras una normalización (reproducciones y letras intactas, sin documentos duplicados).
  - **Letras Pixel:** las escalas (Silkscreen 0.8, VT323 1.2, Press Start 0.62) y los pesos de Pixelify (Bold se dibuja a 500) están ajustados a ojo en un solo teléfono. VT323 con separación -0.7 sp toca letras en negrita.
  - **`setSingle()` en etiquetas:** corrige FLAC con varios `ARTIST`, comprobado en 21 archivos; no en MP3 con ID3v2.4 con dos `TPE1` ni en Ogg/M4A.
  - **Normalizar, ideas sin hacer:** releer el archivo tras escribir y marcar como fallida la canción cuyo valor no coincida (dos veces dijo «actualizada» y el álbum no cambió; luego resultó ser un vaivén de Deezer, pero el aviso falso no se descartó); revisar las tres «sin hallar».
  - **Archivos `.kmp_dl_*`:** MediaStore parece indexar el archivo de descarga a medias de Telegram y llegó a contarse como reproducción («Unknown Artist - .kmp_dl_Ado - Monstruo»). Sin investigar; ocultarlos con `.nomedia` o excluirlos al escanear.

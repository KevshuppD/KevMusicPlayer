# Compilación y publicación (§7)

> **R8 y reflexión (26/12/2026):** con AGP 9, `-keep class X` no conserva el constructor. La 1.28.0 se cerraba al escanear un QR (registradores de ML Kit sin `<init>()`); revisar `outputs/mapping/release/usage.txt` al añadir una librería que cree clases por reflexión.

> Parte de `app.md` (índice en `/app.md`). R8, Baseline Profile, script de release y GitHub Actions.

---

## 7. Automatización de Compilación y Publicación (CI/CD)

### Reglas de R8 (`app/proguard-rules.pro`)
- **Nunca usar `-keep class * { ... }`:** con `class *` R8 conserva todas las clases de la app y de las librerías aunque el bloque de miembros no coincida, y el shrinking queda anulado (APK release de 39 MB, con `material-icons-extended` entero). Las clases de Room se conservan con `-keep @androidx.room.Entity class *` (y lo mismo para `Database`/`Dao`); Room, OkHttp y Firebase ya traen sus propias reglas. Con el cambio el APK bajó a 16 MB.

### Baseline Profile (v1.20.2)
- Módulo `baselineprofile/` (`BaselineProfileGenerator`: arranque, Inicio, Biblioteca, artista, álbumes) y `profileinstaller`, que compila el perfil al instalar el APK (la app no viene de Play). El perfil está en Git (`app/src/release/generated/baselineProfiles/`): la CI no lo genera, solo lo empaqueta (`assets/dexopt/baseline.prof`).
- Regenerar con el teléfono conectado, desbloqueado y la debug ya configurada: `./gradlew :app:generateReleaseBaselineProfile`. Las variantes `nonMinifiedRelease`/`benchmarkRelease` usan el paquete y la firma de la debug (`androidComponents.onVariants` en `app/build.gradle.kts`; en el DSL el plugin lo pisaba). Al terminar, `installDebug` para recuperar la debug normal (la variante no lleva la tuerca).
- **Sin perfil de arranque (`startup-prof.txt`):** con él, R8 optimizó distinto el código de arranque y la v1.20.1 se cerraba al abrir: `VerifyError` en `MediaCodecVideoRenderer` de Media3 (`buildVideoRenderers` ← `PlaybackService.onCreate`). Solo se usa `baseline-prof.txt` (`includeInStartupProfile = false`). Para probar un cambio de R8 sin tocar la release: `./gradlew :app:installBenchmarkRelease` (minificada, con paquete y firma de la debug).
- **Nunca sin `android.injected.androidTest.leaveApksInstalledAfterRun=true`** (`gradle.properties`): el 14/11/2026 la primera prueba intentó instalarse sobre la release, falló por firma y Gradle desinstaló la release al limpiar (se perdieron la sesión de Telegram y Mis videos).

### Script de Publicación Local
Ubicado en `/home/kevshupp/Escritorio/publicar_release.sh` (con alias `release` en `~/.bashrc`):
1. Solicita el mensaje del cambio y el tipo de versión (*patch*, *minor* o *major*).
2. Incrementa automáticamente el `versionCode` (+1) y `versionName` en `app/build.gradle.kts`.
3. Realiza el commit, genera el tag de Git y ejecuta `git push origin main --tags`.

### GitHub Actions Workflow (`.github/workflows/release.yml`)
- Se dispara automáticamente al recibir un nuevo tag `v*` o vía `workflow_dispatch`.
- Decodifica el secreto `GOOGLE_SERVICES_JSON_BASE64` para generar `app/google-services.json` de forma segura.
- Compila con Gradle (`./gradlew assembleRelease`).
- Publica el APK firmado y optimizado en **GitHub Releases**. Las notas de la versión salen de `changelog/<tag>.md` (por ejemplo `changelog/v1.2.47.md`) si existe; si no, se usa el changelog automático de GitHub (lista de commits).
- **Aviso y descarga automáticos:** Ajustes › Acerca de tiene dos interruptores: `update_auto_check` (por defecto activado; `MainActivity` solo busca al abrir si está activo) y `update_auto_download` (por defecto desactivado; si hay versión nueva empieza `startUpdateDownload()` sin esperar al botón y al terminar abre el instalador, que el sistema siempre pide confirmar). Las claves están en `AppUpdater.KEY_AUTO_CHECK`/`KEY_AUTO_DOWNLOAD`.
- **Buscador de actualizaciones y tags sin release (20/11/2026, v1.21.2):** `releases.atom` también lista los tags que aún no tienen release (la CI tarda en compilar el APK), y `AppUpdater.fromFeed()` armaba la dirección del APK a ciegas: con la API caída ofrecía v1.21.1 cuyo APK daba 404. Ahora toma las 3 versiones más altas del feed y ofrece la primera cuyo APK responde 200 a un HEAD (`apkExists()`); si ninguna, no hay actualización.
- **Notas de la versión:** antes de crear el tag se escribe `changelog/vX.Y.Z.md` con la lista de cambios en lenguaje para el usuario (viñetas `- ` anidadas con dos espacios, `**negrita**`). La app la muestra en el diálogo de actualización: `AppUpdater.checkUpdate()` lee `body` con `JSONObject` (antes una regex lo cortaba en la primera comilla) y `AppUpdater.formatChangelog()` convierte ese Markdown en viñetas y negritas.

---

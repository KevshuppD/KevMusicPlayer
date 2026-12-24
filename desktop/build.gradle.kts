import java.util.Properties
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
    id("org.jetbrains.compose") version "1.9.3"
}

group = "com.kevshupp.kevmusic"
// Versión del PC, independiente de la app Android. publicar.sh la sube y crea el tag desktop-v<versión>
version = "1.10.2"

// La app conoce su propia versión (para buscar actualizaciones) mediante un objeto generado
val generateBuildInfo by tasks.registering {
    val out = layout.buildDirectory.dir("generated/buildinfo")
    val ver = project.version.toString()
    // Credenciales de Telegram (my.telegram.org), como en la app: de local.properties de la raíz o del entorno
    val rootProps = Properties().apply {
        val f = rootDir.resolve("../local.properties"); if (f.exists()) f.inputStream().use { load(it) }
    }
    val tgId = (rootProps.getProperty("TELEGRAM_API_ID") ?: System.getenv("TELEGRAM_API_ID") ?: "0").trim().toIntOrNull() ?: 0
    val tgHash = (rootProps.getProperty("TELEGRAM_API_HASH") ?: System.getenv("TELEGRAM_API_HASH") ?: "").trim()
    inputs.property("version", ver)
    inputs.property("tgId", tgId)
    inputs.property("tgHash", tgHash)
    outputs.dir(out)
    doLast {
        val file = out.get().file("com/kevshupp/kevmusic/desktop/BuildInfo.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            "package com.kevshupp.kevmusic.desktop\n\nobject BuildInfo {\n    const val VERSION = \"$ver\"\n" +
                "    const val TELEGRAM_API_ID = $tgId\n    const val TELEGRAM_API_HASH = \"$tgHash\"\n}\n"
        )
    }
}
sourceSets.main {
    kotlin.srcDir(generateBuildInfo)
    // Cliente de Soulseek compartido con la app de Android
    kotlin.srcDir("../soulseek-core/src/main/kotlin")
}

kotlin {
    jvmToolchain(21)
}

// Runtime del paquete: Java 25 por su caché AOT (cds-train.sh), que abre la ventana en ~1,4 s frente a ~3,3 s con
// Java 21 + AppCDS (medido en el portátil). Kotlin sigue compilando con el toolchain 21. En GitHub Actions lo da
// setup-java (JAVA_HOME_25_X64); en local, RUNTIME_JDK o la primera ~/.jdks/jdk-25*.
val runtimeJdk: String? = System.getenv("RUNTIME_JDK")
    ?: System.getenv("JAVA_HOME_25_X64")
    ?: File(System.getProperty("user.home"), ".jdks").listFiles()
        ?.filter { it.name.startsWith("jdk-25") && File(it, "bin/java").exists() }
        ?.maxByOrNull { it.name }?.absolutePath
if (runtimeJdk == null) logger.warn("Sin JDK 25 para el paquete: se usará el del toolchain (sin caché AOT)")

// El runtime recortado por jlink no trae el archivo CDS (lib/server/classes.jsa) del JDK y la JVM arrancaba
// cargando todas las clases base desde cero. Se genera con el propio runtime: Compose lo recorta sin bin/java
// (--strip-native-commands, por eso no sirve el plugin --generate-cds-archive de jlink), así que se copia un
// momento el lanzador `java` del mismo JDK, se ejecuta -Xshare:dump y se borra.
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask>().configureEach {
    doLast {
        val runtime = destinationDir.get().asFile
        val java = File(runtime, "bin/java")
        val jdkJava = File(javaHome.get(), "bin/java")
        if (!jdkJava.exists()) return@doLast
        java.parentFile.mkdirs()
        jdkJava.copyTo(java, overwrite = true)
        java.setExecutable(true)
        try {
            val proc = ProcessBuilder(java.absolutePath, "-Xshare:dump").redirectErrorStream(true).start()
            proc.inputStream.readAllBytes()
            if (proc.waitFor() != 0) logger.warn("No se pudo generar el archivo CDS del runtime")
        } finally {
            java.delete()
            java.parentFile.takeIf { it.list()?.isEmpty() == true }?.delete()
        }
    }
}

// Telegram en el PC (TDLib, la misma versión que la app): el jar trae los binarios de todos los sistemas (~105 MB);
// se copia sin ellos salvo el del sistema que compila, así el .deb solo lleva linux/x64 y el .msi windows/x64.
val tdl by configurations.creating { isTransitive = false }
val tdlSlim by tasks.registering(Jar::class) {
    val keep = if (System.getProperty("os.name").lowercase().contains("windows")) "windows/x64/" else "linux/x64/"
    archiveFileName.set("tdl-coroutines-jvm-13.0.0-slim.jar")
    destinationDirectory.set(layout.buildDirectory.dir("tdl"))
    from({ zipTree(tdl.singleFile) }) {
        exclude { e -> listOf("linux/", "macos/", "windows/").any { e.path.startsWith(it) } && !e.path.startsWith(keep) }
    }
}

dependencies {
    tdl("dev.g000sha256:tdl-coroutines-jvm:13.0.0")
    implementation(files(tdlSlim))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:atomicfu-jvm:0.32.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.11.0")
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
    // Modo local: audio con libmpv (JNA) y etiquetas con jaudiotagger (la misma que la app Android)
    implementation("net.java.dev.jna:jna:5.15.0")
    implementation("net.jthink:jaudiotagger:3.0.1")
    testImplementation(kotlin("test"))
    implementation("org.jmdns:jmdns:3.6.4")
    implementation("org.slf4j:slf4j-nop:2.0.16")
    // MPRIS (teclas multimedia y applet de sonido de GNOME/Cinnamon) por D-Bus
    implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
}

compose.desktop {
    application {
        mainClass = "com.kevshupp.kevmusic.desktop.MainKt"
        runtimeJdk?.let { javaHome = it }
        // Para fijar WM_CLASS (ver setWmClass() en Main.kt) y que Cinnamon asocie la ventana con su lanzador
        jvmArgs += listOf("--add-opens", "java.desktop/sun.awt.X11=ALL-UNNAMED")
        // Sin tope, Java puede quedarse hasta con un cuarto de la RAM
        jvmArgs += "-Xmx512m"
        // Skiko llama a System.gc() cada 30 s mientras dibuja: como limpieza completa paraba la app 30-60 ms (un tirón).
        // En segundo plano quedan ~20 ms. ZGC lo quita del todo, pero retrasaba el arranque de 1,8 a 2,3 s
        jvmArgs += "-XX:+ExplicitGCInvokesConcurrent"
        nativeDistributions {
            // appResources/windows-x64/libmpv-2.dll la descarga desktop-release.yml antes de empaquetar el .msi
            appResourcesRootDir.set(project.layout.projectDirectory.dir("appResources"))
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage, TargetFormat.Msi)
            packageName = "kevmusic-desktop"
            packageVersion = project.version.toString()
            description = "Control remoto de escritorio para KevMusicPlayer"
            vendor = "kevshupp"
            modules("java.naming", "jdk.unsupported", "jdk.security.auth", "jdk.net", "jdk.httpserver", "java.logging")
            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
                menuGroup = "AudioVideo"
                appCategory = "Audio"
                shortcut = true
                debMaintainer = "kevshupp@users.noreply.github.com"
            }
            // Se compila en un runner de Windows (desktop-release.yml): jpackage solo genera paquetes de su sistema
            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
                menuGroup = "KevMusic"
                shortcut = true
                dirChooser = false
                perUserInstall = false
                // Fijo para siempre: es lo que hace que un .msi nuevo reemplace al instalado en vez de duplicarlo
                upgradeUuid = "5b0c7a1e-3f42-4d6a-9c1b-8e2f6a7d4b93"
            }
        }
    }
}

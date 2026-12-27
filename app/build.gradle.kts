import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.devtools.ksp)
    alias(libs.plugins.jetbrains.kotlin.plugin.serialization)
    alias(libs.plugins.google.services)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "com.kevshupp.kevmusicplayer"

    // Cliente de Soulseek compartido con KevMusic Desktop (protocolo, descargas y compartidos)
    sourceSets.getByName("main").kotlin.srcDir("../soulseek-core/src/main/kotlin")
    compileSdk = 37

    defaultConfig {
        applicationId = "com.kevshupp.kevmusicplayer"
        minSdk = 33
        targetSdk = 37
        versionCode = 117
        versionName = "1.28.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Credenciales de la API de Telegram (my.telegram.org): local.properties o variables de entorno, nunca en Git
        val localProps = Properties().apply {
            val f = rootProject.file("local.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        val tgApiId = (localProps.getProperty("TELEGRAM_API_ID") ?: System.getenv("TELEGRAM_API_ID") ?: "0").trim()
        val tgApiHash = (localProps.getProperty("TELEGRAM_API_HASH") ?: System.getenv("TELEGRAM_API_HASH") ?: "").trim()
        buildConfigField("int", "TELEGRAM_API_ID", tgApiId.toIntOrNull()?.toString() ?: "0")
        buildConfigField("String", "TELEGRAM_API_HASH", "\"$tgApiHash\"")

        // TDLib pesa ~20 MB por arquitectura: solo las de teléfonos reales
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    signingConfigs {
        // Debug: siempre shared.keystore (su SHA-1 está registrado en la app debug de Firebase)
        create("shared") {
            storeFile = file("shared.keystore")
            storePassword = "password"
            keyAlias = "devkey"
            keyPassword = "password"
        }
        // Release: llave privada desde GitHub Actions (variables RELEASE_*) o, en el PC,
        // ~/.android-keys/kevshupp-release.jks con RELEASE_KEYSTORE_PASSWORD en local.properties
        create("release") {
            val localProps = Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            val localKeystore = file("${System.getProperty("user.home")}/.android-keys/kevshupp-release.jks")
            val keystoreFilePath = System.getenv("RELEASE_KEYSTORE_FILE")
                ?.takeIf { it.isNotEmpty() } ?: localKeystore.takeIf { it.exists() }?.path
            val alias = System.getenv("RELEASE_KEY_ALIAS") ?: localProps.getProperty("RELEASE_KEY_ALIAS") ?: "kevshupp"
            val pass = System.getenv("RELEASE_KEYSTORE_PASSWORD") ?: localProps.getProperty("RELEASE_KEYSTORE_PASSWORD")
            if (!keystoreFilePath.isNullOrEmpty() && file(keystoreFilePath).exists() && alias.isNotBlank() && !pass.isNullOrBlank()) {
                storeFile = file(keystoreFilePath)
                storePassword = pass
                keyAlias = alias
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: localProps.getProperty("RELEASE_KEY_PASSWORD") ?: pass
            } else {
                storeFile = file("shared.keystore")
                storePassword = "password"
                keyAlias = "devkey"
                keyPassword = "password"
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-DEBUG"
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isCrunchPngs = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            keepDebugSymbols += listOf(
                "**/libandroidx.graphics.path.so",
                "**/libdatastore_shared_counter.so"
            )
        }
        resources {
            excludes += listOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

composeCompiler {
    includeSourceInformation = false
}

// Variantes que crea el plugin de Baseline Profile para generar el perfil en el teléfono: con el paquete y la
// firma de la debug, para no reemplazar la release instalada (y google-services tiene ese cliente). En el DSL
// no sirve: el plugin las configura después y las dejaba con el paquete de la release.
androidComponents {
    onVariants(selector().withBuildType("nonMinifiedRelease")) { variant ->
        variant.applicationId.set("com.kevshupp.kevmusicplayer.debug")
        variant.signingConfig.setConfig(android.signingConfigs.getByName("shared"))
    }
    onVariants(selector().withBuildType("benchmarkRelease")) { variant ->
        variant.applicationId.set("com.kevshupp.kevmusicplayer.debug")
        variant.signingConfig.setConfig(android.signingConfigs.getByName("shared"))
    }
}

dependencies {
    // Instala el Baseline Profile al instalar el APK (la app no viene de Play, que lo haría en la nube)
    implementation(libs.androidx.profileinstaller)
    "baselineProfile"(project(":baselineprofile"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation("com.google.android.gms:play-services-cast-framework:22.1.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.compose.adaptive)
    implementation(libs.androidx.compose.adaptive.navigation3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)
    implementation(libs.coil.compose)
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("com.mpatric:mp3agic:0.9.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.core)
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation(libs.material)
    implementation(libs.okhttp)
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    implementation("dev.g000sha256:tdl-coroutines:13.0.0")
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.database)
    implementation(libs.play.services.auth)
    // Amigos: dibujar el QR y leerlo (el escáner de Google no pide permiso de cámara)
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    testImplementation(libs.androidx.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("org.json:json:20231013")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.runner)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
    "ksp"(libs.androidx.room.compiler)
}
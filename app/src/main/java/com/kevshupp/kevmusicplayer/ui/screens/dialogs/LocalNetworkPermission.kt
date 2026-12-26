package com.kevshupp.kevmusicplayer.ui.screens.dialogs

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Android 17 corta el acceso a la red local sin este permiso (targetSdk 37): Nearby falla con "INTERNAL_ERROR",
 * y el PC, Chromecast y DLNA no se ven. Va en el grupo "Dispositivos cercanos".
 */
const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
val needsLocalNetworkPermission get() = Build.VERSION.SDK_INT >= 37

/** Pide el permiso al entrar en una pantalla que usa la red local; con [active] en false no hace nada. */
@Composable
fun RequestLocalNetwork(active: Boolean = true) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(active) {
        if (active && needsLocalNetworkPermission &&
            ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED
        ) launcher.launch(LOCAL_NETWORK_PERMISSION)
    }
}

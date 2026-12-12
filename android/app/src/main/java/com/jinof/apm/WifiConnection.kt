package com.jinof.apm

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

internal class WifiConnection(
    val ssid: String? = null,
    val needsPermission: Boolean = false,
    val locationOff: Boolean = false,
)

// WifiManager.UNKNOWN_SSID was made public in API 30. Android 10 uses the same sentinel.
// Do not trim spaces inside the quotes around a UTF-8 name.
internal fun wifiName(raw: String?): String? =
    raw?.takeUnless { it == "0x" }?.removeSurrounding("\"")?.takeUnless {
        it.isBlank() || it.equals("<unknown ssid>", ignoreCase = true)
    }

// getNetworkCapabilities() may redact the SSID on Android 12+. Read the primary Wi-Fi
// connection synchronously at task start so a cached callback cannot select a stale address.
@Suppress("DEPRECATION")
internal fun Context.readWifi(): WifiConnection {
    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
        return WifiConnection(needsPermission = true)
    }
    return try {
        if (getSystemService(LocationManager::class.java)?.isLocationEnabled != true) {
            return WifiConnection(locationOff = true)
        }
        val cm = getSystemService(ConnectivityManager::class.java) ?: return WifiConnection()
        val network = cm.activeNetwork ?: return WifiConnection()
        if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            return WifiConnection()
        }
        val info = applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
        if (info?.supplicantState != SupplicantState.COMPLETED || cm.activeNetwork != network) WifiConnection()
        else WifiConnection(wifiName(info.ssid))
    } catch (_: RuntimeException) {
        // Permission revocation and unavailable system services both mean Base URL.
        WifiConnection()
    }
}

/** Observe only while a configured rule is visible. Never use this preview to dispatch a request. */
@Composable
@Suppress("DEPRECATION")
internal fun rememberWifiConnection(enabled: Boolean): WifiConnection {
    if (!enabled) return WifiConnection()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(WifiConnection(), context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { value = context.readWifi() }
            }
            val filter = IntentFilter().apply {
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(LocationManager.MODE_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            value = context.readWifi()
            try { awaitCancellation() } finally { context.unregisterReceiver(receiver) }
        }
    }.value
}

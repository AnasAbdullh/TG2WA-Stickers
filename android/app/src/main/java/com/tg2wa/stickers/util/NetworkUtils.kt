package com.tg2wa.stickers.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.tg2wa.stickers.R
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Returns `true` when the device currently has a validated internet-capable network.
 */
fun isNetworkAvailable(context: Context): Boolean {
    val cm = runCatching {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }.getOrNull() ?: return false

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } else {
        @Suppress("DEPRECATION")
        return cm.activeNetworkInfo?.isConnected == true
    }
}

/**
 * Returns `true` if [throwable] or any cause in its chain is a network connectivity failure
 * (`UnknownHostException`, `ConnectException`, or `SocketTimeoutException`).
 */
internal fun isNetworkConnectivityException(throwable: Throwable?): Boolean {
    if (throwable == null) return false
    return generateSequence(throwable) { it.cause }
        .take(12)
        .any { err ->
            err is UnknownHostException ||
                err is ConnectException ||
                err is SocketTimeoutException
        }
}

/**
 * Maps network connectivity failures to the localized offline/network error string so raw
 * proxy hostnames are never surfaced to users.
 */
internal fun resolveFriendlyNetworkError(context: Context, throwable: Throwable?): String? {
    return if (isNetworkConnectivityException(throwable)) {
        context.getString(R.string.error_no_internet)
    } else {
        null
    }
}

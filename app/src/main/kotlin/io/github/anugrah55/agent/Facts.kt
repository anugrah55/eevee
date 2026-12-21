package io.github.anugrah55.agent

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings

/** Things Android can simply tell us. They go along with a question, so nobody has to dig through settings pages. */
object Facts {
    fun read(context: Context): String = listOfNotNull(
        runCatching {
            val b = context.getSystemService(BatteryManager::class.java)
            "battery ${b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (b.isCharging) ", charging" else ", not charging"}"
        }.getOrNull(),
        runCatching {
            val s = StatFs(Environment.getDataDirectory().path)
            "free storage ${gigabytes(s.availableBytes)} GB of ${gigabytes(s.totalBytes)} GB for apps and files"
        }.getOrNull(),
        "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}",
        runCatching {
            val on = Settings.Global.getInt(context.contentResolver, Settings.Global.WIFI_ON, 0) != 0
            val net = context.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }
            val wifi = net?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            // The network's name needs the location permission, which Eevee does not ask for.
            "Wi-Fi ${if (!on) "off" else if (wifi) "on and connected, name on the Wi-Fi settings page" else "on, not connected"}" +
                if (net?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) ", using mobile data" else if (net == null) ", no internet" else ""
        }.getOrNull(),
        runCatching { "Bluetooth ${if (Settings.Global.getInt(context.contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0) "on" else "off"}" }.getOrNull(),
    ).joinToString("; ")

    /** Phone makers count a gigabyte as 1000 million bytes, and so does the storage page. */
    fun gigabytes(bytes: Long): String = "%.1f".format(java.util.Locale.ENGLISH, bytes / 1e9).removeSuffix(".0")
}

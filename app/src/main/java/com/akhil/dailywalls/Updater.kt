package com.akhil.dailywalls

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks this app's GitHub Releases for a newer build and installs it.
 * Android only accepts the update if it's signed with the same key as the installed app,
 * so a tampered file can't replace it.
 */
object Updater {
    private const val TAG = "Updater"
    private const val REPO = "akhilrambo/daily-walls"
    private val allowedHosts = setOf(
        "api.github.com", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"
    )

    data class Info(val build: Int, val apkUrl: String)

    fun currentBuild(ctx: Context): Int =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    private fun get(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "DailyWalls")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        return c
    }

    /** Returns info if a newer build exists, null if up to date. Throws if the check itself failed. */
    fun check(ctx: Context): Info? {
        val c = get("https://api.github.com/repos/$REPO/releases/tags/latest")
        try {
            if (c.responseCode == 404) throw IllegalStateException("Updates need the repo to be public")
            if (c.responseCode !in 200..299) throw IllegalStateException("GitHub said ${c.responseCode}")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val build = Regex("build (\\d+)").find(o.optString("name"))?.groupValues?.get(1)?.toInt() ?: return null
            val assets = o.getJSONArray("assets")
            var url: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
            }
            Prefs.sp(ctx).edit().putLong("updateChecked", System.currentTimeMillis()).putInt("latestBuild", build).apply()
            return if (url != null && build > currentBuild(ctx)) Info(build, url) else null
        } finally {
            c.disconnect()
        }
    }

    private fun download(ctx: Context, url: String): File? {
        val out = File(ctx.cacheDir, "update.apk")
        val c = get(url)
        c.setRequestProperty("Accept", "application/octet-stream")
        try {
            if (c.responseCode !in 200..299) return null
            if (c.url.host !in allowedHosts) { Log.w(TAG, "blocked host ${c.url.host}"); return null }
            var total = 0L
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > 80L * 1024 * 1024) return null
                        o.write(buf, 0, n)
                    }
                }
            }
            val head = ByteArray(2)
            out.inputStream().use { it.read(head) }
            return if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) out else null
        } finally {
            c.disconnect()
        }
    }

    /** Downloads and hands the update to Android's installer. */
    fun downloadAndInstall(ctx: Context, info: Info): Boolean {
        val apk = download(ctx, info.apkUrl) ?: return false
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val pi = PendingIntent.getBroadcast(
                ctx, 3, Intent(ctx, InstallReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            s.commit(pi.intentSender)
        }
        apk.delete()
        return true
    }

    /** Called by the hourly job: at most twice a day, quietly look for an update. */
    fun backgroundCheck(ctx: Context) {
        val sp = Prefs.sp(ctx)
        if (System.currentTimeMillis() - sp.getLong("updateChecked", 0) < 12 * 3600_000L) return
        try {
            val info = check(ctx) ?: return
            // The update is about 48 MB: only over Wi-Fi, and only once per version.
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            if (!canInstall(ctx) || cm.isActiveNetworkMetered || sp.getInt("autoTriedBuild", 0) >= info.build) return
            sp.edit().putInt("autoTriedBuild", info.build).apply()
            downloadAndInstall(ctx, info)
        } catch (e: Exception) {
            Log.w(TAG, "background check failed", e)
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { ctx.startActivity(confirm) } catch (_: Exception) { }
                notify(ctx, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Prefs.sp(ctx).edit().remove("updateError").apply()
            else -> Prefs.sp(ctx).edit()
                .putString("updateError", intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install failed")
                .apply()
        }
    }

    private fun notify(ctx: Context, confirm: Intent) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("updates", "App updates", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(ctx, 4, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = android.app.Notification.Builder(ctx, "updates")
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .setContentTitle("Daily Walls update ready")
                .setContentText("Tap to install the new version")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(7, n)
        } catch (_: SecurityException) {
        }
    }
}

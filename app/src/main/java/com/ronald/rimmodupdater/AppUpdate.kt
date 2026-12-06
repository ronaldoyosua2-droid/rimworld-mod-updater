package com.ronald.rimmodupdater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Update aplikasi dari rilis GitHub terbaru (build-N + ModSyncUpdate.apk). */
object AppUpdate {
    private const val LATEST = "https://api.github.com/repos/ronaldoyosua2-droid/rimworld-mod-updater/releases/latest"

    class Info(val build: Int, val notes: List<String>, val apkUrl: String, val size: Long)

    /** Rilis terbaru kalau lebih baru dari aplikasi ini; null kalau sudah terbaru / gagal. */
    fun check(): Info? = try {
        val c = URL(LATEST).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 10_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "ModSyncUpdate")
        if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val build = o.optString("tag_name").removePrefix("build-").toIntOrNull() ?: 0
        val assets = o.optJSONArray("assets")
        var url = ""
        var size = 0L
        if (assets != null) for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name") == "ModSyncUpdate.apk") { url = a.optString("browser_download_url"); size = a.optLong("size") }
        }
        if (build > BuildConfig.VERSION_CODE && url.isNotBlank()) Info(build, notes(o.optString("body")), url, size) else null
    } catch (e: Exception) {
        AppLog.w("Cek update aplikasi gagal: ${e.message}")
        null
    }

    /** Poin "What's new" dari deskripsi rilis (tanpa tanda markdown). */
    private fun notes(body: String): List<String> {
        val start = body.indexOf("What's new")
        val part = if (start < 0) body else body.substring(start).substringBefore("\n---")
        return part.lines().map { it.trim() }.filter { it.startsWith("- ") }
            .map { it.removePrefix("- ").replace("**", "").replace("`", "") }.take(6)
    }

    /** Download APK ke cache (folder yang dibagikan lewat FileProvider). */
    fun download(ctx: Context, info: Info, onProgress: (Long, Long) -> Unit): File {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.filter { it.name.startsWith("ModSyncUpdate-") }?.forEach { it.delete() }
        val out = File(dir, "ModSyncUpdate-${info.build}.apk")
        val c = URL(info.apkUrl).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "ModSyncUpdate")
        if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
        val total = c.contentLengthLong.takeIf { it > 0 } ?: info.size
        var done = 0L
        c.inputStream.use { i ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                var last = 0L
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - last > 150) { last = now; onProgress(done, total) }
                }
            }
        }
        onProgress(done, total)
        if (total > 0 && done < total) throw Exception(tr("Download terputus", "Download interrupted"))
        return out
    }

    /** Boleh memasang APK? Kalau belum, buka pengaturan "Install unknown apps" untuk aplikasi ini. */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
        )
    }

    /** Tampilkan layar "Install update?" dari Android. */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

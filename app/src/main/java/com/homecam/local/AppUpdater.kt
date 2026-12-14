package com.homecam.local

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** Testing channel: public GitHub metadata only; never sends camera/account data. */
internal object UpdatePolicy {
    const val REPO = "shbhmprdhi/MiCAMGo2rtc"
    const val SIGNER = "2338c560e1520bea50f2d4d4ec20f03bd35f4ec1c409f1957a7e319014d4ffe2"
    const val MAX_APK = 150L * 1024 * 1024
    const val SUCCESS_INTERVAL_MS=5*60*1000L
    const val FAILURE_INTERVAL_MS=2*60*1000L
    fun due(now:Long,lastAttempt:Long,lastSuccess:Long):Boolean{
        if(lastAttempt<=0L||now<lastAttempt)return true
        return now-lastAttempt>= (if(lastSuccess>=lastAttempt)SUCCESS_INTERVAL_MS else FAILURE_INTERVAL_MS)
    }
    private val tagPattern = Regex("homecam-build-([1-9][0-9]{0,8})")
    data class Release(val code: Int, val tag: String)
    data class Info(val code: Int, val version: String, val apk: String, val size: Long, val sha: String, val notes: String) {
        val url: String get() = "https://github.com/$REPO/releases/download/homecam-build-$code/$apk"
    }
    fun newest(releases: JSONArray, installed: Int): Release? {
        var best: Release? = null
        for (i in 0 until releases.length()) {
            val item = releases.optJSONObject(i) ?: continue
            if (item.optBoolean("draft", true) || !item.optBoolean("prerelease")) continue
            val tag = item.optString("tag_name")
            val code = tagPattern.matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (code <= installed || code <= (best?.code ?: installed)) continue
            best = Release(code, tag)
        }
        return best
    }
    fun parse(raw: JSONObject, expected: Int, installed: Int): Info {
        val code = raw.getInt("versionCode")
        val version = raw.getString("versionName")
        val apk = raw.getString("apk")
        val size = raw.getLong("size")
        val sha = raw.getString("sha256")
        val notes = raw.getString("notes")
        require(raw.getInt("schema") == 1 && raw.getString("channel") == "testing")
        require(raw.getString("package") == "com.homecam.local" && raw.getString("signer") == SIGNER)
        require(code == expected && code > installed)
        require(version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.]+)?")))
        require(apk in setOf("HomeCam-v$version.apk", "MiCamGo2RTC-v$version.apk") && size in 1..MAX_APK)
        require(sha.matches(Regex("[0-9a-f]{64}")) && notes.length <= 6000)
        return Info(code, version, apk, size, sha, notes)
    }
    fun allowed(url: URL): Boolean =
        url.protocol == "https" && url.port in listOf(-1, 443) && url.userInfo == null &&
            url.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Main-thread state: discovery is not presentation, and a blocked prompt is not consumed. */
internal class UpdateOfferState {
    private var pending: UpdatePolicy.Info? = null
    private var offeredCode = 0

    fun discovered(info: UpdatePolicy.Info?) { pending = info }

    fun candidate(manual: Boolean, blocked: Boolean): UpdatePolicy.Info? =
        pending?.takeIf { !blocked && (manual || it.code > offeredCode) }

    fun presented(info: UpdatePolicy.Info) {
        offeredCode = maxOf(offeredCode, info.code)
        if (pending == info) pending = null
    }
}

@Suppress("DEPRECATION")
internal class AppUpdater(private val activity: MainActivity) {
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = activity.getSharedPreferences("update_channel", 0)
    @Volatile private var closed = false
    private var busy = false
    private var foreground = false
    private var dialog: AlertDialog? = null
    private var downloadingDialog: android.app.ProgressDialog? = null
    private var permissionPending: UpdatePolicy.Info? = null
    private val dir = File(activity.cacheDir, "updates")
    private val offers = UpdateOfferState()

    fun resumed() {
        foreground = true
        val info = permissionPending ?: return
        permissionPending = null
        if (activity.packageManager.canRequestPackageInstalls()) download(info)
        else toast("Allow MiCamGo2RTC to install updates, then check again.")
    }
    fun paused() { foreground = false }
    fun close() { closed = true; dialog?.dismiss(); downloadingDialog?.dismiss(); worker.shutdownNow() }
    private fun ui(action: () -> Unit) {
        activity.runOnUiThread { if (!closed && !activity.isFinishing) action() }
    }
    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    private fun validatedNetwork(): Boolean {
        val manager = activity.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }
    private fun metered(): Boolean = activity.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    fun check(manual: Boolean) {
        if (BuildConfig.DEBUG) { if (manual) toast("Updates are disabled in CI debug builds."); return }
        if(closed||!foreground)return
        if(busy){if(manual)toast("Update check or download already running.");return}
        if(!activity.canShowUpdatePrompt()){if(manual)toast("Close playback before checking for an update.");return}
        if (dialog?.isShowing == true) return
        if (!manual && offerPending(manual = false)) return
        if (!validatedNetwork()) { if (manual) toast("Internet is needed to check GitHub. Local viewing still works."); return }
        val now = System.currentTimeMillis()
        if(!manual&&!UpdatePolicy.due(now,prefs.getLong("last_attempt_v2",0L),prefs.getLong("last_success_v2",0L)))return
        busy=true
        prefs.edit().putLong("last_attempt_v2",now).apply()
        worker.execute {
            try {
                val releases = JSONArray(readText("https://api.github.com/repos/${UpdatePolicy.REPO}/releases?per_page=20", 512 * 1024))
                val release = UpdatePolicy.newest(releases, BuildConfig.VERSION_CODE)
                val info = release?.let {
                    val raw = readText("https://github.com/${UpdatePolicy.REPO}/releases/download/${it.tag}/update.json", 32 * 1024)
                    UpdatePolicy.parse(JSONObject(raw), it.code, BuildConfig.VERSION_CODE)
                }
                prefs.edit().putLong("last_success_v2",System.currentTimeMillis()).apply()
                ui {
                    busy = false
                    offers.discovered(info)
                    if (!foreground || !activity.canShowUpdatePrompt()) return@ui
                    if (!offerPending(manual) && info == null && manual)
                        toast("MiCamGo2RTC is up to date.")
                }
            }catch(e:Exception){
                val message=when(e){is UpdateHttpException->if(e.status==403||e.status==429)"GitHub update rate limit reached. Try again later." else "GitHub update server returned HTTP ${e.status}.";is java.net.SocketTimeoutException->"Update check timed out. Local viewing is unaffected.";is IllegalArgumentException,is org.json.JSONException->"Update metadata did not pass validation.";else->"Could not reach the update channel. Check phone internet."}
                ui{busy=false;if(manual&&foreground)toast(message)}
            }
        }
    }

    private fun offerPending(manual: Boolean): Boolean {
        val blocked = closed || !foreground || !activity.canShowUpdatePrompt() ||
            dialog?.isShowing == true
        val info = offers.candidate(manual, blocked) ?: return false
        show(info)
        return true
    }

    private fun show(info: UpdatePolicy.Info) {
        val size = String.format(java.util.Locale.ROOT, "%.1f MB", info.size / (1024.0 * 1024.0))
        val notice = if (metered()) "\n\nYou are on a metered connection." else ""
        val message = "MiCamGo2RTC ${info.version} · $size\nTesting channel$notice\n\nWhat's new\n${info.notes}\n\nYour saved cameras and login are retained by a normal signed update."
        dialog = AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage(message)
            .setNegativeButton("Later", null)
            .setPositiveButton("Update") { _, _ -> download(info) }
            .setNeutralButton("Release notes") { _, _ ->
                val link = "https://github.com/${UpdatePolicy.REPO}/releases/tag/homecam-build-${info.code}"
                try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                catch (_: Exception) { toast("No browser available.") }
            }.create()
        dialog?.show()
        offers.presented(info)
        dialog?.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun download(info: UpdatePolicy.Info) {
        if (busy || closed || !foreground) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            permissionPending = info
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
            } catch (_: Exception) {
                permissionPending = null
                toast("Enable installation from MiCamGo2RTC in Android settings, then retry.")
            }
            return
        }
        busy = true
        val progress = android.app.ProgressDialog(activity).apply {
            setTitle("Downloading MiCamGo2RTC")
            setMessage("Verifying the signed APK before installation…")
            setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            setCancelable(false)
            show()
        }
        downloadingDialog = progress
        worker.execute {
            val target = File(dir, "HomeCam-${info.code}.apk")
            val part = File(dir, "download.part")
            try {
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Update storage unavailable")
                dir.listFiles()?.filter { it != target && it != part }?.forEach { it.delete() }
                if (!target.isFile || target.length() != info.size || digest(target) != info.sha) {
                    target.delete(); part.delete()
                    val connection = open(info.url)
                    try {
                        connection.inputStream.use { input ->
                            part.outputStream().use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var count = 0L
                                var last = -1
                                while (true) {
                                    if (closed || Thread.currentThread().isInterrupted) throw IOException("Cancelled")
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    count += n
                                    if (count > info.size || count > UpdatePolicy.MAX_APK) throw IOException("Unexpected APK size")
                                    out.write(buffer, 0, n)
                                    val percent = (count * 100 / info.size).toInt()
                                    if (percent != last) { last = percent; ui { progress.progress = percent } }
                                }
                            }
                        }
                    } finally { connection.disconnect() }
                    if (part.length() != info.size || digest(part) != info.sha || !part.renameTo(target))
                        throw IOException("APK integrity check failed")
                }
                verify(target, info)
                ui {
                    busy = false; progress.dismiss(); downloadingDialog = null
                    if (!foreground) { toast("Update downloaded. Check for updates to install."); return@ui }
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".updates", target)
                    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try { activity.startActivity(intent) } catch (_: Exception) { toast("Android installer unavailable.") }
                }
            } catch (_: Exception) {
                part.delete(); target.delete()
                ui { busy = false; progress.dismiss(); downloadingDialog = null; toast("Update failed verification or download. Existing app is unchanged.") }
            }
        }
    }

    private fun verify(file: File, info: UpdatePolicy.Info) {
        val pm = activity.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: throw IOException("Invalid APK")
        val installed = pm.getPackageInfo(activity.packageName, flags)
        val version = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        fun signer(p: android.content.pm.PackageInfo): String {
            val signatures = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures
            require(signatures?.size == 1)
            return UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(signatures!![0].toByteArray()))
        }
        require(archive.packageName == activity.packageName && version == info.code.toLong() &&
            version > BuildConfig.VERSION_CODE && archive.versionName == info.version)
        require(signer(archive) == UpdatePolicy.SIGNER && signer(installed) == UpdatePolicy.SIGNER)
    }

    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
        }
        return UpdatePolicy.hex(md.digest())
    }
    private fun readText(url: String, max: Int): String {
        val connection = open(url,true)
        try {
            return connection.inputStream.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) { val n = input.read(buffer); if (n < 0) break; if (out.size() + n > max) throw IOException("Metadata too large"); out.write(buffer, 0, n) }
                out.toString("UTF-8")
            }
        } finally { connection.disconnect() }
    }
    private class UpdateHttpException(val status:Int):IOException("Update HTTP failure")
    private fun open(raw: String,fresh:Boolean=false): HttpsURLConnection {
        var url = URL(raw)
        repeat(5) {
            if (!UpdatePolicy.allowed(url)) throw IOException("Untrusted update host")
            val c = url.openConnection() as HttpsURLConnection
            c.instanceFollowRedirects = false
            if(fresh){c.useCaches=false;c.setRequestProperty("Cache-Control","no-cache, no-store, max-age=0");c.setRequestProperty("Pragma","no-cache")}
            c.connectTimeout = 8_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "MiCamGo2RTC-Updater")
            c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
            try {
                val status = c.responseCode
                if (status == HttpURLConnection.HTTP_OK) return c
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = c.getHeaderField("Location") ?: throw IOException("Missing redirect")
                    url = URL(url, location)
                } else throw UpdateHttpException(status)
            } catch (e: Exception) { c.disconnect(); throw e }
            c.disconnect()
        }
        throw IOException("Too many redirects")
    }
}

package com.homecam.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Started only by a visible Activity; the child lifetime is independent of the UI. */
class EngineService : Service() {
    sealed interface State {
        data object Stopped : State
        data object Starting : State
        class Ready(val root: String, val socket: String, val base: String, val mediaTicket: String,
                    val timing: StartupTiming) : State
        data class Retrying(val attempt: Int) : State
        data object Failed : State
    }

    // Monotonic clock only; never contains endpoint, credentials or camera identity.
    data class StartupTiming(val startAt: Long, val readyAt: Long, val retry: Boolean,
                             val vaultReadMs: Long, val vaultPrepareMs: Long,
                             val spawnMs: Long, val vaultConnectMs: Long,
                             val launchMs: Long, val readinessMs: Long)

    companion object {
        internal const val CHANNEL = "camera_engine"
        private const val NOTIFICATION = 41
        private const val STOP = "com.homecam.local.STOP_ENGINE"
        private const val MAX_FAILURES = 5
        private const val STABLE_MS = 60_000L
        // All observers and state transitions are confined to the app's main thread.
        private var state: State = State.Stopped
        private val observers = linkedSetOf<(State) -> Unit>()

        fun observe(observer: (State) -> Unit) {
            check(Looper.myLooper() == Looper.getMainLooper())
            observers.add(observer)
            observer(state)
        }

        fun removeObserver(observer: (State) -> Unit) {
            check(Looper.myLooper() == Looper.getMainLooper())
            observers.remove(observer)
        }

        private fun publish(next: State) {
            state = next
            observers.toList().forEach { it(next) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val processLock = Any()
    @Volatile private var active = false
    private var process: Process? = null
    private var socketFile: File? = null
    private var vaultSocketFile: File? = null
    private var vaultSocket: android.net.LocalSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Diagnostics.initialize(noBackupFilesDir, BuildConfig.VERSION_NAME)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Camera engine", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY
        // A network-connected external camera is not the phone's own camera.
        val notification = notification("Starting local camera engine")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else startForeground(NOTIFICATION, notification)
        active = true
        publish(State.Starting)
        worker.execute { supervise() }
        return START_NOT_STICKY
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, EngineService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(message)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun emit(next: State, message: String) {
        main.post {
            if (!active) return@post
            publish(next)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(message))
        }
    }

    private fun supervise() {
        var failures = 0
        while (active && !Thread.currentThread().isInterrupted) {
            var readyAt = 0L
            try {
                val started = SystemClock.elapsedRealtime()
                val launch = launch()
                val (child, endpoint, socket, base, mediaTicket) = launch
                val launched = SystemClock.elapsedRealtime()
                awaitReady(child, endpoint, socket, base)
                val checked = SystemClock.elapsedRealtime()
                Diagnostics.add("Engine launch " + (launched - started) + " ms; readiness " + (checked - launched) + " ms")
                if (!active) break
                readyAt = checked
                Diagnostics.add("Local API ready")
                Log.i("HomeCam", "Engine supervisor ready")
                val timing = StartupTiming(started, checked, failures > 0, launch.vaultReadMs,
                    launch.vaultPrepareMs, launch.spawnMs, launch.vaultConnectMs, launched - started, checked - launched)
                emit(State.Ready(endpoint, socket, base, mediaTicket, timing), "Local camera engine running")
                // Detect child exits even when no Activity is attached.
                while (active && !child.waitFor(1, TimeUnit.SECONDS)) { /* interruptible */ }
                if (active) throw IOException("Engine process exited")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (e: Exception) {
                if (!active) break
                val reason = Diagnostics.classify(e.message)
                Diagnostics.add("Engine supervisor failure: " + reason)
                // Only the fixed allowlisted categories are emitted to logcat.
                Log.w("HomeCam", "Engine supervisor failure: " + reason)
                // History stays app-private; do not dump it into logcat.
            } finally {
                terminateChild()
            }
            if (!active) break
            if (readyAt != 0L && SystemClock.elapsedRealtime() - readyAt >= STABLE_MS) failures = 0
            failures++
            if (failures >= MAX_FAILURES) {
                main.post {
                    if (active) {
                        publish(State.Failed)
                        stopSelf()
                    }
                }
                break
            }
            Log.i("HomeCam", "Engine supervisor restart scheduled")
            emit(State.Retrying(failures), "Reconnecting local camera engine")
            try {
                val delay = (1000L shl (failures - 1)).coerceAtMost(30_000L)
                Thread.sleep(delay + Random.nextLong(0, 501))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }

    private data class Launch(val child: Process, val endpoint: String, val socket: String, val base: String,
                              val mediaTicket: String, val vaultReadMs: Long, val vaultPrepareMs: Long,
                              val spawnMs: Long, val vaultConnectMs: Long)

    private fun launch(): Launch {
        val dir = File(noBackupFilesDir, "engine")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Private directory unavailable")
        val config = File(dir, "go2rtc.yaml")
        val vaultStarted = SystemClock.elapsedRealtime()
        val channel = VaultChannel(CredentialVault(this), config)
        val initial = channel.initial()
        val vaultPrepareMs = SystemClock.elapsedRealtime() - vaultStarted
        Diagnostics.add("Encrypted configuration prepared")
        val (port, rtcPort) = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { http ->
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { rtc ->
                http.localPort to rtc.localPort
            }
        }
        val random = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val base = "/" + random.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
        val mediaTicket = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
        val endpoint = "http://127.0.0.1:" + port + base + "/"
        val socket = File(dir, "ctl-" + base.substring(1, 9) + ".sock")
        socketFile = socket
        val vaultPath = File(dir, "vlt-" + base.substring(1, 9) + ".sock")
        vaultSocketFile = vaultPath
        // Preserve the previously validated Java override format exactly. Only generated
        // numeric ports and a hex path are interpolated; no user inputs are included.
        val overrideConfig = """{"app":{"modules":["api","ws","mp4","webrtc","xiaomi"]},"api":{"listen":"127.0.0.1:$port","unix_listen":"${socket.absolutePath}","tls_listen":"","base_path":"$base","allow_paths":["$base/","$base/api","$base/api/ws","$base/api/xiaomi","$base/api/homecam/prepare","$base/api/homecam/cameras","$base/api/homecam/motor","$base/api/homecam/protocol","$base/api/homecam/warm","$base/api/homecam/native","$base/api/homecam/benchmark-memory","$base/api/homecam/session-retry","$base/api/homecam/archive-lab","$base/api/streams","$base/api/preload"]},"webrtc":{"listen":"127.0.0.1:$rtcPort","candidates":["127.0.0.1:$rtcPort"],"ice_servers":[],"filters":{"loopback":true,"ips":["127.0.0.1"],"networks":["udp4","tcp4"]}},"log":{"level":"info"}}"""
        val binary = File(applicationInfo.nativeLibraryDir, "libgo2rtc.so")
        if (!binary.canExecute()) throw IOException("Packaged engine is not executable")
        Diagnostics.add("Engine executable verified")
        val builder = ProcessBuilder(binary.absolutePath, "-config", overrideConfig)
        builder.directory(dir)
        builder.redirectErrorStream(true)
        builder.environment()["HOMECAM_VAULT_SOCKET"] = vaultPath.absolutePath
        // The media ticket is transferred only through the initial private vault frame.
        builder.environment().remove("HOMECAM_MEDIA_TICKET")
        builder.environment()["HOME"] = dir.absolutePath
        builder.environment()["TMPDIR"] = cacheDir.absolutePath
        val spawnStarted = SystemClock.elapsedRealtime()
        val child = synchronized(processLock) {
            if (!active) throw InterruptedException()
            builder.start().also { process = it }
        }
        val spawnMs = SystemClock.elapsedRealtime() - spawnStarted
        val diagnosticGeneration = Diagnostics.engineRunStarted()
        Diagnostics.add("Packaged go2rtc process started")
        Thread {
            try {
                child.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { Diagnostics.engineForRun(diagnosticGeneration,it) }
                }
                Diagnostics.addForRun(diagnosticGeneration,"Engine output closed")
            } catch (_: IOException) {
                Diagnostics.addForRun(diagnosticGeneration,"Engine output interrupted")
            }
        }.apply { isDaemon = true; start() }
        val connectStarted = SystemClock.elapsedRealtime()
        val connection = try { channel.connect(vaultPath.absolutePath, initial, mediaTicket) } finally { initial.fill(0) }
        val vaultConnectMs = SystemClock.elapsedRealtime() - connectStarted
        vaultSocket = connection
        Thread {
            try { channel.serve(connection) }
            catch (_: Exception) {
                // If persistence is lost, stop this child. Supervisor restores last acknowledged state.
                child.destroyForcibly()
            }
        }.apply { isDaemon = true; start() }
        Log.i("HomeCam", "Encrypted configuration channel ready")
        return Launch(child, endpoint, socket.absolutePath, base, mediaTicket,
            channel.initialReadMs, vaultPrepareMs, spawnMs, vaultConnectMs)
    }

    private fun awaitReady(child: Process, endpoint: String, socket: String, base: String) {
        val control = EngineControl(socket, base)
        val began = SystemClock.elapsedRealtime()
        while (true) {
            if (!active) throw InterruptedException()
            if (!child.isAlive) throw IOException("Engine process exited")
            try {
                if (StartupPolicy.ready(BuildConfig.DEBUG,
                        { method, path -> control.request(method, path, timeout = 300).status },
                        { path -> tcpStatus(endpoint + path) })) {
                    Log.i("HomeCam", "Private control ready; TCP control blocked")
                    if (BuildConfig.DEBUG) Log.i("HomeCam", "Extended startup route checks passed")
                    return
                }
            } catch (_: IOException) { /* Listeners not ready yet. */ }
            val delay = StartupPolicy.pauseMs(SystemClock.elapsedRealtime() - began, StartupPolicy.READINESS_TIMEOUT_MS)
            if (delay == 0L) break
            Thread.sleep(delay)
        }
        throw IOException("Engine readiness timeout")
    }

    private fun tcpStatus(url: String): Int {
        val connection = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.connectTimeout = 300
            connection.readTimeout = 300
            connection.instanceFollowRedirects = false
            return connection.responseCode
        } finally { connection.disconnect() }
    }

    private fun terminateChild() {
        val child = synchronized(processLock) {
            process.also { process = null }
        }
        try { vaultSocket?.close() } catch (_: IOException) { }
        vaultSocket = null
        vaultSocketFile?.delete()
        vaultSocketFile = null
        if (child == null) { socketFile?.delete(); socketFile = null; return }
        child.destroy()
        try {
            if (!child.waitFor(1, TimeUnit.SECONDS)) child.destroyForcibly()
        } catch (_: InterruptedException) {
            child.destroyForcibly()
            Thread.currentThread().interrupt()
        }
        socketFile?.delete()
        socketFile = null
        Diagnostics.add("Engine stopped")
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // Prevent a racing launch from leaving a detached child.
        synchronized(processLock) {
            active = false
            process?.destroyForcibly()
        }
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (state !is State.Failed) publish(State.Stopped)
        super.onDestroy()
    }
}

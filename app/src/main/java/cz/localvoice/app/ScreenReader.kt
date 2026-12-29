package cz.localvoice.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import cz.localvoice.app.ReaderOverlay.Mode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** Owned by the connected accessibility service. Only an explicit read request traverses the tree. */
internal class ScreenReader(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val config: ReaderConfig,
    private val canRead: () -> Boolean,
    private val excluded: () -> Set<String>,
) : AutoCloseable {
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private var targetId: Int? = null
    private var job: Job? = null
    private var scanning = false
    private var timeout: Job? = null
    private var closed = false
    private val stopAction = service.packageName + ".STOP_READING"
    private val controls = ReaderOverlay(service, ::open, { read(null) }, { select(Mode.PICK) }, ::read, ::cancel)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> dismiss(hide = true)
                Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> refresh()
                stopAction -> cancel()
            }
        }
    }

    init {
        ContextCompat.registerReceiver(service, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(stopAction)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun available(): Boolean =
        !closed && canRead() && power.isInteractive && !keyguard.isKeyguardLocked

    fun refresh() {
        if (!available()) dismiss(hide = true)
        else if (targetId != null && targetWindow()?.id != targetId) cancel()
        else if (controls.mode == Mode.HIDDEN) controls.show(Mode.IDLE)
    }

    private fun targetWindow(): AccessibilityWindowInfo? =
        service.windows.firstOrNull { it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

    private fun open() {
        if (!available() || job?.isActive == true) return
        targetId = targetWindow()?.id
        if (targetId == null) toast(R.string.reader_unavailable) else select(Mode.MENU)
    }

    private fun select(mode: Mode) {
        timeout?.cancel()
        if (!controls.show(mode)) return cancel()
        timeout = scope.launch {
            delay(maxOf(15_000L, service.dictationActionTimeoutMillis()))
            cancel()
        }
    }

    private fun read(point: Point?) {
        val window = targetWindow()
        if (window == null || window.id != targetId || !available()) return cancel()
        timeout?.cancel()
        val bounds = Rect().also(window::getBoundsInScreen)
        if (!controls.show(Mode.PLAYING)) return cancel()
        val blocked = excluded()
        scanning = true
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val text = runInterruptible(Dispatchers.IO) {
                    val root = window.root ?: return@runInterruptible ""
                    try {
                        val app = root.packageName?.toString()
                        if (app.isNullOrBlank() || app in blocked || root.windowId != window.id) ""
                        else ScreenText.collect(root, bounds, point)
                    } finally {
                        @Suppress("DEPRECATION")
                        root.recycle()
                    }
                }
                ensureActive()
                scanning = false
                if (!available() || targetWindow()?.id != window.id) return@launch
                if (text.isBlank()) return@launch toast(R.string.reader_unavailable)
                val pack = config.packId?.let { id ->
                    val selected = LocalVoices.downloadable.find { it.id == id } ?: runInterruptible(Dispatchers.IO) {
                        PocketStore(service).list().single { it.id == id }
                    }
                    selected.also {
                        check(config.language in it.languages && config.speaker in it.speakers.indices)
                    }
                }
                check(ReaderPlayback.awaitIdle())
                if (!available() || targetWindow()?.id != window.id) return@launch
                // API 35 requires foreground status for audio focus when another app is on screen.
                if (Build.VERSION.SDK_INT >= 35) {
                    startPlaybackNotification()
                    notificationOwner = coroutineContext[Job]
                }
                try {
                    ReaderPlayback.speak(service, text, config.language, config.nativeVoice, pack,
                        config.speaker, config.speed)
                } finally {
                    if (Build.VERSION.SDK_INT >= 35 && notificationOwner === coroutineContext[Job]) {
                        notificationOwner = null
                        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                if (BuildConfig.DEBUG) Log.w("SeliaSpeakReader", "Playback failed: ${failure.javaClass.simpleName}")
                toast(R.string.reader_failed)
            } finally {
                if (job === coroutineContext[Job]) {
                    job = null
                    targetId = null
                    controls.show(if (available()) Mode.IDLE else Mode.HIDDEN)
                }
            }
        }
        job?.start()
    }

    @androidx.annotation.RequiresApi(35)
    private fun startPlaybackNotification() {
        val channel = "read_aloud"
        service.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, service.getString(R.string.reader_settings_title), NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getBroadcast(service, 0, Intent(stopAction).setPackage(service.packageName),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(service, channel)
            .setSmallIcon(R.drawable.ic_read_aloud)
            .setContentTitle(service.getString(R.string.reader_playing))
            .setContentText(service.getString(R.string.reader_stop))
            .setContentIntent(stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        service.startForeground(READING_NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    fun cancel() = dismiss(hide = !available())

    private fun dismiss(hide: Boolean) {
        timeout?.cancel()
        timeout = null
        targetId = null
        job?.cancel()
        job = null
        controls.show(if (hide) Mode.HIDDEN else Mode.IDLE)
    }

    fun resize() {
        if (!scanning && controls.mode == Mode.PLAYING && available() && targetWindow()?.id == targetId) {
            controls.show(Mode.HIDDEN)
            if (!controls.show(Mode.PLAYING)) cancel()
            return
        }
        dismiss(hide = true)
        refresh()
    }

    override fun close() {
        closed = true
        service.unregisterReceiver(receiver)
        dismiss(hide = true)
    }

    private fun toast(@StringRes message: Int) {
        if (BuildConfig.DEBUG) Log.d("SeliaSpeakReader", service.resources.getResourceEntryName(message))
        Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val READING_NOTIFICATION = 514
        // A voice change can replace the reader before the old playback finishes releasing.
        private var notificationOwner: Job? = null
    }
}

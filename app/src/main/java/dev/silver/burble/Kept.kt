package dev.silver.burble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.Log
import java.io.File

/**
 * A failed dictation the user closed with ✕ while "Keep failed dictations" is on. Its audio
 * stays for up to an hour, with a notification that sends it again in a new session; the text
 * then goes to the clipboard, since the field it was for may be gone. Only the latest is kept.
 * It goes when it is sent, when the user deletes or swipes away the notification, and after an
 * hour. The machine: nothing kept; a folder under [root] with its notification waiting or
 * failed again; [sendingDir] while that folder is sent.
 */
object Kept {

    /** On, and Burble may post notifications: without one the audio couldn't be reached. */
    fun allowed(context: Context): Boolean =
        Prefs.settings.value.keepFailed && notificationsOn(context)

    fun notificationsOn(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() &&
            nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun keep(context: Context, from: File) {
        val app = context.applicationContext
        root(app).deleteRecursively()
        root(app).mkdirs()
        val to = File(root(app), System.currentTimeMillis().toString())
        if (!from.renameTo(to)) {
            Log.w(TAG, "couldn't keep the audio")
            return
        }
        Log.i(TAG, "kept a failed dictation")
        notify(app, Shown.WAITING)
        scheduleExpiry(app)
    }

    fun send(context: Context) {
        val app = context.applicationContext
        val dir = current(app) ?: return notifyGone(app)
        if (sendingDir == dir) return
        val s = DictationSession.recover(dir,
            newRecognizer = { onDone -> DebugAudio.recognizer(app, onDone) ?: S3Stream(Dictation.loadRequest(dir), onDone) },
            onResult = { r -> main.post { done(app, dir, r) } })
            ?: return delete(app)
        sendingDir = dir
        notify(app, Shown.SENDING)
        Log.i(TAG, "sending a kept dictation")
        if (!s.retry()) {
            sendingDir = null
            notify(app, Shown.FAILED)
        }
    }

    fun delete(context: Context) {
        val app = context.applicationContext
        root(app).deleteRecursively()
        nm(app).cancel(NOTIF_ID)
    }

    /**
     * Deletes a dictation kept over an hour; the app calls it at start. One kept less long gets
     * its notification back: a force stop removes it, and a process stopped mid-send leaves
     * "Sending" with no buttons.
     */
    fun expire(context: Context) {
        val app = context.applicationContext
        val dir = current(app) ?: return
        if (age(dir) >= KEEP_MS) {
            Log.i(TAG, "deleted a kept dictation after an hour")
            delete(app)
            return
        }
        if (!notificationsOn(app)) return delete(app)
        notify(app, Shown.WAITING)
        scheduleExpiry(app)
    }

    private enum class Shown { WAITING, SENDING, FAILED }

    /** Main thread only, as are [send] and [done]. */
    private var sendingDir: File? = null
    private val main = Handler(Looper.getMainLooper())
    private val expiry = Runnable { app?.let(::expire) }
    private var app: Context? = null

    private fun done(app: Context, dir: File, r: Result<String>) {
        if (sendingDir == dir) sendingDir = null
        if (current(app) != dir) return // deleted or replaced while it was sent
        val text = r.getOrNull()
        when {
            text != null && text.isNotBlank() -> {
                Dictation.copy(app, text)
                Log.i(TAG, "sent a kept dictation: copied")
                delete(app)
                // The shade may hide Android's clipboard preview. No words: a notification shows on
                // the lock screen and stays in Android's notification history.
                notifyGone(app, R.string.kept_copied)
            }
            text != null -> {
                Log.i(TAG, "sent a kept dictation: no words")
                delete(app)
                notifyGone(app, R.string.kept_no_words)
            }
            else -> {
                Log.w(TAG, "sending a kept dictation failed: ${r.exceptionOrNull()?.let(::describe)}")
                notify(app, Shown.FAILED)
            }
        }
    }

    private fun scheduleExpiry(app: Context) {
        this.app = app
        val dir = current(app) ?: return
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, maxOf(0, KEEP_MS - age(dir)))
    }

    private fun notify(app: Context, shown: Shown) {
        val dir = current(app) ?: return
        val left = maxOf(1, KEEP_MS - age(dir))
        val until = DateFormat.getTimeFormat(app).format(dir.name.toLong() + KEEP_MS)
        val b = builder(app)
            .setTimeoutAfter(left)
            .setDeleteIntent(intent(app, ACTION_DELETE, 1))
        when (shown) {
            Shown.SENDING -> b.setContentTitle(app.getString(R.string.kept_sending)).setOngoing(true)
            Shown.WAITING, Shown.FAILED -> b
                .setContentTitle(app.getString(R.string.kept_title))
                .setContentText(app.getString(
                    if (shown == Shown.FAILED) R.string.kept_failed_again else R.string.kept_text, until))
                .addAction(Notification.Action.Builder(null, app.getString(R.string.kept_send), intent(app, ACTION_SEND, 2)).build())
                .addAction(Notification.Action.Builder(null, app.getString(R.string.kept_delete), intent(app, ACTION_DELETE, 3)).build())
        }
        nm(app).notify(NOTIF_ID, b.build())
    }

    private fun notifyGone(app: Context, text: Int = R.string.kept_gone) {
        nm(app).notify(NOTIF_ID, builder(app).setContentTitle(app.getString(text)).setTimeoutAfter(60_000).build())
    }

    private fun builder(app: Context): Notification.Builder {
        nm(app).createNotificationChannel(NotificationChannel(CHANNEL,
            app.getString(R.string.kept_channel), NotificationManager.IMPORTANCE_DEFAULT))
        return Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_ERROR)
    }

    private fun intent(app: Context, action: String, code: Int) = PendingIntent.getBroadcast(app, code,
        Intent(app, KeptReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private fun nm(app: Context) = app.getSystemService(NotificationManager::class.java)

    private fun root(app: Context) = File(app.noBackupFilesDir, "kept")

    /** The kept dictation's folder, named for when it was kept. */
    private fun current(app: Context): File? =
        root(app).listFiles().orEmpty().filter { it.isDirectory && it.name.toLongOrNull() != null }.maxByOrNull { it.name }

    private fun age(dir: File) = System.currentTimeMillis() - dir.name.toLong()

    internal const val ACTION_SEND = "dev.silver.burble.kept.SEND"
    internal const val ACTION_DELETE = "dev.silver.burble.kept.DELETE"
    private const val CHANNEL = "failed"
    private const val NOTIF_ID = 3
    private const val KEEP_MS = 60 * 60 * 1000L
    private const val TAG = "Kept"
}

/** The kept dictation's notification actions. */
class KeptReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Kept.ACTION_SEND -> Kept.send(context)
            Kept.ACTION_DELETE -> Kept.delete(context)
        }
    }
}

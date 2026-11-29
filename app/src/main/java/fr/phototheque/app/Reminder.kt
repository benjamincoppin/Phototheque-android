package fr.phototheque.app

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.Calendar

/** Rappel quotidien du tri du soir. */
object Reminder {
    private const val REQ = 4201
    private const val NOTIF_ID = 1

    private fun pending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, ReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx))
        if (!Prefs.reminderOn || !Prefs.isLoggedIn) return
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, Prefs.reminderHour)
        cal.set(Calendar.MINUTE, Prefs.reminderMinute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= System.currentTimeMillis() + 30_000) cal.add(Calendar.DAY_OF_YEAR, 1)
        // Fenêtre de 10 minutes : pas besoin d'autorisation « alarme exacte »
        am.setWindow(AlarmManager.RTC_WAKEUP, cal.timeInMillis, 10 * 60_000L, pending(ctx))
    }

    fun notifyIfNeeded(ctx: Context) {
        val n = MediaRepo.countNew(ctx)
        val pendingUploads = LocalDb.get(ctx).pendingCount()
        if (n == 0 && pendingUploads == 0) return
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, if (n > 0) SortActivity::class.java else UploadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (n > 0) "$n nouvel${if (n > 1) "s" else ""} élément${if (n > 1) "s" else ""} à trier" else "$pendingUploads élément(s) en attente d’envoi"
        val notif = NotificationCompat.Builder(ctx, App.CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(if (n > 0) "C’est l’heure du tri du soir : garde ce que tu veux sauvegarder." else "Ouvre l’appli pour terminer l’envoi.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(NOTIF_ID, notif)
        } catch (_: SecurityException) { }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Prefs.init(context)
        val result = goAsync()
        Thread {
            try {
                Reminder.notifyIfNeeded(context)
            } finally {
                Reminder.schedule(context)
                result.finish()
            }
        }.start()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Prefs.init(context)
        Reminder.schedule(context)
    }
}

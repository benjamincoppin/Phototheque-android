package fr.phototheque.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDER, getString(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT)
        )
        if (Prefs.isLoggedIn && Prefs.reminderOn) Reminder.schedule(this)
    }

    companion object {
        const val CHANNEL_REMINDER = "rappel_tri"
    }
}

package fr.phototheque.app

import android.content.Context
import android.content.SharedPreferences

/** Réglages de l'appli, stockés dans l'espace privé de l'application. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        if (!::sp.isInitialized) sp = ctx.applicationContext.getSharedPreferences("phototheque", Context.MODE_PRIVATE)
    }

    var serverUrl: String
        get() = sp.getString("server", "") ?: ""
        set(v) = sp.edit().putString("server", v).apply()

    var token: String
        get() = sp.getString("token", "") ?: ""
        set(v) = sp.edit().putString("token", v).apply()

    val isLoggedIn: Boolean get() = serverUrl.isNotEmpty() && token.isNotEmpty()

    var maxChunk: Int
        get() = sp.getInt("max_chunk", 1_500_000)
        set(v) = sp.edit().putInt("max_chunk", v).apply()

    var reminderOn: Boolean
        get() = sp.getBoolean("reminder_on", true)
        set(v) = sp.edit().putBoolean("reminder_on", v).apply()

    var reminderHour: Int
        get() = sp.getInt("reminder_h", 20)
        set(v) = sp.edit().putInt("reminder_h", v).apply()

    var reminderMinute: Int
        get() = sp.getInt("reminder_m", 30)
        set(v) = sp.edit().putInt("reminder_m", v).apply()

    var includeVideos: Boolean
        get() = sp.getBoolean("videos", true)
        set(v) = sp.edit().putBoolean("videos", v).apply()

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", true)
        set(v) = sp.edit().putBoolean("wifi_only", v).apply()

    var deleteAfterUpload: Boolean
        get() = sp.getBoolean("delete_after", false)
        set(v) = sp.edit().putBoolean("delete_after", v).apply()

    /** Seules les photos ajoutées après cette date (secondes) sont proposées au tri. */
    var baselineSec: Long
        get() = sp.getLong("baseline", -1L)
        set(v) = sp.edit().putLong("baseline", v).apply()

    var stickyFolderId: Int
        get() = sp.getInt("folder", 0)
        set(v) = sp.edit().putInt("folder", v).apply()

    var stickyFolderName: String
        get() = sp.getString("folder_name", "") ?: ""
        set(v) = sp.edit().putString("folder_name", v).apply()

    var autoUpdate: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(v) = sp.edit().putBoolean("auto_update", v).apply()

    fun logout() {
        sp.edit().remove("token").apply()
    }
}

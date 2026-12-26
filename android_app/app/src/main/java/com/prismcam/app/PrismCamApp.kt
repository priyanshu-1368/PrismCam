package com.prismcam.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.prismcam.app.model.PrismThemeId
import com.prismcam.app.util.ThemePreferences

class PrismCamApp : Application() {

    @Volatile
    var initialTheme: PrismThemeId = PrismThemeId.PRISM_LIME
        private set

    override fun onCreate() {
        super.onCreate()
        // Read saved theme synchronously before any Activity or Service initializes Compose state.
        initialTheme = ThemePreferences.loadTheme(this)
        createStreamingNotificationChannel()
    }

    private fun createStreamingNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            STREAM_CHANNEL_ID,
            getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.service_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val STREAM_CHANNEL_ID = "prismcam_stream_channel"
    }
}

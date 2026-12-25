package com.prismcam.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class PrismCamApp : Application() {

    override fun onCreate() {
        super.onCreate()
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

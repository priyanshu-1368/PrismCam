package com.prismcam.app.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class BatteryState(
    val percent: Int = 100,
    val isCharging: Boolean = false,
    val temperatureC: Float = 28.0f
)

object BatteryMonitor {

    fun observe(context: Context): Flow<BatteryState> = callbackFlow {
        val appContext = context.applicationContext

        fun readState(intent: Intent?): BatteryState {
            if (intent == null) return BatteryState()
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 280)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            return BatteryState(
                percent = ((level * 100f) / scale).toInt().coerceIn(0, 100),
                isCharging = charging,
                temperatureC = tempTenths / 10f
            )
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                trySend(readState(intent))
            }
        }

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        // Android 14 / 15 / 16 / 17 mandatory receiver export flag
        val initial = ContextCompat.registerReceiver(
            appContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        trySend(readState(initial))

        awaitClose {
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: Exception) {
                // Already unregistered
            }
        }
    }
}

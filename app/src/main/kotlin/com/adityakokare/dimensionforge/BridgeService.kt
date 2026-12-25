package com.adityakokare.dimensionforge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the process, and so the bridge, alive while another app (such as Termux) is in front. */
class BridgeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("bridge", "AI bridge", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "bridge")
            .setSmallIcon(R.drawable.ic_forge)
            .setContentTitle("DimensionForge bridge")
            .setContentText("Local control on 127.0.0.1:${ForgeApp.PORT}")
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
        (application as ForgeApp).startBridge()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as ForgeApp).stopBridge()
        super.onDestroy()
    }
}

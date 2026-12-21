package io.github.anugrah55.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The notification that carries a Stop button while a task runs. */
object Notices {
    private const val CHANNEL = "running"
    private const val ID = 1

    fun running(context: Context, task: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Running task", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            ID,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_eyes_small).setContentTitle("Eevee is working. Tap to stop")
                .setContentText(task.take(80)).setOngoing(true).setColor(context.getColor(R.color.ink))
                // Folded notifications hide their buttons, so the whole notification is a stop button too.
                .setContentIntent(stop)
                // Android 16 and later keep it on top and in the status bar when this is asked for.
                .addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build(),
        )
    }

    fun finished(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AgentService.live.value?.stopEverything("notification")
    }
}

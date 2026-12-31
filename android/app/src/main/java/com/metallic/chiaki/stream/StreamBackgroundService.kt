// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.metallic.chiaki.R

/**
 * Lightweight foreground service that keeps the Remote Play session alive briefly
 * when the user switches apps (e.g. replying to a message), preventing sudden disconnects.
 */
class StreamBackgroundService : Service()
{
	companion object
	{
		private const val CHANNEL_ID = "kagami_stream_bg"
		private const val NOTIFICATION_ID = 4102

		fun start(context: Context)
		{
			val intent = Intent(context, StreamBackgroundService::class.java)
			runCatching {
				if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
					context.startForegroundService(intent)
				else
					context.startService(intent)
			}
		}

		fun stop(context: Context)
		{
			runCatching { context.stopService(Intent(context, StreamBackgroundService::class.java)) }
		}
	}

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int
	{
		createChannel()
		val notif = buildNotification()
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
			startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
		else
			startForeground(NOTIFICATION_ID, notif)
		return START_NOT_STICKY
	}

	private fun createChannel()
	{
		if(Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
		val nm = getSystemService(NotificationManager::class.java) ?: return
		val ch = NotificationChannel(
			CHANNEL_ID,
			getString(R.string.stream_bg_notif_channel),
			NotificationManager.IMPORTANCE_LOW
		)
		nm.createNotificationChannel(ch)
	}

	private fun buildNotification(): Notification
	{
		val launchIntent = Intent(this, StreamActivity::class.java).apply {
			flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
		}
		val piFlags = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
			PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
		else PendingIntent.FLAG_UPDATE_CURRENT
		val pi = PendingIntent.getActivity(this, 0, launchIntent, piFlags)

		return NotificationCompat.Builder(this, CHANNEL_ID)
			.setSmallIcon(R.drawable.ic_console_simple)
			.setContentTitle(getString(R.string.app_name))
			.setContentText(getString(R.string.stream_bg_notif_text))
			.setContentIntent(pi)
			.setOngoing(true)
			.build()
	}
}

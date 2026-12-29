// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.metallic.chiaki.R
import kagamitunnel.Kagamitunnel
import kagamitunnel.PlatformHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors

data class TailscalePeer(
	val name: String,
	val dnsName: String,
	val ip: String,
	val online: Boolean,
	val os: String
)

data class TailscaleUiState(
	val state: String = "Stopped",
	val authUrl: String = "",
	val selfIp: String = "",
	val selfName: String = "",
	val tailnet: String = "",
	val peers: List<TailscalePeer> = emptyList(),
	val errorMessage: String? = null
)
{
	val isRunning: Boolean get() = state == "Running"
	val isActive: Boolean get() = state != "Stopped" && state != "Error"
}

object TailscaleState
{
	private val _state = MutableStateFlow(TailscaleUiState())
	val state: StateFlow<TailscaleUiState> = _state.asStateFlow()

	internal fun update(transform: (TailscaleUiState) -> TailscaleUiState)
	{
		_state.value = transform(_state.value)
	}

	internal fun setError(message: String)
	{
		_state.value = _state.value.copy(state = "Error", errorMessage = message)
	}
}

class KagamiTailscaleVpnService : VpnService(), PlatformHost
{
	companion object
	{
		private const val TAG = "KagamiTailscale"
		private const val NOTIFICATION_CHANNEL_ID = "kagami_tailscale_vpn"
		private const val NOTIFICATION_ID = 4101

		const val ACTION_START = "com.metallic.chiaki.tunnel.START"
		const val ACTION_STOP = "com.metallic.chiaki.tunnel.STOP"
		const val ACTION_LOGIN = "com.metallic.chiaki.tunnel.LOGIN"
		const val ACTION_LOGOUT = "com.metallic.chiaki.tunnel.LOGOUT"
		const val ACTION_REFRESH = "com.metallic.chiaki.tunnel.REFRESH"
		const val EXTRA_AUTH_KEY = "auth_key"
	}

	private val executor = Executors.newSingleThreadExecutor()
	private var activeTunPfd: ParcelFileDescriptor? = null
	private var networkCallback: ConnectivityManager.NetworkCallback? = null

	override fun onCreate()
	{
		super.onCreate()
		createNotificationChannel()
		registerNetworkMonitor()
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int
	{
		when(intent?.action)
		{
			ACTION_START -> {
				val authKey = intent.getStringExtra(EXTRA_AUTH_KEY) ?: ""
				startForegroundCompat(buildNotification(getString(R.string.tailscale_status_starting)))
				executor.execute {
					startBackend(authKey)
				}
			}
			ACTION_LOGIN -> {
				executor.execute {
					runCatching { Kagamitunnel.startInteractiveLogin() }
						.onFailure { Log.e(TAG, "StartInteractiveLogin failed", it) }
					refreshStatusFromGo()
				}
			}
			ACTION_LOGOUT -> {
				executor.execute {
					runCatching { Kagamitunnel.logout() }
						.onFailure { Log.e(TAG, "Logout failed", it) }
					stopBackend()
				}
			}
			ACTION_REFRESH -> {
				executor.execute {
					pushAndroidInterfaces()
					refreshStatusFromGo()
				}
			}
			ACTION_STOP -> {
				executor.execute {
					stopBackend()
				}
			}
		}
		return START_STICKY
	}

	override fun onRevoke()
	{
		executor.execute {
			stopBackend()
		}
		super.onRevoke()
	}

	override fun onDestroy()
	{
		unregisterNetworkMonitor()
		executor.execute {
			runCatching { Kagamitunnel.stop() }
			closeTun()
			TailscaleState.update { TailscaleUiState(state = "Stopped") }
		}
		executor.shutdown()
		super.onDestroy()
	}

	private fun startBackend(authKey: String)
	{
		TailscaleState.update { it.copy(state = "Starting", errorMessage = null) }
		pushAndroidInterfaces()

		val dataDir = File(filesDir, "tailscale").absolutePath
		val hostname = ("kagami4x-" + Build.MODEL.lowercase().replace(Regex("[^a-z0-9-]"), ""))
			.take(32)
			.trimEnd('-')
			.ifBlank { "kagami4x-android" }

		try
		{
			Kagamitunnel.start(dataDir, authKey, hostname, this)
			refreshStatusFromGo()
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Failed to start embedded Tailscale", e)
			TailscaleState.setError(e.message ?: "Failed to start Tailscale")
			stopForegroundCompat()
			stopSelf()
		}
	}

	private fun stopBackend()
	{
		runCatching { Kagamitunnel.stop() }
		closeTun()
		TailscaleState.update { TailscaleUiState(state = "Stopped") }
		stopForegroundCompat()
		stopSelf()
	}

	private fun closeTun()
	{
		runCatching { activeTunPfd?.close() }
		activeTunPfd = null
	}

	// PlatformHost callbacks called from Go
	override fun protectSocket(fd: Int): Boolean
	{
		return try
		{
			protect(fd)
		}
		catch(e: Exception)
		{
			Log.e(TAG, "protect($fd) failed", e)
			false
		}
	}

	override fun openTun(selfIp: String, mtu: Int): Int
	{
		return try
		{
			closeTun()
			val builder = Builder()
				.setSession(getString(R.string.app_name))
				.addAddress(selfIp, 32)
				.addRoute("100.64.0.0", 10)
				.setMtu(if(mtu > 0) mtu else 1280)
				.setBlocking(false)

			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
				builder.setMetered(false)

			val pfd = builder.establish() ?: run {
				Log.e(TAG, "VpnService.Builder.establish() returned null")
				return -1
			}
			// Detach fd so wireguard-go owns closing it cleanly.
			val rawFd = pfd.detachFd()
			activeTunPfd = null
			rawFd
		}
		catch(e: Exception)
		{
			Log.e(TAG, "openTun($selfIp, $mtu) failed", e)
			-1
		}
	}

	override fun onStateChanged(state: String, authUrl: String, selfIp: String)
	{
		TailscaleState.update {
			it.copy(
				state = state,
				authUrl = authUrl,
				selfIp = if(selfIp.isNotBlank()) selfIp else it.selfIp,
				errorMessage = null
			)
		}
		refreshStatusFromGo()

		val notifText = when(state)
		{
			"Running" -> if(selfIp.isNotBlank()) getString(R.string.tailscale_notif_connected, selfIp) else getString(R.string.tailscale_status_running)
			"NeedsLogin" -> getString(R.string.tailscale_status_needs_login)
			else -> getString(R.string.tailscale_status_starting)
		}
		val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
		nm.notify(NOTIFICATION_ID, buildNotification(notifText))
	}

	override fun log(msg: String)
	{
		Log.d(TAG, msg)
	}

	private fun refreshStatusFromGo()
	{
		val jsonStr = runCatching { Kagamitunnel.getStatusJSON() }.getOrNull() ?: return
		runCatching {
			val obj = JSONObject(jsonStr)
			val peersJson = obj.optJSONArray("peers")
			val peers = mutableListOf<TailscalePeer>()
			if(peersJson != null)
			{
				for(i in 0 until peersJson.length())
				{
					val p = peersJson.getJSONObject(i)
					peers.add(
						TailscalePeer(
							name = p.optString("name", ""),
							dnsName = p.optString("dnsName", ""),
							ip = p.optString("ip", ""),
							online = p.optBoolean("online", false),
							os = p.optString("os", "")
						)
					)
				}
			}
			peers.sortWith(compareByDescending<TailscalePeer> { it.online }.thenBy { it.name.lowercase() })
			TailscaleState.update {
				it.copy(
					state = obj.optString("state", it.state),
					authUrl = obj.optString("authUrl", it.authUrl),
					selfIp = obj.optString("selfIp", it.selfIp),
					selfName = obj.optString("selfName", it.selfName),
					tailnet = obj.optString("tailnet", it.tailnet),
					peers = peers
				)
			}
		}
	}

	private fun pushAndroidInterfaces()
	{
		runCatching {
			val arr = JSONArray()
			val ifaces = NetworkInterface.getNetworkInterfaces()
			while(ifaces != null && ifaces.hasMoreElements())
			{
				val nif = ifaces.nextElement()
				val addrs = JSONArray()
				for(ia in nif.interfaceAddresses)
				{
					val addr = ia.address ?: continue
					val hostAddr = addr.hostAddress?.substringBefore('%') ?: continue
					val prefix = if(ia.networkPrefixLength > 0) ia.networkPrefixLength else if(addr is Inet4Address) 32 else 128
					addrs.put("$hostAddr/$prefix")
				}
				val item = JSONObject()
				item.put("name", nif.name)
				item.put("index", nif.index)
				item.put("mtu", nif.mtu)
				item.put("up", nif.isUp)
				item.put("loopback", nif.isLoopback)
				item.put("addrs", addrs)
				arr.put(item)
			}
			Kagamitunnel.updateInterfaces(arr.toString())
		}.onFailure {
			Log.w(TAG, "Failed to enumerate network interfaces", it)
		}
	}

	private fun registerNetworkMonitor()
	{
		val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
		val cb = object : ConnectivityManager.NetworkCallback()
		{
			override fun onAvailable(network: Network)
			{
				executor.execute { pushAndroidInterfaces() }
			}

			override fun onLost(network: Network)
			{
				executor.execute { pushAndroidInterfaces() }
			}
		}
		networkCallback = cb
		runCatching {
			val req = NetworkRequest.Builder()
				.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
				.build()
			cm.registerNetworkCallback(req, cb)
		}
	}

	private fun unregisterNetworkMonitor()
	{
		val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
		networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
		networkCallback = null
	}

	private fun createNotificationChannel()
	{
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
		{
			val channel = NotificationChannel(
				NOTIFICATION_CHANNEL_ID,
				getString(R.string.tailscale_title),
				NotificationManager.IMPORTANCE_LOW
			)
			val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
			nm.createNotificationChannel(channel)
		}
	}

	private fun buildNotification(text: String): Notification
	{
		val openIntent = PendingIntent.getActivity(
			this,
			0,
			Intent(this, TailscaleActivity::class.java),
			PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
		)
		val stopIntent = PendingIntent.getService(
			this,
			1,
			Intent(this, KagamiTailscaleVpnService::class.java).setAction(ACTION_STOP),
			PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
		)
		return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
			.setContentTitle(getString(R.string.tailscale_title))
			.setContentText(text)
			.setSmallIcon(R.drawable.ic_vpn_tunnel)
			.setOngoing(true)
			.setContentIntent(openIntent)
			.addAction(0, getString(R.string.tailscale_action_disconnect), stopIntent)
			.build()
	}

	private fun startForegroundCompat(notification: Notification)
	{
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
			startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
		else
			startForeground(NOTIFICATION_ID, notification)
	}

	private fun stopForegroundCompat()
	{
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
			stopForeground(STOP_FOREGROUND_REMOVE)
		else
			@Suppress("DEPRECATION")
			stopForeground(true)
	}
}

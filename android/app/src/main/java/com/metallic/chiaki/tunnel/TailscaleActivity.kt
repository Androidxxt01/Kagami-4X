// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.tunnel

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ManualHost
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.databinding.ActivityTailscaleBinding
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.stream.StreamActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TailscaleActivity : AppCompatActivity()
{
	companion object
	{
		private const val TAILSCALE_ADMIN_URL = "https://login.tailscale.com/admin/machines"
	}

	private lateinit var binding: ActivityTailscaleBinding
	private var pendingAuthKey: String = ""

	private val vpnPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		if(result.resultCode == Activity.RESULT_OK)
			startVpnService(pendingAuthKey)
		else
			Toast.makeText(this, R.string.tailscale_vpn_permission_denied, Toast.LENGTH_SHORT).show()
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		binding = ActivityTailscaleBinding.inflate(layoutInflater)
		setContentView(binding.root)

		binding.toolbar.setNavigationOnClickListener { finish() }

		val prefs = Preferences(this)
		binding.autoConnectSwitch.isChecked = prefs.tailscaleAutoConnect
		binding.autoConnectSwitch.setOnCheckedChangeListener { _, isChecked ->
			prefs.tailscaleAutoConnect = isChecked
		}

		binding.toggleTunnelButton.setOnClickListener {
			val current = TailscaleState.state.value
			if(current.isActive)
			{
				sendServiceAction(KagamiTailscaleVpnService.ACTION_STOP)
			}
			else
			{
				val authKey = binding.authKeyEditText.text?.toString()?.trim() ?: ""
				requestStartTunnel(authKey)
			}
		}

		binding.openLoginButton.setOnClickListener {
			val url = TailscaleState.state.value.authUrl
			if(url.isNotBlank())
				openUrl(url)
			else
				sendServiceAction(KagamiTailscaleVpnService.ACTION_LOGIN)
		}

		binding.logoutButton.setOnClickListener {
			sendServiceAction(KagamiTailscaleVpnService.ACTION_LOGOUT)
		}

		binding.refreshButton.setOnClickListener {
			if(TailscaleState.state.value.isActive)
				sendServiceAction(KagamiTailscaleVpnService.ACTION_REFRESH)
		}

		binding.openTailscaleAdminButton.setOnClickListener {
			openUrl(TAILSCALE_ADMIN_URL)
		}

		lifecycleScope.launch {
			TailscaleState.state.collect { uiState ->
				renderState(uiState)
			}
		}
	}

	override fun onResume()
	{
		super.onResume()
		if(TailscaleState.state.value.isActive)
			sendServiceAction(KagamiTailscaleVpnService.ACTION_REFRESH)
	}

	private fun requestStartTunnel(authKey: String)
	{
		pendingAuthKey = authKey
		val prepareIntent = VpnService.prepare(this)
		if(prepareIntent != null)
			vpnPermissionLauncher.launch(prepareIntent)
		else
			startVpnService(authKey)
	}

	private fun startVpnService(authKey: String)
	{
		val intent = Intent(this, KagamiTailscaleVpnService::class.java).apply {
			action = KagamiTailscaleVpnService.ACTION_START
			putExtra(KagamiTailscaleVpnService.EXTRA_AUTH_KEY, authKey)
		}
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
			startForegroundService(intent)
		else
			startService(intent)
	}

	private fun sendServiceAction(action: String)
	{
		val intent = Intent(this, KagamiTailscaleVpnService::class.java).setAction(action)
		startService(intent)
	}

	private fun renderState(ui: TailscaleUiState)
	{
		val statusLabel = when(ui.state)
		{
			"Running" -> getString(R.string.tailscale_status_running)
			"NeedsLogin" -> getString(R.string.tailscale_status_needs_login)
			"Starting" -> getString(R.string.tailscale_status_starting)
			"Error" -> getString(R.string.tailscale_status_error)
			else -> getString(R.string.tailscale_status_stopped)
		}
		binding.statusTextView.text = statusLabel

		val dotColorRes = when(ui.state)
		{
			"Running" -> R.color.status_ready
			"NeedsLogin", "Starting" -> R.color.status_standby
			else -> R.color.status_offline
		}
		binding.statusDot.background = GradientDrawable().apply {
			shape = GradientDrawable.OVAL
			setColor(ContextCompat.getColor(this@TailscaleActivity, dotColorRes))
		}

		if(ui.selfIp.isNotBlank())
		{
			binding.ipInfoTextView.visibility = View.VISIBLE
			val tailnetSuffix = if(ui.tailnet.isNotBlank()) " • ${ui.tailnet}" else ""
			binding.ipInfoTextView.text = "IP: ${ui.selfIp}$tailnetSuffix"
		}
		else
			binding.ipInfoTextView.visibility = View.GONE

		if(!ui.errorMessage.isNullOrBlank())
		{
			binding.errorTextView.visibility = View.VISIBLE
			binding.errorTextView.text = ui.errorMessage
		}
		else
			binding.errorTextView.visibility = View.GONE

		binding.toggleTunnelButton.text = getString(
			if(ui.isActive) R.string.tailscale_action_disconnect else R.string.tailscale_action_connect
		)

		binding.openLoginButton.visibility = if(ui.state == "NeedsLogin" || ui.authUrl.isNotBlank()) View.VISIBLE else View.GONE
		binding.logoutButton.visibility = if(ui.isRunning) View.VISIBLE else View.GONE
		binding.authKeyLayout.visibility = if(ui.isActive) View.GONE else View.VISIBLE

		renderPeers(ui.peers)
	}

	private fun renderPeers(peers: List<TailscalePeer>)
	{
		binding.peersContainer.removeAllViews()
		if(peers.isEmpty())
		{
			binding.peersEmptyTextView.visibility = View.VISIBLE
			return
		}
		binding.peersEmptyTextView.visibility = View.GONE

		val density = resources.displayMetrics.density
		for(peer in peers)
		{
			val row = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
				setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
				background = GradientDrawable().apply {
					cornerRadius = 12f * density
					setColor(ContextCompat.getColor(this@TailscaleActivity, R.color.ps_surface_elevated))
					setStroke((1 * density).toInt(), ContextCompat.getColor(this@TailscaleActivity, R.color.ps_outline_subtle))
				}
				val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
				lp.bottomMargin = (8 * density).toInt()
				layoutParams = lp
				isClickable = true
				isFocusable = true
				setOnClickListener { onPeerClicked(peer) }
			}

			val dot = View(this).apply {
				val size = (10 * density).toInt()
				layoutParams = LinearLayout.LayoutParams(size, size).apply {
					marginEnd = (12 * density).toInt()
				}
				background = GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(ContextCompat.getColor(this@TailscaleActivity, if(peer.online) R.color.status_ready else R.color.status_offline))
				}
			}

			val textCol = LinearLayout(this).apply {
				orientation = LinearLayout.VERTICAL
				layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
			}

			val titleTv = TextView(this).apply {
				text = peer.name.ifBlank { peer.ip }
				setTextColor(ContextCompat.getColor(this@TailscaleActivity, R.color.text_primary))
				textSize = 14f
			}

			val subTv = TextView(this).apply {
				val stateStr = if(peer.online) getString(R.string.tailscale_peer_online) else getString(R.string.tailscale_peer_offline)
				val osSuffix = if(peer.os.isNotBlank()) " • ${peer.os}" else ""
				text = "${peer.ip} • $stateStr$osSuffix"
				setTextColor(ContextCompat.getColor(this@TailscaleActivity, R.color.text_secondary))
				textSize = 12f
			}

			textCol.addView(titleTv)
			textCol.addView(subTv)
			row.addView(dot)
			row.addView(textCol)
			binding.peersContainer.addView(row)
		}
	}

	private fun onPeerClicked(peer: TailscalePeer)
	{
		lifecycleScope.launch {
			val registeredHosts = withContext(Dispatchers.IO) {
				getDatabase(this@TailscaleActivity).registeredHostDao().getAll().first()
			}
			if(isFinishing || isDestroyed)
				return@launch

			if(registeredHosts.isEmpty())
			{
				MaterialAlertDialogBuilder(this@TailscaleActivity)
					.setTitle(peer.name.ifBlank { peer.ip })
					.setMessage(getString(R.string.tailscale_peer_no_registered_console, peer.ip))
					.setPositiveButton(android.R.string.ok, null)
					.show()
				return@launch
			}

			if(registeredHosts.size == 1)
			{
				connectPeerToHost(peer, registeredHosts.first())
				return@launch
			}

			val names = registeredHosts.map { host ->
				val type = if(host.target.isPS5) "PS5" else "PS4"
				"${host.serverNickname ?: type} ($type • ${host.serverMac})"
			}.toTypedArray()

			MaterialAlertDialogBuilder(this@TailscaleActivity)
				.setTitle(getString(R.string.tailscale_peer_pick_console, peer.ip))
				.setItems(names) { _, which ->
					connectPeerToHost(peer, registeredHosts[which])
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
		}
	}

	private fun connectPeerToHost(peer: TailscalePeer, selected: com.metallic.chiaki.common.RegisteredHost)
	{
		lifecycleScope.launch(Dispatchers.IO) {
			val db = getDatabase(this@TailscaleActivity)
			val existing = db.manualHostDao().getAll().first().firstOrNull { it.host == peer.ip }
			if(existing == null)
				db.manualHostDao().insert(ManualHost(host = peer.ip, registeredHost = selected.id))
		}
		val connectInfo = ConnectInfo(
			ps5 = selected.target.isPS5,
			host = peer.ip,
			registKey = selected.rpRegistKey,
			morning = selected.rpKey,
			videoProfile = Preferences(this@TailscaleActivity).remoteVideoProfile
		)
		Intent(this@TailscaleActivity, StreamActivity::class.java).let {
			it.putExtra(StreamActivity.EXTRA_CONNECT_INFO, connectInfo)
			startActivity(it)
		}
	}

	private fun openUrl(url: String)
	{
		runCatching {
			startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
		}
	}
}

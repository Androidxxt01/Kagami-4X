// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.common.*
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.databinding.ActivityMainBinding
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.PsnDevice
import com.metallic.chiaki.lib.PsnRemotePlay
import com.metallic.chiaki.manualconsole.EditManualConsoleActivity
import com.metallic.chiaki.regist.PsnAccount
import com.metallic.chiaki.regist.PsnLoginActivity
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.settings.ControllerTesterActivity
import com.metallic.chiaki.settings.SettingsActivity
import com.metallic.chiaki.stream.StreamActivity
import com.metallic.chiaki.tunnel.KagamiTailscaleVpnService
import com.metallic.chiaki.tunnel.TailscaleActivity
import com.metallic.chiaki.tunnel.TailscaleState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity()
{
	private lateinit var viewModel: MainViewModel
	private lateinit var binding: ActivityMainBinding

	private val uiHandler = Handler(Looper.getMainLooper())
	private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
	private var isSideDrawerOpen = false

	private val clockTicker = object : Runnable {
		override fun run()
		{
			updateClock()
			uiHandler.postDelayed(this, 15_000L)
		}
	}

	private val inputDeviceListener = object : InputManager.InputDeviceListener {
		override fun onInputDeviceAdded(deviceId: Int) = updateControllerWidget()
		override fun onInputDeviceRemoved(deviceId: Int) = updateControllerWidget()
		override fun onInputDeviceChanged(deviceId: Int) = updateControllerWidget()
	}

	private val psnLoginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		if(result.resultCode == Activity.RESULT_OK && PsnAccount.isLoggedIn(this))
			openPsnRemotePlayPicker()
	}

	private val tailscaleVpnPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		if(result.resultCode == Activity.RESULT_OK)
			startTailscaleTunnel()
	}

	private fun maybeAutoConnectTailscale()
	{
		if(!Preferences(this).tailscaleAutoConnect)
			return
		if(TailscaleState.state.value.isActive)
			return
		val prepareIntent = android.net.VpnService.prepare(this)
		if(prepareIntent != null)
			tailscaleVpnPermissionLauncher.launch(prepareIntent)
		else
			startTailscaleTunnel()
	}

	private fun startTailscaleTunnel()
	{
		val intent = Intent(this, KagamiTailscaleVpnService::class.java).apply {
			action = KagamiTailscaleVpnService.ACTION_START
		}
		if(android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
			startForegroundService(intent)
		else
			startService(intent)
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		binding = ActivityMainBinding.inflate(layoutInflater)
		setContentView(binding.root)

		val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

		// Responsive layout: in landscape (Odin 2 / Tablet / TV), 3 widgets sit side-by-side and consoles scroll horizontally
		if(isLandscape)
		{
			val density = resources.displayMetrics.density
			val gap = (5 * density).toInt()
			binding.waveSpacer.layoutParams = binding.waveSpacer.layoutParams.apply {
				height = (30 * density).toInt()
			}
			binding.widgetsRow.orientation = LinearLayout.HORIZONTAL

			val lp1 = binding.controllerWidgetCard.layoutParams as LinearLayout.LayoutParams
			lp1.width = 0
			lp1.weight = 1f
			lp1.marginEnd = gap
			binding.controllerWidgetCard.layoutParams = lp1

			val lp2 = binding.profileWidgetCard.layoutParams as LinearLayout.LayoutParams
			lp2.width = 0
			lp2.weight = 1f
			lp2.topMargin = 0
			lp2.marginStart = gap
			lp2.marginEnd = gap
			binding.profileWidgetCard.layoutParams = lp2

			val lp3 = binding.vpnWidgetCard.layoutParams as LinearLayout.LayoutParams
			lp3.width = 0
			lp3.weight = 1f
			lp3.topMargin = 0
			lp3.marginStart = gap
			binding.vpnWidgetCard.layoutParams = lp3
		}

		// Top PS5 Pill Navigation
		binding.navConsolesPill.setOnClickListener {
			binding.homeScrollView.smoothScrollTo(0, 0)
		}
		binding.navTailscalePill.setOnClickListener {
			startActivity(Intent(this, TailscaleActivity::class.java))
		}
		binding.navPsnPill.setOnClickListener {
			openPsnRemotePlayPicker()
		}

		// Top-Right Action Circles
		binding.headerDiscoveryButton.setOnClickListener {
			viewModel.discoveryManager.active = !(viewModel.discoveryActive.value ?: false)
		}
		binding.headerMenuButton.setOnClickListener {
			toggleSideDrawer(true)
		}

		// Bottom Dashboard Widgets
		binding.controllerWidgetCard.setOnClickListener {
			startActivity(Intent(this, ControllerTesterActivity::class.java))
		}
		binding.profileWidgetCard.setOnClickListener {
			startActivity(Intent(this, SettingsActivity::class.java).apply {
				putExtra(SettingsActivity.EXTRA_INITIAL_SCREEN_KEY, "screen_stream")
			})
		}
		binding.vpnWidgetCard.setOnClickListener {
			startActivity(Intent(this, TailscaleActivity::class.java))
		}

		// ChiakiTV-style Right Side Drawer
		binding.sideDrawerScrim.setOnClickListener { toggleSideDrawer(false) }
		binding.drawerCloseButton.setOnClickListener { toggleSideDrawer(false) }
		binding.drawerControllerTesterItem.setOnClickListener {
			toggleSideDrawer(false)
			startActivity(Intent(this, ControllerTesterActivity::class.java))
		}
		binding.drawerTailscaleItem.setOnClickListener {
			toggleSideDrawer(false)
			startActivity(Intent(this, TailscaleActivity::class.java))
		}
		binding.drawerConnectionTestItem.setOnClickListener {
			toggleSideDrawer(false)
			showQuickConnectionTestDialog()
		}
		binding.drawerDiagnosticsItem.setOnClickListener {
			toggleSideDrawer(false)
			DiagnosticsReport.shareReport(this)
		}
		binding.drawerSettingsItem.setOnClickListener {
			toggleSideDrawer(false)
			startActivity(Intent(this, SettingsActivity::class.java))
		}

		setupBackNavigation()

		viewModel = ViewModelProvider(this, viewModelFactory { MainViewModel(getDatabase(this), Preferences(this)) })
			.get(MainViewModel::class.java)

		val recyclerViewAdapter = DisplayHostRecyclerViewAdapter(
			this::hostTriggered,
			this::wakeupHost,
			this::editHost,
			this::deleteHost,
			this::showAddConsoleDialog,
			isHorizontalCarousel = isLandscape
		)
		binding.hostsRecyclerView.adapter = recyclerViewAdapter
		binding.hostsRecyclerView.layoutManager = LinearLayoutManager(
			this,
			if(isLandscape) LinearLayoutManager.HORIZONTAL else LinearLayoutManager.VERTICAL,
			false
		)

		viewModel.displayHosts.observe(this, Observer { hosts ->
			val top = binding.hostsRecyclerView.computeVerticalScrollOffset() == 0
			recyclerViewAdapter.hosts = hosts
			if(top)
				binding.hostsRecyclerView.scrollToPosition(0)
			updateEmptyInfo()
			updateStatusSubtitle(hosts)
		})

		viewModel.discoveryActive.observe(this, Observer { active ->
			binding.headerDiscoveryButton.setImageResource(
				if(active) R.drawable.ic_discover_on else R.drawable.ic_discover_off
			)
			binding.headerDiscoveryButton.alpha = if(active) 1.0f else 0.55f
			updateEmptyInfo()
			updateStatusSubtitle(viewModel.displayHosts.value.orEmpty())
		})

		lifecycleScope.launch {
			TailscaleState.state.collect { st ->
				val active = st.isActive
				binding.navTailscaleDot.visibility = if(active) View.VISIBLE else View.GONE
				binding.vpnIconRing.setBackgroundResource(
					if(active) R.drawable.bg_ps5_controller_ring_active else R.drawable.bg_ps5_icon_circle
				)
				val ipSuffix = if(st.selfIp.isNotBlank()) " · ${st.selfIp}" else ""
				val label = if(active)
					getString(R.string.home_vpn_connected) + ipSuffix
				else
					getString(R.string.home_vpn_disconnected)
				binding.profileVpnStatus.text = label
				binding.profileVpnStatus.setTextColor(
					ContextCompat.getColor(this@MainActivity, if(active) R.color.status_ready else R.color.text_secondary)
				)
				binding.drawerTailscaleSub.text = label
				binding.drawerTailscaleSub.setTextColor(
					ContextCompat.getColor(this@MainActivity, if(active) R.color.status_ready else R.color.text_secondary)
				)
			}
		}

		maybeAutoConnectTailscale()
	}

	override fun onResume()
	{
		super.onResume()
		updateClock()
		uiHandler.removeCallbacks(clockTicker)
		uiHandler.postDelayed(clockTicker, 15_000L)
		updateControllerWidget()
		updateProfileWidget()
		(getSystemService(INPUT_SERVICE) as? InputManager)?.registerInputDeviceListener(inputDeviceListener, uiHandler)
	}

	override fun onPause()
	{
		super.onPause()
		uiHandler.removeCallbacks(clockTicker)
		(getSystemService(INPUT_SERVICE) as? InputManager)?.unregisterInputDeviceListener(inputDeviceListener)
	}

	private fun updateClock()
	{
		val now = clockFormat.format(Date())
		binding.headerClockText.text = now
		binding.drawerClockText.text = now
	}

	private fun updateStatusSubtitle(hosts: List<DisplayHost>)
	{
		val readyCount = hosts.count {
			it is DiscoveredDisplayHost && it.discoveredHost.state == DiscoveryHost.State.READY
		}
		binding.homeStatusSubtitle.text = when
		{
			readyCount == 1 -> getString(R.string.home_consoles_ready_one)
			readyCount > 1 -> getString(R.string.home_consoles_ready_many, readyCount)
			hosts.isNotEmpty() -> "${hosts.size} ${getString(R.string.home_tab_consoles).lowercase()}"
			viewModel.discoveryActive.value == true -> getString(R.string.home_consoles_scanning)
			else -> getString(R.string.home_section_consoles)
		}
	}

	private fun updateControllerWidget()
	{
		val pads = InputDevice.getDeviceIds().toList().mapNotNull { id ->
			val d = InputDevice.getDevice(id) ?: return@mapNotNull null
			val isPad = (d.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
				(d.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
			if(isPad) d.name else null
		}
		if(pads.isEmpty())
		{
			binding.controllerRingContainer.setBackgroundResource(R.drawable.bg_ps5_controller_ring_idle)
			binding.controllerWidgetName.setText(R.string.home_controller_none)
			binding.controllerWidgetSub.setText(R.string.home_controller_tap_test)
			binding.controllerWidgetSub.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
			binding.drawerControllerTitle.setText(R.string.controller_tester_title)
			binding.drawerControllerSub.setText(R.string.home_controller_none)
		}
		else
		{
			binding.controllerRingContainer.setBackgroundResource(R.drawable.bg_ps5_controller_ring_active)
			binding.controllerWidgetName.text = pads.first()
			val sub = if(pads.size == 1)
				getString(R.string.home_controller_player)
			else
				getString(R.string.home_controller_players, pads.size)
			binding.controllerWidgetSub.text = sub
			binding.controllerWidgetSub.setTextColor(ContextCompat.getColor(this, R.color.status_ready))
			binding.drawerControllerTitle.text = pads.first()
			binding.drawerControllerSub.text = sub
		}
	}

	private fun updateProfileWidget()
	{
		val prefs = Preferences(this)
		val res = "${prefs.resolution.value}p"
		val fps = "${prefs.fps.value} fps"
		val codec = when(prefs.codec.codec)
		{
			com.metallic.chiaki.lib.Codec.CODEC_H265 -> "HEVC"
			com.metallic.chiaki.lib.Codec.CODEC_H265_HDR -> "HEVC HDR10"
			else -> "H.264"
		}
		val bitrate = prefs.bitrate?.let { "${it / 1000} Mbps" } ?: "Auto"
		val summary = "$res · $fps · $codec · $bitrate"
		binding.profileWidgetSummary.text = summary
		binding.drawerSettingsSub.text = summary
	}

	private fun toggleSideDrawer(open: Boolean)
	{
		if(isSideDrawerOpen == open) return
		isSideDrawerOpen = open
		val panel = binding.sideDrawerPanel
		val scrim = binding.sideDrawerScrim
		if(open)
		{
			updateClock()
			updateControllerWidget()
			updateProfileWidget()
			scrim.alpha = 0f
			scrim.visibility = View.VISIBLE
			scrim.animate().alpha(1f).setDuration(180).start()

			panel.visibility = View.VISIBLE
			panel.post {
				panel.translationX = panel.width.toFloat().coerceAtLeast(320f)
				panel.animate().translationX(0f).setDuration(220).start()
				binding.drawerControllerTesterItem.requestFocus()
			}
		}
		else
		{
			scrim.animate().alpha(0f).setDuration(160).withEndAction {
				scrim.visibility = View.GONE
			}.start()
			panel.animate().translationX(panel.width.toFloat().coerceAtLeast(320f)).setDuration(180).withEndAction {
				panel.visibility = View.GONE
			}.start()
		}
	}

	private fun showAddConsoleDialog()
	{
		val options = arrayOf(
			getString(R.string.action_register),
			getString(R.string.action_add_manual)
		)
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.home_add_console_title)
			.setItems(options) { _, which ->
				when(which)
				{
					0 -> showRegistration()
					1 -> addManualConsole()
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun showQuickConnectionTestDialog()
	{
		val input = EditText(this).apply {
			hint = getString(R.string.connection_test_hint)
			setSingleLine(true)
			val firstHost = viewModel.displayHosts.value?.firstOrNull()?.host
			if(!firstHost.isNullOrBlank()) setText(firstHost)
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.preferences_connection_test_title)
			.setView(input)
			.setPositiveButton(R.string.connection_test_run) { _, _ ->
				val host = input.text?.toString()?.trim().orEmpty()
				if(host.isEmpty()) return@setPositiveButton
				val progress = MaterialAlertDialogBuilder(this)
					.setTitle(R.string.preferences_connection_test_title)
					.setMessage(getString(R.string.connection_test_running))
					.setCancelable(false)
					.show()
				lifecycleScope.launch {
					val result = ConnectionTester.runTest(host)
					progress.dismiss()
					val summary = buildString {
						appendLine("Host: ${result.host}")
						appendLine("TCP 9295: ${if(result.remotePlayPortOpen) "OK" else "Unreachable"}")
						if(result.received > 0)
						{
							appendLine("RTT: min ${"%.1f".format(result.minMs)} ms / avg ${"%.1f".format(result.avgMs)} ms / max ${"%.1f".format(result.maxMs)} ms")
							appendLine("Jitter: ${"%.1f".format(result.jitterMs)} ms  |  Loss: ${result.lossPercent}%")
						}
						else
						{
							appendLine("Host unreachable (100% loss)")
						}
					}
					MaterialAlertDialogBuilder(this@MainActivity)
						.setTitle(R.string.preferences_connection_test_title)
						.setMessage(summary)
						.setPositiveButton(android.R.string.ok, null)
						.show()
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun updateEmptyInfo()
	{
		if(viewModel.displayHosts.value?.isEmpty() ?: true)
		{
			binding.emptyInfoLayout.visibility = View.VISIBLE
			val discoveryActive = viewModel.discoveryActive.value ?: false
			binding.emptyInfoImageView.setImageResource(if(discoveryActive) R.drawable.ic_discover_on else R.drawable.ic_discover_off)
			binding.emptyInfoTextView.setText(if(discoveryActive) R.string.display_hosts_empty_discovery_on_info else R.string.display_hosts_empty_discovery_off_info)
		}
		else
			binding.emptyInfoLayout.visibility = View.GONE
	}

	override fun onStart()
	{
		super.onStart()
		viewModel.discoveryManager.resume()
	}

	override fun onStop()
	{
		super.onStop()
		viewModel.discoveryManager.pause()
	}

	private fun setupBackNavigation()
	{
		onBackPressedDispatcher.addCallback(this) {
			if(isSideDrawerOpen)
			{
				toggleSideDrawer(false)
			}
			else
			{
				isEnabled = false
				onBackPressedDispatcher.onBackPressed()
			}
		}
	}

	private fun openPsnRemotePlayPicker()
	{
		if(!PsnAccount.isLoggedIn(this))
		{
			MaterialAlertDialogBuilder(this)
				.setTitle(R.string.psn_remote_play_title)
				.setMessage(R.string.psn_remote_play_login_prompt)
				.setPositiveButton(R.string.psn_login) { _, _ ->
					psnLoginLauncher.launch(Intent(this, PsnLoginActivity::class.java))
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
			return
		}

		val loadingDialog = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.psn_remote_play_title)
			.setMessage(R.string.psn_remote_play_loading)
			.setCancelable(false)
			.show()

		lifecycleScope.launch {
			val result = withContext(Dispatchers.IO) {
				val token = PsnAccount.refreshAccessToken(this@MainActivity)
				if(token.isNullOrBlank())
					null to emptyList<RegisteredHost>()
				else
				{
					val devices = PsnRemotePlay.listDevices(token)
					val registered = getDatabase(this@MainActivity).registeredHostDao().getAll().first()
					devices to registered
				}
			}

			if(isFinishing || isDestroyed)
				return@launch
			loadingDialog.dismiss()

			val devices = result.first
			val registeredHosts = result.second
			if(devices == null)
			{
				MaterialAlertDialogBuilder(this@MainActivity)
					.setTitle(R.string.psn_remote_play_title)
					.setMessage(R.string.psn_remote_play_error)
					.setPositiveButton(R.string.psn_login) { _, _ ->
						psnLoginLauncher.launch(Intent(this@MainActivity, PsnLoginActivity::class.java))
					}
					.setNegativeButton(android.R.string.cancel, null)
					.show()
				return@launch
			}

			if(devices.isEmpty())
			{
				MaterialAlertDialogBuilder(this@MainActivity)
					.setTitle(R.string.psn_remote_play_title)
					.setMessage(R.string.psn_remote_play_no_devices)
					.setPositiveButton(android.R.string.ok, null)
					.setNeutralButton(R.string.psn_logout) { _, _ ->
						PsnAccount.clear(this@MainActivity)
						Toast.makeText(this@MainActivity, R.string.psn_remote_play_logged_out, Toast.LENGTH_SHORT).show()
					}
					.show()
				return@launch
			}

			val labels = devices.map { dev ->
				val type = if(dev.ps5) "PS5" else "PS4"
				val status = if(dev.remotePlayEnabled) getString(R.string.psn_remote_play_enabled) else getString(R.string.psn_remote_play_disabled)
				"${dev.name.ifBlank { type }} ($type • $status)"
			}.toTypedArray()

			MaterialAlertDialogBuilder(this@MainActivity)
				.setTitle(R.string.psn_remote_play_select_console)
				.setItems(labels) { _, which ->
					connectPsnDevice(devices[which], registeredHosts)
				}
				.setNeutralButton(R.string.psn_logout) { _, _ ->
					PsnAccount.clear(this@MainActivity)
					Toast.makeText(this@MainActivity, R.string.psn_remote_play_logged_out, Toast.LENGTH_SHORT).show()
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
		}
	}

	private fun connectPsnDevice(device: PsnDevice, registeredHosts: List<RegisteredHost>)
	{
		val accountIdBytes = PsnAccount.accountId(this)?.let {
			runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
		}?.takeIf { it.size == 8 }

		val matchingHost = registeredHosts.firstOrNull {
			it.target.isPS5 == device.ps5 && !it.serverNickname.isNullOrBlank() && it.serverNickname == device.name
		} ?: registeredHosts.firstOrNull { it.target.isPS5 == device.ps5 }

		val registKey = matchingHost?.rpRegistKey ?: ByteArray(16)
		val morning = matchingHost?.rpKey ?: ByteArray(16)
		val prefs = Preferences(this)

		val connectInfo = ConnectInfo(
			ps5 = device.ps5,
			host = "",
			registKey = registKey,
			morning = morning,
			videoProfile = prefs.remoteVideoProfile,
			psnDuid = device.duidHex,
			psnAccountId = accountIdBytes
		)
		Intent(this, StreamActivity::class.java).let {
			it.putExtra(StreamActivity.EXTRA_CONNECT_INFO, connectInfo)
			startActivity(it)
		}
	}

	private fun addManualConsole()
	{
		startActivity(Intent(this, EditManualConsoleActivity::class.java))
	}

	private fun showRegistration()
	{
		startActivity(Intent(this, RegistActivity::class.java))
	}

	private fun hostTriggered(host: DisplayHost)
	{
		val registeredHost = host.registeredHost
		if(registeredHost != null)
		{
			fun connect() {
				val prefs = Preferences(this)
				val isLocal = host is DiscoveredDisplayHost || Preferences.isLocalHostAddress(host.host)
				val profile = if(isLocal) prefs.videoProfile else prefs.remoteVideoProfile
				val connectInfo = ConnectInfo(host.isPS5, host.host, registeredHost.rpRegistKey, registeredHost.rpKey, profile)
				Intent(this, StreamActivity::class.java).let {
					it.putExtra(StreamActivity.EXTRA_CONNECT_INFO, connectInfo)
					startActivity(it)
				}
			}

			if(host is DiscoveredDisplayHost && host.discoveredHost.state == DiscoveryHost.State.STANDBY)
			{
				MaterialAlertDialogBuilder(this)
					.setMessage(R.string.alert_message_standby_wakeup)
					.setPositiveButton(R.string.action_wakeup) { _, _ ->
						wakeupHost(host)
					}
					.setNeutralButton(R.string.action_connect_immediately) { _, _ ->
						connect()
					}
					.setNegativeButton(R.string.action_connect_cancel_connect) { _, _ -> }
					.create()
					.show()
			}
			else
				connect()
		}
		else
		{
			Intent(this, RegistActivity::class.java).let {
				it.putExtra(RegistActivity.EXTRA_HOST, host.host)
				it.putExtra(RegistActivity.EXTRA_BROADCAST, false)
				if(host is ManualDisplayHost)
					it.putExtra(RegistActivity.EXTRA_ASSIGN_MANUAL_HOST_ID, host.manualHost.id)
				startActivity(it)
			}
		}
	}

	private fun wakeupHost(host: DisplayHost)
	{
		val registeredHost = host.registeredHost ?: return
		viewModel.discoveryManager.sendWakeup(host.host, registeredHost.rpRegistKey, registeredHost.target.isPS5)
	}

	private fun editHost(host: DisplayHost)
	{
		if(host !is ManualDisplayHost)
			return
		Intent(this, EditManualConsoleActivity::class.java).also {
			it.putExtra(EditManualConsoleActivity.EXTRA_MANUAL_HOST_ID, host.manualHost.id)
			startActivity(it)
		}
	}

	private fun deleteHost(host: DisplayHost)
	{
		if(host !is ManualDisplayHost)
			return
		MaterialAlertDialogBuilder(this)
			.setMessage(getString(R.string.alert_message_delete_manual_host, host.manualHost.host))
			.setPositiveButton(R.string.action_delete) { _, _ ->
				viewModel.deleteManualHost(host.manualHost)
			}
			.setNegativeButton(R.string.action_keep) { _, _ -> }
			.create()
			.show()
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean
	{
		return when(keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_START ->
			{
				toggleSideDrawer(!isSideDrawerOpen)
				true
			}
			KeyEvent.KEYCODE_BUTTON_Y ->
			{
				startActivity(Intent(this, TailscaleActivity::class.java))
				true
			}
			KeyEvent.KEYCODE_BUTTON_X ->
			{
				openPsnRemotePlayPicker()
				true
			}
			else -> super.onKeyDown(keyCode, event)
		}
	}
}

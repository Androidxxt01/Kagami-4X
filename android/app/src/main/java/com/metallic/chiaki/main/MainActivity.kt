// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.common.*
import com.metallic.chiaki.common.ext.putRevealExtra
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
import com.metallic.chiaki.settings.SettingsActivity
import com.metallic.chiaki.stream.StreamActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity()
{
	private lateinit var viewModel: MainViewModel

	private lateinit var binding: ActivityMainBinding
	private var discoveryMenuItem: MenuItem? = null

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
		if(com.metallic.chiaki.tunnel.TailscaleState.state.value.isActive)
			return
		val prepareIntent = android.net.VpnService.prepare(this)
		if(prepareIntent != null)
			tailscaleVpnPermissionLauncher.launch(prepareIntent)
		else
			startTailscaleTunnel()
	}

	private fun startTailscaleTunnel()
	{
		val intent = Intent(this, com.metallic.chiaki.tunnel.KagamiTailscaleVpnService::class.java).apply {
			action = com.metallic.chiaki.tunnel.KagamiTailscaleVpnService.ACTION_START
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

		title = ""
		setSupportActionBar(binding.toolbar)

		binding.floatingActionButton.setOnClickListener {
			expandFloatingActionButton(!binding.floatingActionButton.isExpanded)
		}
		binding.floatingActionButtonDialBackground.setOnClickListener {
			expandFloatingActionButton(false)
		}

		binding.addManualButton.setOnClickListener { addManualConsole() }
		binding.addManualLabelButton.setOnClickListener { addManualConsole() }

		binding.registerButton.setOnClickListener { showRegistration() }
		binding.registerLabelButton.setOnClickListener { showRegistration() }

		setupBackNavigation()

		viewModel = ViewModelProvider(this, viewModelFactory { MainViewModel(getDatabase(this), Preferences(this)) })
			.get(MainViewModel::class.java)

		val recyclerViewAdapter = DisplayHostRecyclerViewAdapter(this::hostTriggered, this::wakeupHost, this::editHost, this::deleteHost)
		binding.hostsRecyclerView.adapter = recyclerViewAdapter
		binding.hostsRecyclerView.layoutManager = LinearLayoutManager(this)
		viewModel.displayHosts.observe(this, Observer {
			val top = binding.hostsRecyclerView.computeVerticalScrollOffset() == 0
			recyclerViewAdapter.hosts = it
			if(top)
				binding.hostsRecyclerView.scrollToPosition(0)
			updateEmptyInfo()
		})

		viewModel.discoveryActive.observe(this, Observer { active ->
			discoveryMenuItem?.let { updateDiscoveryMenuItem(it, active) }
			updateEmptyInfo()
		})

		maybeAutoConnectTailscale()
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

	private fun expandFloatingActionButton(expand: Boolean)
	{
		binding.floatingActionButton.isExpanded = expand
		binding.floatingActionButton.isActivated = binding.floatingActionButton.isExpanded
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
			if(binding.floatingActionButton.isExpanded)
			{
				expandFloatingActionButton(false)
			}
			else
			{
				isEnabled = false
				onBackPressedDispatcher.onBackPressed()
			}
		}
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean
	{
		menuInflater.inflate(R.menu.main, menu)
		val discoveryItem = menu.findItem(R.id.action_discover)
		discoveryMenuItem = discoveryItem
		val discoveryActive = viewModel.discoveryActive.value ?: false
		updateDiscoveryMenuItem(discoveryItem, discoveryActive)
		return true
	}

	private fun updateDiscoveryMenuItem(item: MenuItem, active: Boolean)
	{
		item.isChecked = active
		item.setIcon(if(active) R.drawable.ic_discover_on else R.drawable.ic_discover_off)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean = when(item.itemId)
	{
		R.id.action_tailscale_tunnel ->
		{
			startActivity(Intent(this, com.metallic.chiaki.tunnel.TailscaleActivity::class.java))
			true
		}

		R.id.action_psn_remote_play ->
		{
			openPsnRemotePlayPicker()
			true
		}

		R.id.action_discover ->
		{
			viewModel.discoveryManager.active = !(viewModel.discoveryActive.value ?: false)
			true
		}

		R.id.action_settings ->
		{
			Intent(this, SettingsActivity::class.java).also {
				startActivity(it)
			}
			true
		}

		else -> super.onOptionsItemSelected(item)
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
		Intent(this, EditManualConsoleActivity::class.java).also {
			it.putRevealExtra(binding.addManualButton, binding.rootLayout)
			startActivity(it, ActivityOptions.makeSceneTransitionAnimation(this).toBundle())
		}
	}

	private fun showRegistration()
	{
		Intent(this, RegistActivity::class.java).also {
			it.putRevealExtra(binding.registerButton, binding.rootLayout)
			startActivity(it, ActivityOptions.makeSceneTransitionAnimation(this).toBundle())
		}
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

	override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean
	{
		return when(keyCode)
		{
			android.view.KeyEvent.KEYCODE_BUTTON_START ->
			{
				startActivity(Intent(this, SettingsActivity::class.java))
				true
			}
			android.view.KeyEvent.KEYCODE_BUTTON_Y ->
			{
				startActivity(Intent(this, com.metallic.chiaki.tunnel.TailscaleActivity::class.java))
				true
			}
			android.view.KeyEvent.KEYCODE_BUTTON_X ->
			{
				openPsnRemotePlayPicker()
				true
			}
			else -> super.onKeyDown(keyCode, event)
		}
	}
}

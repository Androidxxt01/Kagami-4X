// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.app.Activity
import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import android.text.InputType
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import com.metallic.chiaki.R
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.exportAndShareAllSettings
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.common.importSettingsFromUri

class DataStore(val preferences: Preferences): PreferenceDataStore()
{
	override fun getBoolean(key: String?, defValue: Boolean) = when(key)
	{
		preferences.logVerboseKey -> preferences.logVerbose
		preferences.swapCrossMoonKey -> preferences.swapCrossMoon
		preferences.rumbleEnabledKey -> preferences.rumbleEnabled
		preferences.motionEnabledKey -> preferences.motionEnabled
		preferences.buttonHapticEnabledKey -> preferences.buttonHapticEnabled
		preferences.lowLatencyEnabledKey -> preferences.lowLatencyEnabled
		preferences.statsOverlayEnabledKey -> preferences.statsOverlayEnabled
		"stream_gamepad_only_mode" -> preferences.gamepadOnlyMode
		"stream_gamepad_combos_enabled" -> preferences.gamepadCombosEnabled
		"stream_ask_sleep_on_disconnect" -> preferences.askSleepOnDisconnect
		"stream_mic_push_to_talk" -> preferences.micPushToTalk
		"tailscale_auto_connect" -> preferences.tailscaleAutoConnect
		"stream_qcom_fg_enabled" -> preferences.qualcommFrameGenEnabled
		"stream_ambient_glow_enabled" -> preferences.ambientGlowEnabled
		"stream_advanced_stats_hud" -> preferences.advancedStatsHud
		"stream_match_display_refresh_rate" -> preferences.matchDisplayRefreshRate
		"stream_keep_alive_background" -> preferences.keepAliveInBackground
		"stream_ps5_audio_3d" -> preferences.ps5Audio3dEnabled
		"dualsense_bt_feedback_enabled" -> preferences.dualsenseBtFeedbackEnabled
		"dualsense_dynamic_lightbar" -> preferences.dualsenseDynamicLightbar
		else -> defValue
	}

	override fun putBoolean(key: String?, value: Boolean)
	{
		when(key)
		{
			preferences.logVerboseKey -> preferences.logVerbose = value
			preferences.swapCrossMoonKey -> preferences.swapCrossMoon = value
			preferences.rumbleEnabledKey -> preferences.rumbleEnabled = value
			preferences.motionEnabledKey -> preferences.motionEnabled = value
			preferences.buttonHapticEnabledKey -> preferences.buttonHapticEnabled = value
			preferences.lowLatencyEnabledKey -> preferences.lowLatencyEnabled = value
			preferences.statsOverlayEnabledKey -> preferences.statsOverlayEnabled = value
			"stream_gamepad_only_mode" -> preferences.gamepadOnlyMode = value
			"stream_gamepad_combos_enabled" -> preferences.gamepadCombosEnabled = value
			"stream_ask_sleep_on_disconnect" -> preferences.askSleepOnDisconnect = value
			"stream_mic_push_to_talk" -> preferences.micPushToTalk = value
			"tailscale_auto_connect" -> preferences.tailscaleAutoConnect = value
			"stream_qcom_fg_enabled" -> preferences.qualcommFrameGenEnabled = value
			"stream_ambient_glow_enabled" -> preferences.ambientGlowEnabled = value
			"stream_advanced_stats_hud" -> preferences.advancedStatsHud = value
			"stream_match_display_refresh_rate" -> preferences.matchDisplayRefreshRate = value
			"stream_keep_alive_background" -> preferences.keepAliveInBackground = value
			"stream_ps5_audio_3d" -> preferences.ps5Audio3dEnabled = value
			"dualsense_bt_feedback_enabled" -> preferences.dualsenseBtFeedbackEnabled = value
			"dualsense_dynamic_lightbar" -> preferences.dualsenseDynamicLightbar = value
		}
	}

	override fun getString(key: String, defValue: String?) = when(key)
	{
		preferences.resolutionKey -> preferences.resolution.value
		preferences.fpsKey -> preferences.fps.value
		preferences.bitrateKey -> preferences.bitrate?.toString() ?: ""
		preferences.codecKey -> preferences.codec.value
		preferences.remoteResolutionKey -> preferences.remoteResolution.value
		preferences.remoteFpsKey -> preferences.remoteFps.value
		preferences.remoteBitrateKey -> preferences.remoteBitrate?.toString() ?: ""
		preferences.remoteCodecKey -> preferences.remoteCodec.value
		preferences.onScreenControlsGamepadModeKey -> preferences.onScreenControlsGamepadMode
		preferences.rumbleIntensityKey -> preferences.rumbleIntensity.toString()
		preferences.analogDeadzoneKey -> preferences.analogDeadzone.toString()
		preferences.audioVolumeKey -> preferences.audioVolume.toString()
		"stream_video_renderer_backend" -> preferences.videoRendererBackend
		"stream_frame_gen_mode" -> preferences.frameGenerationMode.toString()
		"stream_display_mode" -> preferences.streamDisplayMode
		"stream_video_zoom_percent" -> preferences.videoZoomPercent.toString()
		"stream_video_sharpening" -> preferences.videoSharpening.toString()
		"stream_video_brightness" -> preferences.videoBrightness.toString()
		"stream_video_contrast" -> preferences.videoContrast.toString()
		"stream_video_saturation" -> preferences.videoSaturation.toString()
		"stream_mic_gain_percent" -> preferences.micGainPercent.toString()
		"dualsense_lightbar_color" -> preferences.dualsenseLightbarColor
		"dualsense_trigger_strength" -> preferences.dualsenseTriggerStrength.toString()
		"stream_ps_button_mode" -> preferences.psButtonMode
		"stream_audio_output_device" -> preferences.audioOutputDevice
		else -> defValue
	}

	override fun putString(key: String, value: String?)
	{
		when(key)
		{
			preferences.resolutionKey ->
			{
				val resolution = Preferences.Resolution.values().firstOrNull { it.value == value } ?: return
				preferences.resolution = resolution
			}
			preferences.fpsKey ->
			{
				val fps = Preferences.FPS.values().firstOrNull { it.value == value } ?: return
				preferences.fps = fps
			}
			preferences.bitrateKey -> preferences.bitrate = value?.toIntOrNull()
			preferences.codecKey ->
			{
				val codec = Preferences.Codec.values().firstOrNull { it.value == value } ?: return
				preferences.codec = codec
			}
			preferences.remoteResolutionKey ->
			{
				val resolution = Preferences.Resolution.values().firstOrNull { it.value == value } ?: return
				preferences.remoteResolution = resolution
			}
			preferences.remoteFpsKey ->
			{
				val fps = Preferences.FPS.values().firstOrNull { it.value == value } ?: return
				preferences.remoteFps = fps
			}
			preferences.remoteBitrateKey -> preferences.remoteBitrate = value?.toIntOrNull()
			preferences.remoteCodecKey ->
			{
				val codec = Preferences.Codec.values().firstOrNull { it.value == value } ?: return
				preferences.remoteCodec = codec
			}
			preferences.onScreenControlsGamepadModeKey -> preferences.onScreenControlsGamepadMode = value ?: "always"
			preferences.rumbleIntensityKey -> value?.toIntOrNull()?.let { preferences.rumbleIntensity = it }
			preferences.analogDeadzoneKey -> value?.toIntOrNull()?.let { preferences.analogDeadzone = it }
			preferences.audioVolumeKey -> value?.toIntOrNull()?.let { preferences.audioVolume = it }
			"stream_video_renderer_backend" -> preferences.videoRendererBackend = value ?: "opengl"
			"stream_frame_gen_mode" -> value?.toIntOrNull()?.let { preferences.frameGenerationMode = it }
			"stream_display_mode" -> preferences.streamDisplayMode = value ?: "fit"
			"stream_video_zoom_percent" -> value?.toIntOrNull()?.let { preferences.videoZoomPercent = it }
			"stream_video_sharpening" -> value?.toIntOrNull()?.let { preferences.videoSharpening = it }
			"stream_video_brightness" -> value?.toIntOrNull()?.let { preferences.videoBrightness = it }
			"stream_video_contrast" -> value?.toIntOrNull()?.let { preferences.videoContrast = it }
			"stream_video_saturation" -> value?.toIntOrNull()?.let { preferences.videoSaturation = it }
			"stream_mic_gain_percent" -> value?.toIntOrNull()?.let { preferences.micGainPercent = it }
			"dualsense_lightbar_color" -> preferences.dualsenseLightbarColor = value ?: "blue"
			"dualsense_trigger_strength" -> value?.toIntOrNull()?.let { preferences.dualsenseTriggerStrength = it }
			"stream_ps_button_mode" -> preferences.psButtonMode = value ?: "console_double_tap"
			"stream_audio_output_device" -> preferences.audioOutputDevice = value ?: "auto"
		}
	}
}

class SettingsFragment: PreferenceFragmentCompat(), TitleFragment
{
	companion object
	{
		private const val PICK_SETTINGS_JSON_REQUEST = 1
		const val ARG_SCREEN_TITLE = "screen_title"
	}

	override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?)
	{
		super.onViewCreated(view, savedInstanceState)
		setDivider(null)
		setDividerHeight(0)
		listView.clipToPadding = false
		val padV = (8 * resources.displayMetrics.density).toInt()
		listView.setPadding(0, padV, 0, padV * 3)
	}

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?)
	{
		val context = context ?: return

		val viewModel = ViewModelProvider(this, viewModelFactory { SettingsViewModel(getDatabase(context), Preferences(context)) })
			.get(SettingsViewModel::class.java)

		val preferences = viewModel.preferences
		preferenceManager.preferenceDataStore = DataStore(preferences)
		setPreferencesFromResource(R.xml.preferences, rootKey)

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_resolution_key))?.let {
			it.entryValues = Preferences.resolutionAll.map { res -> res.value }.toTypedArray()
			it.entries = Preferences.resolutionAll.map { res -> getString(res.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_fps_key))?.let {
			it.entryValues = Preferences.fpsAll.map { fps -> fps.value }.toTypedArray()
			it.entries = Preferences.fpsAll.map { fps -> getString(fps.title) }.toTypedArray()
		}

		val bitratePreference = preferenceScreen.findPreference<EditTextPreference>(getString(R.string.preferences_bitrate_key))
		val bitrateSummaryProvider = Preference.SummaryProvider<EditTextPreference> {
			preferences.bitrate?.toString() ?: getString(R.string.preferences_bitrate_auto, preferences.bitrateAuto)
		}
		bitratePreference?.let {
			it.summaryProvider = bitrateSummaryProvider
			it.setOnBindEditTextListener { editText ->
				editText.hint = getString(R.string.preferences_bitrate_auto, preferences.bitrateAuto)
				editText.inputType = InputType.TYPE_CLASS_NUMBER
				editText.setText(preferences.bitrate?.toString() ?: "")
			}
		}
		viewModel.bitrateAuto.observe(this, Observer {
			bitratePreference?.summaryProvider = bitrateSummaryProvider
		})

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_codec_key))?.let {
			it.entryValues = Preferences.codecAll.map { codec -> codec.value }.toTypedArray()
			it.entries = Preferences.codecAll.map { codec -> getString(codec.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_remote_resolution_key))?.let {
			it.entryValues = Preferences.resolutionAll.map { res -> res.value }.toTypedArray()
			it.entries = Preferences.resolutionAll.map { res -> getString(res.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_remote_fps_key))?.let {
			it.entryValues = Preferences.fpsAll.map { fps -> fps.value }.toTypedArray()
			it.entries = Preferences.fpsAll.map { fps -> getString(fps.title) }.toTypedArray()
		}

		val remoteBitratePreference = preferenceScreen.findPreference<EditTextPreference>(getString(R.string.preferences_remote_bitrate_key))
		val remoteBitrateSummaryProvider = Preference.SummaryProvider<EditTextPreference> {
			preferences.remoteBitrate?.toString() ?: getString(R.string.preferences_bitrate_auto, preferences.remoteBitrateAuto)
		}
		remoteBitratePreference?.let {
			it.summaryProvider = remoteBitrateSummaryProvider
			it.setOnBindEditTextListener { editText ->
				editText.hint = getString(R.string.preferences_bitrate_auto, preferences.remoteBitrateAuto)
				editText.inputType = InputType.TYPE_CLASS_NUMBER
				editText.setText(preferences.remoteBitrate?.toString() ?: "")
			}
		}
		viewModel.remoteBitrateAuto.observe(this, Observer {
			remoteBitratePreference?.summaryProvider = remoteBitrateSummaryProvider
		})

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_remote_codec_key))?.let {
			it.entryValues = Preferences.codecAll.map { codec -> codec.value }.toTypedArray()
			it.entries = Preferences.codecAll.map { codec -> getString(codec.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>("stream_video_renderer_backend")?.let { pref ->
			pref.entryValues = arrayOf("opengl", "vulkan", "surface")
			pref.entries = arrayOf(
				getString(R.string.preferences_video_renderer_opengl),
				getString(R.string.preferences_video_renderer_vulkan),
				getString(R.string.preferences_video_renderer_surface)
			)
			pref.setOnPreferenceChangeListener { _, newValue ->
				val selected = newValue as? String ?: "opengl"
				if(selected == "vulkan")
				{
					val apiOk = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q
					val vkOk = apiOk && runCatching { com.metallic.chiaki.stream.ZeroFgNative.isVulkan13Supported() }.getOrDefault(false)
					val diag = if(apiOk)
						runCatching { com.metallic.chiaki.stream.ZeroFgNative.getVulkanDiagnostics() }.getOrNull() ?: "Vulkan 1.3"
					else
						"Android 10+ requerido"

					if(vkOk)
					{
						com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
							.setTitle(R.string.renderer_dialog_title)
							.setMessage(getString(R.string.renderer_dialog_vulkan_ok, diag))
							.setPositiveButton(android.R.string.ok, null)
							.show()
						true
					}
					else
					{
						com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
							.setTitle(R.string.renderer_dialog_title)
							.setMessage(getString(R.string.renderer_dialog_vulkan_fail, diag))
							.setPositiveButton(android.R.string.ok, null)
							.show()
						false
					}
				}
				else
				{
					val label = if(selected == "surface")
						getString(R.string.preferences_video_renderer_surface)
					else
						getString(R.string.preferences_video_renderer_opengl)
					com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
						.setTitle(R.string.renderer_dialog_title)
						.setMessage(getString(R.string.renderer_dialog_selected_ok, label))
						.setPositiveButton(android.R.string.ok, null)
						.show()
					true
				}
			}
		}

		preferenceScreen.findPreference<ListPreference>("stream_frame_gen_mode")?.let {
			it.entryValues = arrayOf("0", "2", "3")
			it.entries = arrayOf(getString(R.string.stream_fg_off), "2x (ZeroFG)", "3x (ZeroFG)")
		}

		preferenceScreen.findPreference<ListPreference>("stream_display_mode")?.let {
			it.entryValues = arrayOf("fit", "zoom", "stretch", "top")
			it.entries = arrayOf(
				getString(R.string.preferences_display_mode_fit),
				getString(R.string.preferences_display_mode_zoom),
				getString(R.string.preferences_display_mode_stretch),
				getString(R.string.preferences_display_mode_top)
			)
		}

		preferenceScreen.findPreference<ListPreference>("stream_video_zoom_percent")?.let {
			val values = arrayOf("85", "90", "95", "100", "105", "110", "115", "120", "130")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>("stream_video_sharpening")?.let {
			it.entryValues = arrayOf("0", "1", "2", "3")
			it.entries = arrayOf(
				getString(R.string.stream_sharpening_off),
				getString(R.string.stream_sharpening_low),
				getString(R.string.stream_sharpening_medium),
				getString(R.string.stream_sharpening_high)
			)
		}

		preferenceScreen.findPreference<ListPreference>("stream_video_brightness")?.let {
			val values = arrayOf("-30", "-20", "-10", "0", "10", "20", "30")
			it.entryValues = values
			it.entries = values.map { v -> if(v.toInt() > 0) "+$v" else v }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>("stream_video_contrast")?.let {
			val values = arrayOf("75", "90", "100", "110", "125", "140")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>("stream_video_saturation")?.let {
			val values = arrayOf("50", "75", "100", "120", "140", "160")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_on_screen_controls_gamepad_mode_key))?.let {
			it.entries = arrayOf(
				getString(R.string.preferences_on_screen_controls_gamepad_always),
				getString(R.string.preferences_on_screen_controls_gamepad_hide),
				getString(R.string.preferences_on_screen_controls_gamepad_dim)
			)
			it.entryValues = arrayOf("always", "hide", "dim")
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_rumble_intensity_key))?.let {
			val values = arrayOf("50", "75", "100", "125", "150")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_analog_deadzone_key))?.let {
			val values = arrayOf("0", "5", "10", "15", "20", "25")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_audio_volume_key))?.let {
			val values = arrayOf("0", "25", "50", "75", "100", "125", "150")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>("stream_mic_gain_percent")?.let {
			val values = arrayOf("50", "75", "100", "125", "150", "200")
			it.entryValues = values
			it.entries = values.map { v -> "$v%" }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>("dualsense_lightbar_color")?.let {
			it.entryValues = arrayOf("blue", "white", "red", "green", "purple", "off")
			it.entries = arrayOf(
				getString(R.string.preferences_dualsense_led_blue),
				getString(R.string.preferences_dualsense_led_white),
				getString(R.string.preferences_dualsense_led_red),
				getString(R.string.preferences_dualsense_led_green),
				getString(R.string.preferences_dualsense_led_purple),
				getString(R.string.preferences_dualsense_led_off)
			)
		}

		preferenceScreen.findPreference<ListPreference>("dualsense_trigger_strength")?.let {
			it.entryValues = arrayOf("0", "1", "2", "3")
			it.entries = arrayOf(
				getString(R.string.preferences_dualsense_triggers_off),
				getString(R.string.preferences_dualsense_triggers_low),
				getString(R.string.preferences_dualsense_triggers_medium),
				getString(R.string.preferences_dualsense_triggers_high)
			)
		}

		preferenceScreen.findPreference<ListPreference>("stream_ps_button_mode")?.let {
			it.entryValues = arrayOf("console_double_tap", "menu")
			it.entries = arrayOf(
				getString(R.string.stream_ps_button_mode_console),
				getString(R.string.stream_ps_button_mode_menu)
			)
		}

		preferenceScreen.findPreference<ListPreference>("stream_audio_output_device")?.let {
			it.entryValues = arrayOf("auto", "speaker", "headset")
			it.entries = arrayOf(
				getString(R.string.stream_audio_output_auto),
				getString(R.string.stream_audio_output_speaker),
				getString(R.string.stream_audio_output_headset)
			)
		}

		val registeredHostsPreference = preferenceScreen.findPreference<Preference>("registered_hosts")
		viewModel.registeredHostsCount.observe(this, Observer {
			registeredHostsPreference?.summary = getString(R.string.preferences_registered_hosts_summary, it)
		})

		preferenceScreen.findPreference<Preference>(getString(R.string.preferences_export_settings_key))?.setOnPreferenceClickListener { exportSettings(); true }
		preferenceScreen.findPreference<Preference>(getString(R.string.preferences_import_settings_key))?.setOnPreferenceClickListener { importSettings(); true }
		preferenceScreen.findPreference<Preference>("tailscale_tunnel")?.setOnPreferenceClickListener {
			startActivity(Intent(requireContext(), com.metallic.chiaki.tunnel.TailscaleActivity::class.java))
			true
		}
		preferenceScreen.findPreference<Preference>("touch_controls")?.setOnPreferenceClickListener {
			startActivity(Intent(requireContext(), TouchControlsEditorActivity::class.java))
			true
		}
		preferenceScreen.findPreference<Preference>("physical_controller_mapping")?.setOnPreferenceClickListener {
			startActivity(Intent(requireContext(), PhysicalControllerMappingActivity::class.java))
			true
		}
		preferenceScreen.findPreference<Preference>("controller_tester")?.setOnPreferenceClickListener {
			startActivity(Intent(requireContext(), ControllerTesterActivity::class.java))
			true
		}
		preferenceScreen.findPreference<Preference>("diagnostics_report")?.setOnPreferenceClickListener {
			com.metallic.chiaki.common.DiagnosticsReport.shareReport(requireContext())
			true
		}
		preferenceScreen.findPreference<Preference>("connection_test")?.setOnPreferenceClickListener {
			showConnectionTestDialog()
			true
		}
	}

	private fun showConnectionTestDialog()
	{
		val ctx = requireContext()
		val input = android.widget.EditText(ctx).apply {
			hint = getString(R.string.connection_test_hint)
			setSingleLine(true)
			val peerIp = com.metallic.chiaki.tunnel.TailscaleState.state.value.peers.firstOrNull { it.online }?.ip
			if(!peerIp.isNullOrBlank()) setText(peerIp)
		}
		val pad = (16 * resources.displayMetrics.density).toInt()
		val container = android.widget.FrameLayout(ctx).apply {
			setPadding(pad, pad / 2, pad, 0)
			addView(input)
		}
		com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
			.setTitle(R.string.preferences_connection_test_title)
			.setView(container)
			.setPositiveButton(R.string.connection_test_run) { _, _ ->
				val host = input.text?.toString()?.trim() ?: ""
				if(host.isNotEmpty())
					runConnectionTest(host)
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun runConnectionTest(host: String)
	{
		val ctx = requireContext()
		val progress = com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
			.setTitle(R.string.preferences_connection_test_title)
			.setMessage("${getString(R.string.connection_test_running)}\n$host")
			.setCancelable(false)
			.show()
		lifecycleScope.launchWhenStarted {
			val res = com.metallic.chiaki.common.ConnectionTester.runTest(host)
			progress.dismiss()
			val msg = if(res.reachable)
			{
				String.format(
					"Host: %s\nPorta 9295 (Remote Play): %s\nPing: %.1f ms (min %.1f / max %.1f)\nJitter: %.1f ms\nPerda: %d%% (%d/%d)",
					res.host,
					if(res.remotePlayPortOpen) "ABERTA ✓" else "Fechada / Standby",
					res.avgMs, res.minMs, res.maxMs, res.jitterMs,
					res.lossPercent, res.received, res.samples
				)
			}
			else
			{
				"Host: ${res.host}\nInacessível (100% perda).\nVerifique se o PS4/PS5 está ligado e se o Wi-Fi ou Tailscale está conectado."
			}
			com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.preferences_connection_test_title)
				.setMessage(msg)
				.setPositiveButton(android.R.string.ok, null)
				.show()
		}
	}

	override fun getTitle(resources: Resources): String =
		arguments?.getString(ARG_SCREEN_TITLE) ?: resources.getString(R.string.title_settings)

	private fun exportSettings()
	{
		val activity = activity ?: return
		exportAndShareAllSettings(activity, lifecycleScope)
	}

	private fun importSettings()
	{
		val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
			addCategory(Intent.CATEGORY_OPENABLE)
			type = "application/json"
		}
		startActivityForResult(intent, PICK_SETTINGS_JSON_REQUEST)
	}

	override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?)
	{
		if(requestCode == PICK_SETTINGS_JSON_REQUEST && resultCode == Activity.RESULT_OK)
		{
			val activity = activity ?: return
			data?.data?.also {
				importSettingsFromUri(activity, it, lifecycleScope)
			}
		}
	}
}

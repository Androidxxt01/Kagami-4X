// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import com.metallic.chiaki.R
import com.metallic.chiaki.lib.Codec
import com.metallic.chiaki.lib.ConnectVideoProfile
import com.metallic.chiaki.lib.VideoFPSPreset
import com.metallic.chiaki.lib.VideoResolutionPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

class Preferences(context: Context)
{
	enum class Resolution(val value: String, @StringRes val title: Int, val preset: VideoResolutionPreset)
	{
		RES_360P("360p", R.string.preferences_resolution_title_360p, VideoResolutionPreset.RES_360P),
		RES_540P("540p", R.string.preferences_resolution_title_540p, VideoResolutionPreset.RES_540P),
		RES_720P("720p", R.string.preferences_resolution_title_720p, VideoResolutionPreset.RES_720P),
		RES_1080P("1080p", R.string.preferences_resolution_title_1080p, VideoResolutionPreset.RES_1080P),
	}

	enum class FPS(val value: String, @StringRes val title: Int, val preset: VideoFPSPreset)
	{
		FPS_30("30", R.string.preferences_fps_title_30, VideoFPSPreset.FPS_30),
		FPS_60("60", R.string.preferences_fps_title_60, VideoFPSPreset.FPS_60)
	}

	enum class Codec(val value: String, @StringRes val title: Int, val codec: com.metallic.chiaki.lib.Codec)
	{
		CODEC_H264("h264", R.string.preferences_codec_title_h264, com.metallic.chiaki.lib.Codec.CODEC_H264),
		CODEC_H265("h265", R.string.preferences_codec_title_h265, com.metallic.chiaki.lib.Codec.CODEC_H265),
		CODEC_H265_HDR("h265_hdr", R.string.preferences_codec_title_h265_hdr, com.metallic.chiaki.lib.Codec.CODEC_H265_HDR)
	}

	companion object
	{
		val resolutionDefault = Resolution.RES_720P
		val resolutionAll = Resolution.values()
		val fpsDefault = FPS.FPS_60
		val fpsAll = FPS.values()
		val codecDefault = Codec.CODEC_H265
		val codecAll = Codec.values()
		val remoteResolutionDefault = Resolution.RES_720P
		val remoteFpsDefault = FPS.FPS_30
		val remoteCodecDefault = Codec.CODEC_H265

		fun isLocalHostAddress(host: String): Boolean
		{
			val h = host.trim().lowercase()
			if(h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local"))
				return true
			if(h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("169.254."))
				return true
			if(h.startsWith("172."))
			{
				val secondOctet = h.removePrefix("172.").substringBefore('.').toIntOrNull()
				if(secondOctet != null && secondOctet in 16..31)
					return true
			}
			if(h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd"))
				return true
			return false
		}
	}

	private val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
	private val sharedPreferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		when(key)
		{
			resolutionKey, fpsKey -> _bitrateAutoFlow.value = bitrateAuto
			remoteResolutionKey, remoteFpsKey -> _remoteBitrateAutoFlow.value = remoteBitrateAuto
		}
	}.also { sharedPreferences.registerOnSharedPreferenceChangeListener(it) }

	private val resources = context.resources

	val discoveryEnabledKey get() = resources.getString(R.string.preferences_discovery_enabled_key)
	var discoveryEnabled
		get() = sharedPreferences.getBoolean(discoveryEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(discoveryEnabledKey, value).apply() }

	val onScreenControlsEnabledKey get() = resources.getString(R.string.preferences_on_screen_controls_enabled_key)
	var onScreenControlsEnabled
		get() = sharedPreferences.getBoolean(onScreenControlsEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(onScreenControlsEnabledKey, value).apply() }

	val onScreenControlsGamepadModeKey get() = resources.getString(R.string.preferences_on_screen_controls_gamepad_mode_key)
	var onScreenControlsGamepadMode: String
		get() = sharedPreferences.getString(onScreenControlsGamepadModeKey, "always") ?: "always"
		set(value) { sharedPreferences.edit().putString(onScreenControlsGamepadModeKey, value).apply() }

	val touchpadOnlyEnabledKey get() = resources.getString(R.string.preferences_touchpad_only_enabled_key)
	var touchpadOnlyEnabled
		get() = sharedPreferences.getBoolean(touchpadOnlyEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(touchpadOnlyEnabledKey, value).apply() }

	val rumbleEnabledKey get() = resources.getString(R.string.preferences_rumble_enabled_key)
	var rumbleEnabled
		get() = sharedPreferences.getBoolean(rumbleEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(rumbleEnabledKey, value).apply() }

	val rumbleIntensityKey get() = resources.getString(R.string.preferences_rumble_intensity_key)
	var rumbleIntensity: Int
		get() = sharedPreferences.getInt(rumbleIntensityKey, 100).coerceIn(25, 150)
		set(value) { sharedPreferences.edit().putInt(rumbleIntensityKey, value.coerceIn(25, 150)).apply() }

	val analogDeadzoneKey get() = resources.getString(R.string.preferences_analog_deadzone_key)
	var analogDeadzone: Int
		get() = sharedPreferences.getInt(analogDeadzoneKey, 0).coerceIn(0, 30)
		set(value) { sharedPreferences.edit().putInt(analogDeadzoneKey, value.coerceIn(0, 30)).apply() }

	val motionEnabledKey get() = resources.getString(R.string.preferences_motion_enabled_key)
	var motionEnabled
		get() = sharedPreferences.getBoolean(motionEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(motionEnabledKey, value).apply() }

	val buttonHapticEnabledKey get() = resources.getString(R.string.preferences_button_haptic_enabled_key)
	var buttonHapticEnabled
		get() = sharedPreferences.getBoolean(buttonHapticEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(buttonHapticEnabledKey, value).apply() }

	val logVerboseKey get() = resources.getString(R.string.preferences_log_verbose_key)
	var logVerbose
		get() = sharedPreferences.getBoolean(logVerboseKey, false)
		set(value) { sharedPreferences.edit().putBoolean(logVerboseKey, value).apply() }

	val swapCrossMoonKey get() = resources.getString(R.string.preferences_swap_cross_moon_key)
	var swapCrossMoon
		get() = sharedPreferences.getBoolean(swapCrossMoonKey, false)
		set(value) { sharedPreferences.edit().putBoolean(swapCrossMoonKey, value).apply() }

	val lowLatencyEnabledKey get() = resources.getString(R.string.preferences_low_latency_enabled_key)
	var lowLatencyEnabled
		get() = sharedPreferences.getBoolean(lowLatencyEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(lowLatencyEnabledKey, value).apply() }

	val statsOverlayEnabledKey get() = resources.getString(R.string.preferences_stats_overlay_enabled_key)
	var statsOverlayEnabled
		get() = sharedPreferences.getBoolean(statsOverlayEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(statsOverlayEnabledKey, value).apply() }

	val audioVolumeKey get() = resources.getString(R.string.preferences_audio_volume_key)
	var audioVolume: Int
		get() = sharedPreferences.getInt(audioVolumeKey, 100).coerceIn(0, 150)
		set(value) { sharedPreferences.edit().putInt(audioVolumeKey, value.coerceIn(0, 150)).apply() }

	val resolutionKey get() = resources.getString(R.string.preferences_resolution_key)
	var resolution
		get() = sharedPreferences.getString(resolutionKey, resolutionDefault.value)?.let { value ->
			Resolution.values().firstOrNull { it.value == value }
		} ?: resolutionDefault
		set(value) { sharedPreferences.edit().putString(resolutionKey, value.value).apply() }

	val fpsKey get() = resources.getString(R.string.preferences_fps_key)
	var fps
		get() = sharedPreferences.getString(fpsKey, fpsDefault.value)?.let { value ->
			FPS.values().firstOrNull { it.value == value }
		}  ?: fpsDefault
		set(value) { sharedPreferences.edit().putString(fpsKey, value.value).apply() }

	fun validateBitrate(bitrate: Int) = max(2000, min(250000, bitrate))
	val bitrateKey get() = resources.getString(R.string.preferences_bitrate_key)
	var bitrate
		get() = sharedPreferences.getInt(bitrateKey, 0).let { if(it == 0) null else validateBitrate(it) }
		set(value) { sharedPreferences.edit().putInt(bitrateKey, if(value != null) validateBitrate(value) else 0).apply() }
	val bitrateAuto get() = videoProfileDefaultBitrate.bitrate
	private val _bitrateAutoFlow by lazy { MutableStateFlow(bitrateAuto) }
	val bitrateAutoFlow: StateFlow<Int> get() = _bitrateAutoFlow.asStateFlow()

	val codecKey get() = resources.getString(R.string.preferences_codec_key)
	var codec
		get() = sharedPreferences.getString(codecKey, codecDefault.value)?.let { value ->
			Codec.values().firstOrNull { it.value == value }
		}  ?: codecDefault
		set(value) { sharedPreferences.edit().putString(codecKey, value.value).apply() }

	private val videoProfileDefaultBitrate get() = ConnectVideoProfile.preset(resolution.preset, fps.preset, codec.codec)
	val videoProfile get() = videoProfileDefaultBitrate.let {
		val bitrate = bitrate
		if(bitrate == null)
			it
		else
			it.copy(bitrate = bitrate)
	}

	val remoteResolutionKey get() = resources.getString(R.string.preferences_remote_resolution_key)
	var remoteResolution
		get() = sharedPreferences.getString(remoteResolutionKey, remoteResolutionDefault.value)?.let { value ->
			Resolution.values().firstOrNull { it.value == value }
		} ?: remoteResolutionDefault
		set(value) { sharedPreferences.edit().putString(remoteResolutionKey, value.value).apply() }

	val remoteFpsKey get() = resources.getString(R.string.preferences_remote_fps_key)
	var remoteFps
		get() = sharedPreferences.getString(remoteFpsKey, remoteFpsDefault.value)?.let { value ->
			FPS.values().firstOrNull { it.value == value }
		} ?: remoteFpsDefault
		set(value) { sharedPreferences.edit().putString(remoteFpsKey, value.value).apply() }

	val remoteBitrateKey get() = resources.getString(R.string.preferences_remote_bitrate_key)
	var remoteBitrate
		get() = sharedPreferences.getInt(remoteBitrateKey, 0).let { if(it == 0) null else validateBitrate(it) }
		set(value) { sharedPreferences.edit().putInt(remoteBitrateKey, if(value != null) validateBitrate(value) else 0).apply() }
	val remoteBitrateAuto get() = remoteVideoProfileDefaultBitrate.bitrate
	private val _remoteBitrateAutoFlow by lazy { MutableStateFlow(remoteBitrateAuto) }
	val remoteBitrateAutoFlow: StateFlow<Int> get() = _remoteBitrateAutoFlow.asStateFlow()

	val remoteCodecKey get() = resources.getString(R.string.preferences_remote_codec_key)
	var remoteCodec
		get() = sharedPreferences.getString(remoteCodecKey, remoteCodecDefault.value)?.let { value ->
			Codec.values().firstOrNull { it.value == value }
		} ?: remoteCodecDefault
		set(value) { sharedPreferences.edit().putString(remoteCodecKey, value.value).apply() }

	private val remoteVideoProfileDefaultBitrate get() = ConnectVideoProfile.preset(remoteResolution.preset, remoteFps.preset, remoteCodec.codec)
	val remoteVideoProfile get() = remoteVideoProfileDefaultBitrate.let {
		val bitrate = remoteBitrate
		if(bitrate == null)
			it
		else
			it.copy(bitrate = bitrate)
	}

	var videoSharpening: Int
		get() = sharedPreferences.getInt("stream_video_sharpening", 0).coerceIn(0, 3)
		set(value) { sharedPreferences.edit().putInt("stream_video_sharpening", value.coerceIn(0, 3)).apply() }

	var streamDisplayMode: String
		get() = sharedPreferences.getString("stream_display_mode", "fit") ?: "fit"
		set(value) { sharedPreferences.edit().putString("stream_display_mode", value).apply() }

	var frameGenerationMode: Int
		get() = when(val v = sharedPreferences.getInt("stream_frame_gen_mode", 0))
		{
			2, 3 -> v
			else -> 0
		}
		set(value)
		{
			val sanitized = if(value == 2 || value == 3) value else 0
			sharedPreferences.edit().putInt("stream_frame_gen_mode", sanitized).apply()
		}

	var videoRendererBackend: String
		get() = sharedPreferences.getString("stream_video_renderer_backend", "opengl") ?: "opengl"
		set(value) { sharedPreferences.edit().putString("stream_video_renderer_backend", value).apply() }

	var videoZoomPercent: Int
		get() = sharedPreferences.getInt("stream_video_zoom_percent", 100).coerceIn(80, 130)
		set(value) { sharedPreferences.edit().putInt("stream_video_zoom_percent", value.coerceIn(80, 130)).apply() }

	var videoBrightness: Int
		get() = sharedPreferences.getInt("stream_video_brightness", 0).coerceIn(-50, 50)
		set(value) { sharedPreferences.edit().putInt("stream_video_brightness", value.coerceIn(-50, 50)).apply() }

	var videoContrast: Int
		get() = sharedPreferences.getInt("stream_video_contrast", 100).coerceIn(50, 150)
		set(value) { sharedPreferences.edit().putInt("stream_video_contrast", value.coerceIn(50, 150)).apply() }

	var videoSaturation: Int
		get() = sharedPreferences.getInt("stream_video_saturation", 100).coerceIn(0, 200)
		set(value) { sharedPreferences.edit().putInt("stream_video_saturation", value.coerceIn(0, 200)).apply() }

	var gamepadOnlyMode: Boolean
		get() = sharedPreferences.getBoolean("stream_gamepad_only_mode", false)
		set(value) { sharedPreferences.edit().putBoolean("stream_gamepad_only_mode", value).apply() }

	var gamepadCombosEnabled: Boolean
		get() = sharedPreferences.getBoolean("stream_gamepad_combos_enabled", true)
		set(value) { sharedPreferences.edit().putBoolean("stream_gamepad_combos_enabled", value).apply() }

	var askSleepOnDisconnect: Boolean
		get() = sharedPreferences.getBoolean("stream_ask_sleep_on_disconnect", true)
		set(value) { sharedPreferences.edit().putBoolean("stream_ask_sleep_on_disconnect", value).apply() }

	var micGainPercent: Int
		get() = sharedPreferences.getInt("stream_mic_gain_percent", 100).coerceIn(50, 200)
		set(value) { sharedPreferences.edit().putInt("stream_mic_gain_percent", value.coerceIn(50, 200)).apply() }

	var micPushToTalk: Boolean
		get() = sharedPreferences.getBoolean("stream_mic_push_to_talk", false)
		set(value) { sharedPreferences.edit().putBoolean("stream_mic_push_to_talk", value).apply() }

	var dualsenseLightbarColor: String
		get() = sharedPreferences.getString("dualsense_lightbar_color", "blue") ?: "blue"
		set(value) { sharedPreferences.edit().putString("dualsense_lightbar_color", value).apply() }

	var dualsenseTriggerStrength: Int
		get() = sharedPreferences.getInt("dualsense_trigger_strength", 0).coerceIn(0, 3)
		set(value) { sharedPreferences.edit().putInt("dualsense_trigger_strength", value.coerceIn(0, 3)).apply() }

	var tailscaleAutoConnect: Boolean
		get() = sharedPreferences.getBoolean("tailscale_auto_connect", false)
		set(value) { sharedPreferences.edit().putBoolean("tailscale_auto_connect", value).apply() }

	var qualcommFrameGenEnabled: Boolean
		get() = sharedPreferences.getBoolean("stream_qcom_fg_enabled", false)
		set(value) { sharedPreferences.edit().putBoolean("stream_qcom_fg_enabled", value).apply() }

	var ambientGlowEnabled: Boolean
		get() = sharedPreferences.getBoolean("stream_ambient_glow_enabled", false)
		set(value) { sharedPreferences.edit().putBoolean("stream_ambient_glow_enabled", value).apply() }

	var advancedStatsHud: Boolean
		get() = sharedPreferences.getBoolean("stream_advanced_stats_hud", false)
		set(value) { sharedPreferences.edit().putBoolean("stream_advanced_stats_hud", value).apply() }

	var matchDisplayRefreshRate: Boolean
		get() = sharedPreferences.getBoolean("stream_match_display_refresh_rate", true)
		set(value) { sharedPreferences.edit().putBoolean("stream_match_display_refresh_rate", value).apply() }

	var keepAliveInBackground: Boolean
		get() = sharedPreferences.getBoolean("stream_keep_alive_background", true)
		set(value) { sharedPreferences.edit().putBoolean("stream_keep_alive_background", value).apply() }

	var psButtonMode: String
		get() = sharedPreferences.getString("stream_ps_button_mode", "console_double_tap") ?: "console_double_tap"
		set(value) { sharedPreferences.edit().putString("stream_ps_button_mode", value).apply() }

	var ps5Audio3dEnabled: Boolean
		get() = sharedPreferences.getBoolean("stream_ps5_audio_3d", false)
		set(value) { sharedPreferences.edit().putBoolean("stream_ps5_audio_3d", value).apply() }

	var audioOutputDevice: String
		get() = sharedPreferences.getString("stream_audio_output_device", "auto") ?: "auto"
		set(value) { sharedPreferences.edit().putString("stream_audio_output_device", value).apply() }

	var dualsenseBtFeedbackEnabled: Boolean
		get() = sharedPreferences.getBoolean("dualsense_bt_feedback_enabled", true)
		set(value) { sharedPreferences.edit().putBoolean("dualsense_bt_feedback_enabled", value).apply() }

	var dualsenseDynamicLightbar: Boolean
		get() = sharedPreferences.getBoolean("dualsense_dynamic_lightbar", true)
		set(value) { sharedPreferences.edit().putBoolean("dualsense_dynamic_lightbar", value).apply() }
}

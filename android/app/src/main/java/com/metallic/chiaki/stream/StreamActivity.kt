// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import androidx.appcompat.app.AlertDialog
import android.graphics.Matrix
import android.os.*
import android.util.Rational
import android.view.*
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.databinding.ActivityStreamBinding
import com.metallic.chiaki.lib.Codec
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.ConnectVideoProfile
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.lib.VideoStats
import com.metallic.chiaki.session.*
import com.metallic.chiaki.touchcontrols.DefaultTouchControlsFragment
import com.metallic.chiaki.touchcontrols.TouchControlsFragment
import com.metallic.chiaki.touchcontrols.TouchpadOnlyFragment
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

private sealed class DialogContents
private object StreamQuitDialog: DialogContents()
private object CreateErrorDialog: DialogContents()
private object PinRequestDialog: DialogContents()

class StreamActivity : AppCompatActivity()
{
	companion object
	{
		const val EXTRA_CONNECT_INFO = "connect_info"
		private const val HIDE_UI_TIMEOUT_MS = 2000L
		private const val STATS_POLL_INTERVAL_MS = 1000L
	}

	private enum class SidebarTab { VIDEO, CONTROLS, AUDIO }

	private lateinit var viewModel: StreamViewModel
	private lateinit var binding: ActivityStreamBinding
	private lateinit var insetsController: WindowInsetsControllerCompat

	private val uiVisibilityHandler = Handler(Looper.getMainLooper())
	private var specialControlsVisibilityOverride: Boolean? = null
	private var rumbleController: RumbleController? = null
	private var micStreamer: MicrophoneStreamer? = null
	private var glVideoRenderer: GlVideoSurfaceRenderer? = null
	private var zeroFgRenderer: ZeroFgSurfaceRenderer? = null
	private var isHdrStream = false
	private var vulkan13Supported = false
	private var activeSidebarTab: SidebarTab? = null
	private var updatingFrameGenUi = false
	private var activityResumed = false
	private var lastStats: VideoStats? = null
	private var lastStatsTimeMs: Long = 0L

	private val micPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
		if(granted)
		{
			startMicrophone()
		}
		else
		{
			Toast.makeText(this, R.string.stream_mic_permission_denied, Toast.LENGTH_SHORT).show()
		}
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)

		val connectInfo = IntentCompat.getParcelableExtra(intent, EXTRA_CONNECT_INFO, ConnectInfo::class.java)
		if(connectInfo == null)
		{
			finish()
			return
		}

		viewModel = ViewModelProvider(this, viewModelFactory {
			StreamViewModel(application, connectInfo)
		})[StreamViewModel::class.java]

		viewModel.input.observe(this)

		binding = ActivityStreamBinding.inflate(layoutInflater)
		setContentView(binding.root)

		WindowCompat.setDecorFitsSystemWindows(window, false)
		insetsController = WindowCompat.getInsetsController(window, window.decorView)
		insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

		val baseStatsMarginStart = (16 * resources.displayMetrics.density).toInt()
		val baseStatsMarginTop = (12 * resources.displayMetrics.density).toInt()
		ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { _, insets ->
			val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
			val params = binding.statsOverlayTextView.layoutParams as? FrameLayout.LayoutParams
			if(params != null)
			{
				params.marginStart = baseStatsMarginStart + cutout.left
				params.topMargin = baseStatsMarginTop + cutout.top
				binding.statsOverlayTextView.layoutParams = params
			}
			insets
		}

		viewModel.onScreenControlsEnabled.observe(this, Observer {
			if(binding.onScreenControlsSwitch.isChecked != it)
				binding.onScreenControlsSwitch.isChecked = it
			if(binding.onScreenControlsSwitch.isChecked)
				binding.touchpadOnlySwitch.isChecked = false
		})
		binding.onScreenControlsSwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.setOnScreenControlsEnabled(isChecked)
			applySpecialControlsVisibilityMode()
		}

		viewModel.touchpadOnlyEnabled.observe(this, Observer {
			if(binding.touchpadOnlySwitch.isChecked != it)
				binding.touchpadOnlySwitch.isChecked = it
			if(binding.touchpadOnlySwitch.isChecked)
				binding.onScreenControlsSwitch.isChecked = false
		})
		binding.touchpadOnlySwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.setTouchpadOnlyEnabled(isChecked)
			applySpecialControlsVisibilityMode()
		}
		viewModel.input.inputDevicesChangedCallback = {
			applySpecialControlsVisibilityMode()
		}
		viewModel.input.toggleOnScreenControlsCallback = {
			val enabled = !(viewModel.onScreenControlsEnabled.value ?: false)
			specialControlsVisibilityOverride = if(enabled) true else null
			viewModel.setTouchpadOnlyEnabled(false)
			viewModel.setOnScreenControlsEnabled(enabled)
			applySpecialControlsVisibilityMode()
		}
		viewModel.input.toggleOnScreenTouchpadCallback = {
			val enabled = !(viewModel.touchpadOnlyEnabled.value ?: false)
			specialControlsVisibilityOverride = if(enabled) true else null
			viewModel.setTouchpadOnlyEnabled(enabled)
			viewModel.setOnScreenControlsEnabled(!enabled)
			applySpecialControlsVisibilityMode()
		}
		binding.controlLayoutButton.setOnClickListener {
			hideOverlay()
			(supportFragmentManager.findFragmentById(R.id.controlsFragment) as? DefaultTouchControlsFragment)
				?.openControlLayoutEditor()
		}

		val activeTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
		val idleTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stream_text))

		viewModel.audioMuted.observe(this, Observer { muted ->
			binding.audioMuteButton.setIconResource(if(muted) R.drawable.ic_volume_off else R.drawable.ic_volume)
			binding.audioMuteButton.iconTint = if(muted) activeTint else idleTint
		})
		binding.audioMuteButton.setOnClickListener {
			viewModel.toggleAudioMuted()
		}

		viewModel.statsOverlayEnabled.observe(this, Observer { enabled ->
			binding.statsOverlayTextView.isVisible = enabled
			binding.statsToggleButton.iconTint = if(enabled) activeTint else idleTint
			updateStatsPolling()
		})
		binding.statsToggleButton.setOnClickListener {
			viewModel.toggleStatsOverlayEnabled()
		}

		viewModel.input.toggleSidebarCallback = {
			if(binding.overlay.isVisible)
				hideOverlay()
			else
				showOverlay()
		}

		micStreamer = MicrophoneStreamer { viewModel.session.activeSession }.also {
			it.gain = viewModel.preferences.micGainPercent / 100.0f
		}
		setupAudioSubPanelUi()

		binding.psButton.setOnClickListener {
			hideOverlay()
			triggerVirtualPsButton(longPress = false)
		}
		binding.psButton.setOnLongClickListener {
			hideOverlay()
			triggerVirtualPsButton(longPress = true)
			true
		}

		binding.sendTextButton.setOnClickListener {
			hideOverlay()
			showSendTextDialog()
		}

		binding.gamepadOnlySwitch.isChecked = viewModel.preferences.gamepadOnlyMode
		binding.gamepadOnlySwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.preferences.gamepadOnlyMode = isChecked
			applyGamepadOnlyMode(isChecked)
		}

		binding.pipButton.isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
			packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
		binding.pipButton.setOnClickListener {
			hideOverlay()
			enterPipMode()
		}

		binding.disconnectButton.setOnClickListener {
			if(viewModel.preferences.askSleepOnDisconnect)
				showDisconnectDialog()
			else
				finish()
		}

		binding.closeSidebarButton.setOnClickListener {
			hideOverlay()
		}

		binding.overlay.setOnClickListener {
			hideOverlay()
		}

		binding.tabVideoButton.setOnClickListener {
			selectSidebarTab(if(activeSidebarTab == SidebarTab.VIDEO) null else SidebarTab.VIDEO)
		}
		binding.tabControlsButton.setOnClickListener {
			selectSidebarTab(if(activeSidebarTab == SidebarTab.CONTROLS) null else SidebarTab.CONTROLS)
		}
		binding.tabAudioButton.setOnClickListener {
			selectSidebarTab(if(activeSidebarTab == SidebarTab.AUDIO) null else SidebarTab.AUDIO)
		}

		binding.overlayMenuButton.setOnClickListener {
			if(binding.overlay.isVisible)
				hideOverlay()
			else
				showOverlay()
		}

		isHdrStream = connectInfo.videoProfile.codec == Codec.CODEC_H265_HDR
		vulkan13Supported = !isHdrStream &&
			Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
			runCatching { ZeroFgNative.isVulkan13Supported() }.getOrDefault(false)

		val initialFgMode = if(vulkan13Supported) viewModel.preferences.frameGenerationMode else 0
		setupVideoSubPanelUi(initialFgMode)
		applyGamepadOnlyMode(viewModel.preferences.gamepadOnlyMode)

		val savedDisplayBtn = when(viewModel.preferences.streamDisplayMode)
		{
			"zoom" -> R.id.display_mode_zoom_button
			"stretch" -> R.id.display_mode_stretch_button
			"top" -> R.id.display_mode_top_button
			else -> R.id.display_mode_normal_button
		}
		binding.displayModeToggle.check(savedDisplayBtn)
		binding.displayModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if(!isChecked) return@addOnButtonCheckedListener
			viewModel.preferences.streamDisplayMode = when(checkedId)
			{
				R.id.display_mode_zoom_button -> "zoom"
				R.id.display_mode_stretch_button -> "stretch"
				R.id.display_mode_top_button -> "top"
				else -> "fit"
			}
			adjustStreamViewAspect()
		}

		binding.ambientGlowView.videoArea = binding.aspectRatioLayout
		binding.ambientGlowView.glowEnabled = viewModel.preferences.ambientGlowEnabled
		binding.ambientGlowSwitch.isChecked = viewModel.preferences.ambientGlowEnabled
		binding.ambientGlowSwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.preferences.ambientGlowEnabled = isChecked
			binding.ambientGlowView.glowEnabled = isChecked
		}

		binding.qcomFgSwitch.isChecked = viewModel.preferences.qualcommFrameGenEnabled
		binding.qcomFgSwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.preferences.qualcommFrameGenEnabled = isChecked
			glVideoRenderer?.qcomFrameGenEnabled = isChecked
			applyDisplayRefreshRate()
		}

		binding.ps5Audio3dSwitch.isVisible = connectInfo.ps5
		binding.ps5Audio3dSwitch.isChecked = viewModel.preferences.ps5Audio3dEnabled
		binding.ps5Audio3dSwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.preferences.ps5Audio3dEnabled = isChecked
			viewModel.session.activeSession?.reconnectAudio()
		}

		updateConnectedPadsLabel()
		applyDisplayRefreshRate()

		viewModel.session.state.observe(this, Observer { this.stateChanged(it) })
		adjustStreamViewAspect()

		if(viewModel.preferences.rumbleEnabled)
		{
			val controller = RumbleController(
				this,
				viewModel.preferences.rumbleIntensity / 100.0f,
				viewModel.input.usbDriver,
				viewModel.input.btFeedback
			)
			rumbleController = controller
			viewModel.session.rumbleState.observe(this, Observer {
				controller.rumble(it.left, it.right)
			})
		}
	}

	private fun updateConnectedPadsLabel()
	{
		val pads = viewModel.input.connectedGamepadNames()
		val txt = if(pads.isEmpty())
			getString(R.string.stream_connected_pads_none)
		else
			pads.mapIndexed { i, n -> "P${i + 1}: $n" }.joinToString(", ")
		binding.connectedPadsText.text = getString(R.string.stream_connected_pads_label, txt)
	}

	private fun applyDisplayRefreshRate()
	{
		if(!viewModel.preferences.matchDisplayRefreshRate)
			return
		val wantHighRefresh = viewModel.preferences.qualcommFrameGenEnabled || viewModel.preferences.frameGenerationMode >= 2
		val targetHz = if(wantHighRefresh) 120f else 60f
		runCatching {
			val disp = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
			val modes = disp?.supportedModes ?: return
			val best = modes.minByOrNull { kotlin.math.abs(it.refreshRate - targetHz) } ?: return
			val attrs = window.attributes
			if(attrs.preferredDisplayModeId != best.modeId)
			{
				attrs.preferredDisplayModeId = best.modeId
				window.attributes = attrs
			}
		}
	}

	private fun triggerVirtualPsButton(longPress: Boolean)
	{
		viewModel.input.psButtonOverride = true
		uiVisibilityHandler.postDelayed({
			viewModel.input.psButtonOverride = false
		}, if(longPress) 1100L else 140L)
	}

	private fun showSendTextDialog()
	{
		val input = EditText(this).apply {
			hint = getString(R.string.stream_send_text_hint)
			setSingleLine(false)
		}
		val pad = (16 * resources.displayMetrics.density).toInt()
		val container = FrameLayout(this).apply {
			setPadding(pad, pad / 2, pad, 0)
			addView(input)
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stream_send_text_title)
			.setView(container)
			.setPositiveButton(R.string.stream_send_text_action) { _, _ ->
				val text = input.text?.toString() ?: ""
				if(text.isNotEmpty())
				{
					viewModel.session.activeSession?.sendKeyboardText(text)
					Toast.makeText(this, R.string.stream_send_text_sent, Toast.LENGTH_SHORT).show()
				}
				hideSystemUI()
			}
			.setNegativeButton(android.R.string.cancel) { _, _ -> hideSystemUI() }
			.setOnCancelListener { hideSystemUI() }
			.show()
	}

	private fun showDisconnectDialog()
	{
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stream_disconnect_dialog_title)
			.setMessage(R.string.stream_disconnect_dialog_message)
			.setPositiveButton(R.string.stream_disconnect_only) { _, _ ->
				finish()
			}
			.setNeutralButton(R.string.stream_disconnect_sleep) { _, _ ->
				viewModel.session.activeSession?.gotoBed()
				uiVisibilityHandler.postDelayed({ finish() }, 350L)
			}
			.setNegativeButton(android.R.string.cancel) { _, _ ->
				hideSystemUI()
			}
			.show()
	}

	private fun applyGamepadOnlyMode(enabled: Boolean)
	{
		binding.aspectRatioLayout.isVisible = !enabled
		binding.gamepadOnlyBanner.isVisible = enabled
		if(enabled)
		{
			zeroFgRenderer?.detach()
			zeroFgRenderer = null
			glVideoRenderer?.detach()
			glVideoRenderer = null
			viewModel.session.setExternalSurface(null)
		}
		else
		{
			val fgMode = if(vulkan13Supported) viewModel.preferences.frameGenerationMode else 0
			setupVideoRenderer(fgMode, viewModel.preferences.videoRendererBackend)
		}
	}

	@android.annotation.SuppressLint("ClickableViewAccessibility")
	private fun setupAudioSubPanelUi()
	{
		val vol = viewModel.preferences.audioVolume
		binding.audioVolumeLabel.text = getString(R.string.stream_volume_label, vol)
		binding.audioVolumeSeekBar.progress = vol
		binding.audioVolumeSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean)
			{
				binding.audioVolumeLabel.text = getString(R.string.stream_volume_label, progress)
				if(fromUser)
				{
					viewModel.preferences.audioVolume = progress
					viewModel.session.setAudioVolume(progress / 100.0f)
				}
			}
			override fun onStartTrackingTouch(seekBar: SeekBar?) {}
			override fun onStopTrackingTouch(seekBar: SeekBar?) {}
		})

		val gain = viewModel.preferences.micGainPercent
		binding.micGainLabel.text = getString(R.string.stream_mic_gain_label, gain)
		binding.micGainSeekBar.progress = (gain - 50).coerceIn(0, 150)
		binding.micGainSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean)
			{
				val pct = (progress + 50).coerceIn(50, 200)
				binding.micGainLabel.text = getString(R.string.stream_mic_gain_label, pct)
				if(fromUser)
				{
					viewModel.preferences.micGainPercent = pct
					micStreamer?.gain = pct / 100.0f
				}
			}
			override fun onStartTrackingTouch(seekBar: SeekBar?) {}
			override fun onStopTrackingTouch(seekBar: SeekBar?) {}
		})

		binding.micPttSwitch.isChecked = viewModel.preferences.micPushToTalk
		updateMicPttButtonState(viewModel.preferences.micPushToTalk)
		binding.micPttSwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.preferences.micPushToTalk = isChecked
			if(isChecked && micStreamer?.isActive == true)
			{
				micStreamer?.stop()
				updateMicButtonUi(false)
			}
			updateMicPttButtonState(isChecked)
		}

		binding.micToggleButton.setOnClickListener {
			if(!viewModel.preferences.micPushToTalk)
				toggleMicrophone()
		}
		binding.micToggleButton.setOnTouchListener { _, event ->
			if(!viewModel.preferences.micPushToTalk)
				return@setOnTouchListener false
			when(event.actionMasked)
			{
				MotionEvent.ACTION_DOWN ->
				{
					if(ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
						startMicrophone()
					else
						micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
					true
				}
				MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
				{
					micStreamer?.stop()
					updateMicButtonUi(false)
					true
				}
				else -> false
			}
		}
	}

	private fun updateMicPttButtonState(ptt: Boolean)
	{
		binding.micToggleButton.setText(
			if(ptt) R.string.stream_mic_ptt_hint else R.string.stream_mic_toggle_content_description
		)
	}

	private fun setupVideoSubPanelUi(currentFgMode: Int)
	{
		binding.rendererVulkanButton.isEnabled = vulkan13Supported
		val savedBackend = viewModel.preferences.videoRendererBackend
		val effectiveBackend = if(savedBackend == "vulkan" && !vulkan13Supported) "opengl" else savedBackend

		updatingFrameGenUi = true
		binding.rendererBackendToggle.check(
			when(effectiveBackend)
			{
				"vulkan" -> R.id.renderer_vulkan_button
				"surface" -> R.id.renderer_surface_button
				else -> R.id.renderer_opengl_button
			}
		)
		updatingFrameGenUi = false

		binding.rendererBackendToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if(!isChecked || updatingFrameGenUi) return@addOnButtonCheckedListener
			val backend = when(checkedId)
			{
				R.id.renderer_vulkan_button -> "vulkan"
				R.id.renderer_surface_button -> "surface"
				else -> "opengl"
			}
			val diag = if(!isHdrStream && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
				runCatching { ZeroFgNative.getVulkanDiagnostics() }.getOrNull() ?: "Vulkan 1.3"
			else
				getString(R.string.stream_frame_gen_hdr_unavailable)

			if(backend == "vulkan" && !vulkan13Supported)
			{
				MaterialAlertDialogBuilder(this)
					.setTitle(R.string.renderer_dialog_title)
					.setMessage(getString(R.string.renderer_dialog_vulkan_fail, diag))
					.setPositiveButton(android.R.string.ok) { _, _ -> hideSystemUI() }
					.show()
				updatingFrameGenUi = true
				binding.rendererBackendToggle.check(R.id.renderer_opengl_button)
				updatingFrameGenUi = false
				return@addOnButtonCheckedListener
			}
			viewModel.preferences.videoRendererBackend = backend
			if(!viewModel.preferences.gamepadOnlyMode)
			{
				val fgMode = if(backend == "vulkan") viewModel.preferences.frameGenerationMode else 0
				if(backend != "vulkan" && viewModel.preferences.frameGenerationMode != 0)
				{
					viewModel.preferences.frameGenerationMode = 0
					updatingFrameGenUi = true
					binding.frameGenToggle.check(R.id.fg_off_button)
					updatingFrameGenUi = false
				}
				setupVideoRenderer(fgMode, backend)
			}
			updateOpenGlEffectsVisibility()
			val msg = when(backend)
			{
				"vulkan" -> getString(R.string.renderer_dialog_vulkan_ok, diag)
				"surface" -> getString(R.string.renderer_dialog_selected_ok, getString(R.string.preferences_video_renderer_surface))
				else -> getString(R.string.renderer_dialog_selected_ok, getString(R.string.preferences_video_renderer_opengl))
			}
			MaterialAlertDialogBuilder(this)
				.setTitle(R.string.renderer_dialog_title)
				.setMessage(msg)
				.setPositiveButton(android.R.string.ok) { _, _ -> hideSystemUI() }
				.show()
		}

		binding.fg2xButton.isEnabled = vulkan13Supported
		binding.fg3xButton.isEnabled = vulkan13Supported
		val diag = if(!isHdrStream && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
			runCatching { ZeroFgNative.getVulkanDiagnostics() }.getOrNull()
		else null
		binding.frameGenStatusText.text = when
		{
			isHdrStream -> getString(R.string.stream_frame_gen_hdr_unavailable)
			vulkan13Supported -> if(!diag.isNullOrBlank()) "$diag • 2x / 3x" else getString(R.string.stream_frame_gen_hint)
			!diag.isNullOrBlank() -> "${getString(R.string.stream_frame_gen_unavailable)} ($diag)"
			else -> getString(R.string.stream_frame_gen_unavailable)
		}

		updatingFrameGenUi = true
		binding.frameGenToggle.check(
			when(currentFgMode)
			{
				2 -> R.id.fg_2x_button
				3 -> R.id.fg_3x_button
				else -> R.id.fg_off_button
			}
		)
		updatingFrameGenUi = false

		binding.frameGenToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if(!isChecked || updatingFrameGenUi) return@addOnButtonCheckedListener
			val mode = when(checkedId)
			{
				R.id.fg_2x_button -> 2
				R.id.fg_3x_button -> 3
				else -> 0
			}
			if(mode >= 2 && !vulkan13Supported)
			{
				Toast.makeText(this, R.string.stream_frame_gen_unavailable, Toast.LENGTH_SHORT).show()
				updatingFrameGenUi = true
				binding.frameGenToggle.check(R.id.fg_off_button)
				updatingFrameGenUi = false
				return@addOnButtonCheckedListener
			}
			viewModel.preferences.frameGenerationMode = mode
			applyFrameGenerationMode(mode)
		}

		// Fine Zoom / Overscan (80% - 130%)
		val savedZoom = viewModel.preferences.videoZoomPercent
		binding.aspectRatioLayout.scalePercent = savedZoom
		binding.zoomLabel.text = getString(R.string.stream_zoom_label, savedZoom)
		binding.zoomSeekBar.progress = (savedZoom - 80).coerceIn(0, 50)
		binding.zoomSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean)
			{
				val pct = (progress + 80).coerceIn(80, 130)
				binding.zoomLabel.text = getString(R.string.stream_zoom_label, pct)
				binding.aspectRatioLayout.scalePercent = pct
				if(fromUser) viewModel.preferences.videoZoomPercent = pct
			}
			override fun onStartTrackingTouch(seekBar: SeekBar?) {}
			override fun onStopTrackingTouch(seekBar: SeekBar?) {}
		})

		binding.sharpeningToggle.check(
			when(viewModel.preferences.videoSharpening)
			{
				1 -> R.id.sharpen_low_button
				2 -> R.id.sharpen_med_button
				3 -> R.id.sharpen_high_button
				else -> R.id.sharpen_off_button
			}
		)
		binding.sharpeningToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if(!isChecked) return@addOnButtonCheckedListener
			val level = when(checkedId)
			{
				R.id.sharpen_low_button -> 1
				R.id.sharpen_med_button -> 2
				R.id.sharpen_high_button -> 3
				else -> 0
			}
			viewModel.preferences.videoSharpening = level
			glVideoRenderer?.sharpness = sharpeningFactorFor(level)
		}

		// Brightness (-50..+50), Contrast (50..150%), Saturation (0..200%)
		fun syncColorUi()
		{
			val b = viewModel.preferences.videoBrightness
			val c = viewModel.preferences.videoContrast
			val s = viewModel.preferences.videoSaturation
			binding.brightnessLabel.text = getString(R.string.stream_brightness_label, b)
			binding.brightnessSeekBar.progress = (b + 50).coerceIn(0, 100)
			binding.contrastLabel.text = getString(R.string.stream_contrast_label, c)
			binding.contrastSeekBar.progress = (c - 50).coerceIn(0, 100)
			binding.saturationLabel.text = getString(R.string.stream_saturation_label, s)
			binding.saturationSeekBar.progress = s.coerceIn(0, 200)
			glVideoRenderer?.let {
				it.brightness = b / 100.0f
				it.contrast = c / 100.0f
				it.saturation = s / 100.0f
			}
		}
		syncColorUi()

		binding.brightnessSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean)
			{
				val b = (progress - 50).coerceIn(-50, 50)
				binding.brightnessLabel.text = getString(R.string.stream_brightness_label, b)
				if(fromUser)
				{
					viewModel.preferences.videoBrightness = b
					glVideoRenderer?.brightness = b / 100.0f
				}
			}
			override fun onStartTrackingTouch(seekBar: SeekBar?) {}
			override fun onStopTrackingTouch(seekBar: SeekBar?) {}
		})

		binding.contrastSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean)
			{
				val c = (progress + 50).coerceIn(50, 150)
				binding.contrastLabel.text = getString(R.string.stream_contrast_label, c)
				if(fromUser)
				{
					viewModel.preferences.videoContrast = c
					glVideoRenderer?.contrast = c / 100.0f
				}
			}
			override fun onStartTrackingTouch(seekBar: SeekBar?) {}
			override fun onStopTrackingTouch(seekBar: SeekBar?) {}
		})

		binding.saturationSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean)
			{
				val s = progress.coerceIn(0, 200)
				binding.saturationLabel.text = getString(R.string.stream_saturation_label, s)
				if(fromUser)
				{
					viewModel.preferences.videoSaturation = s
					glVideoRenderer?.saturation = s / 100.0f
				}
			}
			override fun onStartTrackingTouch(seekBar: SeekBar?) {}
			override fun onStopTrackingTouch(seekBar: SeekBar?) {}
		})

		binding.resetColorsButton.setOnClickListener {
			viewModel.preferences.videoBrightness = 0
			viewModel.preferences.videoContrast = 100
			viewModel.preferences.videoSaturation = 100
			viewModel.preferences.videoZoomPercent = 100
			binding.aspectRatioLayout.scalePercent = 100
			binding.zoomLabel.text = getString(R.string.stream_zoom_label, 100)
			binding.zoomSeekBar.progress = 20
			syncColorUi()
		}

		updateOpenGlEffectsVisibility()
	}

	private fun updateOpenGlEffectsVisibility()
	{
		val showOpenGl = !isHdrStream &&
			viewModel.preferences.frameGenerationMode == 0 &&
			viewModel.preferences.videoRendererBackend == "opengl"
		binding.openGlEffectsSection.isVisible = showOpenGl
	}

	private fun applyFrameGenerationMode(mode: Int)
	{
		if(viewModel.preferences.gamepadOnlyMode)
			return
		val activeFg = zeroFgRenderer
		if(activeFg != null)
		{
			if(mode >= 2)
			{
				activeFg.multiplier = mode
				return
			}
			else if(viewModel.preferences.videoRendererBackend == "vulkan")
			{
				activeFg.multiplier = 1
				updateOpenGlEffectsVisibility()
				return
			}
		}
		val backend = if(mode >= 2) "vulkan" else viewModel.preferences.videoRendererBackend
		if(mode >= 2)
		{
			updatingFrameGenUi = true
			binding.rendererBackendToggle.check(R.id.renderer_vulkan_button)
			updatingFrameGenUi = false
		}
		setupVideoRenderer(mode, backend)
		updateOpenGlEffectsVisibility()
	}

	private fun setupVideoRenderer(fgMode: Int, backend: String)
	{
		zeroFgRenderer?.detach()
		zeroFgRenderer = null
		glVideoRenderer?.detach()
		glVideoRenderer = null

		if(isHdrStream || backend == "surface")
		{
			viewModel.session.attachToSurfaceView(binding.surfaceView)
			return
		}

		val useVulkan = (fgMode >= 2 || backend == "vulkan") && vulkan13Supported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
		if(useVulkan)
		{
			val profile = viewModel.session.connectInfo.videoProfile
			val mult = if(fgMode >= 2) fgMode else 1
			val fg = ZeroFgSurfaceRenderer(
				surfaceView = binding.surfaceView,
				videoWidth = profile.width,
				videoHeight = profile.height,
				initialMultiplier = mult,
				onDecoderSurfaceChanged = { decoderSurface ->
					runOnUiThread {
						viewModel.session.setExternalSurface(decoderSurface)
					}
				},
				onFallbackRequired = {
					vulkan13Supported = false
					viewModel.preferences.frameGenerationMode = 0
					if(viewModel.preferences.videoRendererBackend == "vulkan")
						viewModel.preferences.videoRendererBackend = "opengl"
					updatingFrameGenUi = true
					binding.frameGenToggle.check(R.id.fg_off_button)
					binding.rendererBackendToggle.check(R.id.renderer_opengl_button)
					updatingFrameGenUi = false
					binding.fg2xButton.isEnabled = false
					binding.fg3xButton.isEnabled = false
					binding.rendererVulkanButton.isEnabled = false
					binding.frameGenStatusText.setText(R.string.stream_frame_gen_unavailable)
					updateOpenGlEffectsVisibility()
					Toast.makeText(this, R.string.stream_vulkan_fallback, Toast.LENGTH_LONG).show()
					setupVideoRenderer(0, "opengl")
				}
			)
			fg.attach()
			zeroFgRenderer = fg
			return
		}

		val renderer = GlVideoSurfaceRenderer(binding.surfaceView) { decoderSurface ->
			runOnUiThread {
				viewModel.session.setExternalSurface(decoderSurface)
			}
		}
		renderer.sharpness = sharpeningFactorFor(viewModel.preferences.videoSharpening)
		renderer.brightness = viewModel.preferences.videoBrightness / 100.0f
		renderer.contrast = viewModel.preferences.videoContrast / 100.0f
		renderer.saturation = viewModel.preferences.videoSaturation / 100.0f
		renderer.qcomFrameGenEnabled = viewModel.preferences.qualcommFrameGenEnabled
		renderer.onQcomSupportChecked = { supported, _ ->
			runOnUiThread {
				binding.qcomFgSwitch.isEnabled = supported
				if(!supported && binding.qcomFgSwitch.isChecked)
				{
					binding.qcomFgSwitch.isChecked = false
					viewModel.preferences.qualcommFrameGenEnabled = false
				}
			}
		}
		renderer.attach()
		glVideoRenderer = renderer
	}

	private fun selectSidebarTab(tab: SidebarTab?)
	{
		activeSidebarTab = tab
		val activeTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
		val idleTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stream_text))
		val idleStroke = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ps_outline))

		val tabs = listOf(
			SidebarTab.VIDEO to binding.tabVideoButton,
			SidebarTab.CONTROLS to binding.tabControlsButton,
			SidebarTab.AUDIO to binding.tabAudioButton
		)
		tabs.forEach { (t, btn) ->
			val selected = t == tab
			btn.iconTint = if(selected) activeTint else idleTint
			btn.setTextColor(if(selected) activeTint else idleTint)
			btn.strokeColor = if(selected) activeTint else idleStroke
		}

		binding.subPanelVideo.isVisible = tab == SidebarTab.VIDEO
		binding.subPanelControls.isVisible = tab == SidebarTab.CONTROLS
		binding.subPanelAudio.isVisible = tab == SidebarTab.AUDIO

		if(tab != null)
		{
			if(!binding.rightSubPanel.isVisible)
			{
				binding.rightSubPanel.translationX = 48f
				binding.rightSubPanel.alpha = 0f
				binding.rightSubPanel.isVisible = true
				binding.rightSubPanel.animate()
					.translationX(0f)
					.alpha(1f)
					.setDuration(150L)
					.setListener(null)
			}
		}
		else if(binding.rightSubPanel.isVisible)
		{
			binding.rightSubPanel.animate()
				.translationX(48f)
				.alpha(0f)
				.setDuration(120L)
				.setListener(object: AnimatorListenerAdapter()
				{
					override fun onAnimationEnd(animation: Animator)
					{
						binding.rightSubPanel.isGone = true
					}
				})
		}
	}

	private fun toggleMicrophone()
	{
		val streamer = micStreamer ?: return
		if(streamer.isActive)
		{
			streamer.stop()
			updateMicButtonUi(false)
			return
		}
		if(ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
		{
			startMicrophone()
		}
		else
		{
			micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
		}
	}

	private fun startMicrophone()
	{
		val started = micStreamer?.start() == true
		updateMicButtonUi(started)
	}

	private fun updateMicButtonUi(active: Boolean)
	{
		val activeTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
		val idleTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stream_text))
		binding.micToggleButton.setIconResource(if(active) R.drawable.ic_mic else R.drawable.ic_mic_off)
		binding.micToggleButton.iconTint = if(active) activeTint else idleTint
	}

	private fun enterPipMode()
	{
		if(Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
			return
		if(!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
			return
		val params = PictureInPictureParams.Builder()
			.setAspectRatio(Rational(16, 9))
			.build()
		runCatching { enterPictureInPictureMode(params) }
	}

	override fun onUserLeaveHint()
	{
		super.onUserLeaveHint()
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
			viewModel.session.state.value == StreamStateConnected &&
			packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
		{
			enterPipMode()
		}
	}

	private fun sharpeningFactorFor(level: Int): Float = when(level)
	{
		1 -> 0.35f
		2 -> 0.70f
		3 -> 1.00f
		else -> 0.0f
	}

	override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration)
	{
		super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
		if(isInPictureInPictureMode)
		{
			binding.overlay.visibility = View.GONE
			binding.overlayMenuButton.visibility = View.GONE
			binding.statsOverlayTextView.visibility = View.GONE
			supportFragmentManager.findFragmentById(R.id.controlsFragment)?.view?.visibility = View.GONE
			supportFragmentManager.findFragmentById(R.id.touchpadOnlyFragment)?.view?.visibility = View.GONE
		}
		else
		{
			binding.overlayMenuButton.visibility = View.VISIBLE
			binding.statsOverlayTextView.isVisible = viewModel.statsOverlayEnabled.value == true
			applySpecialControlsVisibilityMode()
			hideSystemUI()
		}
	}

	private val controlsJobs = mutableMapOf<Int, Job>()
	private var defaultControlsState = ControllerState()
	private var touchpadOnlyState = ControllerState()

	override fun onAttachFragment(fragment: Fragment)
	{
		super.onAttachFragment(fragment)
		if(fragment is TouchControlsFragment)
		{
			val fragmentKey = fragment.id
			controlsJobs.remove(fragmentKey)?.cancel()
			controlsJobs[fragmentKey] = fragment.controllerState
				.onEach { state ->
					if(fragment is TouchpadOnlyFragment)
						touchpadOnlyState = state
					else
						defaultControlsState = state
					viewModel.input.touchControllerState = defaultControlsState or touchpadOnlyState
				}
				.launchIn(lifecycleScope)
			fragment.onScreenControlsEnabled = viewModel.onScreenControlsEnabled
			val mode = effectiveGamepadDisplayMode()
			fragment.gamepadDisplayMode = if(fragment is TouchpadOnlyFragment || viewModel.touchpadOnlyEnabled.value != true) mode else "hide"
			if(fragment is TouchpadOnlyFragment)
				fragment.touchpadOnlyEnabled = viewModel.touchpadOnlyEnabled
		}
	}

	private fun applySpecialControlsVisibilityMode()
	{
		val mode = effectiveGamepadDisplayMode()
		(supportFragmentManager.findFragmentById(R.id.controlsFragment) as? TouchControlsFragment)?.let {
			it.gamepadDisplayMode = if(viewModel.touchpadOnlyEnabled.value == true) "hide" else mode
			it.refreshControlsVisibility()
		}
		(supportFragmentManager.findFragmentById(R.id.touchpadOnlyFragment) as? TouchControlsFragment)?.let {
			it.gamepadDisplayMode = mode
			it.refreshControlsVisibility()
		}
	}

	private fun effectiveGamepadDisplayMode(): String = when(specialControlsVisibilityOverride)
	{
		false -> "hide"
		true -> "always"
		null -> viewModel.preferences.onScreenControlsGamepadMode
	}

	override fun onResume()
	{
		super.onResume()
		StreamBackgroundService.stop(this)
		activityResumed = true
		hideSystemUI()
		applySpecialControlsVisibilityMode()
		updateConnectedPadsLabel()
		AudioRoutingHelper.applyOutputRoute(this, viewModel.preferences.audioOutputDevice)
		rumbleController?.setIntensity(viewModel.preferences.rumbleIntensity / 100.0f)
		viewModel.session.setAudioVolume(viewModel.preferences.audioVolume / 100.0f)
		viewModel.session.resume()
		updateStatsPolling()
	}

	override fun onPause()
	{
		super.onPause()
		val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
		if(inPip)
			return
		val keepAlive = !isFinishing && viewModel.preferences.keepAliveInBackground &&
			viewModel.session.state.value == StreamStateConnected
		activityResumed = false
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
		uiVisibilityHandler.removeCallbacks(statsPollRunnable)
		lastStats = null
		micStreamer?.stop()
		updateMicButtonUi(false)
		rumbleController?.cancel()
		if(keepAlive)
		{
			StreamBackgroundService.start(this)
		}
		else
		{
			viewModel.session.pause()
		}
	}

	override fun onStop()
	{
		super.onStop()
		if(activityResumed)
		{
			val keepAlive = !isFinishing && viewModel.preferences.keepAliveInBackground &&
				viewModel.session.state.value == StreamStateConnected
			activityResumed = false
			uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
			uiVisibilityHandler.removeCallbacks(statsPollRunnable)
			lastStats = null
			micStreamer?.stop()
			updateMicButtonUi(false)
			rumbleController?.cancel()
			if(keepAlive)
				StreamBackgroundService.start(this)
			else
				viewModel.session.pause()
		}
	}

	override fun onDestroy()
	{
		super.onDestroy()
		StreamBackgroundService.stop(this)
		activityResumed = false
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
		uiVisibilityHandler.removeCallbacks(statsPollRunnable)
		micStreamer?.stop()
		binding.ambientGlowView.release()
		zeroFgRenderer?.detach()
		zeroFgRenderer = null
		glVideoRenderer?.detach()
		glVideoRenderer = null
		rumbleController?.cancel()
		dialog?.dismiss()
		dialog = null
		controlsJobs.values.forEach { it.cancel() }
		controlsJobs.clear()
		if(::viewModel.isInitialized)
			viewModel.input.inputDevicesChangedCallback = null
	}

	private fun reconnect()
	{
		lastStats = null
		viewModel.session.shutdown()
		viewModel.session.resume()
		updateStatsPolling()
	}

	private val hideSystemUIRunnable = Runnable { hideSystemUI() }

	private val statsPollRunnable = object: Runnable {
		override fun run()
		{
			if(!activityResumed || viewModel.statsOverlayEnabled.value != true)
				return
			val stats = viewModel.session.getVideoStats()
			val now = SystemClock.elapsedRealtime()
			val profile = viewModel.session.connectInfo.videoProfile
			val codecLabel = if(viewModel.session.connectInfo.ps5 && profile.codec != Codec.CODEC_H264) "H265" else "H264"
			var fps = 0.0
			var mbps = 0.0
			val prev = lastStats
			if(stats != null && prev != null && stats.framesReceived >= prev.framesReceived)
			{
				val elapsedSec = (now - lastStatsTimeMs) / 1000.0
				if(elapsedSec > 0.05)
				{
					fps = ((stats.framesDecoded - prev.framesDecoded).coerceAtLeast(0L)) / elapsedSec
					mbps = (((stats.bytesReceived - prev.bytesReceived).coerceAtLeast(0L)) * 8.0) / (elapsedSec * 1_000_000.0)
				}
			}
			if(stats != null)
			{
				lastStats = stats
				lastStatsTimeMs = now
			}
			val baseLine = getString(
				R.string.stream_stats_format,
				profile.width,
				profile.height,
				codecLabel,
				fps,
				mbps,
				stats?.framesLost ?: 0L
			)
			binding.statsOverlayTextView.text = if(viewModel.preferences.advancedStatsHud)
			{
				val backendTag = when
				{
					zeroFgRenderer != null && viewModel.preferences.frameGenerationMode >= 2 -> "VK+ZFG${viewModel.preferences.frameGenerationMode}x"
					zeroFgRenderer != null -> "Vulkan"
					glVideoRenderer?.qcomFrameGenEnabled == true && glVideoRenderer?.qcomFrameGenSupported == true -> "GL+QFG"
					glVideoRenderer != null -> "OpenGL"
					else -> "Direct"
				}
				val recov = stats?.framesRecovered ?: 0L
				val pads = viewModel.input.connectedGamepadNames().size
				"$baseLine\n$backendTag • recov:$recov • pads:$pads"
			}
			else
			{
				baseLine
			}
			uiVisibilityHandler.postDelayed(this, STATS_POLL_INTERVAL_MS)
		}
	}

	private fun updateStatsPolling()
	{
		uiVisibilityHandler.removeCallbacks(statsPollRunnable)
		if(activityResumed && viewModel.statsOverlayEnabled.value == true)
		{
			lastStats = null
			uiVisibilityHandler.post(statsPollRunnable)
		}
	}

	private fun showOverlay()
	{
		if(!binding.overlay.isVisible)
		{
			binding.overlay.alpha = 0.0f
			binding.overlay.isVisible = true
			binding.leftSidebar.translationX = -64f
			binding.leftSidebar.animate()
				.translationX(0f)
				.setDuration(160L)
				.setListener(null)
		}
		binding.overlay.animate()
			.alpha(1.0f)
			.setDuration(160L)
			.setListener(object: AnimatorListenerAdapter()
			{
				override fun onAnimationEnd(animation: Animator)
				{
					binding.overlay.alpha = 1.0f
				}
			})
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
	}

	private fun hideOverlay()
	{
		selectSidebarTab(null)
		binding.leftSidebar.animate()
			.translationX(-64f)
			.setDuration(130L)
			.setListener(null)
		binding.overlay.animate()
			.alpha(0.0f)
			.setDuration(130L)
			.setListener(object: AnimatorListenerAdapter()
			{
				override fun onAnimationEnd(animation: Animator)
				{
					binding.overlay.isGone = true
					binding.rightSubPanel.isGone = true
					binding.leftSidebar.translationX = 0f
				}
			})
		hideSystemUI()
	}

	override fun onWindowFocusChanged(hasFocus: Boolean)
	{
		super.onWindowFocusChanged(hasFocus)
		if(hasFocus)
			hideSystemUI()
	}

	private fun hideSystemUI()
	{
		insetsController.hide(WindowInsetsCompat.Type.systemBars())
	}

	private var dialogContents: DialogContents? = null
	private var dialog: AlertDialog? = null
		set(value)
		{
			field = value
			if(value == null)
				dialogContents = null
		}

	private fun stateChanged(state: StreamState)
	{
		binding.progressBar.visibility = if(state == StreamStateConnecting) View.VISIBLE else View.GONE

		when(state)
		{
			is StreamStateQuit ->
			{
				if(dialogContents != StreamQuitDialog)
				{
					if(state.reason.isError)
					{
						dialog?.dismiss()
						val reasonStr = state.reasonString
						val newDialog = MaterialAlertDialogBuilder(this)
							.setMessage(getString(R.string.alert_message_session_quit, state.reason.toString())
									+ (if(reasonStr != null) "\n$reasonStr" else ""))
							.setPositiveButton(R.string.action_reconnect) { _, _ ->
								dialog = null
								reconnect()
							}
							.setOnCancelListener {
								dialog = null
								finish()
							}
							.setNegativeButton(R.string.action_quit_session) { _, _ ->
								dialog = null
								finish()
							}
							.create()
						dialog = newDialog
						dialogContents = StreamQuitDialog
						newDialog.show()
					}
					else
						finish()
				}
			}

			is StreamStateCreateError ->
			{
				if(dialogContents != CreateErrorDialog)
				{
					dialog?.dismiss()
					val newDialog = MaterialAlertDialogBuilder(this)
						.setMessage(getString(R.string.alert_message_session_create_error, state.error.errorCode.toString()))
						.setOnDismissListener {
							dialog = null
							finish()
						}
						.setNegativeButton(R.string.action_quit_session) { _, _ -> }
						.create()
					dialog = newDialog
					dialogContents = CreateErrorDialog
					newDialog.show()
				}
			}

			is StreamStateLoginPinRequest ->
			{
				if(dialogContents != PinRequestDialog)
				{
					dialog?.dismiss()

					val view = layoutInflater.inflate(R.layout.dialog_login_pin, null)
					val pinEditText = view.findViewById<EditText>(R.id.pinEditText)

					val newDialog = MaterialAlertDialogBuilder(this)
						.setMessage(
							if(state.pinIncorrect)
								R.string.alert_message_login_pin_request_incorrect
							else
								R.string.alert_message_login_pin_request)
						.setView(view)
						.setPositiveButton(R.string.action_login_pin_connect) { _, _ ->
							dialog = null
							viewModel.session.setLoginPin(pinEditText.text.toString())
						}
						.setOnCancelListener {
							dialog = null
							finish()
						}
						.setNegativeButton(R.string.action_quit_session) { _, _ ->
							dialog = null
							finish()
						}
						.create()
					dialog = newDialog
					dialogContents = PinRequestDialog
					newDialog.show()
				}
			}
			else ->{}
		}
	}

	private fun adjustTextureViewAspect(textureView: TextureView)
	{
		val trans = TextureViewTransform(viewModel.session.connectInfo.videoProfile, textureView)
		val resolution = trans.resolutionFor(TransformMode.fromButton(binding.displayModeToggle.checkedButtonId))
		Matrix().also {
			textureView.getTransform(it)
			it.setScale(resolution.width / trans.viewWidth, resolution.height / trans.viewHeight)
			it.postTranslate((trans.viewWidth - resolution.width) * 0.5f, (trans.viewHeight - resolution.height) * 0.5f)
			textureView.setTransform(it)
		}
	}

	private fun adjustSurfaceViewAspect()
	{
		val videoProfile = viewModel.session.connectInfo.videoProfile
		val mode = TransformMode.fromButton(binding.displayModeToggle.checkedButtonId)
		binding.aspectRatioLayout.aspectRatio = videoProfile.width.toFloat() / videoProfile.height.toFloat()
		binding.aspectRatioLayout.mode = mode
		val lp = binding.aspectRatioLayout.layoutParams as? FrameLayout.LayoutParams
		if(lp != null)
		{
			val desiredGravity = if(mode == TransformMode.TOP) (Gravity.TOP or Gravity.CENTER_HORIZONTAL) else Gravity.CENTER
			if(lp.gravity != desiredGravity)
			{
				lp.gravity = desiredGravity
				binding.aspectRatioLayout.layoutParams = lp
			}
		}
	}

	private fun adjustStreamViewAspect() = adjustSurfaceViewAspect()

	override fun dispatchKeyEvent(event: KeyEvent) = viewModel.input.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
	override fun onGenericMotionEvent(event: MotionEvent) = viewModel.input.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)
}

enum class TransformMode
{
	FIT,
	STRETCH,
	ZOOM,
	TOP;

	companion object
	{
		fun fromButton(displayModeButtonId: Int)
			= when (displayModeButtonId)
			{
				R.id.display_mode_stretch_button -> STRETCH
				R.id.display_mode_zoom_button -> ZOOM
				R.id.display_mode_top_button -> TOP
				else -> FIT
			}
	}
}

class TextureViewTransform(private val videoProfile: ConnectVideoProfile, private val textureView: TextureView)
{
	private val contentWidth : Float get() = videoProfile.width.toFloat()
	private val contentHeight : Float get() = videoProfile.height.toFloat()
	val viewWidth : Float get() = textureView.width.toFloat()
	val viewHeight : Float get() = textureView.height.toFloat()
	private val contentAspect : Float get() =  contentHeight / contentWidth

	fun resolutionFor(mode: TransformMode): Resolution
		= when(mode)
		{
			TransformMode.STRETCH -> strechedResolution
			TransformMode.ZOOM -> zoomedResolution
			TransformMode.FIT, TransformMode.TOP -> normalResolution
		}

	private val strechedResolution get() = Resolution(viewWidth, viewHeight)

	private val zoomedResolution get() =
		if(viewHeight > viewWidth * contentAspect)
		{
			val zoomFactor = viewHeight / contentHeight
			Resolution(contentWidth * zoomFactor, viewHeight)
		}
		else
		{
			val zoomFactor = viewWidth / contentWidth
			Resolution(viewWidth, contentHeight * zoomFactor)
		}

	private val normalResolution get() =
		if(viewHeight > viewWidth * contentAspect)
			Resolution(viewWidth, viewWidth * contentAspect)
		else
			Resolution(viewHeight / contentAspect, viewHeight)
}


data class Resolution(val width: Float, val height: Float)

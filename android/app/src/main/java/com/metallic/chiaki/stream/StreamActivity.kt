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

	private lateinit var viewModel: StreamViewModel
	private lateinit var binding: ActivityStreamBinding
	private lateinit var insetsController: WindowInsetsControllerCompat

	private val uiVisibilityHandler = Handler(Looper.getMainLooper())
	private var specialControlsVisibilityOverride: Boolean? = null
	private var rumbleController: RumbleController? = null
	private var micStreamer: MicrophoneStreamer? = null
	private var glVideoRenderer: GlVideoSurfaceRenderer? = null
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
			val systemBars = insets.isVisible(WindowInsetsCompat.Type.systemBars())
			if(systemBars)
				showOverlay()
			else
				hideOverlay()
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
			showOverlay()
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
			showOverlay()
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
			showOverlay()
		}
		viewModel.input.toggleOnScreenTouchpadCallback = {
			val enabled = !(viewModel.touchpadOnlyEnabled.value ?: false)
			specialControlsVisibilityOverride = if(enabled) true else null
			viewModel.setTouchpadOnlyEnabled(enabled)
			viewModel.setOnScreenControlsEnabled(!enabled)
			applySpecialControlsVisibilityMode()
			showOverlay()
		}
		binding.controlLayoutButton.setOnClickListener {
			(supportFragmentManager.findFragmentById(R.id.controlsFragment) as? DefaultTouchControlsFragment)
				?.openControlLayoutEditor()
			showOverlay()
		}

		val activeTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
		val idleTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stream_text))

		viewModel.audioMuted.observe(this, Observer { muted ->
			binding.audioMuteButton.setIconResource(if(muted) R.drawable.ic_volume_off else R.drawable.ic_volume)
			binding.audioMuteButton.iconTint = if(muted) activeTint else idleTint
		})
		binding.audioMuteButton.setOnClickListener {
			viewModel.toggleAudioMuted()
			showOverlay()
		}

		viewModel.statsOverlayEnabled.observe(this, Observer { enabled ->
			binding.statsOverlayTextView.isVisible = enabled
			binding.statsToggleButton.iconTint = if(enabled) activeTint else idleTint
			updateStatsPolling()
		})
		binding.statsToggleButton.setOnClickListener {
			viewModel.toggleStatsOverlayEnabled()
			showOverlay()
		}

		micStreamer = MicrophoneStreamer { viewModel.session.activeSession }
		binding.micToggleButton.setOnClickListener {
			toggleMicrophone()
			showOverlay()
		}

		binding.pipButton.isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
			packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
		binding.pipButton.setOnClickListener {
			enterPipMode()
		}

		binding.overlayMenuButton.setOnClickListener {
			if(binding.overlay.visibility == View.VISIBLE && binding.overlay.alpha > 0.5f)
				hideOverlay()
			else
				showOverlay()
		}

		val isHdrStream = connectInfo.videoProfile.codec == Codec.CODEC_H265_HDR
		if(!isHdrStream)
		{
			val renderer = GlVideoSurfaceRenderer(binding.surfaceView) { decoderSurface ->
				runOnUiThread {
					viewModel.session.setExternalSurface(decoderSurface)
				}
			}
			renderer.sharpness = sharpeningFactorFor(viewModel.preferences.videoSharpening)
			renderer.attach()
			glVideoRenderer = renderer
		}
		else
		{
			// Preserve native 10-bit HDR10 hardware surface path
			viewModel.session.attachToSurfaceView(binding.surfaceView)
		}

		updateSharpeningButtonUi(viewModel.preferences.videoSharpening)
		binding.sharpeningButton.isVisible = !isHdrStream
		binding.sharpeningButton.setOnClickListener {
			val next = (viewModel.preferences.videoSharpening + 1) % 4
			viewModel.preferences.videoSharpening = next
			glVideoRenderer?.sharpness = sharpeningFactorFor(next)
			updateSharpeningButtonUi(next)
			Toast.makeText(this, sharpeningLabelRes(next), Toast.LENGTH_SHORT).show()
			showOverlay()
		}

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
			showOverlay()
		}

		viewModel.session.state.observe(this, Observer { this.stateChanged(it) })
		adjustStreamViewAspect()

		if(viewModel.preferences.rumbleEnabled)
		{
			val controller = RumbleController(this, viewModel.preferences.rumbleIntensity / 100.0f, viewModel.input.usbDriver)
			rumbleController = controller
			viewModel.session.rumbleState.observe(this, Observer {
				controller.rumble(it.left, it.right)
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

	private fun sharpeningLabelRes(level: Int): Int = when(level)
	{
		1 -> R.string.stream_sharpening_low
		2 -> R.string.stream_sharpening_medium
		3 -> R.string.stream_sharpening_high
		else -> R.string.stream_sharpening_off
	}

	private fun updateSharpeningButtonUi(level: Int)
	{
		val activeTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
		val idleTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stream_text))
		binding.sharpeningButton.iconTint = if(level > 0) activeTint else idleTint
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
		activityResumed = true
		hideSystemUI()
		applySpecialControlsVisibilityMode()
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
		activityResumed = false
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
		uiVisibilityHandler.removeCallbacks(statsPollRunnable)
		lastStats = null
		micStreamer?.stop()
		updateMicButtonUi(false)
		rumbleController?.cancel()
		viewModel.session.pause()
	}

	override fun onStop()
	{
		super.onStop()
		if(activityResumed)
		{
			activityResumed = false
			uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
			uiVisibilityHandler.removeCallbacks(statsPollRunnable)
			lastStats = null
			micStreamer?.stop()
			updateMicButtonUi(false)
			rumbleController?.cancel()
			viewModel.session.pause()
		}
	}

	override fun onDestroy()
	{
		super.onDestroy()
		activityResumed = false
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
		uiVisibilityHandler.removeCallbacks(statsPollRunnable)
		micStreamer?.stop()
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
			binding.statsOverlayTextView.text = getString(
				R.string.stream_stats_format,
				profile.width,
				profile.height,
				codecLabel,
				fps,
				mbps,
				stats?.framesLost ?: 0L
			)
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
		binding.overlay.isVisible = true
		binding.overlay.animate()
			.alpha(1.0f)
			.setListener(object: AnimatorListenerAdapter()
			{
				override fun onAnimationEnd(animation: Animator)
				{
					binding.overlay.alpha = 1.0f
				}
			})
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
		uiVisibilityHandler.postDelayed(hideSystemUIRunnable, HIDE_UI_TIMEOUT_MS)
	}

	private fun hideOverlay()
	{
		binding.overlay.animate()
			.alpha(0.0f)
			.setListener(object: AnimatorListenerAdapter()
			{
				override fun onAnimationEnd(animation: Animator)
				{
					binding.overlay.isGone = true
				}
			})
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

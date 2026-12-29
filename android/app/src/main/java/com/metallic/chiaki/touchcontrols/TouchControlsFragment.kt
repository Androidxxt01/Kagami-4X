// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.databinding.FragmentControlsBinding
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.session.PhysicalControllerMappings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlin.math.roundToInt

private const val GRID_STEP = 0.025f // 2.5% snap grid (40 columns/rows)

/**
 * Draws a subtle alignment grid and selection highlight while in edit mode.
 * Does not intercept touch events so dragging any control stays smooth and direct.
 */
private class EditorGridOverlay(context: Context) : View(context)
{
	var showGrid: Boolean = true
		set(value) { field = value; invalidate() }

	var selectedView: View? = null
		set(value) { field = value; invalidate() }

	var canvasPaddingLeft = 0
	var canvasPaddingTop = 0
	var canvasPaddingRight = 0
	var canvasPaddingBottom = 0

	private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = 0x22FFFFFF
		strokeWidth = 1f
		style = Paint.Style.STROKE
	}
	private val centerLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = 0x55339DFF
		strokeWidth = 1.6f
		style = Paint.Style.STROKE
		pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
	}
	private val selectionFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = 0x24339DFF
		style = Paint.Style.FILL
	}
	private val selectionStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = 0xFF339DFF.toInt()
		strokeWidth = 2.5f * context.resources.displayMetrics.density
		style = Paint.Style.STROKE
	}
	private val selRect = RectF()

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		val usableW = (width - canvasPaddingLeft - canvasPaddingRight).toFloat()
		val usableH = (height - canvasPaddingTop - canvasPaddingBottom).toFloat()
		if(usableW <= 1f || usableH <= 1f)
			return

		if(showGrid)
		{
			val steps = 20
			for(i in 1 until steps)
			{
				val frac = i.toFloat() / steps
				val x = canvasPaddingLeft + usableW * frac
				val y = canvasPaddingTop + usableH * frac
				val paint = if(i == steps / 2) centerLinePaint else gridPaint
				canvas.drawLine(x, canvasPaddingTop.toFloat(), x, canvasPaddingTop + usableH, paint)
				canvas.drawLine(canvasPaddingLeft.toFloat(), y, canvasPaddingLeft + usableW, y, paint)
			}
		}

		val sel = selectedView
		if(sel != null && sel.visibility == VISIBLE && sel.width > 0 && sel.height > 0)
		{
			val pad = 4f * resources.displayMetrics.density
			selRect.set(
				sel.left - pad,
				sel.top - pad,
				sel.right + pad,
				sel.bottom + pad
			)
			val corner = 12f * resources.displayMetrics.density
			canvas.drawRoundRect(selRect, corner, corner, selectionFillPaint)
			canvas.drawRoundRect(selRect, corner, corner, selectionStrokePaint)
		}
	}
}

abstract class TouchControlsFragment : Fragment()
{
	protected var ownControllerState = ControllerState()
		set(value)
		{
			val diff = field != value
			field = value
			if(diff)
				_ownControllerStateFlow.value = ownControllerState
		}

	protected val _ownControllerStateFlow = MutableStateFlow(ControllerState())

	// Proxy to delay attaching to the touchpadView until it's available.
	// Starts emitting ownControllerState, then switches to combined flow when touchpad is ready.
	protected val _controllerStateSource = MutableStateFlow<Flow<ControllerState>>(_ownControllerStateFlow)

	@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
	val controllerState: Flow<ControllerState> get() =
		_controllerStateSource.flatMapLatest { it }

	var onScreenControlsEnabled: LiveData<Boolean>? = null
	var gamepadDisplayMode: String = "always"
	protected var controlsEnabled = true

	fun refreshControlsVisibility()
	{
		view?.let { updateControlsVisibility(it) }
	}

	protected fun updateControlsVisibility(view: View)
	{
		val hasGamepad = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
			.any { PhysicalControllerMappings.isController(it) }
		val mode = if(hasGamepad) gamepadDisplayMode else "always"
		val shouldShow = controlsEnabled && (!hasGamepad || mode != "hide")
		view.visibility = if(shouldShow) View.VISIBLE else View.GONE
		view.alpha = if(mode == "dim") 0.45f else 1.0f
	}
}

class DefaultTouchControlsFragment : TouchControlsFragment()
{
	private var _binding: FragmentControlsBinding? = null
	private val binding get() = _binding!!

	private val layoutStore by lazy { ControlLayoutStore(requireContext()) }
	private var profiles = mutableListOf<ControlLayoutProfile>()
	private var activeProfile: ControlLayoutProfile = ControlCatalog.defaultProfile()

	private var editing = false
	private var selectedControlId: String? = null

	private var gridOverlay: EditorGridOverlay? = null
	private var topEditBar: View? = null
	private var bottomSelectedBar: View? = null
	private var profileChipButton: TextView? = null
	private var gridChipButton: TextView? = null
	private var globalOpacitySeekBar: SeekBar? = null

	private val controlViews: Map<String, View>
		get() = mapOf(
			"dpad" to binding.dpadView,
			"cross" to binding.crossButtonView,
			"circle" to binding.moonButtonView,
			"triangle" to binding.pyramidButtonView,
			"square" to binding.boxButtonView,
			"l1" to binding.l1ButtonView,
			"l2" to binding.l2ButtonView,
			"r1" to binding.r1ButtonView,
			"r2" to binding.r2ButtonView,
			"l3" to binding.l3ButtonView,
			"r3" to binding.r3ButtonView,
			"options" to binding.optionsButtonView,
			"share" to binding.shareButtonView,
			"ps" to binding.psButtonView,
			"touchpad" to binding.touchpadView,
			"left_stick" to binding.leftAnalogStickView,
			"right_stick" to binding.rightAnalogStickView
		)

	private val importLayoutLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
		if(uri != null)
			importLayoutFromUri(uri)
	}

	private val exportLayoutLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
		if(uri != null)
			exportLayoutToUri(uri)
	}

	private val canvasLayoutChangeListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
		if(l != ol || t != ot || r != or || b != ob)
		{
			applyLayoutToViews()
		}
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		FragmentControlsBinding.inflate(inflater, container, false).let {
			_binding = it
			_controllerStateSource.value =
				combine(_ownControllerStateFlow, binding.touchpadView.controllerState) { a, b -> a or b }
			it.root
		}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?)
	{
		super.onViewCreated(view, savedInstanceState)

		configureControlVisuals()
		wireControllerCallbacks()
		installSafeAreaInsets(binding.controlsCanvas)
		binding.controlsCanvas.addOnLayoutChangeListener(canvasLayoutChangeListener)

		loadProfilesFromStore()
		binding.controlsCanvas.post {
			if(_binding != null)
				applyLayoutToViews()
		}

		onScreenControlsEnabled?.observe(viewLifecycleOwner, Observer {
			controlsEnabled = it
			updateControlsVisibility(view)
		})
	}

	override fun onResume()
	{
		super.onResume()
		view?.let { updateControlsVisibility(it) }
		if(_binding != null)
			applyLayoutToViews()
	}

	override fun onDestroyView()
	{
		_binding?.controlsCanvas?.removeOnLayoutChangeListener(canvasLayoutChangeListener)
		removeEditorChrome()
		editing = false
		selectedControlId = null
		_binding = null
		super.onDestroyView()
	}

	private fun configureControlVisuals()
	{
		binding.crossButtonView.buttonStyle = ButtonView.ButtonStyle.CROSS
		binding.moonButtonView.buttonStyle = ButtonView.ButtonStyle.CIRCLE
		binding.pyramidButtonView.buttonStyle = ButtonView.ButtonStyle.TRIANGLE
		binding.boxButtonView.buttonStyle = ButtonView.ButtonStyle.SQUARE
		binding.l1ButtonView.buttonStyle = ButtonView.ButtonStyle.L1
		binding.r1ButtonView.buttonStyle = ButtonView.ButtonStyle.R1
		binding.l2ButtonView.buttonStyle = ButtonView.ButtonStyle.L2
		binding.r2ButtonView.buttonStyle = ButtonView.ButtonStyle.R2
		binding.l3ButtonView.buttonStyle = ButtonView.ButtonStyle.L3
		binding.r3ButtonView.buttonStyle = ButtonView.ButtonStyle.R3
		binding.shareButtonView.buttonStyle = ButtonView.ButtonStyle.SHARE
		binding.optionsButtonView.buttonStyle = ButtonView.ButtonStyle.OPTIONS
		binding.psButtonView.buttonStyle = ButtonView.ButtonStyle.PS
		binding.leftAnalogStickView.stickLabel = "L"
		binding.rightAnalogStickView.stickLabel = "R"
	}

	private fun wireControllerCallbacks()
	{
		binding.dpadView.stateChangeCallback = this::dpadStateChanged
		binding.crossButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_CROSS)
		binding.moonButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_MOON)
		binding.pyramidButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_PYRAMID)
		binding.boxButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_BOX)
		binding.l1ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_L1)
		binding.r1ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_R1)
		binding.l3ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_L3)
		binding.r3ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_R3)
		binding.optionsButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_OPTIONS)
		binding.shareButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_SHARE)
		binding.psButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_PS)
		binding.l2ButtonView.buttonPressedCallback = { ownControllerState = ownControllerState.copy().apply { l2State = if(it) 255U else 0U } }
		binding.r2ButtonView.buttonPressedCallback = { ownControllerState = ownControllerState.copy().apply { r2State = if(it) 255U else 0U } }

		val quantizeStick = { f: Float -> (Short.MAX_VALUE * f).toInt().toShort() }
		binding.leftAnalogStickView.stateChangedCallback = {
			ownControllerState = ownControllerState.copy().apply {
				leftX = quantizeStick(it.x)
				leftY = quantizeStick(it.y)
			}
		}
		binding.rightAnalogStickView.stateChangedCallback = {
			ownControllerState = ownControllerState.copy().apply {
				rightX = quantizeStick(it.x)
				rightY = quantizeStick(it.y)
			}
		}
	}

	private fun installSafeAreaInsets(canvas: View)
	{
		ViewCompat.setOnApplyWindowInsetsListener(canvas) { v, insets ->
			val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
			v.setPadding(cutout.left, cutout.top, cutout.right, cutout.bottom)
			applyLayoutToViews()
			insets
		}
		ViewCompat.requestApplyInsets(canvas)
	}

	private fun loadProfilesFromStore()
	{
		profiles = layoutStore.profiles()
		if(profiles.none { it.name == "Padrão" })
			profiles.add(0, ControlCatalog.defaultProfile())
		val desired = layoutStore.activeName()
		activeProfile = (profiles.firstOrNull { it.name == desired } ?: profiles.first()).ensureComplete()
	}

	private fun persistProfiles()
	{
		layoutStore.save(profiles, activeProfile.name)
	}

	/**
	 * Deterministic, drift-free layout pass: computes exact pixel size and position
	 * from normalized (cx, cy, scale) without ever mutating saved coordinates.
	 */
	private fun applyLayoutToViews()
	{
		val b = _binding ?: return
		val canvas = b.controlsCanvas
		val totalW = canvas.width
		val totalH = canvas.height
		if(totalW <= 0 || totalH <= 0)
			return

		val padL = canvas.paddingLeft
		val padT = canvas.paddingTop
		val padR = canvas.paddingRight
		val padB = canvas.paddingBottom
		val usableW = (totalW - padL - padR).coerceAtLeast(1)
		val usableH = (totalH - padT - padB).coerceAtLeast(1)
		val density = resources.displayMetrics.density

		// Fit base dp sizes proportionally on very compact screens so buttons never collide
		val screenScale = (minOf(usableW / (760f * density), usableH / (380f * density))).coerceIn(0.75f, 1.25f)

		val profile = activeProfile.ensureComplete()
		val views = controlViews

		for(spec in ControlCatalog.all)
		{
			val control = views[spec.id] ?: continue
			val item = profile.items[spec.id] ?: continue
			item.sanitize()

			control.visibility = if(item.visible) View.VISIBLE else View.GONE
			control.alpha = (profile.opacity / 100f) * (item.opacity / 100f)

			val wPx = (spec.baseWidthDp * density * screenScale * item.scale).roundToInt().coerceIn(dp(24), usableW)
			val hPx = (spec.baseHeightDp * density * screenScale * item.scale).roundToInt().coerceIn(dp(24), usableH)

			val rawLeft = (padL + item.cx * usableW - wPx * 0.5f).roundToInt()
			val rawTop = (padT + item.cy * usableH - hPx * 0.5f).roundToInt()
			val clampedLeft = rawLeft.coerceIn(padL, (padL + usableW - wPx).coerceAtLeast(padL))
			val clampedTop = rawTop.coerceIn(padT, (padT + usableH - hPx).coerceAtLeast(padT))

			val lp = (control.layoutParams as? FrameLayout.LayoutParams)
				?: FrameLayout.LayoutParams(wPx, hPx)
			lp.width = wPx
			lp.height = hPx
			lp.gravity = Gravity.TOP or Gravity.START
			lp.leftMargin = clampedLeft - padL
			lp.topMargin = clampedTop - padT
			control.translationX = 0f
			control.translationY = 0f
			control.layoutParams = lp
		}

		gridOverlay?.apply {
			canvasPaddingLeft = padL
			canvasPaddingTop = padT
			canvasPaddingRight = padR
			canvasPaddingBottom = padB
			showGrid = editing && activeProfile.snapToGrid
			selectedView = selectedControlId?.let { views[it] }
			invalidate()
		}
	}

	/** Opens the layout manager/editor from the stream overlay. */
	fun openControlLayoutEditor()
	{
		if(!isAdded)
			return
		openProfileManagerDialog()
	}

	fun enterEditMode()
	{
		if(editing || _binding == null)
			return
		if(binding.controlsCanvas.width == 0 || binding.controlsCanvas.height == 0)
		{
			binding.controlsCanvas.post { enterEditMode() }
			return
		}

		editing = true
		selectedControlId = null

		installEditorChrome()
		installDragListeners()
		applyLayoutToViews()

		Toast.makeText(requireContext(), R.string.touch_editor_hint, Toast.LENGTH_SHORT).show()
	}

	private fun exitEditMode()
	{
		persistProfiles()
		editing = false
		selectedControlId = null
		controlViews.values.forEach { it.setOnTouchListener(null) }
		removeEditorChrome()
		applyLayoutToViews()
		if(activity is com.metallic.chiaki.settings.TouchControlsEditorActivity)
		{
			activity?.finish()
		}
	}

	private fun installDragListeners()
	{
		val views = controlViews
		for((id, control) in views)
		{
			control.setOnTouchListener { target, event ->
				if(!editing)
					return@setOnTouchListener false

				val canvas = binding.controlsCanvas
				val usableW = (canvas.width - canvas.paddingLeft - canvas.paddingRight).coerceAtLeast(1).toFloat()
				val usableH = (canvas.height - canvas.paddingTop - canvas.paddingBottom).coerceAtLeast(1).toFloat()

				when(event.actionMasked)
				{
					MotionEvent.ACTION_DOWN ->
					{
						selectControl(id)
						val item = activeProfile.items[id] ?: return@setOnTouchListener true
						target.setTag(
							R.id.virtual_control_edit_touch,
							floatArrayOf(event.rawX, event.rawY, item.cx, item.cy)
						)
						true
					}
					MotionEvent.ACTION_MOVE ->
					{
						val data = target.getTag(R.id.virtual_control_edit_touch) as? FloatArray
							?: return@setOnTouchListener true
						val item = activeProfile.items[id] ?: return@setOnTouchListener true

						val dxNorm = (event.rawX - data[0]) / usableW
						val dyNorm = (event.rawY - data[1]) / usableH
						var newCx = (data[2] + dxNorm).coerceIn(0.02f, 0.98f)
						var newCy = (data[3] + dyNorm).coerceIn(0.02f, 0.98f)

						if(activeProfile.snapToGrid)
						{
							newCx = (newCx / GRID_STEP).roundToInt() * GRID_STEP
							newCy = (newCy / GRID_STEP).roundToInt() * GRID_STEP
						}

						item.cx = newCx.coerceIn(0.02f, 0.98f)
						item.cy = newCy.coerceIn(0.02f, 0.98f)
						applyLayoutToViews()
						true
					}
					MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
					{
						persistProfiles()
						true
					}
					else -> true
				}
			}
		}

		// Tap empty background to clear selection
		binding.controlsBackgroundView.setOnTouchListener { _, event ->
			if(editing && event.actionMasked == MotionEvent.ACTION_DOWN)
			{
				selectControl(null)
			}
			true
		}
	}

	private fun installEditorChrome()
	{
		removeEditorChrome()

		val root = binding.controlsRoot
		val overlay = EditorGridOverlay(requireContext()).apply {
			showGrid = activeProfile.snapToGrid
			importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
		}
		// Place grid overlay right above background and behind controls
		root.addView(overlay, 1, FrameLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.MATCH_PARENT
		))
		gridOverlay = overlay

		// Floating top toolbar
		val barContent = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(10), dp(6), dp(10), dp(6))
		}

		val profileBtn = makePillButton(getString(R.string.touch_editor_profile_chip, activeProfile.name)) {
			openProfileManagerDialog()
		}
		profileChipButton = profileBtn
		barContent.addView(profileBtn)

		val gridBtn = makePillButton(gridButtonLabel()) {
			activeProfile.snapToGrid = !activeProfile.snapToGrid
			gridChipButton?.text = gridButtonLabel()
			gridOverlay?.showGrid = activeProfile.snapToGrid
			persistProfiles()
		}
		gridChipButton = gridBtn
		barContent.addView(gridBtn, pillLayoutParams())

		val visibilityBtn = makePillButton(getString(R.string.touch_editor_visibility)) {
			openVisibilityDialog()
		}
		barContent.addView(visibilityBtn, pillLayoutParams())

		val opacityLabel = TextView(requireContext()).apply {
			text = getString(R.string.touch_editor_opacity_short)
			setTextColor(0xCCDFE9F7.toInt())
			textSize = 12f
			setPadding(dp(8), 0, dp(4), 0)
		}
		barContent.addView(opacityLabel)

		val opacitySeek = SeekBar(requireContext()).apply {
			max = 90
			progress = (activeProfile.opacity - 10).coerceIn(0, 90)
			setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean)
				{
					if(!fromUser) return
					activeProfile.opacity = (value + 10).coerceIn(10, 100)
					applyLayoutToViews()
				}
				override fun onStartTrackingTouch(seekBar: SeekBar?) {}
				override fun onStopTrackingTouch(seekBar: SeekBar?) { persistProfiles() }
			})
		}
		globalOpacitySeekBar = opacitySeek
		barContent.addView(opacitySeek, LinearLayout.LayoutParams(dp(104), dp(36)))

		val doneBtn = makePillButton(getString(R.string.touch_editor_done), accent = true) {
			exitEditMode()
		}
		barContent.addView(doneBtn, pillLayoutParams())

		val scroll = HorizontalScrollView(requireContext()).apply {
			isHorizontalScrollBarEnabled = false
			background = makeFloatingBarBackground()
			addView(barContent)
		}

		val topLp = FrameLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT,
			ViewGroup.LayoutParams.WRAP_CONTENT,
			Gravity.TOP or Gravity.CENTER_HORIZONTAL
		).apply {
			topMargin = dp(10)
			marginStart = dp(12)
			marginEnd = dp(12)
		}
		root.addView(scroll, topLp)
		topEditBar = scroll
	}

	private fun removeEditorChrome()
	{
		val root = _binding?.controlsRoot ?: return
		gridOverlay?.let { root.removeView(it) }
		topEditBar?.let { root.removeView(it) }
		bottomSelectedBar?.let { root.removeView(it) }
		gridOverlay = null
		topEditBar = null
		bottomSelectedBar = null
		profileChipButton = null
		gridChipButton = null
		globalOpacitySeekBar = null
		_binding?.controlsBackgroundView?.setOnTouchListener(null)
	}

	private fun selectControl(id: String?)
	{
		selectedControlId = id
		gridOverlay?.selectedView = id?.let { controlViews[it] }
		rebuildSelectedBar()
	}

	private fun rebuildSelectedBar()
	{
		val root = _binding?.controlsRoot ?: return
		bottomSelectedBar?.let { root.removeView(it) }
		bottomSelectedBar = null

		val id = selectedControlId ?: return
		if(!editing)
			return
		val spec = ControlCatalog.byId[id] ?: return
		val item = activeProfile.items[id] ?: return

		val bar = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(10), dp(6), dp(10), dp(6))
		}

		val title = TextView(requireContext()).apply {
			text = spec.displayName
			setTextColor(0xFF66B8FF.toInt())
			textSize = 13f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setPadding(dp(4), 0, dp(8), 0)
		}
		bar.addView(title)

		val sizeLabel = TextView(requireContext()).apply {
			text = getString(R.string.touch_editor_size)
			setTextColor(0xCCDFE9F7.toInt())
			textSize = 12f
		}
		bar.addView(sizeLabel)

		val scaleRange = CONTROL_MAX_SCALE - CONTROL_MIN_SCALE
		val sizeSeek = SeekBar(requireContext()).apply {
			max = 100
			progress = (((item.scale - CONTROL_MIN_SCALE) / scaleRange) * 100f).roundToInt().coerceIn(0, 100)
			setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean)
				{
					if(!fromUser) return
					item.scale = CONTROL_MIN_SCALE + scaleRange * (value / 100f)
					applyLayoutToViews()
				}
				override fun onStartTrackingTouch(seekBar: SeekBar?) {}
				override fun onStopTrackingTouch(seekBar: SeekBar?) { persistProfiles() }
			})
		}
		bar.addView(sizeSeek, LinearLayout.LayoutParams(dp(110), dp(36)))

		val opacityLabel = TextView(requireContext()).apply {
			text = getString(R.string.touch_editor_button_opacity)
			setTextColor(0xCCDFE9F7.toInt())
			textSize = 12f
		}
		bar.addView(opacityLabel)

		val opacitySeek = SeekBar(requireContext()).apply {
			max = 90
			progress = (item.opacity - 10).coerceIn(0, 90)
			setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean)
				{
					if(!fromUser) return
					item.opacity = (value + 10).coerceIn(10, 100)
					applyLayoutToViews()
				}
				override fun onStartTrackingTouch(seekBar: SeekBar?) {}
				override fun onStopTrackingTouch(seekBar: SeekBar?) { persistProfiles() }
			})
		}
		bar.addView(opacitySeek, LinearLayout.LayoutParams(dp(96), dp(36)))

		val hideBtn = makePillButton(getString(R.string.touch_editor_hide_button)) {
			item.visible = false
			persistProfiles()
			selectControl(null)
			applyLayoutToViews()
		}
		bar.addView(hideBtn, pillLayoutParams())

		val resetBtn = makePillButton(getString(R.string.touch_editor_reset_button)) {
			activeProfile.items[id] = ControlLayoutItem(spec.defaultCx, spec.defaultCy, 1.0f, 100, true)
			persistProfiles()
			applyLayoutToViews()
			rebuildSelectedBar()
		}
		bar.addView(resetBtn, pillLayoutParams())

		val scroll = HorizontalScrollView(requireContext()).apply {
			isHorizontalScrollBarEnabled = false
			background = makeFloatingBarBackground()
			addView(bar)
		}
		val bottomLp = FrameLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT,
			ViewGroup.LayoutParams.WRAP_CONTENT,
			Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
		).apply {
			bottomMargin = dp(10)
			marginStart = dp(12)
			marginEnd = dp(12)
		}
		root.addView(scroll, bottomLp)
		bottomSelectedBar = scroll
	}

	private fun openVisibilityDialog()
	{
		val specs = ControlCatalog.all
		val labels = specs.map { it.displayName }.toTypedArray()
		val checked = BooleanArray(specs.size) { idx ->
			activeProfile.items[specs[idx].id]?.visible ?: true
		}

		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.touch_editor_visibility_title)
			.setMultiChoiceItems(labels, checked) { _, which, isChecked ->
				val spec = specs[which]
				activeProfile.items[spec.id]?.visible = isChecked
				if(!isChecked && selectedControlId == spec.id)
					selectControl(null)
				applyLayoutToViews()
			}
			.setNeutralButton(R.string.touch_editor_show_all) { _, _ ->
				activeProfile.items.values.forEach { it.visible = true }
				persistProfiles()
				applyLayoutToViews()
			}
			.setPositiveButton(android.R.string.ok) { _, _ ->
				persistProfiles()
				applyLayoutToViews()
			}
			.show()
	}

	private fun openProfileManagerDialog()
	{
		val actions = mutableListOf<Pair<String, () -> Unit>>()

		if(!editing)
		{
			actions.add(getString(R.string.touch_editor_action_edit_current) to { enterEditMode() })
		}
		actions.add(getString(R.string.touch_editor_action_switch_profile, activeProfile.name) to { openSwitchProfileDialog() })
		actions.add(getString(R.string.touch_editor_action_new_profile) to { openCreateProfileDialog() })
		actions.add(getString(R.string.touch_editor_action_import_json) to {
			importLayoutLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
		})
		actions.add(getString(R.string.touch_editor_action_export_json) to {
			val safeName = activeProfile.name.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifBlank { "layout" }
			exportLayoutLauncher.launch("kagami4x_layout_${safeName}.json")
		})
		if(activeProfile.name != "Padrão")
		{
			actions.add(getString(R.string.touch_editor_action_rename_profile) to { openRenameProfileDialog() })
			actions.add(getString(R.string.touch_editor_action_delete_profile) to { confirmDeleteActiveProfile() })
		}
		actions.add(getString(R.string.touch_editor_action_restore_default) to { restoreActiveToDefault() })

		MaterialAlertDialogBuilder(requireContext())
			.setTitle(getString(R.string.touch_editor_manager_title, activeProfile.name))
			.setItems(actions.map { it.first }.toTypedArray()) { _, which ->
				actions[which].second.invoke()
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun openSwitchProfileDialog()
	{
		val labels = profiles.map { p ->
			if(p.name == activeProfile.name) "✓ ${p.name}" else p.name
		}.toTypedArray()

		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.touch_editor_switch_title)
			.setItems(labels) { _, which ->
				activeProfile = profiles[which].ensureComplete()
				persistProfiles()
				refreshEditorBarState()
				applyLayoutToViews()
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun openCreateProfileDialog()
	{
		val templates = arrayOf(
			getString(R.string.touch_editor_template_default),
			getString(R.string.touch_editor_template_current),
			getString(R.string.touch_editor_template_2d_rhythm)
		)
		var selectedTemplate = 0

		val container = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), 0)
		}
		val input = EditText(requireContext()).apply {
			hint = getString(R.string.touch_editor_profile_name_hint)
		}
		container.addView(input)

		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.touch_editor_action_new_profile)
			.setSingleChoiceItems(templates, 0) { _, which -> selectedTemplate = which }
			.setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.touch_editor_create) { _, _ ->
				val rawName = input.text.toString().trim().ifBlank { "Layout ${profiles.size + 1}" }
				val uniqueName = makeUniqueProfileName(rawName)
				val created = when(selectedTemplate)
				{
					1 -> activeProfile.deepCopy(uniqueName)
					2 -> ControlCatalog.preset2DRhythm(uniqueName)
					else -> ControlCatalog.defaultProfile(uniqueName)
				}
				profiles.add(created)
				activeProfile = created
				persistProfiles()
				refreshEditorBarState()
				applyLayoutToViews()
				if(!editing)
					enterEditMode()
			}
			.show()
	}

	private fun openRenameProfileDialog()
	{
		val input = EditText(requireContext()).apply {
			setText(activeProfile.name)
			setSelection(text.length)
		}
		val container = FrameLayout(requireContext()).apply {
			setPadding(dp(20), dp(12), dp(20), 0)
			addView(input)
		}
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.touch_editor_action_rename_profile)
			.setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				val newName = input.text.toString().trim()
				if(newName.isNotEmpty() && newName != "Padrão")
				{
					activeProfile.name = makeUniqueProfileName(newName, exclude = activeProfile)
					persistProfiles()
					refreshEditorBarState()
				}
			}
			.show()
	}

	private fun confirmDeleteActiveProfile()
	{
		val target = activeProfile
		if(target.name == "Padrão")
			return
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.touch_editor_action_delete_profile)
			.setMessage(getString(R.string.touch_editor_delete_confirm, target.name))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				profiles.remove(target)
				activeProfile = (profiles.firstOrNull { it.name == "Padrão" } ?: ControlCatalog.defaultProfile().also { profiles.add(0, it) }).ensureComplete()
				persistProfiles()
				refreshEditorBarState()
				applyLayoutToViews()
			}
			.show()
	}

	private fun restoreActiveToDefault()
	{
		val fresh = ControlCatalog.defaultItems()
		activeProfile.items.clear()
		activeProfile.items.putAll(fresh)
		activeProfile.opacity = 80
		activeProfile.snapToGrid = true
		persistProfiles()
		refreshEditorBarState()
		applyLayoutToViews()
		Toast.makeText(requireContext(), R.string.touch_editor_restored_toast, Toast.LENGTH_SHORT).show()
	}

	private fun importLayoutFromUri(uri: Uri)
	{
		try
		{
			val content = requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
				?: throw IllegalStateException("Cannot read file")
			val imported = ControlLayoutStore.importProfileJson(content)
			imported.name = makeUniqueProfileName(imported.name)
			profiles.add(imported)
			activeProfile = imported
			persistProfiles()
			refreshEditorBarState()
			applyLayoutToViews()
			Toast.makeText(requireContext(), getString(R.string.touch_editor_import_success, imported.name), Toast.LENGTH_LONG).show()
		}
		catch(e: Exception)
		{
			Toast.makeText(requireContext(), getString(R.string.touch_editor_import_failed, e.message ?: "JSON inválido"), Toast.LENGTH_LONG).show()
		}
	}

	private fun exportLayoutToUri(uri: Uri)
	{
		try
		{
			val json = ControlLayoutStore.exportProfileJson(activeProfile)
			requireContext().contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
				?: throw IllegalStateException("Cannot open file for writing")
			Toast.makeText(requireContext(), getString(R.string.touch_editor_export_success, activeProfile.name), Toast.LENGTH_LONG).show()
		}
		catch(e: Exception)
		{
			Toast.makeText(requireContext(), getString(R.string.touch_editor_export_failed, e.message ?: "Erro"), Toast.LENGTH_LONG).show()
		}
	}

	private fun makeUniqueProfileName(base: String, exclude: ControlLayoutProfile? = null): String
	{
		val clean = base.trim().ifBlank { "Layout" }
		if(profiles.none { it !== exclude && it.name.equals(clean, ignoreCase = true) })
			return clean
		var suffix = 2
		while(profiles.any { it !== exclude && it.name.equals("$clean ($suffix)", ignoreCase = true) })
			suffix++
		return "$clean ($suffix)"
	}

	private fun refreshEditorBarState()
	{
		profileChipButton?.text = getString(R.string.touch_editor_profile_chip, activeProfile.name)
		gridChipButton?.text = gridButtonLabel()
		globalOpacitySeekBar?.progress = (activeProfile.opacity - 10).coerceIn(0, 90)
		gridOverlay?.showGrid = editing && activeProfile.snapToGrid
		rebuildSelectedBar()
	}

	private fun gridButtonLabel(): String =
		getString(if(activeProfile.snapToGrid) R.string.touch_editor_grid_on else R.string.touch_editor_grid_off)

	private fun makeFloatingBarBackground(): GradientDrawable = GradientDrawable().apply {
		cornerRadius = dp(18).toFloat()
		setColor(0xE00C1322.toInt())
		setStroke(dp(1), 0x55339DFF)
	}

	private fun makePillButton(label: String, accent: Boolean = false, onClick: () -> Unit): TextView =
		TextView(requireContext()).apply {
			text = label
			textSize = 12.5f
			setTextColor(Color.WHITE)
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			gravity = Gravity.CENTER
			setPadding(dp(12), dp(7), dp(12), dp(7))
			background = GradientDrawable().apply {
				cornerRadius = dp(14).toFloat()
				setColor(if(accent) 0xFF0070D1.toInt() else 0xFF1A2538.toInt())
				setStroke(dp(1), if(accent) 0xFF5CA8FF.toInt() else 0x44FFFFFF)
			}
			isClickable = true
			isFocusable = true
			setOnClickListener { onClick() }
		}

	private fun pillLayoutParams(): LinearLayout.LayoutParams =
		LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
			marginStart = dp(6)
		}

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

	private fun dpadStateChanged(direction: DPadView.Direction?)
	{
		ownControllerState = ownControllerState.copy().apply {
			buttons = ((buttons
					and ControllerState.BUTTON_DPAD_LEFT.inv()
					and ControllerState.BUTTON_DPAD_RIGHT.inv()
					and ControllerState.BUTTON_DPAD_UP.inv()
					and ControllerState.BUTTON_DPAD_DOWN.inv())
				or when(direction)
				{
					DPadView.Direction.UP -> ControllerState.BUTTON_DPAD_UP
					DPadView.Direction.DOWN -> ControllerState.BUTTON_DPAD_DOWN
					DPadView.Direction.LEFT -> ControllerState.BUTTON_DPAD_LEFT
					DPadView.Direction.RIGHT -> ControllerState.BUTTON_DPAD_RIGHT
					DPadView.Direction.LEFT_UP -> ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_UP
					DPadView.Direction.LEFT_DOWN -> ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_DOWN
					DPadView.Direction.RIGHT_UP -> ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_UP
					DPadView.Direction.RIGHT_DOWN -> ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN
					null -> 0U
				})
		}
	}

	private fun buttonStateChanged(buttonMask: UInt) = { pressed: Boolean ->
		ownControllerState = ownControllerState.copy().apply {
			buttons = if(pressed) buttons or buttonMask else buttons and buttonMask.inv()
		}
	}
}

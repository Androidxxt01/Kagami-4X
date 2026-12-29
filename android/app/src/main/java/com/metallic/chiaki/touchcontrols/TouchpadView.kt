// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.metallic.chiaki.R
import com.metallic.chiaki.lib.ControllerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

class TouchpadView @JvmOverloads constructor(
	context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr)
{
	companion object
	{
		private const val BUTTON_PRESS_MAX_MOVE_DIST_DP = 32.0f
		private const val SHORT_BUTTON_PRESS_DURATION_MS = 200L
		private const val BUTTON_HOLD_DELAY_MS = 500L
	}

	private val haptics = ButtonHaptics(context)

	private val drawableIdle: Drawable?
	private val drawablePressed: Drawable?

	private val state: ControllerState = ControllerState()

	inner class Touch(
		val stateId: UByte,
		private val startX: Float,
		private val startY: Float)
	{
		var lifted = false // will be true but touch still in list when only relevant for short touch
		private var maxDist: Float = 0.0f
		val moveInsignificant: Boolean get() = maxDist < BUTTON_PRESS_MAX_MOVE_DIST_DP

		fun onMove(x: Float, y: Float)
		{
			val d = (Vector(x, y) - Vector(startX, startY)).length / resources.displayMetrics.density
			maxDist = max(d, maxDist)
		}

		val startButtonHoldRunnable = Runnable {
			if(!moveInsignificant || buttonHeld)
				return@Runnable
			haptics.trigger(true)
			state.buttons = state.buttons or ControllerState.BUTTON_TOUCHPAD
			buttonHeld = true
			triggerStateChanged()
		}
	}
	private val pointerTouches = mutableMapOf<Int, Touch>()

	private val _controllerState = MutableStateFlow(state.deepCopy())
	val controllerState: StateFlow<ControllerState> get() = _controllerState.asStateFlow()

	private var shortPressingTouches = listOf<Touch>()
	private val shortButtonPressLiftRunnable = Runnable {
		state.buttons = state.buttons and ControllerState.BUTTON_TOUCHPAD.inv()
		shortPressingTouches.forEach {
			state.stopTouch(it.stateId)
		}
		shortPressingTouches = listOf()
		triggerStateChanged()
	}

	private var buttonHeld = false

	init
	{
		context.theme.obtainStyledAttributes(attrs, R.styleable.TouchpadView, 0, 0).apply {
			drawableIdle = getDrawable(R.styleable.TouchpadView_drawableIdle)
			drawablePressed = getDrawable(R.styleable.TouchpadView_drawablePressed)
			recycle()
		}
		isClickable = true
	}

	override fun onDetachedFromWindow()
	{
		super.onDetachedFromWindow()
		cancelAllTouches()
	}

	private val padFillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
		style = android.graphics.Paint.Style.FILL
	}
	private val padStrokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
		style = android.graphics.Paint.Style.STROKE
	}
	private val padRect = android.graphics.RectF()

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		val w = (width - paddingLeft - paddingRight).toFloat()
		val h = (height - paddingTop - paddingBottom).toFloat()
		if(w <= 4f || h <= 4f)
			return

		val hasActiveTouch = pointerTouches.values.any { !it.lifted }
		val isClicked = (state.buttons and ControllerState.BUTTON_TOUCHPAD) != 0U
		val strokeW = (kotlin.math.min(w, h) * 0.03f).coerceIn(1.5f, 3.2f)
		val inset = strokeW * 0.75f
		padRect.set(paddingLeft + inset, paddingTop + inset, width - paddingRight - inset, height - paddingBottom - inset)
		val corner = kotlin.math.min(w, h) * 0.18f

		padFillPaint.color = when
		{
			isClicked -> 0x7A2997FF
			hasActiveTouch -> 0x5C1B3458
			else -> 0x480E1624
		}
		canvas.drawRoundRect(padRect, corner, corner, padFillPaint)

		padStrokePaint.strokeWidth = strokeW
		padStrokePaint.color = when
		{
			isClicked -> 0xFF66B8FF.toInt()
			hasActiveTouch -> 0xCC339DFF.toInt()
			else -> 0x55FFFFFF
		}
		canvas.drawRoundRect(padRect, corner, corner, padStrokePaint)

		// Subtle DualSense micro-dot grid in center
		padFillPaint.color = if(isClicked || hasActiveTouch) 0x88FFFFFF.toInt() else 0x33FFFFFF
		val dotR = (kotlin.math.min(w, h) * 0.022f).coerceIn(1.2f, 2.6f)
		val cols = 7
		val rows = 3
		val spanX = w * 0.44f
		val spanY = h * 0.34f
		val startX = paddingLeft + (w - spanX) * 0.5f
		val startY = paddingTop + (h - spanY) * 0.5f
		for(r in 0 until rows)
		{
			for(c in 0 until cols)
			{
				val dx = startX + spanX * (c.toFloat() / (cols - 1))
				val dy = startY + spanY * (r.toFloat() / (rows - 1))
				canvas.drawCircle(dx, dy, dotR, padFillPaint)
			}
		}
	}

	private fun touchX(event: MotionEvent, index: Int): UShort
	{
		if(width <= 0) return 0U
		val x = event.getX(index).coerceIn(0.0f, width.toFloat())
		return minOf((ControllerState.TOUCHPAD_WIDTH - 1u).toUShort(),
			(ControllerState.TOUCHPAD_WIDTH.toFloat() * x / width.toFloat()).toInt().toUShort())
	}

	private fun touchY(event: MotionEvent, index: Int): UShort
	{
		if(height <= 0) return 0U
		val y = event.getY(index).coerceIn(0.0f, height.toFloat())
		return minOf((ControllerState.TOUCHPAD_HEIGHT - 1u).toUShort(),
			(ControllerState.TOUCHPAD_HEIGHT.toFloat() * y / height.toFloat()).toInt().toUShort())
	}

	private fun cancelAllTouches()
	{
		pointerTouches.values.forEach {
			removeCallbacks(it.startButtonHoldRunnable)
			state.stopTouch(it.stateId)
		}
		pointerTouches.clear()
		removeCallbacks(shortButtonPressLiftRunnable)
		shortPressingTouches.forEach {
			state.stopTouch(it.stateId)
		}
		shortPressingTouches = listOf()
		buttonHeld = false
		state.buttons = state.buttons and ControllerState.BUTTON_TOUCHPAD.inv()
		triggerStateChanged()
	}

	override fun onTouchEvent(event: MotionEvent): Boolean
	{
		when(event.actionMasked)
		{
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
				state.startTouch(touchX(event, event.actionIndex), touchY(event, event.actionIndex))?.let {
					haptics.trigger()
					val touch = Touch(it, event.getX(event.actionIndex), event.getY(event.actionIndex))
					pointerTouches[event.getPointerId(event.actionIndex)] = touch
					if(!buttonHeld)
						postDelayed(touch.startButtonHoldRunnable, BUTTON_HOLD_DELAY_MS)
					triggerStateChanged()
				}
			}
			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
				pointerTouches.remove(event.getPointerId(event.actionIndex))?.let {
					removeCallbacks(it.startButtonHoldRunnable)
					when
					{
						buttonHeld ->
						{
							buttonHeld = false
							state.buttons = state.buttons and ControllerState.BUTTON_TOUCHPAD.inv()
							state.stopTouch(it.stateId)
						}
						it.moveInsignificant -> triggerShortButtonPress(it)
						else -> state.stopTouch(it.stateId)
					}
					triggerStateChanged()
				}
			}
			MotionEvent.ACTION_CANCEL -> {
				cancelAllTouches()
			}
			MotionEvent.ACTION_MOVE -> {
				val changed = pointerTouches.entries.fold(false) { acc, it ->
					val index = event.findPointerIndex(it.key)
					if(index < 0)
						acc
					else
					{
						it.value.onMove(event.getX(index), event.getY(index))
						state.setTouchPos(it.value.stateId, touchX(event, index), touchY(event, index)) || acc
					}
				}
				if(changed)
					triggerStateChanged()
			}
		}
		return true
	}

	private fun triggerShortButtonPress(touch: Touch)
	{
		shortPressingTouches = shortPressingTouches + listOf(touch)
		removeCallbacks(shortButtonPressLiftRunnable)
		state.buttons = state.buttons or ControllerState.BUTTON_TOUCHPAD
		postDelayed(shortButtonPressLiftRunnable, SHORT_BUTTON_PRESS_DURATION_MS)
	}

	private fun triggerStateChanged()
	{
		invalidate()
		_controllerState.value = state.deepCopy()
	}
}

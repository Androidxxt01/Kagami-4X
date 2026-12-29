// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Custom virtual touch button supporting multi-button combos (HOLD),
 * auto-hold latch (TOGGLE), and rapid-fire (TURBO).
 */
class MacroButtonView @JvmOverloads constructor(
	context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr)
{
	private val haptics = ButtonHaptics(context)
	private val turboHandler = Handler(Looper.getMainLooper())
	private var turboPhaseOn = false
	private var fingerDown = false
	private var toggleLatched = false

	var macroLabel: String = "MACRO"
		set(value) { field = value; invalidate() }

	var macroMode: MacroMode = MacroMode.HOLD
		set(value)
		{
			if(field != value)
			{
				resetState()
				field = value
				invalidate()
			}
		}

	var activeOutput: Boolean = false
		private set(value)
		{
			if(field != value)
			{
				field = value
				invalidate()
				stateChangedCallback?.invoke(value)
			}
		}

	var stateChangedCallback: ((Boolean) -> Unit)? = null

	private val turboRunnable = object : Runnable {
		override fun run()
		{
			if(!fingerDown || macroMode != MacroMode.TURBO)
				return
			turboPhaseOn = !turboPhaseOn
			activeOutput = turboPhaseOn
			turboHandler.postDelayed(this, 38L) // ~13 Hz rapid-fire
		}
	}

	private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
	private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		textAlign = Paint.Align.CENTER
		typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
	}
	private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		textAlign = Paint.Align.CENTER
		typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
	}
	private val rectF = RectF()

	init
	{
		isClickable = true
	}

	fun resetState()
	{
		fingerDown = false
		toggleLatched = false
		turboPhaseOn = false
		turboHandler.removeCallbacks(turboRunnable)
		activeOutput = false
	}

	override fun onDetachedFromWindow()
	{
		super.onDetachedFromWindow()
		resetState()
	}

	private fun accentColor(): Int = when(macroMode)
	{
		MacroMode.HOLD -> 0xFF33B5FF.toInt()
		MacroMode.TOGGLE -> 0xFFB388FF.toInt()
		MacroMode.TURBO -> 0xFFFFB74D.toInt()
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		val w = (width - paddingLeft - paddingRight).toFloat()
		val h = (height - paddingTop - paddingBottom).toFloat()
		if(w <= 4f || h <= 4f)
			return

		val cx = paddingLeft + w * 0.5f
		val cy = paddingTop + h * 0.5f
		val accent = accentColor()
		val isLit = activeOutput || toggleLatched
		val strokeW = (min(w, h) * 0.045f).coerceIn(1.8f, 4.0f)

		canvas.save()
		if(fingerDown)
			canvas.scale(0.94f, 0.94f, cx, cy)

		val inset = strokeW * 0.75f
		rectF.set(paddingLeft + inset, paddingTop + inset, width - paddingRight - inset, height - paddingBottom - inset)
		val corner = min(rectF.width(), rectF.height()) * 0.38f

		fillPaint.color = if(isLit) ((accent and 0x00FFFFFF) or 0x7A000000) else 0x8C101828.toInt()
		canvas.drawRoundRect(rectF, corner, corner, fillPaint)

		strokePaint.strokeWidth = strokeW
		strokePaint.color = if(isLit) accent else ((accent and 0x00FFFFFF) or 0xAA000000.toInt())
		canvas.drawRoundRect(rectF, corner, corner, strokePaint)

		val displayText = macroLabel.take(10)
		textPaint.textSize = (min(w / (displayText.length.coerceAtLeast(3) * 0.62f), h * 0.36f)).coerceIn(10f, 34f)
		textPaint.color = if(isLit) Color.WHITE else 0xF0EAF2FF.toInt()
		val fm = textPaint.fontMetrics
		val yOffset = if(macroMode != MacroMode.HOLD) -h * 0.06f else 0f
		canvas.drawText(displayText, cx, cy + yOffset - (fm.ascent + fm.descent) * 0.5f, textPaint)

		if(macroMode != MacroMode.HOLD)
		{
			val tag = if(macroMode == MacroMode.TURBO) "TURBO" else if(toggleLatched) "ON" else "LOCK"
			badgePaint.textSize = (h * 0.19f).coerceIn(8f, 16f)
			badgePaint.color = accent
			val bfm = badgePaint.fontMetrics
			canvas.drawText(tag, cx, cy + h * 0.25f - (bfm.ascent + bfm.descent) * 0.5f, badgePaint)
		}

		canvas.restore()
	}

	override fun onTouchEvent(event: MotionEvent): Boolean
	{
		when(event.actionMasked)
		{
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
			{
				fingerDown = true
				haptics.trigger()
				when(macroMode)
				{
					MacroMode.HOLD -> activeOutput = true
					MacroMode.TOGGLE ->
					{
						toggleLatched = !toggleLatched
						activeOutput = toggleLatched
					}
					MacroMode.TURBO ->
					{
						turboPhaseOn = true
						activeOutput = true
						turboHandler.removeCallbacks(turboRunnable)
						turboHandler.postDelayed(turboRunnable, 38L)
					}
				}
				invalidate()
			}
			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL ->
			{
				fingerDown = false
				when(macroMode)
				{
					MacroMode.HOLD -> activeOutput = false
					MacroMode.TOGGLE -> {} // keep latched state
					MacroMode.TURBO ->
					{
						turboHandler.removeCallbacks(turboRunnable)
						turboPhaseOn = false
						activeOutput = false
					}
				}
				invalidate()
			}
		}
		return true
	}
}

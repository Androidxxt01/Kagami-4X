// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.min

class AnalogStickView @JvmOverloads constructor(
	context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr)
{
	var radius: Float = 0f
		private set
	private var handleRadius: Float = 0f

	var stickLabel: String = ""
		set(value)
		{
			field = value
			invalidate()
		}

	var state = Vector(0f, 0f)
		private set(value)
		{
			field = value
			stateChangedCallback?.let { it(field) }
		}

	var stateChangedCallback: ((Vector) -> Unit)? = null

	private val touchTracker = TouchTracker().also {
		it.positionChangedCallback = this::updateState
	}

	private var center: Vector? = null
	private var handlePosition: Vector = Vector(0f, 0f)

	private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
	private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		textAlign = Paint.Align.CENTER
		typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int)
	{
		super.onSizeChanged(w, h, oldw, oldh)
		val minDim = min(w, h).toFloat().coerceAtLeast(1f)
		// Always proportional to actual view size — never drifts across rotations/resizes.
		radius = minDim * 0.28f
		handleRadius = minDim * 0.19f
		invalidate()
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		if(radius <= 1f || handleRadius <= 1f)
			return

		val activeCenter = center
		val drawCenter = activeCenter ?: Vector(width * 0.5f, height * 0.5f)
		val isActive = activeCenter != null

		val outerRadius = radius + handleRadius
		val strokeW = (outerRadius * 0.045f).coerceIn(1.6f, 3.8f)

		// Base ring
		fillPaint.color = if(isActive) 0x5A0F1A2E else 0x3D0E1624
		canvas.drawCircle(drawCenter.x, drawCenter.y, outerRadius, fillPaint)

		strokePaint.strokeWidth = strokeW
		strokePaint.color = if(isActive) 0xCC339DFF.toInt() else 0x5AFFFFFF
		canvas.drawCircle(drawCenter.x, drawCenter.y, outerRadius - strokeW * 0.5f, strokePaint)

		// Subtle inner guide ring
		strokePaint.strokeWidth = strokeW * 0.6f
		strokePaint.color = if(isActive) 0x44339DFF else 0x24FFFFFF
		canvas.drawCircle(drawCenter.x, drawCenter.y, radius * 0.62f, strokePaint)

		// Thumbstick cap
		val handleX = drawCenter.x + handlePosition.x * radius
		val handleY = drawCenter.y + handlePosition.y * radius

		fillPaint.color = if(isActive) 0xCC1E3A5F.toInt() else 0x9E141E30.toInt()
		canvas.drawCircle(handleX, handleY, handleRadius, fillPaint)

		// Concave inner rim
		strokePaint.strokeWidth = strokeW * 0.9f
		strokePaint.color = if(isActive) 0xFF66B8FF.toInt() else 0x8AFFFFFF.toInt()
		canvas.drawCircle(handleX, handleY, handleRadius - strokeW * 0.5f, strokePaint)

		strokePaint.strokeWidth = strokeW * 0.6f
		strokePaint.color = if(isActive) 0x55FFFFFF else 0x33FFFFFF
		canvas.drawCircle(handleX, handleY, handleRadius * 0.66f, strokePaint)

		if(stickLabel.isNotEmpty())
		{
			textPaint.textSize = (handleRadius * 0.82f).coerceIn(10f, 36f)
			textPaint.color = if(isActive) Color.WHITE else 0xB8DFE9F7.toInt()
			val fm = textPaint.fontMetrics
			canvas.drawText(stickLabel, handleX, handleY - (fm.ascent + fm.descent) * 0.5f, textPaint)
		}
	}

	private fun updateState(position: Vector?)
	{
		if(radius <= 0f)
			return

		if(position == null)
		{
			center = null
			state = Vector(0f, 0f)
			handlePosition = Vector(0f, 0f)
			invalidate()
			return
		}

		val outerRadius = radius + handleRadius
		val currentCenter = this.center ?: Vector(
			position.x.coerceIn(outerRadius, (width - outerRadius).coerceAtLeast(outerRadius)),
			position.y.coerceIn(outerRadius, (height - outerRadius).coerceAtLeast(outerRadius))
		)
		this.center = currentCenter

		val dir = position - currentCenter
		val length = dir.length
		if(length > 0f)
		{
			val strength = if(length > radius) 1.0f else length / radius
			val dirNormalized = dir / length
			handlePosition = dirNormalized * strength
			val dirBoxNormalized =
				if(abs(dirNormalized.x) > abs(dirNormalized.y))
					dirNormalized / abs(dirNormalized.x)
				else
					dirNormalized / abs(dirNormalized.y)
			state = dirBoxNormalized * strength
		}
		else
		{
			handlePosition = Vector(0f, 0f)
			state = Vector(0f, 0f)
		}

		invalidate()
	}

	override fun onTouchEvent(event: MotionEvent): Boolean
	{
		touchTracker.touchEvent(event)
		return true
	}
}

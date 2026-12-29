// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.min

class DPadView @JvmOverloads constructor(
	context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr)
{
	private val haptics = ButtonHaptics(context)

	enum class Direction {
		LEFT,
		RIGHT,
		UP,
		DOWN,
		LEFT_UP,
		RIGHT_UP,
		LEFT_DOWN,
		RIGHT_DOWN;

		val isDiagonal get() = when(this) {
			LEFT_UP, RIGHT_UP, LEFT_DOWN, RIGHT_DOWN -> true
			else -> false
		}
	}

	var state: Direction? = null
		private set

	var stateChangeCallback: ((Direction?) -> Unit)? = null

	/**
	 * Radius (as a fraction of the entire DPad Radius)
	 * to be used as a deadzone in the center on move events
	 */
	private val deadzoneRadius = 0.28f

	private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
	private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeJoin = Paint.Join.ROUND
	}
	private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
	private val armPath = Path()
	private val arrowPath = Path()

	private val touchTracker = TouchTracker().also {
		it.positionChangedCallback = this::updateState
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)

		val w = (width - paddingLeft - paddingRight).toFloat()
		val h = (height - paddingTop - paddingBottom).toFloat()
		val size = min(w, h)
		if(size <= 4f)
			return

		val cx = paddingLeft + w * 0.5f
		val cy = paddingTop + h * 0.5f
		val r = size * 0.48f
		val strokeW = (size * 0.022f).coerceIn(1.6f, 3.6f)

		// Subtle circular backing ring
		fillPaint.color = 0x420E1624
		canvas.drawCircle(cx, cy, r, fillPaint)
		strokePaint.color = 0x35FFFFFF
		strokePaint.strokeWidth = strokeW * 0.8f
		canvas.drawCircle(cx, cy, r - strokeW * 0.5f, strokePaint)

		val active = state
		val upPressed = active == Direction.UP || active == Direction.LEFT_UP || active == Direction.RIGHT_UP
		val downPressed = active == Direction.DOWN || active == Direction.LEFT_DOWN || active == Direction.RIGHT_DOWN
		val leftPressed = active == Direction.LEFT || active == Direction.LEFT_UP || active == Direction.LEFT_DOWN
		val rightPressed = active == Direction.RIGHT || active == Direction.RIGHT_UP || active == Direction.RIGHT_DOWN

		drawArm(canvas, cx, cy, r, strokeW, 0f, upPressed)
		drawArm(canvas, cx, cy, r, strokeW, 90f, rightPressed)
		drawArm(canvas, cx, cy, r, strokeW, 180f, downPressed)
		drawArm(canvas, cx, cy, r, strokeW, 270f, leftPressed)

		// Center pivot dot
		fillPaint.color = if(active != null) 0x99339DFF.toInt() else 0x55FFFFFF
		canvas.drawCircle(cx, cy, r * 0.11f, fillPaint)
	}

	private fun drawArm(canvas: Canvas, cx: Float, cy: Float, r: Float, strokeW: Float, rotationDeg: Float, pressed: Boolean)
	{
		canvas.save()
		canvas.rotate(rotationDeg, cx, cy)

		val innerTip = r * 0.17f
		val shoulder = r * 0.34f
		val outer = r * 0.90f
		val halfW = r * 0.24f
		val corner = r * 0.09f

		armPath.reset()
		armPath.moveTo(cx, cy - innerTip)
		armPath.lineTo(cx - halfW, cy - shoulder)
		armPath.lineTo(cx - halfW, cy - outer + corner)
		armPath.quadTo(cx - halfW, cy - outer, cx - halfW + corner, cy - outer)
		armPath.lineTo(cx + halfW - corner, cy - outer)
		armPath.quadTo(cx + halfW, cy - outer, cx + halfW, cy - outer + corner)
		armPath.lineTo(cx + halfW, cy - shoulder)
		armPath.close()

		fillPaint.color = if(pressed) 0xB02997FF.toInt() else 0x9910192A.toInt()
		canvas.drawPath(armPath, fillPaint)

		strokePaint.color = if(pressed) 0xFF66B8FF.toInt() else 0x7AFFFFFF
		strokePaint.strokeWidth = strokeW
		canvas.drawPath(armPath, strokePaint)

		// Directional chevron indicator
		val arrowTipY = cy - outer * 0.78f
		val arrowBaseY = cy - outer * 0.56f
		val arrowHalfW = halfW * 0.44f
		arrowPath.reset()
		arrowPath.moveTo(cx, arrowTipY)
		arrowPath.lineTo(cx - arrowHalfW, arrowBaseY)
		arrowPath.lineTo(cx + arrowHalfW, arrowBaseY)
		arrowPath.close()

		arrowPaint.color = if(pressed) Color.WHITE else 0xCCDFE9F7.toInt()
		canvas.drawPath(arrowPath, arrowPaint)

		canvas.restore()
	}

	private fun directionForPosition(position: Vector): Direction
	{
		val dir = (position / Vector(width.toFloat(), height.toFloat()) - 0.5f) * 2.0f
		val angleSection = PI.toFloat() * 2.0f / 8.0f
		val angle = atan2(dir.x, dir.y) + PI + angleSection * 0.5f
		return when
		{
			angle < 1.0f * angleSection -> Direction.UP
			angle < 2.0f * angleSection -> Direction.LEFT_UP
			angle < 3.0f * angleSection -> Direction.LEFT
			angle < 4.0f * angleSection -> Direction.LEFT_DOWN
			angle < 5.0f * angleSection -> Direction.DOWN
			angle < 6.0f * angleSection -> Direction.RIGHT_DOWN
			angle < 7.0f * angleSection -> Direction.RIGHT
			angle < 8.0f * angleSection -> Direction.RIGHT_UP
			else -> Direction.UP
		}
	}

	private fun updateState(position: Vector?)
	{
		val newState =
			if(position == null)
				null
			else
			{
				val xFrac = 2.0f * (position.x / width.toFloat() - 0.5f)
				val yFrac = 2.0f * (position.y / height.toFloat() - 0.5f)
				val radiusSq = xFrac * xFrac + yFrac * yFrac
				if(radiusSq < deadzoneRadius * deadzoneRadius && state != null)
					state
				else
					directionForPosition(position)
			}

		if(state != newState)
		{
			if(newState != null)
				haptics.trigger()
			state = newState
			invalidate()
			stateChangeCallback?.let { it(state) }
		}
	}

	override fun onTouchEvent(event: MotionEvent): Boolean
	{
		touchTracker.touchEvent(event)
		return true
	}
}
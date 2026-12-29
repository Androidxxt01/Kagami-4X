// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import com.metallic.chiaki.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class ButtonView @JvmOverloads constructor(
	context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr)
{
	enum class ButtonStyle
	{
		DRAWABLE,
		CROSS,
		CIRCLE,
		TRIANGLE,
		SQUARE,
		L1,
		R1,
		L2,
		R2,
		L3,
		R3,
		SHARE,
		OPTIONS,
		PS
	}

	private val haptics = ButtonHaptics(context)

	var buttonStyle: ButtonStyle = ButtonStyle.DRAWABLE
		set(value)
		{
			if(field != value)
			{
				field = value
				invalidate()
			}
		}

	var buttonPressed = false
		private set(value)
		{
			val diff = field != value
			field = value
			if(diff)
			{
				if(value)
					haptics.trigger()
				invalidate()
				buttonPressedCallback?.let { it(field) }
			}
		}

	var buttonPressedCallback: ((Boolean) -> Unit)? = null

	private val drawableIdle: Drawable?
	private val drawablePressed: Drawable?

	private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
	private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeCap = Paint.Cap.ROUND
		strokeJoin = Paint.Join.ROUND
	}
	private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		textAlign = Paint.Align.CENTER
		typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
	}
	private val rectF = RectF()
	private val triPath = Path()

	init
	{
		context.theme.obtainStyledAttributes(attrs, R.styleable.ButtonView, 0, 0).apply {
			drawableIdle = getDrawable(R.styleable.ButtonView_drawableIdle)
			drawablePressed = getDrawable(R.styleable.ButtonView_drawablePressed)
			recycle()
		}
		isClickable = true
	}

	private fun accentColorFor(style: ButtonStyle): Int = when(style)
	{
		ButtonStyle.CROSS -> 0xFF5CA8FF.toInt()
		ButtonStyle.CIRCLE -> 0xFFFF6B6B.toInt()
		ButtonStyle.TRIANGLE -> 0xFF4CE0A8.toInt()
		ButtonStyle.SQUARE -> 0xFFE680FF.toInt()
		ButtonStyle.PS -> 0xFF2997FF.toInt()
		else -> 0xFF339DFF.toInt()
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		if(buttonStyle == ButtonStyle.DRAWABLE)
		{
			val drawable = if(buttonPressed) drawablePressed else drawableIdle
			drawable?.setBounds(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom)
			drawable?.draw(canvas)
			return
		}

		val w = (width - paddingLeft - paddingRight).toFloat()
		val h = (height - paddingTop - paddingBottom).toFloat()
		if(w <= 2f || h <= 2f)
			return

		val cx = paddingLeft + w * 0.5f
		val cy = paddingTop + h * 0.5f

		canvas.save()
		if(buttonPressed)
			canvas.scale(0.93f, 0.93f, cx, cy)

		val accent = accentColorFor(buttonStyle)
		val strokeW = (min(w, h) * 0.045f).coerceIn(1.8f, 4.2f)

		when(buttonStyle)
		{
			ButtonStyle.CROSS, ButtonStyle.CIRCLE, ButtonStyle.TRIANGLE, ButtonStyle.SQUARE ->
			{
				val r = min(w, h) * 0.46f
				drawGlassCircle(canvas, cx, cy, r, strokeW, accent)
				drawFaceSymbol(canvas, buttonStyle, cx, cy, r * 0.44f, strokeW * 1.45f, accent)
			}
			ButtonStyle.L3, ButtonStyle.R3 ->
			{
				val r = min(w, h) * 0.46f
				drawGlassCircle(canvas, cx, cy, r, strokeW, accent)
				// Subtle inner ring for thumbstick click feel
				strokePaint.color = if(buttonPressed) 0xBBFFFFFF.toInt() else 0x38FFFFFF
				strokePaint.strokeWidth = strokeW * 0.75f
				canvas.drawCircle(cx, cy, r * 0.72f, strokePaint)
				drawCenteredLabel(canvas, if(buttonStyle == ButtonStyle.L3) "L3" else "R3", cx, cy, r * 0.68f, accent)
			}
			ButtonStyle.PS ->
			{
				val r = min(w, h) * 0.46f
				drawGlassCircle(canvas, cx, cy, r, strokeW, accent)
				drawCenteredLabel(canvas, "PS", cx, cy, r * 0.72f, accent)
			}
			ButtonStyle.L1, ButtonStyle.R1, ButtonStyle.L2, ButtonStyle.R2 ->
			{
				val inset = strokeW * 0.75f
				rectF.set(paddingLeft + inset, paddingTop + inset, width - paddingRight - inset, height - paddingBottom - inset)
				val corner = min(rectF.width(), rectF.height()) * (if(buttonStyle == ButtonStyle.L2 || buttonStyle == ButtonStyle.R2) 0.36f else 0.46f)
				drawGlassRoundedRect(canvas, rectF, corner, strokeW, accent)
				val label = when(buttonStyle)
				{
					ButtonStyle.L1 -> "L1"
					ButtonStyle.R1 -> "R1"
					ButtonStyle.L2 -> "L2"
					ButtonStyle.R2 -> "R2"
					else -> ""
				}
				drawCenteredLabel(canvas, label, cx, cy, min(w, h) * 0.42f, accent)
			}
			ButtonStyle.SHARE, ButtonStyle.OPTIONS ->
			{
				val inset = strokeW * 0.75f
				rectF.set(paddingLeft + inset, paddingTop + inset, width - paddingRight - inset, height - paddingBottom - inset)
				val corner = min(rectF.width(), rectF.height()) * 0.5f
				drawGlassRoundedRect(canvas, rectF, corner, strokeW, accent)
				val label = if(buttonStyle == ButtonStyle.SHARE) "SHARE" else "OPT"
				drawCenteredLabel(canvas, label, cx, cy, min(w, h) * 0.38f, accent)
			}
			ButtonStyle.DRAWABLE -> {}
		}

		canvas.restore()
	}

	private fun drawGlassCircle(canvas: Canvas, cx: Float, cy: Float, r: Float, strokeW: Float, accent: Int)
	{
		fillPaint.color = if(buttonPressed) withAlpha(accent, 0x7A) else 0x8C0E1624.toInt()
		canvas.drawCircle(cx, cy, r, fillPaint)

		// Top subtle glass highlight
		if(!buttonPressed)
		{
			fillPaint.color = 0x16FFFFFF
			canvas.drawCircle(cx, cy - r * 0.14f, r * 0.76f, fillPaint)
		}

		strokePaint.strokeWidth = strokeW
		strokePaint.color = if(buttonPressed) accent else 0x7AFFFFFF
		canvas.drawCircle(cx, cy, r - strokeW * 0.5f, strokePaint)
	}

	private fun drawGlassRoundedRect(canvas: Canvas, rect: RectF, corner: Float, strokeW: Float, accent: Int)
	{
		fillPaint.color = if(buttonPressed) withAlpha(accent, 0x7A) else 0x8C0E1624.toInt()
		canvas.drawRoundRect(rect, corner, corner, fillPaint)

		strokePaint.strokeWidth = strokeW
		strokePaint.color = if(buttonPressed) accent else 0x7AFFFFFF
		canvas.drawRoundRect(rect, corner, corner, strokePaint)
	}

	private fun drawFaceSymbol(canvas: Canvas, style: ButtonStyle, cx: Float, cy: Float, size: Float, strokeW: Float, accent: Int)
	{
		symbolPaint.strokeWidth = strokeW
		symbolPaint.color = if(buttonPressed) Color.WHITE else accent
		when(style)
		{
			ButtonStyle.CROSS ->
			{
				val d = size * 0.82f
				canvas.drawLine(cx - d, cy - d, cx + d, cy + d, symbolPaint)
				canvas.drawLine(cx + d, cy - d, cx - d, cy + d, symbolPaint)
			}
			ButtonStyle.CIRCLE ->
			{
				canvas.drawCircle(cx, cy, size * 0.88f, symbolPaint)
			}
			ButtonStyle.SQUARE ->
			{
				val d = size * 0.78f
				rectF.set(cx - d, cy - d, cx + d, cy + d)
				canvas.drawRoundRect(rectF, size * 0.12f, size * 0.12f, symbolPaint)
			}
			ButtonStyle.TRIANGLE ->
			{
				val r = size * 0.96f
				triPath.reset()
				for(i in 0 until 3)
				{
					val angle = Math.toRadians((-90 + i * 120).toDouble())
					val px = cx + (r * cos(angle)).toFloat()
					val py = cy + (r * sin(angle)).toFloat() + size * 0.12f
					if(i == 0) triPath.moveTo(px, py) else triPath.lineTo(px, py)
				}
				triPath.close()
				canvas.drawPath(triPath, symbolPaint)
			}
			else -> {}
		}
	}

	private fun drawCenteredLabel(canvas: Canvas, label: String, cx: Float, cy: Float, textSizePx: Float, accent: Int)
	{
		textPaint.textSize = textSizePx.coerceIn(10f, 52f)
		textPaint.color = if(buttonPressed) Color.WHITE else 0xF0EAF2FF.toInt()
		if(buttonStyle == ButtonStyle.PS && !buttonPressed)
			textPaint.color = accent
		val fm = textPaint.fontMetrics
		val baseline = cy - (fm.ascent + fm.descent) * 0.5f
		canvas.drawText(label, cx, baseline, textPaint)
	}

	private fun withAlpha(color: Int, alpha: Int): Int =
		(color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

	/**
	 * If this button overlaps with others in the same layout,
	 * let the visible one whose center is closest to the touch handle it.
	 */
	private fun bestFittingTouchView(x: Float, y: Float): View
	{
		val loc = locationOnScreen + Vector(x, y)
		return (parent as? ViewGroup)?.children?.filter {
			it is ButtonView && it.visibility == VISIBLE
		}?.filter {
			val pos = it.locationOnScreen
			loc.x >= pos.x && loc.x < pos.x + it.width && loc.y >= pos.y && loc.y < pos.y + it.height
		}?.sortedBy {
			(loc - (it.locationOnScreen + Vector(it.width.toFloat(), it.height.toFloat()) * 0.5f)).lengthSq
		}?.firstOrNull() ?: this
	}

	override fun onTouchEvent(event: MotionEvent): Boolean
	{
		when(event.actionMasked)
		{
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
				if(bestFittingTouchView(event.getX(event.actionIndex), event.getY(event.actionIndex)) != this)
					return false
				buttonPressed = true
			}
			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
				buttonPressed = false
			}
		}
		return true
	}
}
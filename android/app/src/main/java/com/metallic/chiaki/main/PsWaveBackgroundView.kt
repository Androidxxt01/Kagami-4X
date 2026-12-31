// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lightweight animated PS5 / XMB-inspired flowing light ribbons and subtle starfield particles.
 * Draws directly on Canvas with pre-allocated Paints/Paths so it runs smoothly at 60fps with negligible overhead.
 */
class PsWaveBackgroundView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr)
{
	private data class Star(
		val xFrac: Float,
		val yFrac: Float,
		val radiusDp: Float,
		val phase: Float,
		val speed: Float,
		val maxAlpha: Int
	)

	private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = Color.WHITE
		style = Paint.Style.FILL
	}
	private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeCap = Paint.Cap.ROUND
	}
	private val ribbonPath = Path()

	private val stars: List<Star> = List(54) { idx ->
		// Deterministic pseudo-random distribution so layout never flickers
		val s1 = ((idx * 37 + 13) % 97) / 97f
		val s2 = ((idx * 53 + 29) % 89) / 89f
		val s3 = ((idx * 17 + 7) % 10) / 10f
		Star(
			xFrac = s1,
			yFrac = s2 * 0.78f,
			radiusDp = 0.7f + s3 * 1.15f,
			phase = idx * 0.73f,
			speed = 0.55f + (idx % 5) * 0.18f,
			maxAlpha = 55 + (idx % 4) * 32
		)
	}

	private val startTimeMs = SystemClock.uptimeMillis()
	private var isAnimating = false

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int)
	{
		super.onSizeChanged(w, h, oldw, oldh)
		if(w <= 0 || h <= 0) return

		bgPaint.shader = LinearGradient(
			0f, 0f, 0f, h.toFloat(),
			intArrayOf(
				Color.parseColor("#070B14"),
				Color.parseColor("#0A1326"),
				Color.parseColor("#060910"),
				Color.parseColor("#05070C")
			),
			floatArrayOf(0f, 0.34f, 0.68f, 1f),
			Shader.TileMode.CLAMP
		)

		glowPaint.shader = RadialGradient(
			w * 0.52f, h * 0.24f, maxOf(w, h) * 0.62f,
			intArrayOf(
				Color.parseColor("#382A7FFF"),
				Color.parseColor("#181C54B8"),
				Color.TRANSPARENT
			),
			floatArrayOf(0f, 0.45f, 1f),
			Shader.TileMode.CLAMP
		)
	}

	override fun onAttachedToWindow()
	{
		super.onAttachedToWindow()
		isAnimating = true
		postInvalidateOnAnimation()
	}

	override fun onDetachedFromWindow()
	{
		isAnimating = false
		super.onDetachedFromWindow()
	}

	override fun onDraw(canvas: Canvas)
	{
		val w = width.toFloat()
		val h = height.toFloat()
		if(w <= 0f || h <= 0f) return

		val density = resources.displayMetrics.density
		val t = (SystemClock.uptimeMillis() - startTimeMs) / 1000f

		// 1. Deep space gradient + soft blue aura
		canvas.drawRect(0f, 0f, w, h, bgPaint)
		canvas.drawRect(0f, 0f, w, h * 0.75f, glowPaint)

		// 2. Subtle twinkling particles
		for(star in stars)
		{
			val twinkle = (0.45f + 0.55f * sin(t * star.speed + star.phase))
			starPaint.alpha = (star.maxAlpha * twinkle).toInt().coerceIn(8, 200)
			val driftX = ((star.xFrac + t * 0.0022f * star.speed) % 1f) * w
			val y = star.yFrac * h
			canvas.drawCircle(driftX, y, star.radiusDp * density, starPaint)
		}

		// 3. Flowing PS5 / XMB luminous light ribbons across the upper third
		val baseY = h * 0.24f
		val amp = minOf(h * 0.085f, 64f * density)
		val segments = 32
		val stepX = w / segments

		// Outer soft glow ribbon + 5 crisp luminous strands
		val strands = listOf(
			StrandConfig(0.00f, 1.00f, 0.00f, 18f * density, Color.parseColor("#183B9EFF")),
			StrandConfig(0.25f, 0.92f, 0.35f, 9f * density, Color.parseColor("#2A5CB8FF")),
			StrandConfig(0.55f, 0.85f, 0.70f, 3.2f * density, Color.parseColor("#708FD4FF")),
			StrandConfig(0.85f, 0.78f, 1.10f, 1.8f * density, Color.parseColor("#A8D8EEFF")),
			StrandConfig(1.15f, 0.96f, 1.55f, 1.3f * density, Color.parseColor("#CCFFFFFF")),
			StrandConfig(1.45f, 0.72f, 2.05f, 2.4f * density, Color.parseColor("#553B9EFF"))
		)

		for(strand in strands)
		{
			ribbonPath.reset()
			ribbonPaint.strokeWidth = strand.widthPx
			ribbonPaint.color = strand.color
			for(i in 0..segments)
			{
				val x = i * stepX
				val nx = i.toFloat() / segments
				val wave1 = sin((nx * 2.15f * PI + t * 0.42f + strand.phase).toDouble()).toFloat()
				val wave2 = sin((nx * 4.2f * PI - t * 0.28f + strand.phase * 1.6f).toDouble()).toFloat() * 0.32f
				val envelope = sin((nx * PI).toDouble()).toFloat() * 0.65f + 0.35f
				val y = baseY + (wave1 + wave2) * amp * strand.ampScale * envelope + (strand.offsetNorm - 0.7f) * 14f * density
				if(i == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
			}
			canvas.drawPath(ribbonPath, ribbonPaint)
		}

		if(isAnimating && windowVisibility == VISIBLE)
			postInvalidateOnAnimation()
	}

	private data class StrandConfig(
		val offsetNorm: Float,
		val ampScale: Float,
		val phase: Float,
		val widthPx: Float,
		val color: Int
	)
}

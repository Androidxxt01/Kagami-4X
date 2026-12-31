// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.AttributeSet
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/**
 * Ambilight-style Ambient Glow for ultrawide screens (20:9 / 21:9):
 * samples the edges of the active video SurfaceView at ~12 Hz off the main thread
 * using PixelCopy (zero added video latency) and paints smooth color gradients onto
 * any black letterbox/pillarbox bars around the video area.
 */
class AmbientGlowView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null
) : View(context, attrs)
{
	var videoArea: ViewGroup? = null

	var glowEnabled: Boolean = false
		set(value)
		{
			if(field != value)
			{
				field = value
				if(value) startSampling() else stopSampling()
			}
		}

	var strength: Float = 0.55f
		set(value)
		{
			field = value.coerceIn(0f, 1f)
			invalidate()
		}

	private val sw = 24
	private val sh = 14
	private val bitmap = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
	private val pixels = IntArray(sw * sh)
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

	private var leftColor = Color.TRANSPARENT
	private var rightColor = Color.TRANSPARENT
	private var topColor = Color.TRANSPARENT
	private var bottomColor = Color.TRANSPARENT

	private val mainHandler = Handler(Looper.getMainLooper())
	private var workerThread: HandlerThread? = null
	private var workerHandler: Handler? = null
	@Volatile
	private var running = false
	@Volatile
	private var copying = false

	private val sampleRunnable = object : Runnable
	{
		override fun run()
		{
			if(!running) return
			val area = videoArea
			val sv = findSurfaceView(area)
			val bars = computeBars(area)
			if(bars == null || sv == null || !sv.holder.surface.isValid)
			{
				if(visibility != INVISIBLE) visibility = INVISIBLE
				mainHandler.postDelayed(this, 450L)
				return
			}
			if(visibility != VISIBLE) visibility = VISIBLE
			if(!copying)
			{
				copying = true
				val h = workerHandler
				if(h != null)
				{
					val ok = runCatching {
						PixelCopy.request(sv, bitmap, { res ->
							if(res == PixelCopy.SUCCESS)
								extractEdgeColors()
							copying = false
						}, h)
					}.isSuccess
					if(!ok) copying = false
				}
				else
				{
					copying = false
				}
			}
			mainHandler.postDelayed(this, 80L)
		}
	}

	private fun startSampling()
	{
		if(running) return
		running = true
		val t = HandlerThread("KagamiAmbientGlow").apply { start() }
		workerThread = t
		workerHandler = Handler(t.looper)
		mainHandler.post(sampleRunnable)
	}

	private fun stopSampling()
	{
		running = false
		mainHandler.removeCallbacks(sampleRunnable)
		visibility = GONE
		workerThread?.quitSafely()
		workerThread = null
		workerHandler = null
	}

	fun release()
	{
		stopSampling()
		runCatching { bitmap.recycle() }
	}

	private fun findSurfaceView(area: ViewGroup?): SurfaceView?
	{
		if(area == null) return null
		for(i in 0 until area.childCount)
		{
			val c = area.getChildAt(i)
			if(c is SurfaceView && c.visibility == VISIBLE && c.width > 0 && c.height > 0)
				return c
		}
		return null
	}

	private fun computeBars(area: ViewGroup?): IntArray?
	{
		if(area == null || width == 0 || height == 0 || area.width == 0) return null
		val l = area.left
		val t = area.top
		val r = area.right
		val b = area.bottom
		val minBar = (6 * resources.displayMetrics.density).toInt()
		val hasBars = l >= minBar || width - r >= minBar || t >= minBar || height - b >= minBar
		return if(hasBars) intArrayOf(l, t, r, b) else null
	}

	private fun avgEdgeColor(startX: Int, endX: Int, startY: Int, endY: Int): Int
	{
		var rSum = 0L
		var gSum = 0L
		var bSum = 0L
		var n = 0
		for(y in startY until endY)
		{
			val row = y * sw
			for(x in startX until endX)
			{
				val c = pixels[row + x]
				rSum += Color.red(c)
				gSum += Color.green(c)
				bSum += Color.blue(c)
				n++
			}
		}
		if(n == 0) return Color.BLACK
		val r = (rSum / n).toFloat()
		val g = (gSum / n).toFloat()
		val b = (bSum / n).toFloat()
		val luma = 0.299f * r + 0.587f * g + 0.114f * b
		val sat = 1.25f
		val sr = (luma + (r - luma) * sat).toInt().coerceIn(0, 255)
		val sg = (luma + (g - luma) * sat).toInt().coerceIn(0, 255)
		val sb = (luma + (b - luma) * sat).toInt().coerceIn(0, 255)
		return Color.rgb(sr, sg, sb)
	}

	private fun blend(prev: Int, next: Int): Int
	{
		val dr = abs(Color.red(next) - Color.red(prev))
		val dg = abs(Color.green(next) - Color.green(prev))
		val db = abs(Color.blue(next) - Color.blue(prev))
		val alpha = if(dr + dg + db > 90) 0.45f else 0.18f
		val r = (Color.red(prev) + (Color.red(next) - Color.red(prev)) * alpha).toInt()
		val g = (Color.green(prev) + (Color.green(next) - Color.green(prev)) * alpha).toInt()
		val b = (Color.blue(prev) + (Color.blue(next) - Color.blue(prev)) * alpha).toInt()
		return Color.rgb(r, g, b)
	}

	private fun extractEdgeColors()
	{
		bitmap.getPixels(pixels, 0, sw, 0, 0, sw, sh)
		val nl = avgEdgeColor(0, 2, 0, sh)
		val nr = avgEdgeColor(sw - 2, sw, 0, sh)
		val nt = avgEdgeColor(0, sw, 0, 2)
		val nb = avgEdgeColor(0, sw, sh - 2, sh)
		leftColor = blend(leftColor, nl)
		rightColor = blend(rightColor, nr)
		topColor = blend(topColor, nt)
		bottomColor = blend(bottomColor, nb)
		postInvalidateOnAnimation()
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		val bars = computeBars(videoArea) ?: return
		val l = bars[0].toFloat()
		val t = bars[1].toFloat()
		val r = bars[2].toFloat()
		val b = bars[3].toFloat()
		val alphaInt = (strength * 210f).toInt().coerceIn(0, 255)

		if(l > 2f)
		{
			val c = Color.argb(alphaInt, Color.red(leftColor), Color.green(leftColor), Color.blue(leftColor))
			paint.shader = LinearGradient(l, 0f, 0f, 0f, c, Color.TRANSPARENT, Shader.TileMode.CLAMP)
			canvas.drawRect(0f, 0f, l, height.toFloat(), paint)
		}
		if(width - r > 2f)
		{
			val c = Color.argb(alphaInt, Color.red(rightColor), Color.green(rightColor), Color.blue(rightColor))
			paint.shader = LinearGradient(r, 0f, width.toFloat(), 0f, c, Color.TRANSPARENT, Shader.TileMode.CLAMP)
			canvas.drawRect(r, 0f, width.toFloat(), height.toFloat(), paint)
		}
		if(t > 2f)
		{
			val c = Color.argb(alphaInt, Color.red(topColor), Color.green(topColor), Color.blue(topColor))
			paint.shader = LinearGradient(0f, t, 0f, 0f, c, Color.TRANSPARENT, Shader.TileMode.CLAMP)
			canvas.drawRect(0f, 0f, width.toFloat(), t, paint)
		}
		if(height - b > 2f)
		{
			val c = Color.argb(alphaInt, Color.red(bottomColor), Color.green(bottomColor), Color.blue(bottomColor))
			paint.shader = LinearGradient(0f, b, 0f, height.toFloat(), c, Color.TRANSPARENT, Shader.TileMode.CLAMP)
			canvas.drawRect(0f, b, width.toFloat(), height.toFloat(), paint)
		}
	}
}

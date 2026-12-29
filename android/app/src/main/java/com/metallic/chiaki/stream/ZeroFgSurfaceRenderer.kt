// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi

object ZeroFgNative
{
	init
	{
		runCatching { System.loadLibrary("chiaki-jni") }
	}

	@JvmStatic
	external fun isVulkan13Supported(): Boolean

	@JvmStatic
	external fun getVulkanDiagnostics(): String

	@JvmStatic
	external fun nativeCreate(displaySurface: Surface, videoWidth: Int, videoHeight: Int, multiplier: Int): Long

	@JvmStatic
	external fun nativeSetMultiplier(ptr: Long, multiplier: Int)

	@JvmStatic
	external fun nativeResize(ptr: Long)

	@JvmStatic
	external fun nativeSubmitHardwareBuffer(ptr: Long, hardwareBuffer: HardwareBuffer, timestampNs: Long)

	@JvmStatic
	external fun nativeDestroy(ptr: Long)
}

/**
 * Vulkan 1.3 + ZeroFG v1.3.0 hardware-accelerated Frame Generation renderer.
 * Captures decoded MediaCodec frames via ImageReader (AHardwareBuffer), runs ZeroFG
 * optical-flow synthesis (2x / 3x), and presents paced frames on the SurfaceView.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class ZeroFgSurfaceRenderer(
	private val surfaceView: SurfaceView,
	private val videoWidth: Int,
	private val videoHeight: Int,
	initialMultiplier: Int,
	private val onDecoderSurfaceChanged: (Surface?) -> Unit,
	private val onFallbackRequired: () -> Unit
)
{
	companion object
	{
		private const val TAG = "ZeroFgRenderer"
	}

	@Volatile
	private var nativePtr: Long = 0L

	@Volatile
	var multiplier: Int = initialMultiplier.coerceIn(1, 3)
		set(value)
		{
			val clamped = value.coerceIn(1, 3)
			field = clamped
			val ptr = nativePtr
			if(ptr != 0L)
				ZeroFgNative.nativeSetMultiplier(ptr, clamped)
		}

	private var readerThread: HandlerThread? = null
	private var readerHandler: Handler? = null
	private var imageReader: ImageReader? = null
	private var attached = false
	private var fallbackNotified = false

	private val holderCallback = object : SurfaceHolder.Callback
	{
		override fun surfaceCreated(holder: SurfaceHolder)
		{
			startPipeline(holder.surface)
		}

		override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int)
		{
			val ptr = nativePtr
			if(ptr != 0L)
				ZeroFgNative.nativeResize(ptr)
		}

		override fun surfaceDestroyed(holder: SurfaceHolder)
		{
			stopPipeline()
		}
	}

	fun attach()
	{
		if(attached) return
		attached = true
		val thread = HandlerThread("KagamiZeroFgReader").apply { start() }
		readerThread = thread
		readerHandler = Handler(thread.looper)

		val holder = surfaceView.holder
		holder.addCallback(holderCallback)
		if(holder.surface != null && holder.surface.isValid)
		{
			startPipeline(holder.surface)
		}
	}

	fun detach()
	{
		if(!attached) return
		attached = false
		surfaceView.holder.removeCallback(holderCallback)
		stopPipeline()
		readerThread?.quitSafely()
		readerThread = null
		readerHandler = null
	}

	private fun startPipeline(displaySurface: Surface)
	{
		stopPipeline()
		val w = videoWidth.coerceAtLeast(64)
		val h = videoHeight.coerceAtLeast(64)

		val ptr = runCatching {
			ZeroFgNative.nativeCreate(displaySurface, w, h, multiplier)
		}.getOrElse {
			Log.e(TAG, "ZeroFgNative.nativeCreate threw", it)
			0L
		}

		if(ptr == 0L)
		{
			Log.w(TAG, "ZeroFG Vulkan 1.3 initialization failed; falling back to OpenGL renderer")
			if(!fallbackNotified)
			{
				fallbackNotified = true
				surfaceView.post { onFallbackRequired() }
			}
			return
		}

		nativePtr = ptr

		val reader = runCatching {
			ImageReader.newInstance(
				w,
				h,
				ImageFormat.PRIVATE,
				4,
				HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
			)
		}.getOrElse {
			Log.e(TAG, "ImageReader.newInstance failed", it)
			ZeroFgNative.nativeDestroy(ptr)
			nativePtr = 0L
			if(!fallbackNotified)
			{
				fallbackNotified = true
				surfaceView.post { onFallbackRequired() }
			}
			return
		}

		reader.setOnImageAvailableListener({ r ->
			val p = nativePtr
			if(p == 0L) return@setOnImageAvailableListener
			val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
			try
			{
				val hwBuf = image.hardwareBuffer
				if(hwBuf != null)
				{
					try
					{
						ZeroFgNative.nativeSubmitHardwareBuffer(p, hwBuf, image.timestamp)
					}
					finally
					{
						hwBuf.close()
					}
				}
			}
			catch(e: Throwable)
			{
				Log.w(TAG, "Frame submit failed", e)
			}
			finally
			{
				image.close()
			}
		}, readerHandler)

		imageReader = reader
		onDecoderSurfaceChanged(reader.surface)
	}

	private fun stopPipeline()
	{
		onDecoderSurfaceChanged(null)
		imageReader?.setOnImageAvailableListener(null, null)
		imageReader?.close()
		imageReader = null

		val ptr = nativePtr
		nativePtr = 0L
		if(ptr != 0L)
		{
			ZeroFgNative.nativeDestroy(ptr)
		}
	}
}

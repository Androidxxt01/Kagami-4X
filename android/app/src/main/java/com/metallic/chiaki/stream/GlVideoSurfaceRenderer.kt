// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Low-latency OpenGL ES 2.0/3.0 GPU video renderer with AMD FidelityFX CAS-inspired
 * Contrast Adaptive Sharpening (FSR-style sharpening) running directly on the
 * MediaCodec SurfaceTexture with zero extra frame buffering.
 */
class GlVideoSurfaceRenderer(
	private val surfaceView: SurfaceView,
	private val onDecoderSurfaceChanged: (Surface?) -> Unit
)
{
	companion object
	{
		private const val TAG = "GlVideoRenderer"

		private const val VERTEX_SHADER = """
			attribute vec4 aPosition;
			attribute vec4 aTexCoord;
			uniform mat4 uTexMatrix;
			varying vec2 vTexCoord;
			void main() {
				gl_Position = aPosition;
				vTexCoord = (uTexMatrix * aTexCoord).xy;
			}
		"""

		// Contrast Adaptive Sharpening (CAS / FSR-style) + live Brightness / Contrast / Saturation
		private const val FRAGMENT_SHADER = """
			#extension GL_OES_EGL_image_external : require
			precision mediump float;
			uniform samplerExternalOES uTexture;
			uniform vec2 uTexelSize;
			uniform float uSharpness;
			uniform float uBrightness;
			uniform float uContrast;
			uniform float uSaturation;
			varying vec2 vTexCoord;

			vec3 applyColorGrade(vec3 col) {
				vec3 c = (col - 0.5) * uContrast + 0.5 + uBrightness;
				float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
				c = mix(vec3(luma), c, uSaturation);
				return clamp(c, 0.0, 1.0);
			}

			void main() {
				vec3 c = texture2D(uTexture, vTexCoord).rgb;
				if (uSharpness <= 0.01) {
					gl_FragColor = vec4(applyColorGrade(c), 1.0);
					return;
				}
				vec3 n = texture2D(uTexture, vTexCoord + vec2(0.0, -uTexelSize.y)).rgb;
				vec3 s = texture2D(uTexture, vTexCoord + vec2(0.0,  uTexelSize.y)).rgb;
				vec3 w = texture2D(uTexture, vTexCoord + vec2(-uTexelSize.x, 0.0)).rgb;
				vec3 e = texture2D(uTexture, vTexCoord + vec2( uTexelSize.x, 0.0)).rgb;

				vec3 minRGB = min(c, min(min(n, s), min(w, e)));
				vec3 maxRGB = max(c, max(max(n, s), max(w, e)));

				vec3 rcpM = 1.0 / max(maxRGB, vec3(0.0001));
				vec3 amp = clamp(min(minRGB, 2.0 - maxRGB) * rcpM, 0.0, 1.0);
				amp = sqrt(amp);

				float peak = -1.0 / mix(8.0, 5.0, clamp(uSharpness, 0.0, 1.0));
				vec3 weight = amp * peak;
				vec3 rcpWeight = 1.0 / (1.0 + 4.0 * weight);

				vec3 outColor = clamp((c + (n + s + w + e) * weight) * rcpWeight, 0.0, 1.0);
				gl_FragColor = vec4(applyColorGrade(outColor), 1.0);
			}
		"""

		private const val BLIT_VERTEX_SHADER = """
			attribute vec4 aPosition;
			attribute vec2 aTexCoord;
			varying vec2 vTexCoord;
			void main() {
				gl_Position = aPosition;
				vTexCoord = aTexCoord;
			}
		"""

		private const val BLIT_FRAGMENT_SHADER = """
			precision mediump float;
			uniform sampler2D uTexture;
			varying vec2 vTexCoord;
			void main() {
				gl_FragColor = texture2D(uTexture, vTexCoord);
			}
		"""

		private val QUAD_VERTICES = floatArrayOf(
			-1f, -1f, 0f, 0f,
			 1f, -1f, 1f, 0f,
			-1f,  1f, 0f, 1f,
			 1f,  1f, 1f, 1f
		)
	}

	@Volatile
	var sharpness: Float = 0.0f
		set(value)
		{
			field = value.coerceIn(0f, 1f)
			renderHandler?.post { drawCurrentFrameIfReady() }
		}

	@Volatile
	var brightness: Float = 0.0f
		set(value)
		{
			field = value.coerceIn(-0.5f, 0.5f)
			renderHandler?.post { drawCurrentFrameIfReady() }
		}

	@Volatile
	var contrast: Float = 1.0f
		set(value)
		{
			field = value.coerceIn(0.5f, 1.5f)
			renderHandler?.post { drawCurrentFrameIfReady() }
		}

	@Volatile
	var saturation: Float = 1.0f
		set(value)
		{
			field = value.coerceIn(0.0f, 2.0f)
			renderHandler?.post { drawCurrentFrameIfReady() }
		}

	@Volatile
	var qcomFrameGenEnabled: Boolean = false
		set(value)
		{
			field = value
			if(!value)
			{
				renderHandler?.removeCallbacks(extrapolateRunnable)
			}
		}

	@Volatile
	var qcomFrameGenSupported: Boolean = false
		private set

	@Volatile
	var gpuRendererName: String = ""
		private set

	var onQcomSupportChecked: ((supported: Boolean, gpuName: String) -> Unit)? = null

	private var renderThread: HandlerThread? = null
	private var renderHandler: Handler? = null

	private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
	private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
	private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
	private var program = 0
	private var blitProgram = 0
	private var textureId = 0
	private var surfaceTexture: SurfaceTexture? = null
	private var decoderSurface: Surface? = null
	private var viewportW = 1
	private var viewportH = 1
	private var hasFrame = false

	// Qualcomm Frame Extrapolation (GL_QCOM_frame_extrapolation) history textures & FBOs
	private val histTex = IntArray(2)
	private val histFbo = IntArray(2)
	private var extrapTex = 0
	private var qfgW = 0
	private var qfgH = 0
	private var histIdx = 0
	private var histReadyCount = 0
	private var lastRealFrameNs = 0L
	private var emaIntervalMs = 16.67f

	private var aPositionLoc = -1
	private var aTexCoordLoc = -1
	private var uTexMatrixLoc = -1
	private var uTexelSizeLoc = -1
	private var uSharpnessLoc = -1
	private var uBrightnessLoc = -1
	private var uContrastLoc = -1
	private var uSaturationLoc = -1
	private var blitPosLoc = -1
	private var blitTexLoc = -1
	private val texMatrix = FloatArray(16)
	private val vertexBuffer: FloatBuffer = ByteBuffer
		.allocateDirect(QUAD_VERTICES.size * 4)
		.order(ByteOrder.nativeOrder())
		.asFloatBuffer()
		.apply { put(QUAD_VERTICES); position(0) }

	private val holderCallback = object : SurfaceHolder.Callback
	{
		override fun surfaceCreated(holder: SurfaceHolder)
		{
			val surf = holder.surface
			val w = surfaceView.width.coerceAtLeast(1)
			val h = surfaceView.height.coerceAtLeast(1)
			renderHandler?.post { initGl(surf, w, h) }
		}

		override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int)
		{
			renderHandler?.post {
				viewportW = width.coerceAtLeast(1)
				viewportH = height.coerceAtLeast(1)
				drawCurrentFrameIfReady()
			}
		}

		override fun surfaceDestroyed(holder: SurfaceHolder)
		{
			renderHandler?.post { releaseGl() }
		}
	}

	fun attach()
	{
		val thread = HandlerThread("KagamiGlVideo").apply { start() }
		renderThread = thread
		renderHandler = Handler(thread.looper)
		surfaceView.holder.addCallback(holderCallback)
		val existingSurface = surfaceView.holder.surface
		if(existingSurface != null && existingSurface.isValid && surfaceView.width > 0 && surfaceView.height > 0)
		{
			val w = surfaceView.width
			val h = surfaceView.height
			renderHandler?.post { initGl(existingSurface, w, h) }
		}
	}

	fun detach()
	{
		surfaceView.holder.removeCallback(holderCallback)
		val h = renderHandler
		val t = renderThread
		renderHandler = null
		renderThread = null
		if(h != null && t != null)
		{
			h.post {
				releaseGl()
				t.quitSafely()
			}
		}
	}

	private fun initGl(outputSurface: Surface, width: Int, height: Int)
	{
		releaseGl()
		viewportW = width.coerceAtLeast(1)
		viewportH = height.coerceAtLeast(1)

		try
		{
			eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
			val version = IntArray(2)
			if(!EGL14.eglInitialize(eglDisplay, version, 0, version, 1))
				throw RuntimeException("eglInitialize failed")

			val attribList = intArrayOf(
				EGL14.EGL_RED_SIZE, 8,
				EGL14.EGL_GREEN_SIZE, 8,
				EGL14.EGL_BLUE_SIZE, 8,
				EGL14.EGL_ALPHA_SIZE, 8,
				EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
				EGL14.EGL_NONE
			)
			val configs = arrayOfNulls<EGLConfig>(1)
			val numConfigs = IntArray(1)
			if(!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) || configs[0] == null)
				throw RuntimeException("eglChooseConfig failed")

			val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
			eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
			if(eglContext == EGL14.EGL_NO_CONTEXT)
				throw RuntimeException("eglCreateContext failed")

			eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], outputSurface, intArrayOf(EGL14.EGL_NONE), 0)
			if(eglSurface == EGL14.EGL_NO_SURFACE)
				throw RuntimeException("eglCreateWindowSurface failed")

			if(!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
				throw RuntimeException("eglMakeCurrent failed")

			// Disable vsync wait inside EGL when possible for lowest latency
			EGL14.eglSwapInterval(eglDisplay, 0)

			program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
			aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
			aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
			uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
			uTexelSizeLoc = GLES20.glGetUniformLocation(program, "uTexelSize")
			uSharpnessLoc = GLES20.glGetUniformLocation(program, "uSharpness")
			uBrightnessLoc = GLES20.glGetUniformLocation(program, "uBrightness")
			uContrastLoc = GLES20.glGetUniformLocation(program, "uContrast")
			uSaturationLoc = GLES20.glGetUniformLocation(program, "uSaturation")

			blitProgram = buildProgram(BLIT_VERTEX_SHADER, BLIT_FRAGMENT_SHADER)
			blitPosLoc = GLES20.glGetAttribLocation(blitProgram, "aPosition")
			blitTexLoc = GLES20.glGetAttribLocation(blitProgram, "aTexCoord")

			qcomFrameGenSupported = runCatching { QualcommFrameExtrapolation.load() }.getOrDefault(false)
			gpuRendererName = runCatching { QualcommFrameExtrapolation.getGpuRenderer() }.getOrDefault("")
			Log.i(TAG, "GL GPU=$gpuRendererName, GL_QCOM_frame_extrapolation=$qcomFrameGenSupported")
			onQcomSupportChecked?.invoke(qcomFrameGenSupported, gpuRendererName)

			val textures = IntArray(1)
			GLES20.glGenTextures(1, textures, 0)
			textureId = textures[0]
			GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
			GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
			GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
			GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
			GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

			val st = SurfaceTexture(textureId)
			st.setOnFrameAvailableListener({
				hasFrame = true
				drawFrame(updateTex = true)
			}, renderHandler)
			surfaceTexture = st
			val surf = Surface(st)
			decoderSurface = surf
			onDecoderSurfaceChanged(surf)
		}
		catch(e: Exception)
		{
			Log.e(TAG, "GL renderer init failed; falling back to direct Surface", e)
			releaseGl()
			onDecoderSurfaceChanged(outputSurface)
		}
	}

	private val extrapolateRunnable = Runnable {
		if(!qcomFrameGenEnabled || !qcomFrameGenSupported || histReadyCount < 2)
			return@Runnable
		if(eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE || extrapTex == 0)
			return@Runnable
		try
		{
			val newerIdx = histIdx
			val olderIdx = 1 - histIdx
			val err = QualcommFrameExtrapolation.extrapolate(histTex[olderIdx], histTex[newerIdx], extrapTex, 0.5f)
			if(err == 0)
			{
				GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
				GLES20.glViewport(0, 0, viewportW, viewportH)
				draw2dTexture(extrapTex)
				EGL14.eglSwapBuffers(eglDisplay, eglSurface)
			}
		}
		catch(e: Exception)
		{
			Log.w(TAG, "QFG extrapolate failed", e)
		}
	}

	private fun ensureQfgTargets(w: Int, h: Int): Boolean
	{
		val tw = w.coerceIn(64, 1920)
		val th = h.coerceIn(64, 1080)
		if(tw == qfgW && th == qfgH && histTex[0] != 0 && extrapTex != 0)
			return true
		releaseQfgTargets()

		val texs = IntArray(3)
		GLES20.glGenTextures(3, texs, 0)
		histTex[0] = texs[0]
		histTex[1] = texs[1]
		extrapTex = texs[2]
		for(t in texs)
		{
			GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
			GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
		}
		GLES20.glGenFramebuffers(2, histFbo, 0)
		for(i in 0..1)
		{
			GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, histFbo[i])
			GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, histTex[i], 0)
		}
		GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
		qfgW = tw
		qfgH = th
		histReadyCount = 0
		return true
	}

	private fun releaseQfgTargets()
	{
		renderHandler?.removeCallbacks(extrapolateRunnable)
		if(histFbo[0] != 0 || histFbo[1] != 0)
		{
			GLES20.glDeleteFramebuffers(2, histFbo, 0)
			histFbo[0] = 0
			histFbo[1] = 0
		}
		val toDel = intArrayOf(histTex[0], histTex[1], extrapTex).filter { it != 0 }.toIntArray()
		if(toDel.isNotEmpty())
			GLES20.glDeleteTextures(toDel.size, toDel, 0)
		histTex[0] = 0
		histTex[1] = 0
		extrapTex = 0
		qfgW = 0
		qfgH = 0
		histReadyCount = 0
	}

	private fun draw2dTexture(texId: Int)
	{
		GLES20.glUseProgram(blitProgram)
		GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
		GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)

		vertexBuffer.position(0)
		GLES20.glEnableVertexAttribArray(blitPosLoc)
		GLES20.glVertexAttribPointer(blitPosLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

		vertexBuffer.position(2)
		GLES20.glEnableVertexAttribArray(blitTexLoc)
		GLES20.glVertexAttribPointer(blitTexLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

		GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
		GLES20.glDisableVertexAttribArray(blitPosLoc)
		GLES20.glDisableVertexAttribArray(blitTexLoc)
	}

	private fun drawOesQuad(w: Int, h: Int)
	{
		GLES20.glViewport(0, 0, w, h)
		GLES20.glUseProgram(program)

		GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
		GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

		vertexBuffer.position(0)
		GLES20.glEnableVertexAttribArray(aPositionLoc)
		GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

		vertexBuffer.position(2)
		GLES20.glEnableVertexAttribArray(aTexCoordLoc)
		GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

		GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
		GLES20.glUniform2f(uTexelSizeLoc, 1.0f / w.toFloat(), 1.0f / h.toFloat())
		GLES20.glUniform1f(uSharpnessLoc, sharpness)
		GLES20.glUniform1f(uBrightnessLoc, brightness)
		GLES20.glUniform1f(uContrastLoc, contrast)
		GLES20.glUniform1f(uSaturationLoc, saturation)

		GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

		GLES20.glDisableVertexAttribArray(aPositionLoc)
		GLES20.glDisableVertexAttribArray(aTexCoordLoc)
	}

	private fun drawCurrentFrameIfReady()
	{
		if(hasFrame && eglSurface != EGL14.EGL_NO_SURFACE)
			drawFrame(updateTex = false)
	}

	private fun drawFrame(updateTex: Boolean)
	{
		val st = surfaceTexture ?: return
		if(eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE)
			return
		try
		{
			if(updateTex)
				st.updateTexImage()
			st.getTransformMatrix(texMatrix)

			if(updateTex && qcomFrameGenEnabled && qcomFrameGenSupported && ensureQfgTargets(viewportW, viewportH))
			{
				renderHandler?.removeCallbacks(extrapolateRunnable)
				val nowNs = System.nanoTime()
				if(lastRealFrameNs != 0L)
				{
					val dtMs = (nowNs - lastRealFrameNs) / 1_000_000f
					if(dtMs in 8f..45f)
						emaIntervalMs = emaIntervalMs * 0.85f + dtMs * 0.15f
				}
				lastRealFrameNs = nowNs

				histIdx = 1 - histIdx
				GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, histFbo[histIdx])
				drawOesQuad(qfgW, qfgH)

				GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
				GLES20.glViewport(0, 0, viewportW, viewportH)
				draw2dTexture(histTex[histIdx])
				EGL14.eglSwapBuffers(eglDisplay, eglSurface)

				if(histReadyCount < 2) histReadyCount++
				if(histReadyCount >= 2)
				{
					val halfDelayMs = (emaIntervalMs * 0.5f).toLong().coerceIn(5L, 18L)
					renderHandler?.postDelayed(extrapolateRunnable, halfDelayMs)
				}
				return
			}

			GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
			drawOesQuad(viewportW, viewportH)
			EGL14.eglSwapBuffers(eglDisplay, eglSurface)
		}
		catch(e: Exception)
		{
			Log.w(TAG, "GL drawFrame error", e)
		}
	}

	private fun releaseGl()
	{
		hasFrame = false
		renderHandler?.removeCallbacks(extrapolateRunnable)
		if(decoderSurface != null)
		{
			onDecoderSurfaceChanged(null)
			runCatching { decoderSurface?.release() }
			decoderSurface = null
		}
		runCatching {
			surfaceTexture?.setOnFrameAvailableListener(null)
			surfaceTexture?.release()
		}
		surfaceTexture = null

		if(eglDisplay != EGL14.EGL_NO_DISPLAY)
		{
			releaseQfgTargets()
			EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
			if(program != 0)
			{
				GLES20.glDeleteProgram(program)
				program = 0
			}
			if(blitProgram != 0)
			{
				GLES20.glDeleteProgram(blitProgram)
				blitProgram = 0
			}
			if(textureId != 0)
			{
				GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
				textureId = 0
			}
			if(eglSurface != EGL14.EGL_NO_SURFACE)
			{
				EGL14.eglDestroySurface(eglDisplay, eglSurface)
				eglSurface = EGL14.EGL_NO_SURFACE
			}
			if(eglContext != EGL14.EGL_NO_CONTEXT)
			{
				EGL14.eglDestroyContext(eglDisplay, eglContext)
				eglContext = EGL14.EGL_NO_CONTEXT
			}
			EGL14.eglTerminate(eglDisplay)
			eglDisplay = EGL14.EGL_NO_DISPLAY
		}
	}

	private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int
	{
		val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
		val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
		val prog = GLES20.glCreateProgram()
		GLES20.glAttachShader(prog, vs)
		GLES20.glAttachShader(prog, fs)
		GLES20.glLinkProgram(prog)
		GLES20.glDeleteShader(vs)
		GLES20.glDeleteShader(fs)
		val status = IntArray(1)
		GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
		if(status[0] == 0)
		{
			val log = GLES20.glGetProgramInfoLog(prog)
			GLES20.glDeleteProgram(prog)
			throw RuntimeException("GL program link failed: $log")
		}
		return prog
	}

	private fun compileShader(type: Int, src: String): Int
	{
		val shader = GLES20.glCreateShader(type)
		GLES20.glShaderSource(shader, src)
		GLES20.glCompileShader(shader)
		val status = IntArray(1)
		GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
		if(status[0] == 0)
		{
			val log = GLES20.glGetShaderInfoLog(shader)
			GLES20.glDeleteShader(shader)
			throw RuntimeException("GL shader compile failed: $log")
		}
		return shader
	}
}

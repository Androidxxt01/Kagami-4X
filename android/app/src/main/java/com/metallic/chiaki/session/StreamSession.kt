// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.*
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.metallic.chiaki.common.LogManager
import com.metallic.chiaki.lib.*

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

sealed class StreamState
object StreamStateIdle: StreamState()
object StreamStateConnecting: StreamState()
object StreamStateConnected: StreamState()
data class StreamStateCreateError(val error: CreateError): StreamState()
data class StreamStateQuit(val reason: QuitReason, val reasonString: String?): StreamState()
data class StreamStateLoginPinRequest(val pinIncorrect: Boolean): StreamState()

class StreamSession(
	val connectInfo: ConnectInfo,
	val logManager: LogManager,
	val logVerbose: Boolean,
	val input: StreamInput,
	val lowLatency: Boolean = true,
	initialAudioVolume: Float = 1.0f,
	private val psnTokenProvider: (() -> String?)? = null
)
{
	@Volatile
	var session: Session? = null
		private set

	@Volatile
	private var pendingPsnSession: Session? = null
	private val connectGeneration = AtomicInteger(0)
	private val connectExecutor = Executors.newSingleThreadExecutor()
	private val disposeExecutor = Executors.newSingleThreadExecutor()

	private val _state = MutableLiveData<StreamState>(StreamStateIdle)
	val state: LiveData<StreamState> get() = _state
	private val _rumbleState = MutableLiveData<RumbleEvent>(RumbleEvent(0U, 0U))
	val rumbleState: LiveData<RumbleEvent> get() = _rumbleState

	private var surfaceTexture: SurfaceTexture? = null
	@Volatile
	private var surface: Surface? = null
	private var audioVolume: Float = initialAudioVolume.coerceIn(0.0f, 2.0f)
	private var audioMuted: Boolean = false

	init
	{
		input.controllerStateChangedCallback = {
			session?.setControllerState(it)
		}
	}

	val activeSession: Session? get() = session

	fun shutdown()
	{
		connectGeneration.incrementAndGet()
		pendingPsnSession?.cancelPsn()
		val oldSession = session
		session = null
		_state.value = StreamStateIdle
		if(oldSession != null)
		{
			oldSession.eventCallback = null
			oldSession.setSurface(null)
			oldSession.cancelPsn()
			oldSession.stop()
			disposeExecutor.execute {
				oldSession.dispose()
			}
		}
		//surfaceTexture?.release()
	}

	fun pause()
	{
		shutdown()
	}

	fun resume()
	{
		if(session != null || pendingPsnSession != null)
			return

		if(connectInfo.psnDuid != null)
		{
			val generation = connectGeneration.incrementAndGet()
			_state.value = StreamStateConnecting
			connectExecutor.execute {
				try
				{
					val token = psnTokenProvider?.invoke()
					if(connectGeneration.get() != generation)
						return@execute
					if(token.isNullOrBlank())
					{
						_state.postValue(StreamStateCreateError(CreateError(ErrorCode(1))))
						return@execute
					}
					val created = Session(connectInfo, logManager.createNewFile().file.absolutePath, logVerbose, lowLatency, token)
					pendingPsnSession = created
					if(connectGeneration.get() != generation)
					{
						pendingPsnSession = null
						created.dispose()
						return@execute
					}
					val psnErr = created.connectPsn()
					pendingPsnSession = null
					if(connectGeneration.get() != generation)
					{
						created.dispose()
						return@execute
					}
					if(!psnErr.isSuccess)
					{
						created.dispose()
						_state.postValue(StreamStateCreateError(CreateError(psnErr)))
						return@execute
					}
					created.setAudioVolume(audioVolume)
					created.setAudioMuted(audioMuted)
					created.eventCallback = this::eventCallback
					val currentSurface = surface
					if(currentSurface != null)
						created.setSurface(currentSurface)
					created.start()
					this.session = created
				}
				catch(e: CreateError)
				{
					pendingPsnSession = null
					if(connectGeneration.get() == generation)
						_state.postValue(StreamStateCreateError(e))
				}
				catch(e: Exception)
				{
					pendingPsnSession = null
					if(connectGeneration.get() == generation)
						_state.postValue(StreamStateCreateError(CreateError(ErrorCode(1))))
				}
			}
			return
		}

		try
		{
			val session = Session(connectInfo, logManager.createNewFile().file.absolutePath, logVerbose, lowLatency)
			session.setAudioVolume(audioVolume)
			session.setAudioMuted(audioMuted)
			_state.value = StreamStateConnecting
			session.eventCallback = this::eventCallback
			session.start()
			val surface = surface
			if(surface != null)
				session.setSurface(surface)
			this.session = session
		}
		catch(e: CreateError)
		{
			_state.value = StreamStateCreateError(e)
		}
	}

	private fun eventCallback(event: Event)
	{
		when(event)
		{
			is ConnectedEvent -> _state.postValue(StreamStateConnected)
			is QuitEvent -> _state.postValue(
				StreamStateQuit(
					event.reason,
					event.reasonString
				)
			)
			is LoginPinRequestEvent -> _state.postValue(
				StreamStateLoginPinRequest(
					event.pinIncorrect
				)
			)
			is RumbleEvent -> _rumbleState.postValue(event)
		}
	}

	fun attachToSurfaceView(surfaceView: SurfaceView)
	{
		surfaceView.holder.addCallback(object: SurfaceHolder.Callback {
			override fun surfaceCreated(holder: SurfaceHolder) { }

			override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int)
			{
				val surface = holder.surface
				this@StreamSession.surface = surface
				session?.setSurface(surface)
			}

			override fun surfaceDestroyed(holder: SurfaceHolder)
			{
				this@StreamSession.surface = null
				session?.setSurface(null)
			}
		})
	}

	fun attachToTextureView(textureView: TextureView)
	{
		textureView.surfaceTextureListener = object: TextureView.SurfaceTextureListener {
			override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int)
			{
				if(surfaceTexture != null)
					return
				surfaceTexture = surface
				this@StreamSession.surface = Surface(surfaceTexture)
				session?.setSurface(Surface(surface))
			}

			override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean
			{
				// return false if we want to keep the surface texture
				return surfaceTexture == null
			}

			override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { }
			override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
		}

		val surfaceTexture = surfaceTexture
		if(surfaceTexture != null)
			textureView.setSurfaceTexture(surfaceTexture)
	}

	fun setExternalSurface(externalSurface: Surface?)
	{
		this.surface = externalSurface
		session?.setSurface(externalSurface)
	}

	fun setLoginPin(pin: String)
	{
		session?.setLoginPin(pin)
	}

	fun setAudioVolume(volume: Float)
	{
		audioVolume = volume.coerceIn(0.0f, 2.0f)
		session?.setAudioVolume(audioVolume)
	}

	fun setAudioMuted(muted: Boolean)
	{
		audioMuted = muted
		session?.setAudioMuted(muted)
	}

	fun reconnectAudio()
	{
		session?.reconnectAudio()
	}

	fun getVideoStats(): VideoStats? = session?.getVideoStats()
}
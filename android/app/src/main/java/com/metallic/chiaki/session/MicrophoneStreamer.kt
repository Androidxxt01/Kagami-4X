// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import com.metallic.chiaki.lib.Session
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Captures 48 kHz mono PCM from Android microphone, encodes to 48 kHz stereo Opus
 * using Android's MediaCodec Opus encoder (API 29+), and streams packets via chiaki_audio_sender.
 */
class MicrophoneStreamer(private val sessionProvider: () -> Session?)
{
	companion object
	{
		private const val TAG = "MicrophoneStreamer"
		private const val SAMPLE_RATE = 48000
		private const val CHANNELS = 2
		private const val FRAME_SAMPLES = 480 // 10 ms at 48 kHz
		private const val BITRATE = 32000
	}

	private val active = AtomicBoolean(false)
	private var captureThread: Thread? = null
	private var connected = false

	@Volatile
	var gain: Float = 1.0f

	val isActive: Boolean get() = active.get()

	@SuppressLint("MissingPermission")
	fun start(): Boolean
	{
		if(active.get())
			return true
		val session = sessionProvider() ?: return false

		val minBuf = AudioRecord.getMinBufferSize(
			SAMPLE_RATE,
			AudioFormat.CHANNEL_IN_MONO,
			AudioFormat.ENCODING_PCM_16BIT
		)
		if(minBuf <= 0)
		{
			Log.e(TAG, "AudioRecord invalid minBufferSize=$minBuf")
			return false
		}

		val record = try
		{
			AudioRecord(
				MediaRecorder.AudioSource.VOICE_COMMUNICATION,
				SAMPLE_RATE,
				AudioFormat.CHANNEL_IN_MONO,
				AudioFormat.ENCODING_PCM_16BIT,
				maxOf(minBuf, FRAME_SAMPLES * 8)
			)
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Failed to create AudioRecord", e)
			return false
		}

		if(record.state != AudioRecord.STATE_INITIALIZED)
		{
			Log.e(TAG, "AudioRecord failed to initialize")
			runCatching { record.release() }
			return false
		}

		val encoder = createOpusEncoder()
		if(encoder == null)
		{
			Log.e(TAG, "Opus MediaCodec encoder unavailable on this device")
			runCatching { record.release() }
			return false
		}

		if(!connected)
		{
			session.connectMicrophone()
			connected = true
		}
		session.toggleMicrophone(false)
		active.set(true)

		captureThread = thread(start = true, name = "KagamiMicCapture") {
			val monoBuf = ShortArray(FRAME_SAMPLES)
			val stereoBytes = ByteArray(FRAME_SAMPLES * CHANNELS * 2)
			val byteOrderBuf = ByteBuffer.wrap(stereoBytes).order(ByteOrder.LITTLE_ENDIAN)
			val bufferInfo = MediaCodec.BufferInfo()
			var ptsUs = 0L

			try
			{
				encoder.start()
				record.startRecording()

				while(active.get())
				{
					var readTotal = 0
					while(readTotal < FRAME_SAMPLES && active.get())
					{
						val r = record.read(monoBuf, readTotal, FRAME_SAMPLES - readTotal)
						if(r <= 0)
							break
						readTotal += r
					}
					if(readTotal != FRAME_SAMPLES || !active.get())
						continue

					val g = gain.coerceIn(0.25f, 2.5f)
					byteOrderBuf.clear()
					for(i in 0 until FRAME_SAMPLES)
					{
						val scaled = (monoBuf[i] * g).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
						byteOrderBuf.putShort(scaled)
						byteOrderBuf.putShort(scaled)
					}

					val inIndex = encoder.dequeueInputBuffer(10_000)
					if(inIndex >= 0)
					{
						val inBuf = encoder.getInputBuffer(inIndex)
						if(inBuf != null)
						{
							inBuf.clear()
							inBuf.put(stereoBytes)
							encoder.queueInputBuffer(inIndex, 0, stereoBytes.size, ptsUs, 0)
							ptsUs += 10_000L
						}
					}

					var outIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
					while(outIndex >= 0)
					{
						val outBuf = encoder.getOutputBuffer(outIndex)
						if(outBuf != null && bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0)
						{
							val packet = ByteArray(bufferInfo.size)
							outBuf.position(bufferInfo.offset)
							outBuf.get(packet)
							sessionProvider()?.sendMicOpusPacket(packet)
						}
						encoder.releaseOutputBuffer(outIndex, false)
						outIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
					}
				}
			}
			catch(e: Exception)
			{
				Log.e(TAG, "Mic capture/encode loop error", e)
			}
			finally
			{
				runCatching { record.stop() }
				runCatching { record.release() }
				runCatching { encoder.stop() }
				runCatching { encoder.release() }
			}
		}
		return true
	}

	private fun createOpusEncoder(): MediaCodec?
	{
		if(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
			return null
		return runCatching {
			val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, CHANNELS).apply {
				setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
				setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_SAMPLES * CHANNELS * 2)
			}
			MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
				configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
			}
		}.onFailure {
			Log.w(TAG, "MediaCodec Opus encoder creation failed", it)
		}.getOrNull()
	}

	fun stop()
	{
		if(!active.getAndSet(false))
			return
		runCatching { captureThread?.join(250) }
		captureThread = null
		sessionProvider()?.toggleMicrophone(true)
	}
}

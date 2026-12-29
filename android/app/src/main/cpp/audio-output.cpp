// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "audio-output.h"

#include "circular-buf.hpp"

#include <chiaki/log.h>
#include <chiaki/thread.h>

#include <oboe/Oboe.h>

#include <atomic>
#include <cmath>
#include <cstring>
#include <mutex>

#define BUFFER_CHUNK_SIZE 1024
#define BUFFER_CHUNKS_COUNT 32

using AudioBuffer = CircularBuffer<BUFFER_CHUNKS_COUNT, BUFFER_CHUNK_SIZE>;

struct AudioOutput;

class AudioOutputCallback: public oboe::AudioStreamCallback
{
private:
	AudioOutput *audio_output;

public:
	AudioOutputCallback(AudioOutput *audio_output) : audio_output(audio_output) {}
	oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) override;
	void onErrorBeforeClose(oboe::AudioStream *stream, oboe::Result error) override;
	void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;
};

struct AudioOutput
{
	ChiakiLog *log;
	std::mutex stream_mutex;
	oboe::ManagedStream stream;
	AudioOutputCallback stream_callback;
	AudioBuffer buf;
	uint32_t channels{0};
	uint32_t rate{0};
	std::atomic<float> volume{1.0f};
	std::atomic<bool> muted{false};
	std::atomic<bool> closing{false};

	AudioOutput() : stream_callback(this) {}
};

static void open_stream_locked(AudioOutput *ao)
{
	if(ao->closing.load(std::memory_order_acquire) || ao->channels == 0 || ao->rate == 0)
		return;

	if(ao->stream)
	{
		if(ao->stream->getState() != oboe::StreamState::Closed)
			ao->stream->requestStop();
		ao->stream = nullptr;
	}
	ao->buf.Flush();

	oboe::AudioStreamBuilder builder;
	builder.setPerformanceMode(oboe::PerformanceMode::LowLatency)
		->setSharingMode(oboe::SharingMode::Exclusive)
		->setFormat(oboe::AudioFormat::I16)
		->setChannelCount(static_cast<int32_t>(ao->channels))
		->setSampleRate(static_cast<int32_t>(ao->rate))
		->setCallback(&ao->stream_callback);

	auto result = builder.openManagedStream(ao->stream);
	if(result != oboe::Result::OK || !ao->stream)
	{
		CHIAKI_LOGW(ao->log, "Audio Output failed to open low-latency exclusive Oboe stream (%s), retrying with shared mode", oboe::convertToText(result));
		ao->stream = nullptr;
		oboe::AudioStreamBuilder fallback_builder;
		fallback_builder.setPerformanceMode(oboe::PerformanceMode::None)
			->setSharingMode(oboe::SharingMode::Shared)
			->setFormat(oboe::AudioFormat::I16)
			->setChannelCount(static_cast<int32_t>(ao->channels))
			->setSampleRate(static_cast<int32_t>(ao->rate))
			->setCallback(&ao->stream_callback);
		result = fallback_builder.openManagedStream(ao->stream);
	}

	if(result != oboe::Result::OK || !ao->stream)
	{
		CHIAKI_LOGE(ao->log, "Audio Output failed to open Oboe stream: %s", oboe::convertToText(result));
		ao->stream = nullptr;
		return;
	}
	CHIAKI_LOGI(ao->log, "Audio Output opened Oboe stream");

	result = ao->stream->start();
	if(result == oboe::Result::OK)
		CHIAKI_LOGI(ao->log, "Audio Output started Oboe stream");
	else
	{
		CHIAKI_LOGE(ao->log, "Audio Output failed to start Oboe stream: %s", oboe::convertToText(result));
		ao->stream = nullptr;
	}
}

extern "C" void *android_chiaki_audio_output_new(ChiakiLog *log)
{
	auto r = new AudioOutput();
	r->log = log;
	return r;
}

extern "C" void android_chiaki_audio_output_free(void *audio_output)
{
	if(!audio_output)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	ao->closing.store(true, std::memory_order_release);
	{
		std::lock_guard<std::mutex> lock(ao->stream_mutex);
		if(ao->stream)
		{
			if(ao->stream->getState() != oboe::StreamState::Closed)
				ao->stream->requestStop();
			ao->stream = nullptr;
		}
	}
	delete ao;
}

extern "C" void android_chiaki_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output)
{
	if(!audio_output)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	std::lock_guard<std::mutex> lock(ao->stream_mutex);
	ao->channels = channels;
	ao->rate = rate;
	open_stream_locked(ao);
}

extern "C" void android_chiaki_audio_output_set_volume(void *audio_output, float volume)
{
	if(!audio_output)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	if(volume < 0.0f)
		volume = 0.0f;
	else if(volume > 2.0f)
		volume = 2.0f;
	ao->volume.store(volume, std::memory_order_relaxed);
}

extern "C" void android_chiaki_audio_output_set_muted(void *audio_output, bool muted)
{
	if(!audio_output)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	ao->muted.store(muted, std::memory_order_relaxed);
}

extern "C" void android_chiaki_audio_output_reconnect(void *audio_output)
{
	if(!audio_output)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	std::lock_guard<std::mutex> lock(ao->stream_mutex);
	open_stream_locked(ao);
}

extern "C" void android_chiaki_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output)
{
	if(!audio_output || !buf || samples_count == 0)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);

	size_t buf_size = samples_count * sizeof(int16_t);
	size_t pushed = ao->buf.Push(reinterpret_cast<uint8_t *>(buf), buf_size);
	if(pushed < buf_size)
		CHIAKI_LOGW(ao->log, "Audio Output Buffer Overflow!");
}

oboe::DataCallbackResult AudioOutputCallback::onAudioReady(oboe::AudioStream *stream, void *audio_data, int32_t num_frames)
{
	if(stream->getFormat() != oboe::AudioFormat::I16)
	{
		CHIAKI_LOGE(audio_output->log, "Oboe stream has invalid format in callback");
		return oboe::DataCallbackResult::Stop;
	}

	int32_t bytes_per_frame = stream->getBytesPerFrame();
	size_t buf_size_requested = static_cast<size_t>(bytes_per_frame * num_frames);
	auto buf = reinterpret_cast<uint8_t *>(audio_data);

	size_t buf_size_delivered = audio_output->buf.Pop(buf, buf_size_requested);

	bool is_muted = audio_output->muted.load(std::memory_order_relaxed);
	float vol = audio_output->volume.load(std::memory_order_relaxed);
	if(is_muted || vol <= 0.001f)
	{
		memset(buf, 0, buf_size_requested);
		return oboe::DataCallbackResult::Continue;
	}

	if(buf_size_delivered < buf_size_requested)
	{
		CHIAKI_LOGV(audio_output->log, "Audio Output Buffer Underflow!");
		memset(buf + buf_size_delivered, 0, buf_size_requested - buf_size_delivered);
	}

	if(std::fabs(vol - 1.0f) > 0.001f)
	{
		auto samples = reinterpret_cast<int16_t *>(audio_data);
		size_t sample_count = buf_size_delivered / sizeof(int16_t);
		for(size_t i = 0; i < sample_count; i++)
		{
			float scaled = static_cast<float>(samples[i]) * vol;
			if(scaled > 32767.0f)
				samples[i] = 32767;
			else if(scaled < -32768.0f)
				samples[i] = -32768;
			else
				samples[i] = static_cast<int16_t>(scaled);
		}
	}

	return oboe::DataCallbackResult::Continue;
}

void AudioOutputCallback::onErrorBeforeClose(oboe::AudioStream *stream, oboe::Result error)
{
	CHIAKI_LOGE(audio_output->log, "Oboe reported error before close: %s", oboe::convertToText(error));
}

void AudioOutputCallback::onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error)
{
	CHIAKI_LOGE(audio_output->log, "Oboe reported error after close: %s", oboe::convertToText(error));
	if(error == oboe::Result::ErrorDisconnected && !audio_output->closing.load(std::memory_order_acquire))
	{
		CHIAKI_LOGI(audio_output->log, "Oboe audio device disconnected, attempting automatic reconnect");
		std::lock_guard<std::mutex> lock(audio_output->stream_mutex);
		open_stream_locked(audio_output);
	}
}

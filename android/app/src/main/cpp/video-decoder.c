// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "video-decoder.h"

#include <jni.h>

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <android/native_window_jni.h>

#include <dlfcn.h>
#include <string.h>
#include <strings.h>

#define INPUT_BUFFER_TIMEOUT_MS 10

static void *android_chiaki_video_decoder_output_thread_func(void *user);

static void set_window_frame_rate_if_supported(ANativeWindow *window, float fps)
{
	if(!window || fps <= 0.0f)
		return;
	typedef int32_t (*SetFrameRateWithChangeStrategyFn)(ANativeWindow *, float, int8_t, int8_t);
	typedef int32_t (*SetFrameRateFn)(ANativeWindow *, float, int8_t);

	void *handle = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
	if(!handle)
		return;

	SetFrameRateWithChangeStrategyFn set_with_strategy =
		(SetFrameRateWithChangeStrategyFn)dlsym(handle, "ANativeWindow_setFrameRateWithChangeStrategy");
	if(set_with_strategy)
	{
		// compatibility=1 (FIXED_SOURCE), changeFrameRateStrategy=1 (ALWAYS)
		set_with_strategy(window, fps, 1, 1);
	}
	else
	{
		SetFrameRateFn set_rate = (SetFrameRateFn)dlsym(handle, "ANativeWindow_setFrameRate");
		if(set_rate)
			set_rate(window, fps, 1);
	}
	dlclose(handle);
}

ChiakiErrorCode android_chiaki_video_decoder_init(AndroidChiakiVideoDecoder *decoder, ChiakiLog *log, int32_t target_width, int32_t target_height, ChiakiCodec codec, bool low_latency)
{
	decoder->log = log;
	decoder->codec = NULL;
	decoder->window = NULL;
	decoder->timestamp_cur = 0;
	decoder->target_width = target_width;
	decoder->target_height = target_height;
	decoder->target_codec = codec;
	decoder->low_latency = low_latency;
	decoder->output_thread_started = false;
	decoder->shutdown_output = false;
	atomic_init(&decoder->frames_received, 0);
	atomic_init(&decoder->frames_decoded, 0);
	atomic_init(&decoder->bytes_received, 0);
	atomic_init(&decoder->frames_lost, 0);
	atomic_init(&decoder->frames_recovered, 0);
	return chiaki_mutex_init(&decoder->codec_mutex, false);
}

void android_chiaki_video_decoder_get_stats(AndroidChiakiVideoDecoder *decoder, AndroidChiakiVideoStats *stats)
{
	if(!decoder || !stats)
		return;
	stats->frames_received = atomic_load_explicit(&decoder->frames_received, memory_order_relaxed);
	stats->frames_decoded = atomic_load_explicit(&decoder->frames_decoded, memory_order_relaxed);
	stats->bytes_received = atomic_load_explicit(&decoder->bytes_received, memory_order_relaxed);
	stats->frames_lost = atomic_load_explicit(&decoder->frames_lost, memory_order_relaxed);
	stats->frames_recovered = atomic_load_explicit(&decoder->frames_recovered, memory_order_relaxed);
}

static void kill_decoder(AndroidChiakiVideoDecoder *decoder)
{
	chiaki_mutex_lock(&decoder->codec_mutex);
	if(!decoder->codec)
	{
		if(decoder->window)
		{
			ANativeWindow_release(decoder->window);
			decoder->window = NULL;
		}
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}
	decoder->shutdown_output = true;
	ssize_t codec_buf_index = AMediaCodec_dequeueInputBuffer(decoder->codec, 100000);
	if(codec_buf_index >= 0)
	{
		CHIAKI_LOGI(decoder->log, "Video Decoder sending EOS buffer");
		AMediaCodec_queueInputBuffer(decoder->codec, (size_t)codec_buf_index, 0, 0, decoder->timestamp_cur++, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
	}
	else
	{
		CHIAKI_LOGE(decoder->log, "Failed to get input buffer for shutting down Video Decoder!");
	}
	AMediaCodec_stop(decoder->codec);
	bool join_thread = decoder->output_thread_started;
	decoder->output_thread_started = false;
	chiaki_mutex_unlock(&decoder->codec_mutex);

	if(join_thread)
		chiaki_thread_join(&decoder->output_thread, NULL);

	chiaki_mutex_lock(&decoder->codec_mutex);
	if(decoder->codec)
	{
		AMediaCodec_delete(decoder->codec);
		decoder->codec = NULL;
	}
	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
	decoder->shutdown_output = false;
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

void android_chiaki_video_decoder_fini(AndroidChiakiVideoDecoder *decoder)
{
	if(decoder->codec || decoder->window)
		kill_decoder(decoder);
	chiaki_mutex_fini(&decoder->codec_mutex);
}

void android_chiaki_video_decoder_set_surface(AndroidChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface)
{
	chiaki_mutex_lock(&decoder->codec_mutex);

	if(!surface)
	{
		if(decoder->codec || decoder->window)
		{
			chiaki_mutex_unlock(&decoder->codec_mutex);
			kill_decoder(decoder);
			CHIAKI_LOGI(decoder->log, "Decoder shut down after surface was removed");
			return;
		}
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	if(decoder->codec)
	{
#if __ANDROID_API__ >= 23
		CHIAKI_LOGI(decoder->log, "Video decoder already initialized, swapping surface");
		ANativeWindow *new_window = ANativeWindow_fromSurface(env, surface);
		if(!new_window)
		{
			CHIAKI_LOGE(decoder->log, "ANativeWindow_fromSurface() returned NULL while swapping surface");
			goto beach;
		}
		AMediaCodec_setOutputSurface(decoder->codec, new_window);
		if(decoder->window)
			ANativeWindow_release(decoder->window);
		decoder->window = new_window;
#else
		CHIAKI_LOGE(decoder->log, "Video Decoder already initialized");
#endif
		goto beach;
	}

	decoder->window = ANativeWindow_fromSurface(env, surface);
	if(!decoder->window)
	{
		CHIAKI_LOGE(decoder->log, "ANativeWindow_fromSurface() returned NULL");
		goto beach;
	}

	const char *mime = chiaki_codec_is_h265(decoder->target_codec) ? "video/hevc" : "video/avc";
	CHIAKI_LOGI(decoder->log, "Initializing decoder with mime %s (low_latency=%d)", mime, decoder->low_latency ? 1 : 0);

	decoder->codec = AMediaCodec_createDecoderByType(mime);
	if(!decoder->codec)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create AMediaCodec for mime type %s", mime);
		goto error_surface;
	}

	if(decoder->low_latency)
		set_window_frame_rate_if_supported(decoder->window, 60.0f);

	AMediaFormat *format = AMediaFormat_new();
	AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height);
	if(decoder->target_codec == CHIAKI_CODEC_H265_HDR)
	{
		// Android MediaFormat constants: COLOR_STANDARD_BT2020=6, COLOR_TRANSFER_ST2084=6, COLOR_RANGE_LIMITED=2
		AMediaFormat_setInt32(format, "color-standard", 6);
		AMediaFormat_setInt32(format, "color-transfer", 6);
		AMediaFormat_setInt32(format, "color-range", 2);
		CHIAKI_LOGI(decoder->log, "Configuring MediaCodec for 10-bit HEVC HDR10 (BT.2020 / PQ)");
	}
	if(decoder->low_latency)
	{
		bool is_hevc = chiaki_codec_is_h265(decoder->target_codec);
		bool is_amlogic = false;
		bool is_qualcomm = false;
		bool is_hisilicon = false;
		bool is_exynos = false;

		typedef media_status_t (*GetNameFn)(AMediaCodec *, char **);
		typedef void (*ReleaseNameFn)(AMediaCodec *, char *);
		void *mndk = dlopen("libmediandk.so", RTLD_NOW | RTLD_LOCAL);
		if(mndk)
		{
			GetNameFn get_name = (GetNameFn)dlsym(mndk, "AMediaCodec_getName");
			ReleaseNameFn release_name = (ReleaseNameFn)dlsym(mndk, "AMediaCodec_releaseName");
			char *cname = NULL;
			if(get_name && get_name(decoder->codec, &cname) == AMEDIA_OK && cname)
			{
				is_amlogic = strncasecmp(cname, "c2.amlogic", 10) == 0 || strncasecmp(cname, "omx.amlogic", 11) == 0;
				is_qualcomm = strncasecmp(cname, "c2.qti", 6) == 0 || strncasecmp(cname, "omx.qcom", 8) == 0;
				is_hisilicon = strncasecmp(cname, "c2.hisi", 7) == 0 || strncasecmp(cname, "omx.hisi", 8) == 0;
				is_exynos = strncasecmp(cname, "c2.exynos", 9) == 0 || strncasecmp(cname, "omx.exynos", 10) == 0;
				CHIAKI_LOGI(decoder->log, "Video decoder component: %s (qti=%d aml=%d hisi=%d exynos=%d)",
					cname, is_qualcomm ? 1 : 0, is_amlogic ? 1 : 0, is_hisilicon ? 1 : 0, is_exynos ? 1 : 0);
				if(release_name)
					release_name(decoder->codec, cname);
			}
			dlclose(mndk);
		}

		AMediaFormat_setInt32(format, "priority", 0);
		AMediaFormat_setInt32(format, "operating-rate", 240);
		if(!(is_hevc && is_amlogic))
			AMediaFormat_setInt32(format, "low-latency", 1);
		if(is_amlogic && !is_hevc)
			AMediaFormat_setInt32(format, "vendor.low-latency.enable", 1);
		if(is_qualcomm)
		{
			AMediaFormat_setInt32(format, "vendor.qti-ext-dec-picture-order.enable", 1);
			AMediaFormat_setInt32(format, "vendor.qti-ext-dec-low-latency.enable", 1);
		}
		if(is_hisilicon)
		{
			AMediaFormat_setInt32(format, "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1);
			AMediaFormat_setInt32(format, "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1);
		}
		if(is_exynos)
			AMediaFormat_setInt32(format, "vendor.rtc-ext-dec-low-latency.enable", 1);
	}

	media_status_t r = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
	if(r != AMEDIA_OK && decoder->low_latency)
	{
		CHIAKI_LOGW(decoder->log, "AMediaCodec_configure() with full low-latency hints failed (%d), retrying core low-latency format", (int)r);
		AMediaFormat_delete(format);
		format = AMediaFormat_new();
		AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height);
		AMediaFormat_setInt32(format, "low-latency", 1);
		AMediaFormat_setInt32(format, "priority", 0);
		r = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
	}
	if(r != AMEDIA_OK && decoder->low_latency)
	{
		CHIAKI_LOGW(decoder->log, "AMediaCodec_configure() with core low-latency hints failed (%d), retrying standard format", (int)r);
		AMediaFormat_delete(format);
		format = AMediaFormat_new();
		AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height);
		r = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
	}
	if(r != AMEDIA_OK)
	{
		CHIAKI_LOGE(decoder->log, "AMediaCodec_configure() failed: %d", (int)r);
		AMediaFormat_delete(format);
		goto error_codec;
	}

	r = AMediaCodec_start(decoder->codec);
	AMediaFormat_delete(format);
	if(r != AMEDIA_OK)
	{
		CHIAKI_LOGE(decoder->log, "AMediaCodec_start() failed: %d", (int)r);
		goto error_codec;
	}

	decoder->shutdown_output = false;
	ChiakiErrorCode err = chiaki_thread_create(&decoder->output_thread, android_chiaki_video_decoder_output_thread_func, decoder);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create output thread for AMediaCodec");
		AMediaCodec_stop(decoder->codec);
		goto error_codec;
	}
	decoder->output_thread_started = true;

	goto beach;

error_codec:
	AMediaCodec_delete(decoder->codec);
	decoder->codec = NULL;

error_surface:
	ANativeWindow_release(decoder->window);
	decoder->window = NULL;

beach:
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

bool android_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user)
{
	bool r = true;
	AndroidChiakiVideoDecoder *decoder = user;
	atomic_fetch_add_explicit(&decoder->frames_received, 1, memory_order_relaxed);
	atomic_fetch_add_explicit(&decoder->bytes_received, (uint64_t)buf_size, memory_order_relaxed);
	if(frames_lost > 0)
		atomic_fetch_add_explicit(&decoder->frames_lost, (uint64_t)frames_lost, memory_order_relaxed);
	if(frame_recovered)
		atomic_fetch_add_explicit(&decoder->frames_recovered, 1, memory_order_relaxed);

	chiaki_mutex_lock(&decoder->codec_mutex);

	if(!decoder->codec || decoder->shutdown_output)
	{
		if(!decoder->codec)
			CHIAKI_LOGE(decoder->log, "Received video data, but decoder is not initialized!");
		goto beach;
	}

	while(buf_size > 0)
	{
		ssize_t codec_buf_index = AMediaCodec_dequeueInputBuffer(decoder->codec, INPUT_BUFFER_TIMEOUT_MS * 1000);
		if(codec_buf_index < 0)
		{
			CHIAKI_LOGE(decoder->log, "Failed to get input buffer");
			r = false;
			goto beach;
		}

		size_t codec_buf_size = 0;
		uint8_t *codec_buf = AMediaCodec_getInputBuffer(decoder->codec, (size_t)codec_buf_index, &codec_buf_size);
		if(!codec_buf || codec_buf_size == 0)
		{
			CHIAKI_LOGE(decoder->log, "AMediaCodec_getInputBuffer() returned NULL");
			r = false;
			goto beach;
		}
		size_t codec_sample_size = buf_size;
		if(codec_sample_size > codec_buf_size)
		{
			//CHIAKI_LOGD(decoder->log, "Sample is bigger than buffer, splitting");
			codec_sample_size = codec_buf_size;
		}
		memcpy(codec_buf, buf, codec_sample_size);
		media_status_t queue_res = AMediaCodec_queueInputBuffer(decoder->codec, (size_t)codec_buf_index, 0, codec_sample_size, decoder->timestamp_cur++, 0); // timestamp just raised by 1 for maximum realtime
		if(queue_res != AMEDIA_OK)
		{
			CHIAKI_LOGE(decoder->log, "AMediaCodec_queueInputBuffer() failed: %d", (int)queue_res);
		}
		buf += codec_sample_size;
		buf_size -= codec_sample_size;

	}

beach:
	chiaki_mutex_unlock(&decoder->codec_mutex);
	return r;
}

static void *android_chiaki_video_decoder_output_thread_func(void *user)
{
	AndroidChiakiVideoDecoder *decoder = user;

	while(1)
	{
		AMediaCodecBufferInfo info;
		ssize_t status = AMediaCodec_dequeueOutputBuffer(decoder->codec, &info, 100000);
		if(status >= 0)
		{
			if(decoder->low_latency && !(info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM))
			{
				while(1)
				{
					AMediaCodecBufferInfo next_info;
					ssize_t next_status = AMediaCodec_dequeueOutputBuffer(decoder->codec, &next_info, 0);
					if(next_status < 0)
						break;
					AMediaCodec_releaseOutputBuffer(decoder->codec, (size_t)status, false);
					if(info.size != 0)
						atomic_fetch_add_explicit(&decoder->frames_decoded, 1, memory_order_relaxed);
					status = next_status;
					info = next_info;
					if(info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)
						break;
				}
			}

			bool render = info.size != 0;
			AMediaCodec_releaseOutputBuffer(decoder->codec, (size_t)status, render);
			if(render)
				atomic_fetch_add_explicit(&decoder->frames_decoded, 1, memory_order_relaxed);
			if(info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)
			{
				CHIAKI_LOGI(decoder->log, "AMediaCodec reported EOS");
				break;
			}
		}
		else
		{
			chiaki_mutex_lock(&decoder->codec_mutex);
			bool shutdown = decoder->shutdown_output;
			chiaki_mutex_unlock(&decoder->codec_mutex);
			if(shutdown)
			{
				CHIAKI_LOGI(decoder->log, "Video Decoder Output Thread detected shutdown after reported error");
				break;
			}
		}
	}

	CHIAKI_LOGI(decoder->log, "Video Decoder Output Thread exiting");

	return NULL;
}

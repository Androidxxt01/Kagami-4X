// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>

#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/hardware_buffer.h>

#include <dlfcn.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "zerofg/zerofg.h"
#include "zerofg-shaders.h"

#define ZFG_TAG "KagamiZeroFG"
#define ZFG_LOGI(...) __android_log_print(ANDROID_LOG_INFO, ZFG_TAG, __VA_ARGS__)
#define ZFG_LOGW(...) __android_log_print(ANDROID_LOG_WARN, ZFG_TAG, __VA_ARGS__)
#define ZFG_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, ZFG_TAG, __VA_ARGS__)

namespace {

using PFN_AHardwareBuffer_fromHardwareBuffer = AHardwareBuffer* (*)(JNIEnv*, jobject);
using PFN_AHardwareBuffer_acquire = void (*)(AHardwareBuffer*);
using PFN_AHardwareBuffer_release = void (*)(AHardwareBuffer*);
using PFN_AHardwareBuffer_describe = void (*)(const AHardwareBuffer*, AHardwareBuffer_Desc*);

struct AndroidHwBufApi {
	void* lib = nullptr;
	PFN_AHardwareBuffer_fromHardwareBuffer fromHardwareBuffer = nullptr;
	PFN_AHardwareBuffer_acquire acquire = nullptr;
	PFN_AHardwareBuffer_release release = nullptr;
	PFN_AHardwareBuffer_describe describe = nullptr;

	bool load() {
		if (fromHardwareBuffer && acquire && release && describe)
			return true;
		lib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
		if (!lib)
			return false;
		fromHardwareBuffer = reinterpret_cast<PFN_AHardwareBuffer_fromHardwareBuffer>(
			dlsym(lib, "AHardwareBuffer_fromHardwareBuffer"));
		acquire = reinterpret_cast<PFN_AHardwareBuffer_acquire>(
			dlsym(lib, "AHardwareBuffer_acquire"));
		release = reinterpret_cast<PFN_AHardwareBuffer_release>(
			dlsym(lib, "AHardwareBuffer_release"));
		describe = reinterpret_cast<PFN_AHardwareBuffer_describe>(
			dlsym(lib, "AHardwareBuffer_describe"));
		return fromHardwareBuffer && acquire && release && describe;
	}
};

static AndroidHwBufApi gHwBufApi;

struct VkDispatch {
	void* lib = nullptr;
	PFN_vkGetInstanceProcAddr vkGetInstanceProcAddr = nullptr;
	PFN_vkEnumerateInstanceVersion vkEnumerateInstanceVersion = nullptr;
	PFN_vkCreateInstance vkCreateInstance = nullptr;
	PFN_vkDestroyInstance vkDestroyInstance = nullptr;
	PFN_vkEnumeratePhysicalDevices vkEnumeratePhysicalDevices = nullptr;
	PFN_vkGetPhysicalDeviceProperties vkGetPhysicalDeviceProperties = nullptr;
	PFN_vkGetPhysicalDeviceProperties2 vkGetPhysicalDeviceProperties2 = nullptr;
	PFN_vkGetPhysicalDeviceFeatures2 vkGetPhysicalDeviceFeatures2 = nullptr;
	PFN_vkGetPhysicalDeviceFormatProperties vkGetPhysicalDeviceFormatProperties = nullptr;
	PFN_vkGetPhysicalDeviceMemoryProperties vkGetPhysicalDeviceMemoryProperties = nullptr;
	PFN_vkGetPhysicalDeviceQueueFamilyProperties vkGetPhysicalDeviceQueueFamilyProperties = nullptr;
	PFN_vkEnumerateDeviceExtensionProperties vkEnumerateDeviceExtensionProperties = nullptr;
	PFN_vkCreateDevice vkCreateDevice = nullptr;
	PFN_vkGetDeviceProcAddr vkGetDeviceProcAddr = nullptr;

	PFN_vkCreateAndroidSurfaceKHR vkCreateAndroidSurfaceKHR = nullptr;
	PFN_vkDestroySurfaceKHR vkDestroySurfaceKHR = nullptr;
	PFN_vkGetPhysicalDeviceSurfaceSupportKHR vkGetPhysicalDeviceSurfaceSupportKHR = nullptr;
	PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR vkGetPhysicalDeviceSurfaceCapabilitiesKHR = nullptr;
	PFN_vkGetPhysicalDeviceSurfaceFormatsKHR vkGetPhysicalDeviceSurfaceFormatsKHR = nullptr;
	PFN_vkGetPhysicalDeviceSurfacePresentModesKHR vkGetPhysicalDeviceSurfacePresentModesKHR = nullptr;

	// Device-level
	PFN_vkDestroyDevice vkDestroyDevice = nullptr;
	PFN_vkDeviceWaitIdle vkDeviceWaitIdle = nullptr;
	PFN_vkGetDeviceQueue vkGetDeviceQueue = nullptr;
	PFN_vkQueueSubmit vkQueueSubmit = nullptr;
	PFN_vkQueueWaitIdle vkQueueWaitIdle = nullptr;
	PFN_vkQueuePresentKHR vkQueuePresentKHR = nullptr;

	PFN_vkCreateSwapchainKHR vkCreateSwapchainKHR = nullptr;
	PFN_vkDestroySwapchainKHR vkDestroySwapchainKHR = nullptr;
	PFN_vkGetSwapchainImagesKHR vkGetSwapchainImagesKHR = nullptr;
	PFN_vkAcquireNextImageKHR vkAcquireNextImageKHR = nullptr;

	PFN_vkCreateCommandPool vkCreateCommandPool = nullptr;
	PFN_vkDestroyCommandPool vkDestroyCommandPool = nullptr;
	PFN_vkAllocateCommandBuffers vkAllocateCommandBuffers = nullptr;
	PFN_vkFreeCommandBuffers vkFreeCommandBuffers = nullptr;
	PFN_vkResetCommandBuffer vkResetCommandBuffer = nullptr;
	PFN_vkBeginCommandBuffer vkBeginCommandBuffer = nullptr;
	PFN_vkEndCommandBuffer vkEndCommandBuffer = nullptr;

	PFN_vkCreateFence vkCreateFence = nullptr;
	PFN_vkDestroyFence vkDestroyFence = nullptr;
	PFN_vkWaitForFences vkWaitForFences = nullptr;
	PFN_vkResetFences vkResetFences = nullptr;
	PFN_vkCreateSemaphore vkCreateSemaphore = nullptr;
	PFN_vkDestroySemaphore vkDestroySemaphore = nullptr;

	PFN_vkCreateImage vkCreateImage = nullptr;
	PFN_vkDestroyImage vkDestroyImage = nullptr;
	PFN_vkGetImageMemoryRequirements vkGetImageMemoryRequirements = nullptr;
	PFN_vkAllocateMemory vkAllocateMemory = nullptr;
	PFN_vkFreeMemory vkFreeMemory = nullptr;
	PFN_vkBindImageMemory vkBindImageMemory = nullptr;
	PFN_vkCreateImageView vkCreateImageView = nullptr;
	PFN_vkDestroyImageView vkDestroyImageView = nullptr;

	PFN_vkGetAndroidHardwareBufferPropertiesANDROID vkGetAndroidHardwareBufferPropertiesANDROID = nullptr;
	PFN_vkCreateSamplerYcbcrConversion vkCreateSamplerYcbcrConversion = nullptr;
	PFN_vkDestroySamplerYcbcrConversion vkDestroySamplerYcbcrConversion = nullptr;

	PFN_vkCreateSampler vkCreateSampler = nullptr;
	PFN_vkDestroySampler vkDestroySampler = nullptr;
	PFN_vkCreateDescriptorSetLayout vkCreateDescriptorSetLayout = nullptr;
	PFN_vkDestroyDescriptorSetLayout vkDestroyDescriptorSetLayout = nullptr;
	PFN_vkCreateDescriptorPool vkCreateDescriptorPool = nullptr;
	PFN_vkDestroyDescriptorPool vkDestroyDescriptorPool = nullptr;
	PFN_vkAllocateDescriptorSets vkAllocateDescriptorSets = nullptr;
	PFN_vkFreeDescriptorSets vkFreeDescriptorSets = nullptr;
	PFN_vkUpdateDescriptorSets vkUpdateDescriptorSets = nullptr;
	PFN_vkCreatePipelineLayout vkCreatePipelineLayout = nullptr;
	PFN_vkDestroyPipelineLayout vkDestroyPipelineLayout = nullptr;
	PFN_vkCreateShaderModule vkCreateShaderModule = nullptr;
	PFN_vkDestroyShaderModule vkDestroyShaderModule = nullptr;
	PFN_vkCreateRenderPass vkCreateRenderPass = nullptr;
	PFN_vkDestroyRenderPass vkDestroyRenderPass = nullptr;
	PFN_vkCreateFramebuffer vkCreateFramebuffer = nullptr;
	PFN_vkDestroyFramebuffer vkDestroyFramebuffer = nullptr;
	PFN_vkCreateGraphicsPipelines vkCreateGraphicsPipelines = nullptr;
	PFN_vkDestroyPipeline vkDestroyPipeline = nullptr;

	PFN_vkCmdPipelineBarrier vkCmdPipelineBarrier = nullptr;
	PFN_vkCmdBeginRenderPass vkCmdBeginRenderPass = nullptr;
	PFN_vkCmdEndRenderPass vkCmdEndRenderPass = nullptr;
	PFN_vkCmdBindPipeline vkCmdBindPipeline = nullptr;
	PFN_vkCmdBindDescriptorSets vkCmdBindDescriptorSets = nullptr;
	PFN_vkCmdSetViewport vkCmdSetViewport = nullptr;
	PFN_vkCmdSetScissor vkCmdSetScissor = nullptr;
	PFN_vkCmdDraw vkCmdDraw = nullptr;
	PFN_vkCmdBlitImage vkCmdBlitImage = nullptr;

	bool loadGlobal() {
		lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
		if (!lib)
			return false;
		vkGetInstanceProcAddr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
			dlsym(lib, "vkGetInstanceProcAddr"));
		if (!vkGetInstanceProcAddr)
			return false;
		vkEnumerateInstanceVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
			vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
		vkCreateInstance = reinterpret_cast<PFN_vkCreateInstance>(
			vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkCreateInstance"));
		return vkEnumerateInstanceVersion && vkCreateInstance;
	}

	template <typename T>
	void loadInst(VkInstance inst, T& fn, const char* name) {
		fn = reinterpret_cast<T>(vkGetInstanceProcAddr(inst, name));
	}

	template <typename T>
	void loadDev(VkDevice dev, T& fn, const char* name) {
		fn = reinterpret_cast<T>(vkGetDeviceProcAddr(dev, name));
	}

	bool loadInstance(VkInstance inst) {
		loadInst(inst, vkDestroyInstance, "vkDestroyInstance");
		loadInst(inst, vkEnumeratePhysicalDevices, "vkEnumeratePhysicalDevices");
		loadInst(inst, vkGetPhysicalDeviceProperties, "vkGetPhysicalDeviceProperties");
		loadInst(inst, vkGetPhysicalDeviceProperties2, "vkGetPhysicalDeviceProperties2");
		loadInst(inst, vkGetPhysicalDeviceFeatures2, "vkGetPhysicalDeviceFeatures2");
		loadInst(inst, vkGetPhysicalDeviceFormatProperties, "vkGetPhysicalDeviceFormatProperties");
		loadInst(inst, vkGetPhysicalDeviceMemoryProperties, "vkGetPhysicalDeviceMemoryProperties");
		loadInst(inst, vkGetPhysicalDeviceQueueFamilyProperties, "vkGetPhysicalDeviceQueueFamilyProperties");
		loadInst(inst, vkEnumerateDeviceExtensionProperties, "vkEnumerateDeviceExtensionProperties");
		loadInst(inst, vkCreateDevice, "vkCreateDevice");
		loadInst(inst, vkGetDeviceProcAddr, "vkGetDeviceProcAddr");
		loadInst(inst, vkCreateAndroidSurfaceKHR, "vkCreateAndroidSurfaceKHR");
		loadInst(inst, vkDestroySurfaceKHR, "vkDestroySurfaceKHR");
		loadInst(inst, vkGetPhysicalDeviceSurfaceSupportKHR, "vkGetPhysicalDeviceSurfaceSupportKHR");
		loadInst(inst, vkGetPhysicalDeviceSurfaceCapabilitiesKHR, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
		loadInst(inst, vkGetPhysicalDeviceSurfaceFormatsKHR, "vkGetPhysicalDeviceSurfaceFormatsKHR");
		loadInst(inst, vkGetPhysicalDeviceSurfacePresentModesKHR, "vkGetPhysicalDeviceSurfacePresentModesKHR");
		return vkDestroyInstance && vkEnumeratePhysicalDevices && vkGetPhysicalDeviceProperties2 &&
		       vkGetPhysicalDeviceFeatures2 && vkCreateDevice && vkGetDeviceProcAddr &&
		       vkCreateAndroidSurfaceKHR && vkDestroySurfaceKHR;
	}

	bool loadDevice(VkDevice dev) {
		loadDev(dev, vkDestroyDevice, "vkDestroyDevice");
		loadDev(dev, vkDeviceWaitIdle, "vkDeviceWaitIdle");
		loadDev(dev, vkGetDeviceQueue, "vkGetDeviceQueue");
		loadDev(dev, vkQueueSubmit, "vkQueueSubmit");
		loadDev(dev, vkQueueWaitIdle, "vkQueueWaitIdle");
		loadDev(dev, vkQueuePresentKHR, "vkQueuePresentKHR");
		loadDev(dev, vkCreateSwapchainKHR, "vkCreateSwapchainKHR");
		loadDev(dev, vkDestroySwapchainKHR, "vkDestroySwapchainKHR");
		loadDev(dev, vkGetSwapchainImagesKHR, "vkGetSwapchainImagesKHR");
		loadDev(dev, vkAcquireNextImageKHR, "vkAcquireNextImageKHR");
		loadDev(dev, vkCreateCommandPool, "vkCreateCommandPool");
		loadDev(dev, vkDestroyCommandPool, "vkDestroyCommandPool");
		loadDev(dev, vkAllocateCommandBuffers, "vkAllocateCommandBuffers");
		loadDev(dev, vkFreeCommandBuffers, "vkFreeCommandBuffers");
		loadDev(dev, vkResetCommandBuffer, "vkResetCommandBuffer");
		loadDev(dev, vkBeginCommandBuffer, "vkBeginCommandBuffer");
		loadDev(dev, vkEndCommandBuffer, "vkEndCommandBuffer");
		loadDev(dev, vkCreateFence, "vkCreateFence");
		loadDev(dev, vkDestroyFence, "vkDestroyFence");
		loadDev(dev, vkWaitForFences, "vkWaitForFences");
		loadDev(dev, vkResetFences, "vkResetFences");
		loadDev(dev, vkCreateSemaphore, "vkCreateSemaphore");
		loadDev(dev, vkDestroySemaphore, "vkDestroySemaphore");
		loadDev(dev, vkCreateImage, "vkCreateImage");
		loadDev(dev, vkDestroyImage, "vkDestroyImage");
		loadDev(dev, vkGetImageMemoryRequirements, "vkGetImageMemoryRequirements");
		loadDev(dev, vkAllocateMemory, "vkAllocateMemory");
		loadDev(dev, vkFreeMemory, "vkFreeMemory");
		loadDev(dev, vkBindImageMemory, "vkBindImageMemory");
		loadDev(dev, vkCreateImageView, "vkCreateImageView");
		loadDev(dev, vkDestroyImageView, "vkDestroyImageView");
		loadDev(dev, vkGetAndroidHardwareBufferPropertiesANDROID, "vkGetAndroidHardwareBufferPropertiesANDROID");
		loadDev(dev, vkCreateSamplerYcbcrConversion, "vkCreateSamplerYcbcrConversion");
		loadDev(dev, vkDestroySamplerYcbcrConversion, "vkDestroySamplerYcbcrConversion");
		loadDev(dev, vkCreateSampler, "vkCreateSampler");
		loadDev(dev, vkDestroySampler, "vkDestroySampler");
		loadDev(dev, vkCreateDescriptorSetLayout, "vkCreateDescriptorSetLayout");
		loadDev(dev, vkDestroyDescriptorSetLayout, "vkDestroyDescriptorSetLayout");
		loadDev(dev, vkCreateDescriptorPool, "vkCreateDescriptorPool");
		loadDev(dev, vkDestroyDescriptorPool, "vkDestroyDescriptorPool");
		loadDev(dev, vkAllocateDescriptorSets, "vkAllocateDescriptorSets");
		loadDev(dev, vkFreeDescriptorSets, "vkFreeDescriptorSets");
		loadDev(dev, vkUpdateDescriptorSets, "vkUpdateDescriptorSets");
		loadDev(dev, vkCreatePipelineLayout, "vkCreatePipelineLayout");
		loadDev(dev, vkDestroyPipelineLayout, "vkDestroyPipelineLayout");
		loadDev(dev, vkCreateShaderModule, "vkCreateShaderModule");
		loadDev(dev, vkDestroyShaderModule, "vkDestroyShaderModule");
		loadDev(dev, vkCreateRenderPass, "vkCreateRenderPass");
		loadDev(dev, vkDestroyRenderPass, "vkDestroyRenderPass");
		loadDev(dev, vkCreateFramebuffer, "vkCreateFramebuffer");
		loadDev(dev, vkDestroyFramebuffer, "vkDestroyFramebuffer");
		loadDev(dev, vkCreateGraphicsPipelines, "vkCreateGraphicsPipelines");
		loadDev(dev, vkDestroyPipeline, "vkDestroyPipeline");
		loadDev(dev, vkCmdPipelineBarrier, "vkCmdPipelineBarrier");
		loadDev(dev, vkCmdBeginRenderPass, "vkCmdBeginRenderPass");
		loadDev(dev, vkCmdEndRenderPass, "vkCmdEndRenderPass");
		loadDev(dev, vkCmdBindPipeline, "vkCmdBindPipeline");
		loadDev(dev, vkCmdBindDescriptorSets, "vkCmdBindDescriptorSets");
		loadDev(dev, vkCmdSetViewport, "vkCmdSetViewport");
		loadDev(dev, vkCmdSetScissor, "vkCmdSetScissor");
		loadDev(dev, vkCmdDraw, "vkCmdDraw");
		loadDev(dev, vkCmdBlitImage, "vkCmdBlitImage");

		return vkDestroyDevice && vkCreateSwapchainKHR && vkGetAndroidHardwareBufferPropertiesANDROID &&
		       vkCreateSamplerYcbcrConversion && vkCreateGraphicsPipelines && vkCmdBlitImage;
	}

	void unload() {
		if (lib) {
			dlclose(lib);
			lib = nullptr;
		}
	}
};

struct FrameSlot {
	VkImage image = VK_NULL_HANDLE;
	VkDeviceMemory memory = VK_NULL_HANDLE;
	VkImageView view = VK_NULL_HANDLE;
	VkFramebuffer framebuffer = VK_NULL_HANDLE;
	VkImageLayout layout = VK_IMAGE_LAYOUT_UNDEFINED;
	uint64_t sequence = 0;
};

struct BlitPipelineState {
	uint64_t externalFormat = 0;
	VkSamplerYcbcrConversion conversion = VK_NULL_HANDLE;
	VkSampler sampler = VK_NULL_HANDLE;
	VkDescriptorSetLayout descLayout = VK_NULL_HANDLE;
	VkPipelineLayout pipeLayout = VK_NULL_HANDLE;
	VkPipeline pipeline = VK_NULL_HANDLE;
};

static bool hasExtension(const std::vector<VkExtensionProperties>& exts, const char* name) {
	for (const auto& e : exts) {
		if (strcmp(e.extensionName, name) == 0)
			return true;
	}
	return false;
}

class ZeroFgRenderer {
public:
	~ZeroFgRenderer() {
		destroy();
	}

	bool init(ANativeWindow* window, uint32_t videoWidth, uint32_t videoHeight, int multiplier) {
		if (!window || videoWidth < 64 || videoHeight < 64)
			return false;
		if (!gHwBufApi.load()) {
			ZFG_LOGE("AHardwareBuffer NDK API unavailable");
			return false;
		}
		if (!vk_.loadGlobal()) {
			ZFG_LOGE("libvulkan.so unavailable");
			return false;
		}

		uint32_t instVersion = VK_API_VERSION_1_0;
		if (vk_.vkEnumerateInstanceVersion(&instVersion) != VK_SUCCESS || instVersion < VK_API_VERSION_1_3) {
			ZFG_LOGW("Vulkan 1.3 not supported by loader (version=0x%x)", instVersion);
			return false;
		}

		window_ = window;
		ANativeWindow_acquire(window_);
		videoWidth_ = videoWidth;
		videoHeight_ = videoHeight;
		multiplier_.store(std::clamp(multiplier, 1, 3), std::memory_order_relaxed);

		VkApplicationInfo appInfo{};
		appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
		appInfo.pApplicationName = "Kagami 4X";
		appInfo.applicationVersion = VK_MAKE_VERSION(1, 0, 0);
		appInfo.pEngineName = "ZeroFG";
		appInfo.engineVersion = VK_MAKE_VERSION(1, 3, 0);
		appInfo.apiVersion = VK_API_VERSION_1_3;

		const char* instExts[] = {
			VK_KHR_SURFACE_EXTENSION_NAME,
			VK_KHR_ANDROID_SURFACE_EXTENSION_NAME,
		};
		VkInstanceCreateInfo instCi{};
		instCi.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
		instCi.pApplicationInfo = &appInfo;
		instCi.enabledExtensionCount = 2;
		instCi.ppEnabledExtensionNames = instExts;

		if (vk_.vkCreateInstance(&instCi, nullptr, &instance_) != VK_SUCCESS) {
			ZFG_LOGE("vkCreateInstance failed");
			return false;
		}
		if (!vk_.loadInstance(instance_)) {
			ZFG_LOGE("Failed to resolve Vulkan instance functions");
			return false;
		}

		VkAndroidSurfaceCreateInfoKHR surfCi{};
		surfCi.sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR;
		surfCi.window = window_;
		if (vk_.vkCreateAndroidSurfaceKHR(instance_, &surfCi, nullptr, &surface_) != VK_SUCCESS) {
			ZFG_LOGE("vkCreateAndroidSurfaceKHR failed");
			return false;
		}

		if (!pickPhysicalDeviceAndCreateDevice())
			return false;

		if (!createSyncAndCommands())
			return false;

		if (!createRenderPassAndShaders())
			return false;

		if (!createFrameSlots())
			return false;

		if (!createSwapchain())
			return false;

		if (!createZeroFg())
			return false;

		running_.store(true, std::memory_order_release);
		worker_ = std::thread(&ZeroFgRenderer::workerLoop, this);
		ZFG_LOGI("ZeroFG Vulkan 1.3 renderer initialized (%ux%u, multiplier=%dx)",
			videoWidth_, videoHeight_, multiplier_.load());
		return true;
	}

	void setMultiplier(int multiplier) {
		multiplier_.store(std::clamp(multiplier, 1, 3), std::memory_order_relaxed);
	}

	void requestSwapchainRecreate() {
		swapchainDirty_.store(true, std::memory_order_release);
	}

	void submitHardwareBuffer(AHardwareBuffer* hwBuf, int64_t timestampNs) {
		if (!hwBuf || !running_.load(std::memory_order_acquire))
			return;
		gHwBufApi.acquire(hwBuf);
		{
			std::lock_guard<std::mutex> lock(queueMutex_);
			if (pendingHwBuf_) {
				gHwBufApi.release(pendingHwBuf_);
			}
			pendingHwBuf_ = hwBuf;
			pendingTimestampNs_ = timestampNs;
		}
		queueCv_.notify_one();
	}

	void destroy() {
		running_.store(false, std::memory_order_release);
		queueCv_.notify_all();
		if (worker_.joinable()) {
			worker_.join();
		}
		{
			std::lock_guard<std::mutex> lock(queueMutex_);
			if (pendingHwBuf_) {
				gHwBufApi.release(pendingHwBuf_);
				pendingHwBuf_ = nullptr;
			}
		}

		if (device_ != VK_NULL_HANDLE && vk_.vkDeviceWaitIdle) {
			vk_.vkDeviceWaitIdle(device_);
		}

		interpolator_.reset();

		destroyBlitPipelines();
		destroySwapchain();
		destroyFrameSlots();

		if (device_ != VK_NULL_HANDLE) {
			if (vertModule_) vk_.vkDestroyShaderModule(device_, vertModule_, nullptr);
			if (fragModule_) vk_.vkDestroyShaderModule(device_, fragModule_, nullptr);
			if (renderPass_) vk_.vkDestroyRenderPass(device_, renderPass_, nullptr);
			if (descPool_) vk_.vkDestroyDescriptorPool(device_, descPool_, nullptr);
			if (acquireSem_) vk_.vkDestroySemaphore(device_, acquireSem_, nullptr);
			if (renderSem_) vk_.vkDestroySemaphore(device_, renderSem_, nullptr);
			if (cmdFence_) vk_.vkDestroyFence(device_, cmdFence_, nullptr);
			if (cmdPool_) vk_.vkDestroyCommandPool(device_, cmdPool_, nullptr);
			vk_.vkDestroyDevice(device_, nullptr);
			device_ = VK_NULL_HANDLE;
		}

		if (instance_ != VK_NULL_HANDLE) {
			if (surface_) vk_.vkDestroySurfaceKHR(instance_, surface_, nullptr);
			vk_.vkDestroyInstance(instance_, nullptr);
			instance_ = VK_NULL_HANDLE;
		}
		surface_ = VK_NULL_HANDLE;
		if (window_) {
			ANativeWindow_release(window_);
			window_ = nullptr;
		}
		vk_.unload();
	}

private:
	uint32_t findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags required) const {
		for (uint32_t i = 0; i < memProps_.memoryTypeCount; ++i) {
			if ((typeBits & (1u << i)) && ((memProps_.memoryTypes[i].propertyFlags & required) == required))
				return i;
		}
		for (uint32_t i = 0; i < memProps_.memoryTypeCount; ++i) {
			if (typeBits & (1u << i))
				return i;
		}
		return UINT32_MAX;
	}

	bool pickPhysicalDeviceAndCreateDevice() {
		uint32_t devCount = 0;
		vk_.vkEnumeratePhysicalDevices(instance_, &devCount, nullptr);
		if (devCount == 0)
			return false;
		std::vector<VkPhysicalDevice> devs(devCount);
		vk_.vkEnumeratePhysicalDevices(instance_, &devCount, devs.data());

		for (VkPhysicalDevice pd : devs) {
			VkPhysicalDeviceSubgroupProperties subgroupProps{};
			subgroupProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES;
			VkPhysicalDeviceProperties2 props2{};
			props2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
			props2.pNext = &subgroupProps;
			vk_.vkGetPhysicalDeviceProperties2(pd, &props2);

			if (props2.properties.apiVersion < VK_API_VERSION_1_3)
				continue;

			VkPhysicalDeviceVulkan13Features f13{};
			f13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
			VkPhysicalDeviceVulkan12Features f12{};
			f12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
			f12.pNext = &f13;
			VkPhysicalDeviceVulkan11Features f11{};
			f11.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
			f11.pNext = &f12;
			VkPhysicalDeviceFeatures2 f2{};
			f2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
			f2.pNext = &f11;
			vk_.vkGetPhysicalDeviceFeatures2(pd, &f2);

			if (!f13.synchronization2 || !f11.samplerYcbcrConversion || !f2.features.shaderStorageImageExtendedFormats)
				continue;

			uint32_t extCount = 0;
			vk_.vkEnumerateDeviceExtensionProperties(pd, nullptr, &extCount, nullptr);
			std::vector<VkExtensionProperties> exts(extCount);
			vk_.vkEnumerateDeviceExtensionProperties(pd, nullptr, &extCount, exts.data());
			if (!hasExtension(exts, VK_KHR_SWAPCHAIN_EXTENSION_NAME) ||
			    !hasExtension(exts, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME))
				continue;

			uint32_t qCount = 0;
			vk_.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qCount, nullptr);
			std::vector<VkQueueFamilyProperties> qProps(qCount);
			vk_.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qCount, qProps.data());

			uint32_t chosenQ = UINT32_MAX;
			for (uint32_t i = 0; i < qCount; ++i) {
				VkBool32 presentSupport = VK_FALSE;
				vk_.vkGetPhysicalDeviceSurfaceSupportKHR(pd, i, surface_, &presentSupport);
				if ((qProps[i].queueFlags & (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) ==
				        (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT) &&
				    presentSupport) {
					chosenQ = i;
					break;
				}
			}
			if (chosenQ == UINT32_MAX)
				continue;

			physDevice_ = pd;
			queueFamily_ = chosenQ;
			vk_.vkGetPhysicalDeviceMemoryProperties(pd, &memProps_);

			std::vector<const char*> enabledExts = {
				VK_KHR_SWAPCHAIN_EXTENSION_NAME,
				VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
			};
			if (hasExtension(exts, VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME))
				enabledExts.push_back(VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);

			VkPhysicalDeviceVulkan13Features en13{};
			en13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
			en13.synchronization2 = VK_TRUE;

			VkPhysicalDeviceVulkan12Features en12{};
			en12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
			en12.pNext = &en13;
			en12.shaderFloat16 = f12.shaderFloat16;

			VkPhysicalDeviceVulkan11Features en11{};
			en11.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
			en11.pNext = &en12;
			en11.samplerYcbcrConversion = VK_TRUE;

			VkPhysicalDeviceFeatures2 en2{};
			en2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
			en2.pNext = &en11;
			en2.features.shaderStorageImageExtendedFormats = VK_TRUE;

			float prio = 1.0f;
			VkDeviceQueueCreateInfo qCi{};
			qCi.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
			qCi.queueFamilyIndex = queueFamily_;
			qCi.queueCount = 1;
			qCi.pQueuePriorities = &prio;

			VkDeviceCreateInfo devCi{};
			devCi.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
			devCi.pNext = &en2;
			devCi.queueCreateInfoCount = 1;
			devCi.pQueueCreateInfos = &qCi;
			devCi.enabledExtensionCount = static_cast<uint32_t>(enabledExts.size());
			devCi.ppEnabledExtensionNames = enabledExts.data();

			if (vk_.vkCreateDevice(physDevice_, &devCi, nullptr, &device_) != VK_SUCCESS) {
				ZFG_LOGE("vkCreateDevice failed");
				return false;
			}
			if (!vk_.loadDevice(device_)) {
				ZFG_LOGE("Failed to load Vulkan device functions");
				return false;
			}
			vk_.vkGetDeviceQueue(device_, queueFamily_, 0, &queue_);

			caps_ = {};
			caps_.effective_api_version = VK_API_VERSION_1_3;
			caps_.synchronization2_enabled = true;
			caps_.shader_storage_image_extended_formats_enabled = true;
			caps_.shader_float16_supported = f12.shaderFloat16 == VK_TRUE;
			caps_.shader_float16_enabled = en12.shaderFloat16 == VK_TRUE;
			caps_.subgroup_size = subgroupProps.subgroupSize;
			caps_.subgroup_supported_stages = subgroupProps.supportedStages;
			caps_.subgroup_supported_operations = subgroupProps.supportedOperations;

			ZFG_LOGI("Selected Vulkan 1.3 GPU: %s (fp16=%d, subgroup=%u)",
				props2.properties.deviceName, caps_.shader_float16_enabled ? 1 : 0, caps_.subgroup_size);
			return true;
		}

		ZFG_LOGW("No compatible Vulkan 1.3 device found for ZeroFG");
		return false;
	}

	bool createSyncAndCommands() {
		VkCommandPoolCreateInfo poolCi{};
		poolCi.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
		poolCi.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
		poolCi.queueFamilyIndex = queueFamily_;
		if (vk_.vkCreateCommandPool(device_, &poolCi, nullptr, &cmdPool_) != VK_SUCCESS)
			return false;

		VkCommandBufferAllocateInfo allocInfo{};
		allocInfo.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
		allocInfo.commandPool = cmdPool_;
		allocInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
		allocInfo.commandBufferCount = 1;
		if (vk_.vkAllocateCommandBuffers(device_, &allocInfo, &cmdBuf_) != VK_SUCCESS)
			return false;

		VkFenceCreateInfo fenceCi{};
		fenceCi.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
		if (vk_.vkCreateFence(device_, &fenceCi, nullptr, &cmdFence_) != VK_SUCCESS)
			return false;

		VkSemaphoreCreateInfo semCi{};
		semCi.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
		if (vk_.vkCreateSemaphore(device_, &semCi, nullptr, &acquireSem_) != VK_SUCCESS)
			return false;
		if (vk_.vkCreateSemaphore(device_, &semCi, nullptr, &renderSem_) != VK_SUCCESS)
			return false;

		VkDescriptorPoolSize poolSize{};
		poolSize.type = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
		poolSize.descriptorCount = 16;
		VkDescriptorPoolCreateInfo dpCi{};
		dpCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
		dpCi.flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT;
		dpCi.maxSets = 16;
		dpCi.poolSizeCount = 1;
		dpCi.pPoolSizes = &poolSize;
		return vk_.vkCreateDescriptorPool(device_, &dpCi, nullptr, &descPool_) == VK_SUCCESS;
	}

	bool createRenderPassAndShaders() {
		// Pick optimal slot format: prefer A2B10G10R10_UNORM_PACK32 (ZeroFG native direct storage)
		VkFormatProperties fp10{};
		vk_.vkGetPhysicalDeviceFormatProperties(physDevice_, VK_FORMAT_A2B10G10R10_UNORM_PACK32, &fp10);
		VkFormatFeatureFlags need =
			VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT |
			VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
			VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT |
			VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
			VK_FORMAT_FEATURE_BLIT_SRC_BIT |
			VK_FORMAT_FEATURE_BLIT_DST_BIT;
		if ((fp10.optimalTilingFeatures & need) == need) {
			slotFormat_ = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
		} else {
			slotFormat_ = VK_FORMAT_R8G8B8A8_UNORM;
		}

		VkAttachmentDescription colorAtt{};
		colorAtt.format = slotFormat_;
		colorAtt.samples = VK_SAMPLE_COUNT_1_BIT;
		colorAtt.loadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
		colorAtt.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
		colorAtt.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
		colorAtt.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
		colorAtt.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
		colorAtt.finalLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

		VkAttachmentReference colorRef{};
		colorRef.attachment = 0;
		colorRef.layout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;

		VkSubpassDescription subpass{};
		subpass.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
		subpass.colorAttachmentCount = 1;
		subpass.pColorAttachments = &colorRef;

		VkSubpassDependency dep{};
		dep.srcSubpass = 0;
		dep.dstSubpass = VK_SUBPASS_EXTERNAL;
		dep.srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
		dep.dstStageMask = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
		dep.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
		dep.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT;

		VkRenderPassCreateInfo rpCi{};
		rpCi.sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO;
		rpCi.attachmentCount = 1;
		rpCi.pAttachments = &colorAtt;
		rpCi.subpassCount = 1;
		rpCi.pSubpasses = &subpass;
		rpCi.dependencyCount = 1;
		rpCi.pDependencies = &dep;
		if (vk_.vkCreateRenderPass(device_, &rpCi, nullptr, &renderPass_) != VK_SUCCESS)
			return false;

		VkShaderModuleCreateInfo vCi{};
		vCi.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
		vCi.codeSize = sizeof(kZeroFgFullscreenVertSpv);
		vCi.pCode = kZeroFgFullscreenVertSpv;
		if (vk_.vkCreateShaderModule(device_, &vCi, nullptr, &vertModule_) != VK_SUCCESS)
			return false;

		VkShaderModuleCreateInfo fCi{};
		fCi.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
		fCi.codeSize = sizeof(kZeroFgBlitFragSpv);
		fCi.pCode = kZeroFgBlitFragSpv;
		return vk_.vkCreateShaderModule(device_, &fCi, nullptr, &fragModule_) == VK_SUCCESS;
	}

	bool createSlot(FrameSlot& slot, VkImageUsageFlags usage, bool withFramebuffer) {
		VkImageCreateInfo imgCi{};
		imgCi.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
		imgCi.imageType = VK_IMAGE_TYPE_2D;
		imgCi.format = slotFormat_;
		imgCi.extent = {videoWidth_, videoHeight_, 1};
		imgCi.mipLevels = 1;
		imgCi.arrayLayers = 1;
		imgCi.samples = VK_SAMPLE_COUNT_1_BIT;
		imgCi.tiling = VK_IMAGE_TILING_OPTIMAL;
		imgCi.usage = usage;
		imgCi.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
		imgCi.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
		if (vk_.vkCreateImage(device_, &imgCi, nullptr, &slot.image) != VK_SUCCESS)
			return false;

		VkMemoryRequirements req{};
		vk_.vkGetImageMemoryRequirements(device_, slot.image, &req);
		uint32_t memType = findMemoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
		if (memType == UINT32_MAX)
			return false;

		VkMemoryAllocateInfo alloc{};
		alloc.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
		alloc.allocationSize = req.size;
		alloc.memoryTypeIndex = memType;
		if (vk_.vkAllocateMemory(device_, &alloc, nullptr, &slot.memory) != VK_SUCCESS)
			return false;
		if (vk_.vkBindImageMemory(device_, slot.image, slot.memory, 0) != VK_SUCCESS)
			return false;

		VkImageViewCreateInfo ivCi{};
		ivCi.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
		ivCi.image = slot.image;
		ivCi.viewType = VK_IMAGE_VIEW_TYPE_2D;
		ivCi.format = slotFormat_;
		ivCi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
		if (vk_.vkCreateImageView(device_, &ivCi, nullptr, &slot.view) != VK_SUCCESS)
			return false;

		if (withFramebuffer) {
			VkFramebufferCreateInfo fbCi{};
			fbCi.sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO;
			fbCi.renderPass = renderPass_;
			fbCi.attachmentCount = 1;
			fbCi.pAttachments = &slot.view;
			fbCi.width = videoWidth_;
			fbCi.height = videoHeight_;
			fbCi.layers = 1;
			if (vk_.vkCreateFramebuffer(device_, &fbCi, nullptr, &slot.framebuffer) != VK_SUCCESS)
				return false;
		}
		slot.layout = VK_IMAGE_LAYOUT_UNDEFINED;
		return true;
	}

	void destroySlot(FrameSlot& slot) {
		if (device_ == VK_NULL_HANDLE)
			return;
		if (slot.framebuffer) vk_.vkDestroyFramebuffer(device_, slot.framebuffer, nullptr);
		if (slot.view) vk_.vkDestroyImageView(device_, slot.view, nullptr);
		if (slot.image) vk_.vkDestroyImage(device_, slot.image, nullptr);
		if (slot.memory) vk_.vkFreeMemory(device_, slot.memory, nullptr);
		slot = {};
	}

	bool createFrameSlots() {
		VkImageUsageFlags realUsage =
			VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT |
			VK_IMAGE_USAGE_SAMPLED_BIT |
			VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
		VkImageUsageFlags synthUsage =
			VK_IMAGE_USAGE_STORAGE_BIT |
			VK_IMAGE_USAGE_SAMPLED_BIT |
			VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
			VK_IMAGE_USAGE_TRANSFER_DST_BIT;

		if (!createSlot(realSlots_[0], realUsage, true)) return false;
		if (!createSlot(realSlots_[1], realUsage, true)) return false;
		if (!createSlot(synthSlot_, synthUsage, false)) return false;
		return true;
	}

	void destroyFrameSlots() {
		destroySlot(realSlots_[0]);
		destroySlot(realSlots_[1]);
		destroySlot(synthSlot_);
	}

	bool createSwapchain() {
		VkSurfaceCapabilitiesKHR sc{};
		if (vk_.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physDevice_, surface_, &sc) != VK_SUCCESS)
			return false;

		uint32_t fmtCount = 0;
		vk_.vkGetPhysicalDeviceSurfaceFormatsKHR(physDevice_, surface_, &fmtCount, nullptr);
		if (fmtCount == 0)
			return false;
		std::vector<VkSurfaceFormatKHR> fmts(fmtCount);
		vk_.vkGetPhysicalDeviceSurfaceFormatsKHR(physDevice_, surface_, &fmtCount, fmts.data());

		VkSurfaceFormatKHR chosenFmt = fmts[0];
		for (const auto& f : fmts) {
			if (f.format == VK_FORMAT_R8G8B8A8_UNORM && f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
				chosenFmt = f;
				break;
			}
		}

		uint32_t pmCount = 0;
		vk_.vkGetPhysicalDeviceSurfacePresentModesKHR(physDevice_, surface_, &pmCount, nullptr);
		std::vector<VkPresentModeKHR> pms(pmCount);
		vk_.vkGetPhysicalDeviceSurfacePresentModesKHR(physDevice_, surface_, &pmCount, pms.data());

		VkPresentModeKHR presentMode = VK_PRESENT_MODE_FIFO_KHR;
		for (auto pm : pms) {
			if (pm == VK_PRESENT_MODE_MAILBOX_KHR) {
				presentMode = pm;
				break;
			}
		}

		VkSurfaceTransformFlagBitsKHR preTransform =
			(sc.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
				? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
				: sc.currentTransform;

		VkExtent2D extent = sc.currentExtent;
		int32_t winW = window_ ? ANativeWindow_getWidth(window_) : 0;
		int32_t winH = window_ ? ANativeWindow_getHeight(window_) : 0;
		if (preTransform == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR && winW > 0 && winH > 0) {
			extent.width = std::clamp(static_cast<uint32_t>(winW), sc.minImageExtent.width, sc.maxImageExtent.width);
			extent.height = std::clamp(static_cast<uint32_t>(winH), sc.minImageExtent.height, sc.maxImageExtent.height);
		} else if (extent.width == UINT32_MAX || extent.width == 0 || extent.height == 0) {
			extent.width = std::clamp(videoWidth_, sc.minImageExtent.width, sc.maxImageExtent.width);
			extent.height = std::clamp(videoHeight_, sc.minImageExtent.height, sc.maxImageExtent.height);
		} else if (preTransform == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR &&
		           (sc.currentTransform == VK_SURFACE_TRANSFORM_ROTATE_90_BIT_KHR ||
		            sc.currentTransform == VK_SURFACE_TRANSFORM_ROTATE_270_BIT_KHR)) {
			std::swap(extent.width, extent.height);
		}
		if (extent.width == 0 || extent.height == 0)
			return false;

		uint32_t imgCount = std::max(3u, sc.minImageCount);
		if (sc.maxImageCount > 0 && imgCount > sc.maxImageCount)
			imgCount = sc.maxImageCount;

		VkCompositeAlphaFlagBitsKHR alpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
		if (!(sc.supportedCompositeAlpha & alpha))
			alpha = VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;

		VkSwapchainCreateInfoKHR swCi{};
		swCi.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR;
		swCi.surface = surface_;
		swCi.minImageCount = imgCount;
		swCi.imageFormat = chosenFmt.format;
		swCi.imageColorSpace = chosenFmt.colorSpace;
		swCi.imageExtent = extent;
		swCi.imageArrayLayers = 1;
		swCi.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
		swCi.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
		swCi.preTransform = preTransform;
		swCi.compositeAlpha = alpha;
		swCi.presentMode = presentMode;
		swCi.clipped = VK_TRUE;
		swCi.oldSwapchain = swapchain_;

		VkSwapchainKHR newSw = VK_NULL_HANDLE;
		if (vk_.vkCreateSwapchainKHR(device_, &swCi, nullptr, &newSw) != VK_SUCCESS)
			return false;

		if (swapchain_ != VK_NULL_HANDLE) {
			vk_.vkDestroySwapchainKHR(device_, swapchain_, nullptr);
		}
		swapchain_ = newSw;
		swapchainExtent_ = extent;

		uint32_t swCount = 0;
		vk_.vkGetSwapchainImagesKHR(device_, swapchain_, &swCount, nullptr);
		swapchainImages_.resize(swCount);
		vk_.vkGetSwapchainImagesKHR(device_, swapchain_, &swCount, swapchainImages_.data());
		swapchainDirty_.store(false, std::memory_order_release);
		return true;
	}

	void destroySwapchain() {
		if (device_ != VK_NULL_HANDLE && swapchain_ != VK_NULL_HANDLE) {
			vk_.vkDestroySwapchainKHR(device_, swapchain_, nullptr);
			swapchain_ = VK_NULL_HANDLE;
		}
		swapchainImages_.clear();
	}

	bool createZeroFg() {
		zerofg::CreateInfo info{};
		info.vulkan.instance = instance_;
		info.vulkan.physical_device = physDevice_;
		info.vulkan.device = device_;
		info.vulkan.get_instance_proc_addr = vk_.vkGetInstanceProcAddr;
		info.mode = zerofg::Mode::kReallyZero;
		info.backend = zerofg::Backend::kAuto;
		info.frame_context_count = 4;
		info.capabilities = caps_;

		zerofg::Status st = zerofg::Status::kSuccess;
		interpolator_ = zerofg::Interpolator::Create(info, &st);
		if (!interpolator_) {
			ZFG_LOGW("ZeroFG kAuto create failed (%d), retrying kCompat", static_cast<int>(st));
			info.backend = zerofg::Backend::kCompat;
			interpolator_ = zerofg::Interpolator::Create(info, &st);
		}
		if (!interpolator_) {
			ZFG_LOGE("ZeroFG Interpolator::Create failed (%d)", static_cast<int>(st));
			return false;
		}

		st = interpolator_->Resize(videoWidth_, videoHeight_, slotFormat_, slotFormat_);
		if (st != zerofg::Status::kSuccess) {
			ZFG_LOGW("ZeroFG Resize failed (%d), retrying kCompat", static_cast<int>(st));
			info.backend = zerofg::Backend::kCompat;
			interpolator_ = zerofg::Interpolator::Create(info, &st);
			if (!interpolator_)
				return false;
			st = interpolator_->Resize(videoWidth_, videoHeight_, slotFormat_, slotFormat_);
		}
		if (st != zerofg::Status::kSuccess) {
			ZFG_LOGE("ZeroFG Resize failed permanently (%d)", static_cast<int>(st));
			return false;
		}
		return true;
	}

	BlitPipelineState* getOrCreateBlitPipeline(const VkAndroidHardwareBufferFormatPropertiesANDROID& fmtProps) {
		uint64_t key = (fmtProps.format == VK_FORMAT_UNDEFINED) ? fmtProps.externalFormat : 0ULL;
		for (auto& p : blitPipelines_) {
			if (p.externalFormat == key)
				return &p;
		}

		BlitPipelineState state{};
		state.externalFormat = key;

		VkSamplerCreateInfo sampCi{};
		sampCi.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
		sampCi.magFilter = VK_FILTER_LINEAR;
		sampCi.minFilter = VK_FILTER_LINEAR;
		sampCi.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
		sampCi.addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
		sampCi.addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
		sampCi.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;

		VkSamplerYcbcrConversionInfo convInfo{};
		if (key != 0) {
			VkExternalFormatANDROID extFmt{};
			extFmt.sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID;
			extFmt.externalFormat = key;

			VkSamplerYcbcrConversionCreateInfo ycbcrCi{};
			ycbcrCi.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_CREATE_INFO;
			ycbcrCi.pNext = &extFmt;
			ycbcrCi.format = VK_FORMAT_UNDEFINED;
			ycbcrCi.ycbcrModel = fmtProps.suggestedYcbcrModel;
			ycbcrCi.ycbcrRange = fmtProps.suggestedYcbcrRange;
			ycbcrCi.components = fmtProps.samplerYcbcrConversionComponents;
			ycbcrCi.xChromaOffset = fmtProps.suggestedXChromaOffset;
			ycbcrCi.yChromaOffset = fmtProps.suggestedYChromaOffset;
			ycbcrCi.chromaFilter =
				(fmtProps.formatFeatures & VK_FORMAT_FEATURE_SAMPLED_IMAGE_YCBCR_CONVERSION_LINEAR_FILTER_BIT)
					? VK_FILTER_LINEAR
					: VK_FILTER_NEAREST;
			ycbcrCi.forceExplicitReconstruction = VK_FALSE;
			if (vk_.vkCreateSamplerYcbcrConversion(device_, &ycbcrCi, nullptr, &state.conversion) != VK_SUCCESS)
				return nullptr;

			convInfo.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO;
			convInfo.conversion = state.conversion;
			sampCi.pNext = &convInfo;
		}

		if (vk_.vkCreateSampler(device_, &sampCi, nullptr, &state.sampler) != VK_SUCCESS) {
			if (state.conversion) vk_.vkDestroySamplerYcbcrConversion(device_, state.conversion, nullptr);
			return nullptr;
		}

		VkDescriptorSetLayoutBinding bind{};
		bind.binding = 0;
		bind.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
		bind.descriptorCount = 1;
		bind.stageFlags = VK_SHADER_STAGE_FRAGMENT_BIT;
		bind.pImmutableSamplers = &state.sampler;

		VkDescriptorSetLayoutCreateInfo dslCi{};
		dslCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
		dslCi.bindingCount = 1;
		dslCi.pBindings = &bind;
		if (vk_.vkCreateDescriptorSetLayout(device_, &dslCi, nullptr, &state.descLayout) != VK_SUCCESS)
			return nullptr;

		VkPipelineLayoutCreateInfo plCi{};
		plCi.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
		plCi.setLayoutCount = 1;
		plCi.pSetLayouts = &state.descLayout;
		if (vk_.vkCreatePipelineLayout(device_, &plCi, nullptr, &state.pipeLayout) != VK_SUCCESS)
			return nullptr;

		VkPipelineShaderStageCreateInfo stages[2]{};
		stages[0].sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
		stages[0].stage = VK_SHADER_STAGE_VERTEX_BIT;
		stages[0].module = vertModule_;
		stages[0].pName = "main";
		stages[1].sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
		stages[1].stage = VK_SHADER_STAGE_FRAGMENT_BIT;
		stages[1].module = fragModule_;
		stages[1].pName = "main";

		VkPipelineVertexInputStateCreateInfo vi{};
		vi.sType = VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO;

		VkPipelineInputAssemblyStateCreateInfo ia{};
		ia.sType = VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO;
		ia.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;

		VkPipelineViewportStateCreateInfo vp{};
		vp.sType = VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO;
		vp.viewportCount = 1;
		vp.scissorCount = 1;

		VkPipelineRasterizationStateCreateInfo rs{};
		rs.sType = VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO;
		rs.polygonMode = VK_POLYGON_MODE_FILL;
		rs.cullMode = VK_CULL_MODE_NONE;
		rs.frontFace = VK_FRONT_FACE_COUNTER_CLOCKWISE;
		rs.lineWidth = 1.0f;

		VkPipelineMultisampleStateCreateInfo ms{};
		ms.sType = VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO;
		ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;

		VkPipelineColorBlendAttachmentState cba{};
		cba.colorWriteMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT |
		                     VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;
		VkPipelineColorBlendStateCreateInfo cb{};
		cb.sType = VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO;
		cb.attachmentCount = 1;
		cb.pAttachments = &cba;

		VkDynamicState dynStates[] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR};
		VkPipelineDynamicStateCreateInfo dyn{};
		dyn.sType = VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO;
		dyn.dynamicStateCount = 2;
		dyn.pDynamicStates = dynStates;

		VkGraphicsPipelineCreateInfo gpCi{};
		gpCi.sType = VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO;
		gpCi.stageCount = 2;
		gpCi.pStages = stages;
		gpCi.pVertexInputState = &vi;
		gpCi.pInputAssemblyState = &ia;
		gpCi.pViewportState = &vp;
		gpCi.pRasterizationState = &rs;
		gpCi.pMultisampleState = &ms;
		gpCi.pColorBlendState = &cb;
		gpCi.pDynamicState = &dyn;
		gpCi.layout = state.pipeLayout;
		gpCi.renderPass = renderPass_;
		gpCi.subpass = 0;

		if (vk_.vkCreateGraphicsPipelines(device_, VK_NULL_HANDLE, 1, &gpCi, nullptr, &state.pipeline) != VK_SUCCESS)
			return nullptr;

		blitPipelines_.push_back(state);
		return &blitPipelines_.back();
	}

	void destroyBlitPipelines() {
		if (device_ == VK_NULL_HANDLE)
			return;
		for (auto& p : blitPipelines_) {
			if (p.pipeline) vk_.vkDestroyPipeline(device_, p.pipeline, nullptr);
			if (p.pipeLayout) vk_.vkDestroyPipelineLayout(device_, p.pipeLayout, nullptr);
			if (p.descLayout) vk_.vkDestroyDescriptorSetLayout(device_, p.descLayout, nullptr);
			if (p.sampler) vk_.vkDestroySampler(device_, p.sampler, nullptr);
			if (p.conversion) vk_.vkDestroySamplerYcbcrConversion(device_, p.conversion, nullptr);
		}
		blitPipelines_.clear();
	}

	bool ingestHardwareBuffer(AHardwareBuffer* hwBuf, FrameSlot& dstSlot) {
		AHardwareBuffer_Desc desc{};
		gHwBufApi.describe(hwBuf, &desc);

		VkAndroidHardwareBufferFormatPropertiesANDROID fmtProps{};
		fmtProps.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID;
		VkAndroidHardwareBufferPropertiesANDROID ahbProps{};
		ahbProps.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID;
		ahbProps.pNext = &fmtProps;
		if (vk_.vkGetAndroidHardwareBufferPropertiesANDROID(device_, hwBuf, &ahbProps) != VK_SUCCESS)
			return false;

		BlitPipelineState* pipe = getOrCreateBlitPipeline(fmtProps);
		if (!pipe)
			return false;

		VkExternalFormatANDROID extFmt{};
		extFmt.sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID;
		extFmt.externalFormat = (fmtProps.format == VK_FORMAT_UNDEFINED) ? fmtProps.externalFormat : 0ULL;

		VkExternalMemoryImageCreateInfo extMemCi{};
		extMemCi.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO;
		extMemCi.pNext = (fmtProps.format == VK_FORMAT_UNDEFINED) ? &extFmt : nullptr;
		extMemCi.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;

		VkImageCreateInfo imgCi{};
		imgCi.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
		imgCi.pNext = &extMemCi;
		imgCi.imageType = VK_IMAGE_TYPE_2D;
		imgCi.format = fmtProps.format;
		imgCi.extent = {desc.width, desc.height, 1};
		imgCi.mipLevels = 1;
		imgCi.arrayLayers = 1;
		imgCi.samples = VK_SAMPLE_COUNT_1_BIT;
		imgCi.tiling = VK_IMAGE_TILING_OPTIMAL;
		imgCi.usage = VK_IMAGE_USAGE_SAMPLED_BIT;
		imgCi.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
		imgCi.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;

		VkImage srcImg = VK_NULL_HANDLE;
		VkDeviceMemory srcMem = VK_NULL_HANDLE;
		VkImageView srcView = VK_NULL_HANDLE;
		VkDescriptorSet descSet = VK_NULL_HANDLE;
		bool ok = false;

		do {
			if (vk_.vkCreateImage(device_, &imgCi, nullptr, &srcImg) != VK_SUCCESS)
				break;

			VkImportAndroidHardwareBufferInfoANDROID importInfo{};
			importInfo.sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID;
			importInfo.buffer = hwBuf;

			VkMemoryDedicatedAllocateInfo dedicated{};
			dedicated.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO;
			dedicated.pNext = &importInfo;
			dedicated.image = srcImg;

			uint32_t memType = findMemoryType(ahbProps.memoryTypeBits, 0);
			if (memType == UINT32_MAX)
				break;

			VkMemoryAllocateInfo alloc{};
			alloc.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
			alloc.pNext = &dedicated;
			alloc.allocationSize = ahbProps.allocationSize;
			alloc.memoryTypeIndex = memType;
			if (vk_.vkAllocateMemory(device_, &alloc, nullptr, &srcMem) != VK_SUCCESS)
				break;
			if (vk_.vkBindImageMemory(device_, srcImg, srcMem, 0) != VK_SUCCESS)
				break;

			VkSamplerYcbcrConversionInfo convInfo{};
			convInfo.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO;
			convInfo.conversion = pipe->conversion;

			VkImageViewCreateInfo ivCi{};
			ivCi.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
			ivCi.pNext = (pipe->conversion != VK_NULL_HANDLE) ? &convInfo : nullptr;
			ivCi.image = srcImg;
			ivCi.viewType = VK_IMAGE_VIEW_TYPE_2D;
			ivCi.format = fmtProps.format;
			ivCi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
			if (vk_.vkCreateImageView(device_, &ivCi, nullptr, &srcView) != VK_SUCCESS)
				break;

			VkDescriptorSetAllocateInfo dsAi{};
			dsAi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
			dsAi.descriptorPool = descPool_;
			dsAi.descriptorSetCount = 1;
			dsAi.pSetLayouts = &pipe->descLayout;
			if (vk_.vkAllocateDescriptorSets(device_, &dsAi, &descSet) != VK_SUCCESS)
				break;

			VkDescriptorImageInfo dii{};
			dii.imageView = srcView;
			dii.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

			VkWriteDescriptorSet wds{};
			wds.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
			wds.dstSet = descSet;
			wds.dstBinding = 0;
			wds.descriptorCount = 1;
			wds.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
			wds.pImageInfo = &dii;
			vk_.vkUpdateDescriptorSets(device_, 1, &wds, 0, nullptr);

			vk_.vkResetCommandBuffer(cmdBuf_, 0);
			VkCommandBufferBeginInfo bi{};
			bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
			bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
			vk_.vkBeginCommandBuffer(cmdBuf_, &bi);

			VkImageMemoryBarrier toShaderRead{};
			toShaderRead.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
			toShaderRead.srcAccessMask = 0;
			toShaderRead.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
			toShaderRead.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
			toShaderRead.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
			toShaderRead.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
			toShaderRead.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
			toShaderRead.image = srcImg;
			toShaderRead.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
			vk_.vkCmdPipelineBarrier(
				cmdBuf_,
				VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
				VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
				0, 0, nullptr, 0, nullptr, 1, &toShaderRead);

			VkRenderPassBeginInfo rpBi{};
			rpBi.sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO;
			rpBi.renderPass = renderPass_;
			rpBi.framebuffer = dstSlot.framebuffer;
			rpBi.renderArea = {{0, 0}, {videoWidth_, videoHeight_}};
			vk_.vkCmdBeginRenderPass(cmdBuf_, &rpBi, VK_SUBPASS_CONTENTS_INLINE);

			VkViewport vp{0.0f, 0.0f, static_cast<float>(videoWidth_), static_cast<float>(videoHeight_), 0.0f, 1.0f};
			VkRect2D sc{{0, 0}, {videoWidth_, videoHeight_}};
			vk_.vkCmdSetViewport(cmdBuf_, 0, 1, &vp);
			vk_.vkCmdSetScissor(cmdBuf_, 0, 1, &sc);
			vk_.vkCmdBindPipeline(cmdBuf_, VK_PIPELINE_BIND_POINT_GRAPHICS, pipe->pipeline);
			vk_.vkCmdBindDescriptorSets(cmdBuf_, VK_PIPELINE_BIND_POINT_GRAPHICS, pipe->pipeLayout, 0, 1, &descSet, 0, nullptr);
			vk_.vkCmdDraw(cmdBuf_, 3, 1, 0, 0);
			vk_.vkCmdEndRenderPass(cmdBuf_);
			vk_.vkEndCommandBuffer(cmdBuf_);

			vk_.vkResetFences(device_, 1, &cmdFence_);
			VkSubmitInfo si{};
			si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
			si.commandBufferCount = 1;
			si.pCommandBuffers = &cmdBuf_;
			if (vk_.vkQueueSubmit(queue_, 1, &si, cmdFence_) == VK_SUCCESS) {
				vk_.vkWaitForFences(device_, 1, &cmdFence_, VK_TRUE, UINT64_MAX);
				dstSlot.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
				ok = true;
			}
		} while (false);

		if (descSet) vk_.vkFreeDescriptorSets(device_, descPool_, 1, &descSet);
		if (srcView) vk_.vkDestroyImageView(device_, srcView, nullptr);
		if (srcImg) vk_.vkDestroyImage(device_, srcImg, nullptr);
		if (srcMem) vk_.vkFreeMemory(device_, srcMem, nullptr);
		return ok;
	}

	zerofg::Image wrapZeroFgImage(const FrameSlot& slot, VkImageUsageFlags usage) const {
		zerofg::Image img{};
		img.image = slot.image;
		img.view = slot.view;
		img.layout = slot.layout;
		img.format = slotFormat_;
		img.width = videoWidth_;
		img.height = videoHeight_;
		img.usage = usage;
		img.tiling = VK_IMAGE_TILING_OPTIMAL;
		img.view_type = VK_IMAGE_VIEW_TYPE_2D;
		img.creation_facts_known = true;
		img.sequence = slot.sequence;
		return img;
	}

	void cmdTransition(VkCommandBuffer cmd, VkImage img, VkImageLayout oldL, VkImageLayout newL,
	                   VkPipelineStageFlags srcStage, VkPipelineStageFlags dstStage,
	                   VkAccessFlags srcAcc, VkAccessFlags dstAcc) {
		VkImageMemoryBarrier b{};
		b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
		b.srcAccessMask = srcAcc;
		b.dstAccessMask = dstAcc;
		b.oldLayout = oldL;
		b.newLayout = newL;
		b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
		b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
		b.image = img;
		b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
		vk_.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, 0, nullptr, 0, nullptr, 1, &b);
	}

	bool presentSlot(FrameSlot& srcSlot, bool runZeroFg, const FrameSlot* prevSlot, float phase) {
		if (swapchainDirty_.load(std::memory_order_acquire) || swapchain_ == VK_NULL_HANDLE) {
			vk_.vkDeviceWaitIdle(device_);
			if (!createSwapchain())
				return false;
		}

		uint32_t imgIdx = 0;
		VkResult acq = vk_.vkAcquireNextImageKHR(device_, swapchain_, 100'000'000ULL, acquireSem_, VK_NULL_HANDLE, &imgIdx);
		if (acq == VK_ERROR_OUT_OF_DATE_KHR || acq == VK_SUBOPTIMAL_KHR) {
			vk_.vkDeviceWaitIdle(device_);
			if (!createSwapchain())
				return false;
			acq = vk_.vkAcquireNextImageKHR(device_, swapchain_, 100'000'000ULL, acquireSem_, VK_NULL_HANDLE, &imgIdx);
		}
		if (acq != VK_SUCCESS && acq != VK_SUBOPTIMAL_KHR)
			return false;

		vk_.vkResetCommandBuffer(cmdBuf_, 0);
		VkCommandBufferBeginInfo bi{};
		bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
		bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
		vk_.vkBeginCommandBuffer(cmdBuf_, &bi);

		FrameSlot* blitSource = &srcSlot;

		if (runZeroFg && interpolator_ && prevSlot) {
			if (synthSlot_.layout == VK_IMAGE_LAYOUT_UNDEFINED) {
				cmdTransition(cmdBuf_, synthSlot_.image,
					VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
					VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
					0, VK_ACCESS_SHADER_WRITE_BIT);
				synthSlot_.layout = VK_IMAGE_LAYOUT_GENERAL;
			}
			VkImageUsageFlags realUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
			VkImageUsageFlags synthUsage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

			zerofg::Image prevImg = wrapZeroFgImage(*prevSlot, realUsage);
			zerofg::Image currImg = wrapZeroFgImage(srcSlot, realUsage);
			zerofg::Image outImg = wrapZeroFgImage(synthSlot_, synthUsage);

			zerofg::Status zst = interpolator_->Interpolate(cmdBuf_, fgCtxIdx_, prevImg, currImg, phase, outImg);
			fgCtxIdx_ = (fgCtxIdx_ + 1) % 4;
			if (zst == zerofg::Status::kSuccess) {
				blitSource = &synthSlot_;
			}
		}

		// Transition blitSource -> TRANSFER_SRC_OPTIMAL
		VkImageLayout savedSrcLayout = blitSource->layout;
		cmdTransition(cmdBuf_, blitSource->image, savedSrcLayout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
			VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
			VK_ACCESS_MEMORY_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT);

		VkImage swImg = swapchainImages_[imgIdx];
		cmdTransition(cmdBuf_, swImg, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
			VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
			0, VK_ACCESS_TRANSFER_WRITE_BIT);

		VkImageBlit blit{};
		blit.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
		blit.srcOffsets[0] = {0, 0, 0};
		blit.srcOffsets[1] = {static_cast<int32_t>(videoWidth_), static_cast<int32_t>(videoHeight_), 1};
		blit.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
		blit.dstOffsets[0] = {0, 0, 0};
		blit.dstOffsets[1] = {static_cast<int32_t>(swapchainExtent_.width), static_cast<int32_t>(swapchainExtent_.height), 1};
		vk_.vkCmdBlitImage(
			cmdBuf_,
			blitSource->image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
			swImg, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
			1, &blit, VK_FILTER_LINEAR);

		// Restore blitSource layout
		cmdTransition(cmdBuf_, blitSource->image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, savedSrcLayout,
			VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
			VK_ACCESS_TRANSFER_READ_BIT, VK_ACCESS_SHADER_READ_BIT);

		// Transition swapchain -> PRESENT_SRC_KHR
		cmdTransition(cmdBuf_, swImg, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
			VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
			VK_ACCESS_TRANSFER_WRITE_BIT, 0);

		vk_.vkEndCommandBuffer(cmdBuf_);

		vk_.vkResetFences(device_, 1, &cmdFence_);
		VkPipelineStageFlags waitStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
		VkSubmitInfo si{};
		si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
		si.waitSemaphoreCount = 1;
		si.pWaitSemaphores = &acquireSem_;
		si.pWaitDstStageMask = &waitStage;
		si.commandBufferCount = 1;
		si.pCommandBuffers = &cmdBuf_;
		si.signalSemaphoreCount = 1;
		si.pSignalSemaphores = &renderSem_;

		if (vk_.vkQueueSubmit(queue_, 1, &si, cmdFence_) != VK_SUCCESS)
			return false;

		VkPresentInfoKHR pi{};
		pi.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR;
		pi.waitSemaphoreCount = 1;
		pi.pWaitSemaphores = &renderSem_;
		pi.swapchainCount = 1;
		pi.pSwapchains = &swapchain_;
		pi.pImageIndices = &imgIdx;
		VkResult pres = vk_.vkQueuePresentKHR(queue_, &pi);
		vk_.vkWaitForFences(device_, 1, &cmdFence_, VK_TRUE, UINT64_MAX);

		if (pres == VK_ERROR_OUT_OF_DATE_KHR || pres == VK_SUBOPTIMAL_KHR) {
			swapchainDirty_.store(true, std::memory_order_release);
		}
		return true;
	}

	void waitPaced(std::chrono::steady_clock::time_point until) {
		std::unique_lock<std::mutex> lock(queueMutex_);
		queueCv_.wait_until(lock, until, [this]() {
			return !running_.load(std::memory_order_acquire) || pendingHwBuf_ != nullptr;
		});
	}

	void workerLoop() {
		int currSlotIdx = 0;
		int prevSlotIdx = 1;
		bool hasPrev = false;
		uint64_t seq = 0;
		double emaDtMs = 16.667;
		auto lastRealArrive = std::chrono::steady_clock::now();
		bool haveArriveTime = false;

		while (running_.load(std::memory_order_acquire)) {
			AHardwareBuffer* hwBuf = nullptr;
			{
				std::unique_lock<std::mutex> lock(queueMutex_);
				queueCv_.wait(lock, [this]() {
					return !running_.load(std::memory_order_acquire) || pendingHwBuf_ != nullptr;
				});
				if (!running_.load(std::memory_order_acquire))
					break;
				hwBuf = pendingHwBuf_;
				pendingHwBuf_ = nullptr;
			}
			if (!hwBuf)
				continue;

			auto now = std::chrono::steady_clock::now();
			if (haveArriveTime) {
				double sampleMs = std::chrono::duration<double, std::milli>(now - lastRealArrive).count();
				if (sampleMs >= 10.0 && sampleMs <= 50.0) {
					emaDtMs = emaDtMs * 0.85 + sampleMs * 0.15;
				}
			}
			lastRealArrive = now;
			haveArriveTime = true;

			FrameSlot& currSlot = realSlots_[currSlotIdx];
			bool ingested = ingestHardwareBuffer(hwBuf, currSlot);
			gHwBufApi.release(hwBuf);
			if (!ingested)
				continue;

			currSlot.sequence = ++seq;
			int mult = multiplier_.load(std::memory_order_relaxed);

			if (hasPrev && mult >= 2) {
				const FrameSlot& prevSlot = realSlots_[prevSlotIdx];
				if (mult == 2) {
					presentSlot(currSlot, true, &prevSlot, 0.5f);
					auto halfStep = std::chrono::microseconds(static_cast<int64_t>(emaDtMs * 500.0));
					waitPaced(now + halfStep);
					if (running_.load(std::memory_order_acquire)) {
						presentSlot(currSlot, false, nullptr, 1.0f);
					}
				} else {
					auto step = std::chrono::microseconds(static_cast<int64_t>(emaDtMs * 333.0));
					presentSlot(currSlot, true, &prevSlot, 1.0f / 3.0f);
					waitPaced(now + step);
					if (running_.load(std::memory_order_acquire)) {
						presentSlot(currSlot, true, &prevSlot, 2.0f / 3.0f);
					}
					waitPaced(now + step * 2);
					if (running_.load(std::memory_order_acquire)) {
						presentSlot(currSlot, false, nullptr, 1.0f);
					}
				}
			} else {
				presentSlot(currSlot, false, nullptr, 1.0f);
			}

			prevSlotIdx = currSlotIdx;
			currSlotIdx = 1 - currSlotIdx;
			hasPrev = true;
		}
	}

	VkDispatch vk_{};
	ANativeWindow* window_ = nullptr;
	uint32_t videoWidth_ = 1280;
	uint32_t videoHeight_ = 720;

	VkInstance instance_ = VK_NULL_HANDLE;
	VkPhysicalDevice physDevice_ = VK_NULL_HANDLE;
	VkDevice device_ = VK_NULL_HANDLE;
	VkQueue queue_ = VK_NULL_HANDLE;
	uint32_t queueFamily_ = 0;
	VkPhysicalDeviceMemoryProperties memProps_{};
	zerofg::Capabilities caps_{};

	VkSurfaceKHR surface_ = VK_NULL_HANDLE;
	VkSwapchainKHR swapchain_ = VK_NULL_HANDLE;
	VkExtent2D swapchainExtent_{};
	std::vector<VkImage> swapchainImages_;
	std::atomic<bool> swapchainDirty_{false};

	VkCommandPool cmdPool_ = VK_NULL_HANDLE;
	VkCommandBuffer cmdBuf_ = VK_NULL_HANDLE;
	VkFence cmdFence_ = VK_NULL_HANDLE;
	VkSemaphore acquireSem_ = VK_NULL_HANDLE;
	VkSemaphore renderSem_ = VK_NULL_HANDLE;
	VkDescriptorPool descPool_ = VK_NULL_HANDLE;

	VkFormat slotFormat_ = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
	VkRenderPass renderPass_ = VK_NULL_HANDLE;
	VkShaderModule vertModule_ = VK_NULL_HANDLE;
	VkShaderModule fragModule_ = VK_NULL_HANDLE;
	std::vector<BlitPipelineState> blitPipelines_;

	FrameSlot realSlots_[2]{};
	FrameSlot synthSlot_{};
	std::unique_ptr<zerofg::Interpolator> interpolator_;
	uint32_t fgCtxIdx_ = 0;

	std::atomic<int> multiplier_{2};
	std::atomic<bool> running_{false};
	std::thread worker_;
	std::mutex queueMutex_;
	std::condition_variable queueCv_;
	AHardwareBuffer* pendingHwBuf_ = nullptr;
	int64_t pendingTimestampNs_ = 0;
};

static std::string probeVulkan13Diagnostics(bool* outSupported) {
	if (outSupported) *outSupported = false;
	if (!gHwBufApi.load())
		return "AHardwareBuffer API unavailable";
	VkDispatch vk{};
	if (!vk.loadGlobal())
		return "libvulkan.so unavailable";
	uint32_t ver = VK_API_VERSION_1_0;
	if (vk.vkEnumerateInstanceVersion(&ver) != VK_SUCCESS) {
		vk.unload();
		return "vkEnumerateInstanceVersion failed";
	}
	if (ver < VK_API_VERSION_1_3) {
		char buf[64];
		snprintf(buf, sizeof(buf), "Vulkan loader %u.%u < 1.3", VK_API_VERSION_MAJOR(ver), VK_API_VERSION_MINOR(ver));
		vk.unload();
		return buf;
	}

	VkApplicationInfo appInfo{};
	appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
	appInfo.pApplicationName = "Kagami4XProbe";
	appInfo.apiVersion = VK_API_VERSION_1_3;

	const char* instExts[] = {
		VK_KHR_SURFACE_EXTENSION_NAME,
		VK_KHR_ANDROID_SURFACE_EXTENSION_NAME,
	};
	VkInstanceCreateInfo ci{};
	ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
	ci.pApplicationInfo = &appInfo;
	ci.enabledExtensionCount = 2;
	ci.ppEnabledExtensionNames = instExts;

	VkInstance inst = VK_NULL_HANDLE;
	std::string reason = "vkCreateInstance failed";
	if (vk.vkCreateInstance(&ci, nullptr, &inst) == VK_SUCCESS) {
		if (!vk.loadInstance(inst)) {
			reason = "Vulkan instance procs missing";
		} else {
			uint32_t count = 0;
			vk.vkEnumeratePhysicalDevices(inst, &count, nullptr);
			std::vector<VkPhysicalDevice> devs(count);
			reason = "No Vulkan physical device";
			if (count > 0 && vk.vkEnumeratePhysicalDevices(inst, &count, devs.data()) == VK_SUCCESS) {
				for (VkPhysicalDevice pd : devs) {
					VkPhysicalDeviceProperties2 p2{};
					p2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
					vk.vkGetPhysicalDeviceProperties2(pd, &p2);
					if (p2.properties.apiVersion < VK_API_VERSION_1_3) {
						char buf[96];
						snprintf(buf, sizeof(buf), "%s: Vulkan %u.%u < 1.3",
							p2.properties.deviceName,
							VK_API_VERSION_MAJOR(p2.properties.apiVersion),
							VK_API_VERSION_MINOR(p2.properties.apiVersion));
						reason = buf;
						continue;
					}

					VkPhysicalDeviceVulkan13Features f13{};
					f13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
					VkPhysicalDeviceVulkan11Features f11{};
					f11.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
					f11.pNext = &f13;
					VkPhysicalDeviceFeatures2 f2{};
					f2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
					f2.pNext = &f11;
					vk.vkGetPhysicalDeviceFeatures2(pd, &f2);
					if (!f13.synchronization2 || !f11.samplerYcbcrConversion ||
					    !f2.features.shaderStorageImageExtendedFormats) {
						char buf[128];
						snprintf(buf, sizeof(buf), "%s: missing sync2=%d ycbcr=%d extFmt=%d",
							p2.properties.deviceName,
							f13.synchronization2 ? 1 : 0,
							f11.samplerYcbcrConversion ? 1 : 0,
							f2.features.shaderStorageImageExtendedFormats ? 1 : 0);
						reason = buf;
						continue;
					}

					uint32_t extCount = 0;
					vk.vkEnumerateDeviceExtensionProperties(pd, nullptr, &extCount, nullptr);
					std::vector<VkExtensionProperties> exts(extCount);
					vk.vkEnumerateDeviceExtensionProperties(pd, nullptr, &extCount, exts.data());
					bool hasSwap = hasExtension(exts, VK_KHR_SWAPCHAIN_EXTENSION_NAME);
					bool hasAhb = hasExtension(exts, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);
					if (hasSwap && hasAhb) {
						if (outSupported) *outSupported = true;
						char buf[128];
						snprintf(buf, sizeof(buf), "%s (Vulkan %u.%u)",
							p2.properties.deviceName,
							VK_API_VERSION_MAJOR(p2.properties.apiVersion),
							VK_API_VERSION_MINOR(p2.properties.apiVersion));
						reason = buf;
						break;
					} else {
						char buf[128];
						snprintf(buf, sizeof(buf), "%s: missing swap=%d ahb=%d",
							p2.properties.deviceName, hasSwap ? 1 : 0, hasAhb ? 1 : 0);
						reason = buf;
					}
				}
			}
		}
		if (vk.vkDestroyInstance)
			vk.vkDestroyInstance(inst, nullptr);
	}
	vk.unload();
	ZFG_LOGI("Vulkan 1.3 probe: supported=%d (%s)", (outSupported && *outSupported) ? 1 : 0, reason.c_str());
	return reason;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_isVulkan13Supported(JNIEnv*, jclass) {
	bool ok = false;
	probeVulkan13Diagnostics(&ok);
	return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_getVulkanDiagnostics(JNIEnv* env, jclass) {
	bool ok = false;
	std::string msg = probeVulkan13Diagnostics(&ok);
	return env->NewStringUTF(msg.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_nativeCreate(
	JNIEnv* env, jclass, jobject displaySurface, jint videoWidth, jint videoHeight, jint multiplier) {
	if (!displaySurface)
		return 0;
	ANativeWindow* window = ANativeWindow_fromSurface(env, displaySurface);
	if (!window)
		return 0;
	auto* renderer = new ZeroFgRenderer();
	bool ok = renderer->init(window, static_cast<uint32_t>(videoWidth), static_cast<uint32_t>(videoHeight), multiplier);
	ANativeWindow_release(window);
	if (!ok) {
		delete renderer;
		return 0;
	}
	return reinterpret_cast<jlong>(renderer);
}

JNIEXPORT void JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_nativeSetMultiplier(JNIEnv*, jclass, jlong ptr, jint multiplier) {
	auto* renderer = reinterpret_cast<ZeroFgRenderer*>(ptr);
	if (renderer)
		renderer->setMultiplier(multiplier);
}

JNIEXPORT void JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_nativeResize(JNIEnv*, jclass, jlong ptr) {
	auto* renderer = reinterpret_cast<ZeroFgRenderer*>(ptr);
	if (renderer)
		renderer->requestSwapchainRecreate();
}

JNIEXPORT void JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_nativeSubmitHardwareBuffer(
	JNIEnv* env, jclass, jlong ptr, jobject hardwareBuffer, jlong timestampNs) {
	auto* renderer = reinterpret_cast<ZeroFgRenderer*>(ptr);
	if (!renderer || !hardwareBuffer || !gHwBufApi.fromHardwareBuffer)
		return;
	AHardwareBuffer* ahb = gHwBufApi.fromHardwareBuffer(env, hardwareBuffer);
	if (ahb)
		renderer->submitHardwareBuffer(ahb, timestampNs);
}

JNIEXPORT void JNICALL
Java_com_metallic_chiaki_stream_ZeroFgNative_nativeDestroy(JNIEnv*, jclass, jlong ptr) {
	auto* renderer = reinterpret_cast<ZeroFgRenderer*>(ptr);
	delete renderer;
}

}  // extern "C"

// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.InputDevice
import androidx.core.content.FileProvider
import com.metallic.chiaki.stream.ZeroFgNative
import java.io.File

/**
 * Generates a privacy-redacted diagnostic report (tokens, auth keys, and sensitive IDs masked)
 * suitable for sharing in GitHub issues or support chats.
 */
object DiagnosticsReport
{
	private val redactPatterns = listOf(
		Regex("tskey-[A-Za-z0-9_-]+") to "[REDACTED_TAILSCALE_KEY]",
		Regex("(?i)(token|npsso|cookie|authorization|regist_key|rp_key|morning|pin)\\s*[:=]\\s*[^\\s,;\"']+") to "$1=[REDACTED]",
		Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b") to { m: MatchResult ->
			val ip = m.value
			if(ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("100.") || ip.startsWith("127."))
				ip
			else
				"[REDACTED_PUBLIC_IP]"
		}
	)

	fun redact(input: String): String
	{
		var out = input
		out = Regex("tskey-[A-Za-z0-9_-]+").replace(out, "[REDACTED_TAILSCALE_KEY]")
		out = Regex("(?i)(token|npsso|cookie|authorization|regist_key|rp_key|morning|account_id)\\s*[:=]\\s*[^\\s,;\"']+")
			.replace(out) { "${it.groupValues[1]}=[REDACTED]" }
		out = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b").replace(out) { m ->
			val ip = m.value
			if(ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("100.") || ip.startsWith("127."))
				ip
			else
				"[REDACTED_PUBLIC_IP]"
		}
		return out
	}

	fun buildReport(context: Context): String
	{
		val prefs = Preferences(context)
		val pkg = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
		val vkDiag = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
			runCatching { ZeroFgNative.getVulkanDiagnostics() }.getOrElse { "Error: ${it.message}" }
		else "Android < 10"

		val gamepads = InputDevice.getDeviceIds().toList().mapNotNull { id ->
			val d = InputDevice.getDevice(id) ?: return@mapNotNull null
			val isPad = (d.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
				(d.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
			if(isPad) "${d.name} (vid=0x${d.vendorId.toString(16)}, pid=0x${d.productId.toString(16)})" else null
		}

		val sb = StringBuilder()
		sb.appendLine("=== Kagami 4X Diagnostic Report (Redacted) ===")
		sb.appendLine("App Version: ${pkg?.versionName ?: "0.1.0"}")
		sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
		sb.appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
		sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
		sb.appendLine("Vulkan 1.3 Probe: $vkDiag")
		sb.appendLine("Renderer Backend: ${prefs.videoRendererBackend} | ZeroFG: ${prefs.frameGenerationMode} | QFG: ${prefs.qualcommFrameGenEnabled}")
		sb.appendLine("Local Profile: ${prefs.resolution.value} @ ${prefs.fps.value}fps (${prefs.codec.value}, bitrate=${prefs.bitrate ?: "auto"}, lowLatency=${prefs.lowLatencyEnabled})")
		sb.appendLine("Remote Profile: ${prefs.remoteResolution.value} @ ${prefs.remoteFps.value}fps (${prefs.remoteCodec.value}, bitrate=${prefs.remoteBitrate ?: "auto"})")
		sb.appendLine("Audio: vol=${prefs.audioVolume}%, 3D=${prefs.ps5Audio3dEnabled}, out=${prefs.audioOutputDevice}, micGain=${prefs.micGainPercent}%, ptt=${prefs.micPushToTalk}")
		sb.appendLine("Connected Gamepads (${gamepads.size}): ${if(gamepads.isEmpty()) "None" else gamepads.joinToString("; ")}")
		sb.appendLine()

		val logManager = LogManager(context)
		val latestLog = logManager.files.firstOrNull()?.file
		if(latestLog != null && latestLog.exists())
		{
			sb.appendLine("--- Latest Session Log (${latestLog.name}, tail) ---")
			val tail = runCatching {
				latestLog.readLines().takeLast(120).joinToString("\n")
			}.getOrDefault("(unable to read log)")
			sb.appendLine(redact(tail))
		}
		else
		{
			sb.appendLine("--- No session logs found ---")
		}
		return sb.toString()
	}

	fun shareReport(context: Context)
	{
		val content = buildReport(context)
		val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
		val outFile = File(dir, "kagami4x_diagnostics.txt")
		outFile.writeText(content)
		val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
		val intent = Intent(Intent.ACTION_SEND).apply {
			type = "text/plain"
			putExtra(Intent.EXTRA_SUBJECT, "Kagami 4X Diagnostic Report")
			putExtra(Intent.EXTRA_STREAM, uri)
			addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		}
		context.startActivity(Intent.createChooser(intent, "Share Diagnostic Report"))
	}
}

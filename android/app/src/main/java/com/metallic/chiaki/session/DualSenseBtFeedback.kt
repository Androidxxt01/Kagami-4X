// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.util.Log
import java.util.zip.CRC32

/**
 * Best-effort Bluetooth HID output report sender for Sony DualSense controllers on Android
 * (Report ID 0x31 with CRC-32): sends rumble/haptic feedback, adaptive trigger resistance,
 * dynamic Lightbar RGB, and Player 1-4 LEDs over Bluetooth without requiring a USB cable.
 */
class DualSenseBtFeedback(private val context: Context)
{
	companion object
	{
		private const val TAG = "DualSenseBtFeedback"
		private const val HID_HOST_PROFILE = 4
		private const val BT_OUTPUT_REPORT_ID: Byte = 0x31
		private const val REPORT_TYPE_OUTPUT: Byte = 2
	}

	@Volatile
	var enabled: Boolean = true

	@Volatile
	var lightbarColor: String = "blue"

	@Volatile
	var dynamicLightbar: Boolean = true

	@Volatile
	var adaptiveTriggerStrength: Int = 0

	@Volatile
	var playerIndex: Int = 1

	private var hidProxy: BluetoothProfile? = null
	private var bluetoothAdapter: BluetoothAdapter? = null
	private var connectedDualSense: BluetoothDevice? = null
	private var smoothedLeft = 0f
	private var smoothedRight = 0f

	private val serviceListener = object : BluetoothProfile.ServiceListener
	{
		override fun onServiceConnected(profile: Int, proxy: BluetoothProfile)
		{
			hidProxy = proxy
			refreshConnectedDevice()
		}

		override fun onServiceDisconnected(profile: Int)
		{
			hidProxy = null
			connectedDualSense = null
		}
	}

	@SuppressLint("MissingPermission")
	fun start()
	{
		if(Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
			return
		runCatching {
			val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
			val adapter = mgr?.adapter ?: return
			if(!adapter.isEnabled) return
			bluetoothAdapter = adapter
			adapter.getProfileProxy(context, serviceListener, HID_HOST_PROFILE)
		}.onFailure {
			Log.d(TAG, "Bluetooth HID proxy unavailable: ${it.message}")
		}
	}

	fun stop()
	{
		runCatching {
			hidProxy?.let { bluetoothAdapter?.closeProfileProxy(HID_HOST_PROFILE, it) }
		}
		hidProxy = null
		connectedDualSense = null
	}

	@SuppressLint("MissingPermission")
	private fun refreshConnectedDevice()
	{
		val proxy = hidProxy ?: return
		val devices = runCatching { proxy.connectedDevices }.getOrNull() ?: return
		connectedDualSense = devices.firstOrNull { dev ->
			val name = runCatching { dev.name }.getOrNull()?.lowercase() ?: ""
			name.contains("dualsense") || name.contains("wireless controller")
		}
	}

	private fun computeLightbarRgb(rumbleEnergy: Float): Triple<Byte, Byte, Byte>
	{
		var (r, g, b) = when(lightbarColor)
		{
			"white" -> Triple(204, 204, 204)
			"red" -> Triple(224, 24, 32)
			"green" -> Triple(16, 200, 64)
			"purple" -> Triple(152, 40, 224)
			"off" -> Triple(0, 0, 0)
			else -> Triple(0, 112, 209)
		}
		if(dynamicLightbar && lightbarColor != "off" && rumbleEnergy > 0.05f)
		{
			// Shift gently toward warm/intense accent on strong rumble/haptics
			val boost = (rumbleEnergy * 180f).toInt().coerceIn(0, 180)
			r = (r + boost).coerceIn(0, 255)
			g = (g + boost / 4).coerceIn(0, 255)
		}
		return Triple(r.toByte(), g.toByte(), b.toByte())
	}

	private fun playerLedMask(index: Int): Byte = when(index)
	{
		1 -> 0x04
		2 -> 0x0A
		3 -> 0x15
		4 -> 0x1B
		else -> 0x04
	}.toByte()

	private fun triggerForceForStrength(strength: Int): Int = when(strength)
	{
		1 -> 75
		2 -> 150
		3 -> 235
		else -> 0
	}

	@SuppressLint("MissingPermission")
	fun sendFeedback(left: UByte, right: UByte): Boolean
	{
		if(!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
			return false
		val proxy = hidProxy ?: return false
		val device = connectedDualSense ?: run {
			refreshConnectedDevice()
			connectedDualSense
		} ?: return false

		// Simple haptic gap-repair smoothing
		smoothedLeft = smoothedLeft * 0.35f + left.toFloat() * 0.65f
		smoothedRight = smoothedRight * 0.35f + right.toFloat() * 0.65f
		val outL = smoothedLeft.toInt().coerceIn(0, 255).toByte()
		val outR = smoothedRight.toInt().coerceIn(0, 255).toByte()
		val energy = maxOf(smoothedLeft, smoothedRight) / 255f

		val report = ByteArray(78)
		report[0] = BT_OUTPUT_REPORT_ID
		report[1] = 0x02 // BT tag
		report[2] = 0xFF.toByte() // ValidFlag0: rumble + triggers
		report[3] = 0xF7.toByte() // ValidFlag1: lightbar + player LEDs
		report[4] = outR
		report[5] = outL

		val force = triggerForceForStrength(adaptiveTriggerStrength)
		if(force > 0)
		{
			report[12] = 0x01
			report[13] = 0x20
			report[14] = force.toByte()
			report[23] = 0x01
			report[24] = 0x20
			report[25] = force.toByte()
		}

		report[45] = playerLedMask(playerIndex)
		val (r, g, b) = computeLightbarRgb(energy)
		report[46] = r
		report[47] = g
		report[48] = b

		// DualSense BT CRC-32 over 0xA2 + report[0..73]
		val crc = CRC32()
		crc.update(0xA2)
		crc.update(report, 0, 74)
		val v = crc.value
		report[74] = (v and 0xFF).toByte()
		report[75] = ((v ushr 8) and 0xFF).toByte()
		report[76] = ((v ushr 16) and 0xFF).toByte()
		report[77] = ((v ushr 24) and 0xFF).toByte()

		return runCatching {
			val hex = report.joinToString("") { "%02X".format(it) }
			val cls = proxy.javaClass
			val sendData = cls.methods.firstOrNull { it.name == "sendData" && it.parameterTypes.size == 2 }
			if(sendData != null)
			{
				sendData.invoke(proxy, device, hex) as? Boolean ?: false
			}
			else
			{
				val setReport = cls.methods.firstOrNull { it.name == "setReport" && it.parameterTypes.size == 3 }
				setReport?.invoke(proxy, device, REPORT_TYPE_OUTPUT, hex) as? Boolean ?: false
			}
		}.getOrDefault(false)
	}
}

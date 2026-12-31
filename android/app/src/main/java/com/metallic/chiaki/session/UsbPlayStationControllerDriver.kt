// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.lib.ControllerTouch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Native Android USB-C / OTG HID driver for Sony DualSense and DualShock 4 controllers.
 * Supports full buttons, sticks, triggers, 2-finger physical touchpad, gyro/accel,
 * dual-motor rumble, lightbar color, and DualSense adaptive trigger resistance.
 */
class UsbPlayStationControllerDriver(
	private val context: Context,
	private val onStateChanged: (ControllerState) -> Unit
)
{
	companion object
	{
		private const val TAG = "UsbPSController"
		private const val ACTION_USB_PERMISSION = "com.kagami4x.app.USB_PS_CONTROLLER_PERMISSION"
		private const val SONY_VID = 0x054C
		private const val PID_DS4_V1 = 0x05C4
		private const val PID_DS4_V2 = 0x09CC
		private const val PID_DUALSENSE = 0x0CE6
		private const val PID_DUALSENSE_EDGE = 0x0DF2

		fun isSupportedDevice(device: UsbDevice): Boolean
		{
			if(device.vendorId != SONY_VID)
				return false
			return device.productId == PID_DS4_V1 ||
				device.productId == PID_DS4_V2 ||
				device.productId == PID_DUALSENSE ||
				device.productId == PID_DUALSENSE_EDGE
		}

		fun isDualSense(device: UsbDevice): Boolean =
			device.vendorId == SONY_VID && (device.productId == PID_DUALSENSE || device.productId == PID_DUALSENSE_EDGE)
	}

	private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
	private val running = AtomicBoolean(false)
	private var activeDevice: UsbDevice? = null
	private var connection: UsbDeviceConnection? = null
	private var hidInterface: UsbInterface? = null
	private var inEndpoint: UsbEndpoint? = null
	private var outEndpoint: UsbEndpoint? = null
	private var readThread: Thread? = null
	private var receiverRegistered = false
	@Volatile
	var isConnected: Boolean = false
		private set

	private val usbReceiver = object : BroadcastReceiver()
	{
		override fun onReceive(ctx: Context, intent: Intent)
		{
			when(intent.action)
			{
				ACTION_USB_PERMISSION ->
				{
					val device = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
						intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
					else
						@Suppress("DEPRECATION")
						intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
					val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
					if(granted && device != null && isSupportedDevice(device))
						openDevice(device)
				}
				UsbManager.ACTION_USB_DEVICE_ATTACHED -> scanAndConnect()
				UsbManager.ACTION_USB_DEVICE_DETACHED ->
				{
					val device = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
						intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
					else
						@Suppress("DEPRECATION")
						intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
					if(device != null && device.deviceId == activeDevice?.deviceId)
						closeDevice()
				}
			}
		}
	}

	fun start()
	{
		if(usbManager == null)
			return
		if(!receiverRegistered)
		{
			val filter = IntentFilter().apply {
				addAction(ACTION_USB_PERMISSION)
				addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
				addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
			}
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
				context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
			else
				@Suppress("UnspecifiedRegisterReceiverFlag")
				context.registerReceiver(usbReceiver, filter)
			receiverRegistered = true
		}
		scanAndConnect()
	}

	fun stop()
	{
		closeDevice()
		if(receiverRegistered)
		{
			runCatching { context.unregisterReceiver(usbReceiver) }
			receiverRegistered = false
		}
	}

	fun scanAndConnect()
	{
		val mgr = usbManager ?: return
		if(isConnected)
			return
		val device = mgr.deviceList.values.firstOrNull { isSupportedDevice(it) } ?: return
		if(mgr.hasPermission(device))
		{
			openDevice(device)
		}
		else
		{
			val flags = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
				PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
			else
				PendingIntent.FLAG_UPDATE_CURRENT
			val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
			runCatching { mgr.requestPermission(device, pi) }
		}
	}

	private fun openDevice(device: UsbDevice)
	{
		closeDevice()
		val mgr = usbManager ?: return

		var foundIf: UsbInterface? = null
		var foundIn: UsbEndpoint? = null
		var foundOut: UsbEndpoint? = null
		for(i in 0 until device.interfaceCount)
		{
			val iface = device.getInterface(i)
			if(iface.interfaceClass != UsbConstants.USB_CLASS_HID)
				continue
			var epIn: UsbEndpoint? = null
			var epOut: UsbEndpoint? = null
			for(j in 0 until iface.endpointCount)
			{
				val ep = iface.getEndpoint(j)
				if(ep.type == UsbConstants.USB_ENDPOINT_XFER_INT)
				{
					if(ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
					else if(ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
				}
			}
			if(epIn != null)
			{
				foundIf = iface
				foundIn = epIn
				foundOut = epOut
				break
			}
		}

		if(foundIf == null || foundIn == null)
			return

		val conn = mgr.openDevice(device) ?: return
		if(!conn.claimInterface(foundIf, true))
		{
			conn.close()
			return
		}

		activeDevice = device
		connection = conn
		hidInterface = foundIf
		inEndpoint = foundIn
		outEndpoint = foundOut
		isConnected = true
		running.set(true)

		Log.i(TAG, "Opened USB PlayStation controller: ${device.productName} (DualSense=${isDualSense(device)})")
		sendFeedback(0U, 0U, adaptiveTriggerLevel = 0)

		val dualSense = isDualSense(device)
		val packetSize = foundIn.maxPacketSize.coerceAtLeast(64)
		readThread = thread(start = true, name = "KagamiUsbHidRead") {
			val buf = ByteArray(packetSize)
			while(running.get())
			{
				val n = conn.bulkTransfer(foundIn, buf, buf.size, 50)
				if(n >= 42 && buf[0] == 0x01.toByte())
				{
					val state = if(dualSense) parseDualSenseReport(buf, n) else parseDualShock4Report(buf, n)
					onStateChanged(state)
				}
			}
		}
	}

	private fun closeDevice()
	{
		running.set(false)
		isConnected = false
		runCatching { readThread?.join(150) }
		readThread = null
		runCatching {
			hidInterface?.let { connection?.releaseInterface(it) }
			connection?.close()
		}
		connection = null
		hidInterface = null
		inEndpoint = null
		outEndpoint = null
		activeDevice = null
		onStateChanged(ControllerState())
	}

	@Volatile
	var lightbarColor: String = "blue"

	@Volatile
	var dynamicLightbar: Boolean = true

	@Volatile
	var playerIndex: Int = 1

	@Volatile
	var defaultAdaptiveTriggerStrength: Int = 0

	private var smoothedLeft = 0f
	private var smoothedRight = 0f

	private fun lightbarRgb(rumbleEnergy: Float): Triple<Byte, Byte, Byte>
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

	/**
	 * Sends smoothed dual-motor rumble, dynamic Lightbar LED, Player 1-4 LEDs,
	 * and DualSense adaptive trigger feedback over USB-C.
	 */
	fun sendFeedback(left: UByte, right: UByte, adaptiveTriggerLevel: Int = 0): Boolean
	{
		val conn = connection ?: return false
		val outEp = outEndpoint ?: return false
		val dev = activeDevice ?: return false
		if(!isConnected)
			return false

		smoothedLeft = smoothedLeft * 0.3f + left.toFloat() * 0.7f
		smoothedRight = smoothedRight * 0.3f + right.toFloat() * 0.7f
		val outL = smoothedLeft.toInt().coerceIn(0, 255).toByte()
		val outR = smoothedRight.toInt().coerceIn(0, 255).toByte()
		val energy = maxOf(smoothedLeft, smoothedRight) / 255f

		val (r, g, b) = lightbarRgb(energy)
		val effectiveTrigger = maxOf(adaptiveTriggerLevel, triggerForceForStrength(defaultAdaptiveTriggerStrength))

		return runCatching {
			if(isDualSense(dev))
			{
				val report = ByteArray(48)
				report[0] = 0x02 // USB Output Report ID
				report[1] = 0xFF.toByte() // ValidFlag0: rumble + triggers
				report[2] = 0xF7.toByte() // ValidFlag1: lightbar + player LEDs
				report[3] = outR
				report[4] = outL
				// Right adaptive trigger (bytes 11..21) & Left adaptive trigger (bytes 22..32)
				if(effectiveTrigger > 0)
				{
					val force = effectiveTrigger.coerceIn(1, 255).toByte()
					// Mode 0x01 = continuous resistance
					report[11] = 0x01
					report[12] = 0x20
					report[13] = force
					report[22] = 0x01
					report[23] = 0x20
					report[24] = force
				}
				report[44] = playerLedMask(playerIndex)
				report[45] = r
				report[46] = g
				report[47] = b
				conn.bulkTransfer(outEp, report, report.size, 25) >= 0
			}
			else
			{
				val report = ByteArray(32)
				report[0] = 0x05 // DS4 USB Output Report ID
				report[1] = 0xFF.toByte()
				report[4] = outR
				report[5] = outL
				report[6] = r
				report[7] = g
				report[8] = b
				conn.bulkTransfer(outEp, report, report.size, 25) >= 0
			}
		}.getOrDefault(false)
	}

	private fun u8(b: Byte): Int = b.toInt() and 0xFF
	private fun s16le(lo: Byte, hi: Byte): Int = ((hi.toInt() shl 8) or (lo.toInt() and 0xFF))
	private fun axisToShort(v: Int): Short = (((v - 128) * 256).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())).toShort()

	private fun parseDpad(nibble: Int): UInt = when(nibble and 0x0F)
	{
		0 -> ControllerState.BUTTON_DPAD_UP
		1 -> ControllerState.BUTTON_DPAD_UP or ControllerState.BUTTON_DPAD_RIGHT
		2 -> ControllerState.BUTTON_DPAD_RIGHT
		3 -> ControllerState.BUTTON_DPAD_DOWN or ControllerState.BUTTON_DPAD_RIGHT
		4 -> ControllerState.BUTTON_DPAD_DOWN
		5 -> ControllerState.BUTTON_DPAD_DOWN or ControllerState.BUTTON_DPAD_LEFT
		6 -> ControllerState.BUTTON_DPAD_LEFT
		7 -> ControllerState.BUTTON_DPAD_UP or ControllerState.BUTTON_DPAD_LEFT
		else -> 0U
	}

	private fun parseTouchPoint(buf: ByteArray, offset: Int): ControllerTouch
	{
		val b0 = u8(buf[offset])
		val active = (b0 and 0x80) == 0
		if(!active)
			return ControllerTouch(0U, 0U, -1)
		val id = b0 and 0x7F
		val x = ((u8(buf[offset + 2]) and 0x0F) shl 8) or u8(buf[offset + 1])
		val y = (u8(buf[offset + 3]) shl 4) or ((u8(buf[offset + 2]) and 0xF0) shr 4)
		return ControllerTouch(x.toUShort(), y.toUShort(), id.toByte())
	}

	private fun parseDualSenseReport(buf: ByteArray, len: Int): ControllerState
	{
		val st = ControllerState()
		st.leftX = axisToShort(u8(buf[1]))
		st.leftY = axisToShort(u8(buf[2]))
		st.rightX = axisToShort(u8(buf[3]))
		st.rightY = axisToShort(u8(buf[4]))
		st.l2State = u8(buf[5]).toUByte()
		st.r2State = u8(buf[6]).toUByte()

		val b8 = u8(buf[8])
		val b9 = u8(buf[9])
		val b10 = u8(buf[10])
		var buttons = parseDpad(b8)
		if((b8 and 0x10) != 0) buttons = buttons or ControllerState.BUTTON_BOX
		if((b8 and 0x20) != 0) buttons = buttons or ControllerState.BUTTON_CROSS
		if((b8 and 0x40) != 0) buttons = buttons or ControllerState.BUTTON_MOON
		if((b8 and 0x80) != 0) buttons = buttons or ControllerState.BUTTON_PYRAMID
		if((b9 and 0x01) != 0) buttons = buttons or ControllerState.BUTTON_L1
		if((b9 and 0x02) != 0) buttons = buttons or ControllerState.BUTTON_R1
		if((b9 and 0x10) != 0) buttons = buttons or ControllerState.BUTTON_SHARE
		if((b9 and 0x20) != 0) buttons = buttons or ControllerState.BUTTON_OPTIONS
		if((b9 and 0x40) != 0) buttons = buttons or ControllerState.BUTTON_L3
		if((b9 and 0x80) != 0) buttons = buttons or ControllerState.BUTTON_R3
		if((b10 and 0x01) != 0) buttons = buttons or ControllerState.BUTTON_PS
		if((b10 and 0x02) != 0) buttons = buttons or ControllerState.BUTTON_TOUCHPAD
		st.buttons = buttons

		if(len >= 28)
		{
			st.gyroX = s16le(buf[16], buf[17]) / 1024.0f
			st.gyroY = s16le(buf[18], buf[19]) / 1024.0f
			st.gyroZ = s16le(buf[20], buf[21]) / 1024.0f
			st.accelX = s16le(buf[22], buf[23]) / 8192.0f
			st.accelY = s16le(buf[24], buf[25]) / 8192.0f
			st.accelZ = s16le(buf[26], buf[27]) / 8192.0f
		}
		if(len >= 41)
		{
			st.touches[0] = parseTouchPoint(buf, 33)
			st.touches[1] = parseTouchPoint(buf, 37)
		}
		return st
	}

	private fun parseDualShock4Report(buf: ByteArray, len: Int): ControllerState
	{
		val st = ControllerState()
		st.leftX = axisToShort(u8(buf[1]))
		st.leftY = axisToShort(u8(buf[2]))
		st.rightX = axisToShort(u8(buf[3]))
		st.rightY = axisToShort(u8(buf[4]))

		val b5 = u8(buf[5])
		val b6 = u8(buf[6])
		val b7 = u8(buf[7])
		var buttons = parseDpad(b5)
		if((b5 and 0x10) != 0) buttons = buttons or ControllerState.BUTTON_BOX
		if((b5 and 0x20) != 0) buttons = buttons or ControllerState.BUTTON_CROSS
		if((b5 and 0x40) != 0) buttons = buttons or ControllerState.BUTTON_MOON
		if((b5 and 0x80) != 0) buttons = buttons or ControllerState.BUTTON_PYRAMID
		if((b6 and 0x01) != 0) buttons = buttons or ControllerState.BUTTON_L1
		if((b6 and 0x02) != 0) buttons = buttons or ControllerState.BUTTON_R1
		if((b6 and 0x10) != 0) buttons = buttons or ControllerState.BUTTON_SHARE
		if((b6 and 0x20) != 0) buttons = buttons or ControllerState.BUTTON_OPTIONS
		if((b6 and 0x40) != 0) buttons = buttons or ControllerState.BUTTON_L3
		if((b6 and 0x80) != 0) buttons = buttons or ControllerState.BUTTON_R3
		if((b7 and 0x01) != 0) buttons = buttons or ControllerState.BUTTON_PS
		if((b7 and 0x02) != 0) buttons = buttons or ControllerState.BUTTON_TOUCHPAD
		st.buttons = buttons

		st.l2State = u8(buf[8]).toUByte()
		st.r2State = u8(buf[9]).toUByte()

		if(len >= 25)
		{
			st.gyroX = s16le(buf[13], buf[14]) / 1024.0f
			st.gyroY = s16le(buf[15], buf[16]) / 1024.0f
			st.gyroZ = s16le(buf[17], buf[18]) / 1024.0f
			st.accelX = s16le(buf[19], buf[20]) / 8192.0f
			st.accelY = s16le(buf[21], buf[22]) / 8192.0f
			st.accelZ = s16le(buf[23], buf[24]) / 8192.0f
		}
		if(len >= 43)
		{
			st.touches[0] = parseTouchPoint(buf, 35)
			st.touches[1] = parseTouchPoint(buf, 39)
		}
		return st
	}
}

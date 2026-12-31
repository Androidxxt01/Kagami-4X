// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.content.Context
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice

class RumbleController(
	private val context: Context,
	intensityMultiplier: Float = 1.0f,
	private val usbDriver: UsbPlayStationControllerDriver? = null,
	private val btFeedback: DualSenseBtFeedback? = null
)
{
	companion object
	{
		private const val RUMBLE_DURATION_MS = 1000L
	}

	private var intensityMultiplier: Float = intensityMultiplier.coerceIn(0.0f, 2.0f)

	private val phoneVibrator: Vibrator? by lazy {
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
			(context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
		else
			@Suppress("DEPRECATION")
			context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
	}

	fun setIntensity(multiplier: Float)
	{
		intensityMultiplier = multiplier.coerceIn(0.0f, 2.0f)
	}

	private fun scaleAmplitude(raw: Int): Int
	{
		if(raw <= 0 || intensityMultiplier <= 0.0f)
			return 0
		return (raw * intensityMultiplier).toInt().coerceIn(1, 255)
	}

	fun rumble(left: UByte, right: UByte)
	{
		val leftAmp = scaleAmplitude(left.toInt())
		val rightAmp = scaleAmplitude(right.toInt())

		var vibratedController = false
		if(usbDriver?.isConnected == true)
		{
			val adaptiveLevel = maxOf(leftAmp, rightAmp) / 2
			if(usbDriver.sendFeedback(leftAmp.toUByte(), rightAmp.toUByte(), adaptiveLevel))
				vibratedController = true
		}

		if(btFeedback?.sendFeedback(leftAmp.toUByte(), rightAmp.toUByte()) == true)
		{
			vibratedController = true
		}

		val deviceIds = InputDevice.getDeviceIds()
		for(id in deviceIds)
		{
			val device = InputDevice.getDevice(id) ?: continue
			if(!PhysicalControllerMappings.isController(device))
				continue
			if(vibrateDevice(device, leftAmp, rightAmp))
				vibratedController = true
		}

		if(!vibratedController)
		{
			val avgAmp = if(leftAmp == 0 && rightAmp == 0)
				0
			else
				((leftAmp + rightAmp) / 2).coerceAtLeast(1)
			vibrateSingle(phoneVibrator, avgAmp)
		}
	}

	fun cancel()
	{
		if(usbDriver?.isConnected == true)
			usbDriver.sendFeedback(0U, 0U, 0)
		btFeedback?.sendFeedback(0U, 0U)
		val deviceIds = InputDevice.getDeviceIds()
		for(id in deviceIds)
		{
			val device = InputDevice.getDevice(id) ?: continue
			if(!PhysicalControllerMappings.isController(device))
				continue
			runCatching {
				if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
					device.vibratorManager.cancel()
				else
					@Suppress("DEPRECATION")
					device.vibrator.cancel()
			}
		}
		runCatching { phoneVibrator?.cancel() }
	}

	private fun vibrateDevice(device: InputDevice, leftAmp: Int, rightAmp: Int): Boolean
	{
		return runCatching {
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
			{
				val manager = device.vibratorManager
				val ids = manager.vibratorIds
				if(ids.isEmpty())
					return@runCatching false

				if(leftAmp == 0 && rightAmp == 0)
				{
					manager.cancel()
					return@runCatching true
				}

				if(ids.size >= 2)
				{
					val parallel = CombinedVibration.startParallel()
					if(leftAmp > 0)
						parallel.addVibrator(ids[0], VibrationEffect.createOneShot(RUMBLE_DURATION_MS, leftAmp))
					if(rightAmp > 0)
						parallel.addVibrator(ids[1], VibrationEffect.createOneShot(RUMBLE_DURATION_MS, rightAmp))
					manager.vibrate(parallel.combine())
				}
				else
				{
					val amp = maxOf(leftAmp, rightAmp)
					manager.vibrate(CombinedVibration.createParallel(VibrationEffect.createOneShot(RUMBLE_DURATION_MS, amp)))
				}
				true
			}
			else
			{
				@Suppress("DEPRECATION")
				val devVibrator = device.vibrator
				if(!devVibrator.hasVibrator())
					return@runCatching false
				vibrateSingle(devVibrator, maxOf(leftAmp, rightAmp))
				true
			}
		}.getOrDefault(false)
	}

	private fun vibrateSingle(vibrator: Vibrator?, amplitude: Int)
	{
		if(vibrator == null)
			return
		runCatching {
			if(!vibrator.hasVibrator())
				return@runCatching
			vibrator.cancel()
			if(amplitude <= 0)
				return@runCatching
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
				vibrator.vibrate(VibrationEffect.createOneShot(RUMBLE_DURATION_MS, amplitude))
			else
				@Suppress("DEPRECATION")
				vibrator.vibrate(RUMBLE_DURATION_MS)
		}
	}
}

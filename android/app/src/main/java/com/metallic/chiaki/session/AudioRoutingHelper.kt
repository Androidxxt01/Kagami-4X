// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Routes stream audio output between Auto, Built-in Speaker, or Headset / Bluetooth / Controller jack.
 */
object AudioRoutingHelper
{
	fun applyOutputRoute(context: Context, mode: String)
	{
		val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
		{
			runCatching {
				when(mode)
				{
					"speaker" ->
					{
						val spk = am.availableCommunicationDevices.firstOrNull {
							it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
						}
						if(spk != null) am.setCommunicationDevice(spk)
					}
					"headset" ->
					{
						val hs = am.availableCommunicationDevices.firstOrNull {
							it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
								it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
								it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
								it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
								it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
								it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
						}
						if(hs != null) am.setCommunicationDevice(hs)
					}
					else -> am.clearCommunicationDevice()
				}
			}
		}
		else
		{
			@Suppress("DEPRECATION")
			runCatching {
				when(mode)
				{
					"speaker" -> am.isSpeakerphoneOn = true
					"headset" -> am.isSpeakerphoneOn = false
					else -> am.isSpeakerphoneOn = false
				}
			}
		}
	}
}

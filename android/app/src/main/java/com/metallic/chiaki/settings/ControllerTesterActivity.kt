// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.metallic.chiaki.R
import com.metallic.chiaki.session.RumbleController
import com.metallic.chiaki.session.UsbPlayStationControllerDriver
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Interactive hardware diagnostic screen for testing connected physical controllers
 * (1-4 gamepads, analog stick drift/deadzone, trigger values, rumble motors) and
 * live microphone input level.
 */
class ControllerTesterActivity : AppCompatActivity()
{
	private lateinit var devicesText: TextView
	private lateinit var buttonsText: TextView
	private lateinit var sticksText: TextView
	private lateinit var triggersText: TextView
	private lateinit var micMeter: ProgressBar
	private lateinit var micButton: MaterialButton

	private val pressedButtons = linkedSetOf<String>()
	private var lx = 0f
	private var ly = 0f
	private var rx = 0f
	private var ry = 0f
	private var l2 = 0f
	private var r2 = 0f

	private var rumbleController: RumbleController? = null
	private var usbDriver: UsbPlayStationControllerDriver? = null
	private val micRunning = AtomicBoolean(false)
	private var micThread: Thread? = null

	private val micPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
		if(granted) startMicTest() else Toast.makeText(this, R.string.stream_mic_permission_denied, Toast.LENGTH_SHORT).show()
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)

		val dp = resources.displayMetrics.density
		val pad = (16 * dp).toInt()

		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(ContextCompat.getColor(this@ControllerTesterActivity, R.color.ps_background))
		}

		val toolbar = MaterialToolbar(this).apply {
			title = getString(R.string.controller_tester_title)
			setTitleTextColor(ContextCompat.getColor(this@ControllerTesterActivity, R.color.text_primary))
			setNavigationIcon(R.drawable.ic_close)
			setNavigationOnClickListener { finish() }
		}
		root.addView(toolbar)

		val scroll = ScrollView(this)
		val content = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad, pad / 2, pad, pad)
		}

		fun label(text: String, bold: Boolean = false, mono: Boolean = false): TextView = TextView(this).apply {
			this.text = text
			setTextColor(ContextCompat.getColor(this@ControllerTesterActivity, if(bold) R.color.primary else R.color.text_primary))
			textSize = if(bold) 15f else 13f
			if(bold) setTypeface(typeface, Typeface.BOLD)
			if(mono) typeface = Typeface.MONOSPACE
			setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
		}

		content.addView(label(getString(R.string.controller_tester_devices_header), bold = true))
		devicesText = label("", mono = true)
		content.addView(devicesText)

		content.addView(label(getString(R.string.controller_tester_buttons_header), bold = true))
		buttonsText = label(getString(R.string.controller_tester_press_any), mono = true)
		content.addView(buttonsText)

		content.addView(label(getString(R.string.controller_tester_sticks_header), bold = true))
		sticksText = label("", mono = true)
		content.addView(sticksText)

		content.addView(label(getString(R.string.controller_tester_triggers_header), bold = true))
		triggersText = label("", mono = true)
		content.addView(triggersText)

		val rumbleBtn = MaterialButton(this).apply {
			text = getString(R.string.controller_tester_test_rumble)
			setOnClickListener {
				rumbleController?.rumble(220U, 220U)
				postDelayed({ rumbleController?.rumble(0U, 0U) }, 450L)
			}
		}
		content.addView(rumbleBtn)

		content.addView(label(getString(R.string.controller_tester_mic_header), bold = true))
		micMeter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
			max = 100
			progress = 0
		}
		content.addView(micMeter)

		micButton = MaterialButton(this).apply {
			text = getString(R.string.controller_tester_start_mic)
			setOnClickListener {
				if(micRunning.get())
				{
					stopMicTest()
				}
				else if(ContextCompat.checkSelfPermission(this@ControllerTesterActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
				{
					startMicTest()
				}
				else
				{
					micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
				}
			}
		}
		content.addView(micButton)

		scroll.addView(content)
		root.addView(scroll)
		setContentView(root)

		usbDriver = UsbPlayStationControllerDriver(this) { _ -> }.also { it.start() }
		rumbleController = RumbleController(this, 1.0f, usbDriver)
		refreshUi()
	}

	override fun onDestroy()
	{
		super.onDestroy()
		stopMicTest()
		rumbleController?.cancel()
		usbDriver?.stop()
	}

	private fun refreshUi()
	{
		val pads = InputDevice.getDeviceIds().toList().mapNotNull { id ->
			val d = InputDevice.getDevice(id) ?: return@mapNotNull null
			val isPad = (d.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
				(d.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
			if(isPad) d.name else null
		}
		devicesText.text = if(pads.isEmpty())
			getString(R.string.controller_tester_no_devices)
		else
			pads.mapIndexed { i, n -> "P${i + 1}: $n" }.joinToString("\n")

		buttonsText.text = if(pressedButtons.isEmpty())
			getString(R.string.controller_tester_press_any)
		else
			pressedButtons.joinToString(" + ")

		val lDrift = (hypot(lx.toDouble(), ly.toDouble()) * 100.0).coerceIn(0.0, 100.0)
		val rDrift = (hypot(rx.toDouble(), ry.toDouble()) * 100.0).coerceIn(0.0, 100.0)
		sticksText.text = String.format(
			"L: X=%+.2f  Y=%+.2f  (mag=%.0f%%)\nR: X=%+.2f  Y=%+.2f  (mag=%.0f%%)",
			lx, ly, lDrift, rx, ry, rDrift
		)
		triggersText.text = String.format("L2: %.0f%%   |   R2: %.0f%%", l2 * 100f, r2 * 100f)
	}

	override fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		val isPad = (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
			(event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
		if(isPad && event.keyCode != KeyEvent.KEYCODE_BACK)
		{
			val name = KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")
			if(event.action == KeyEvent.ACTION_DOWN)
				pressedButtons.add(name)
			else if(event.action == KeyEvent.ACTION_UP)
				pressedButtons.remove(name)
			refreshUi()
			return true
		}
		return super.dispatchKeyEvent(event)
	}

	override fun onGenericMotionEvent(event: MotionEvent): Boolean
	{
		if((event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
		{
			lx = event.getAxisValue(MotionEvent.AXIS_X)
			ly = event.getAxisValue(MotionEvent.AXIS_Y)
			rx = event.getAxisValue(MotionEvent.AXIS_Z)
			ry = event.getAxisValue(MotionEvent.AXIS_RZ)
			l2 = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
			r2 = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
			if(abs(lx) < 0.005f) lx = 0f
			if(abs(ly) < 0.005f) ly = 0f
			if(abs(rx) < 0.005f) rx = 0f
			if(abs(ry) < 0.005f) ry = 0f
			refreshUi()
			return true
		}
		return super.onGenericMotionEvent(event)
	}

	@SuppressLint("MissingPermission")
	private fun startMicTest()
	{
		if(micRunning.getAndSet(true)) return
		micButton.setText(R.string.controller_tester_stop_mic)
		micThread = thread(start = true, name = "KagamiMicTest") {
			val rate = 48000
			val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2048)
			val rec = runCatching {
				AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
			}.getOrNull()
			if(rec == null || rec.state != AudioRecord.STATE_INITIALIZED)
			{
				runOnUiThread { stopMicTest() }
				return@thread
			}
			val buf = ShortArray(1024)
			try
			{
				rec.startRecording()
				while(micRunning.get())
				{
					val n = rec.read(buf, 0, buf.size)
					if(n > 0)
					{
						var sumSq = 0.0
						for(i in 0 until n) sumSq += buf[i].toDouble() * buf[i].toDouble()
						val rms = sqrt(sumSq / n)
						val pct = ((rms / 8000.0) * 100.0).toInt().coerceIn(0, 100)
						runOnUiThread { micMeter.progress = pct }
					}
				}
			}
			finally
			{
				runCatching { rec.stop() }
				runCatching { rec.release() }
			}
		}
	}

	private fun stopMicTest()
	{
		micRunning.set(false)
		runCatching { micThread?.join(200) }
		micThread = null
		micMeter.progress = 0
		micButton.setText(R.string.controller_tester_start_mic)
	}
}

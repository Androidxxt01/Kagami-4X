// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.Toast
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.session.PhysicalControllerMappings
import com.metallic.chiaki.session.PhysicalInputBinding
import com.metallic.chiaki.session.PhysicalInputAtom
import com.metallic.chiaki.session.PhysicalInputKind
import com.metallic.chiaki.session.PhysicalMappingTarget

class PhysicalControllerMappingActivity : AppCompatActivity()
{
	private lateinit var deviceSpinner: Spinner
	private lateinit var deviceStatus: TextView
	private lateinit var profileSpinner: Spinner
	private lateinit var rowsContainer: LinearLayout
	private lateinit var learningPanel: LinearLayout
	private lateinit var learningTitle: TextView
	private lateinit var learningStatus: TextView
	private lateinit var learningDiag: TextView
	private lateinit var learningTypeContainer: LinearLayout
	private lateinit var learningButtonsContainer: LinearLayout
	private lateinit var btnRemoveLast: Button
	private lateinit var btnRedo: Button
	private lateinit var btnConfirm: Button
	private lateinit var btnCancel: Button

	private var devices: List<InputDevice> = emptyList()
	private var selectedDeviceId: Int? = null
	private var selectedProfileId: String = "default"
	private var updatingProfileSpinner = false
	private var learningTarget: PhysicalMappingTarget? = null
	private var learningCombo = false
	private val capturedCombo = mutableListOf<PhysicalInputAtom>()
	private val mappingButtons = mutableMapOf<String, Button>()

	private fun color(resId: Int) = ContextCompat.getColor(this, resId)

	private fun roundedSurface(fillRes: Int, strokeRes: Int, radiusDp: Int = 16) = GradientDrawable().apply {
		shape = GradientDrawable.RECTANGLE
		cornerRadius = dp(radiusDp).toFloat()
		setColor(color(fillRes))
		setStroke(dp(1), color(strokeRes))
	}

	private fun createPrimaryButton(label: String, onClick: () -> Unit): MaterialButton =
		MaterialButton(this).apply {
			text = label
			cornerRadius = dp(12)
			backgroundTintList = ColorStateList.valueOf(color(R.color.primary))
			setTextColor(color(R.color.on_primary))
			setOnClickListener { onClick() }
		}

	private fun createOutlinedButton(label: String, onClick: () -> Unit): MaterialButton =
		MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
			text = label
			cornerRadius = dp(12)
			strokeWidth = dp(1)
			strokeColor = ColorStateList.valueOf(color(R.color.ps_outline))
			backgroundTintList = ColorStateList.valueOf(color(R.color.ps_surface_elevated))
			setTextColor(color(R.color.text_primary))
			setOnClickListener { onClick() }
		}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		val page = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(color(R.color.ps_background))
			setPadding(dp(16), dp(12), dp(16), dp(16))
		}
		page.addView(TextView(this).apply {
			text = getString(R.string.physical_mapping_title)
			textSize = 22f
			setTextColor(color(R.color.text_primary))
			setTypeface(null, android.graphics.Typeface.BOLD)
			setPadding(0, dp(4), 0, dp(4))
		}, matchWidth())
		page.addView(TextView(this).apply {
			text = getString(R.string.physical_mapping_instructions)
			textSize = 13f
			setTextColor(color(R.color.text_secondary))
			setPadding(0, 0, 0, dp(12))
		}, matchWidth())

		val controlsCard = MaterialCardView(this).apply {
			radius = dp(18).toFloat()
			cardElevation = 0f
			setCardBackgroundColor(color(R.color.ps_surface))
			strokeColor = color(R.color.ps_outline)
			strokeWidth = dp(1)
		}
		val controlsCardInner = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(14), dp(12), dp(14), dp(12))
		}
		profileSpinner = Spinner(this).apply {
			background = roundedSurface(R.color.ps_surface_elevated, R.color.ps_outline_subtle, 12)
			setPadding(dp(10), dp(8), dp(10), dp(8))
		}
		controlsCardInner.addView(profileSpinner, matchWidth(bottomMarginDp = 8))
		controlsCardInner.addView(createOutlinedButton(getString(R.string.physical_mapping_profile_actions)) {
			showProfileActions()
		}, matchWidth(bottomMarginDp = 8))
		deviceSpinner = Spinner(this).apply {
			background = roundedSurface(R.color.ps_surface_elevated, R.color.ps_outline_subtle, 12)
			setPadding(dp(10), dp(8), dp(10), dp(8))
		}
		controlsCardInner.addView(deviceSpinner, matchWidth(bottomMarginDp = 6))
		deviceStatus = TextView(this).apply {
			textSize = 13f
			setTextColor(color(R.color.primary))
			setPadding(dp(2), dp(2), dp(2), 0)
		}
		controlsCardInner.addView(deviceStatus, matchWidth())
		controlsCard.addView(controlsCardInner, matchWidth())
		page.addView(controlsCard, matchWidth(bottomMarginDp = 10))

		setupLearningPanel()
		page.addView(learningPanel, matchWidth(bottomMarginDp = 10))

		val scrollView = ScrollView(this)
		rowsContainer = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, dp(2), 0, dp(8))
		}
		scrollView.addView(rowsContainer)
		page.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

		page.addView(createOutlinedButton(getString(R.string.physical_mapping_restore_default)) {
			restoreSelectedProfile()
		}, matchWidth(topMarginDp = 8))
		setContentView(page)
		deviceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onNothingSelected(parent: AdapterView<*>?) { selectedDeviceId = null; renderRows() }
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long)
			{
				selectedDeviceId = devices.getOrNull(position)?.id
				renderRows()
			}
		}
		profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onNothingSelected(parent: AdapterView<*>?) = Unit
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long)
			{
				if(updatingProfileSpinner) return
				val profile = PhysicalControllerMappings.profiles(this@PhysicalControllerMappingActivity).getOrNull(position) ?: return
				selectedProfileId = profile.id
				if(profile.deviceKey == null) PhysicalControllerMappings.setActiveGlobalProfile(this@PhysicalControllerMappingActivity, profile.id)
				renderRows()
			}
		}
		refreshDevices()
	}

	private fun setupLearningPanel()
	{
		learningPanel = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(14), dp(14), dp(14), dp(14))
			background = roundedSurface(R.color.ps_surface_elevated, R.color.primary, 18)
			visibility = View.GONE
		}
		learningTitle = TextView(this).apply {
			textSize = 18f
			setTextColor(color(R.color.text_primary))
			setTypeface(null, android.graphics.Typeface.BOLD)
		}
		learningPanel.addView(learningTitle, matchWidth())

		learningDiag = TextView(this).apply {
			textSize = 12f
			setTextColor(color(R.color.text_secondary))
			text = "key=none"
			setPadding(0, dp(2), 0, dp(6))
		}
		learningPanel.addView(learningDiag, matchWidth())

		learningTypeContainer = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			setPadding(0, dp(4), 0, dp(4))
		}
		val btnSingleChoice = createPrimaryButton(getString(R.string.physical_mapping_single)) {
			learningCombo = false
			capturedCombo.clear()
			learningTypeContainer.visibility = View.GONE
			updateLearningPanelUI()
		}.apply {
			isFocusable = false
			isFocusableInTouchMode = false
		}
		val btnComboChoice = createOutlinedButton(getString(R.string.physical_mapping_combo)) {
			learningCombo = true
			capturedCombo.clear()
			learningTypeContainer.visibility = View.GONE
			updateLearningPanelUI()
		}.apply {
			isFocusable = false
			isFocusableInTouchMode = false
		}
		learningTypeContainer.addView(btnSingleChoice, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
		learningTypeContainer.addView(btnComboChoice, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
		learningPanel.addView(learningTypeContainer, matchWidth())

		learningStatus = TextView(this).apply {
			textSize = 14f
			setTextColor(color(R.color.text_primary))
			setPadding(0, dp(6), 0, dp(10))
		}
		learningPanel.addView(learningStatus, matchWidth())

		learningButtonsContainer = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
		}
		btnRemoveLast = createOutlinedButton(getString(R.string.physical_mapping_combo_remove_last)) {
			if(capturedCombo.isNotEmpty()) capturedCombo.removeAt(capturedCombo.lastIndex)
			updateLearningPanelUI()
		}.apply {
			isFocusable = false
			isFocusableInTouchMode = false
		}
		btnRedo = createOutlinedButton(getString(R.string.physical_mapping_combo_redo)) {
			capturedCombo.clear()
			updateLearningPanelUI()
		}.apply {
			isFocusable = false
			isFocusableInTouchMode = false
		}
		btnConfirm = createPrimaryButton(getString(R.string.physical_mapping_combo_confirm)) {
			confirmCombo()
		}.apply {
			isFocusable = false
			isFocusableInTouchMode = false
		}
		btnCancel = createOutlinedButton(getString(android.R.string.cancel)) {
			cancelLearning()
		}.apply {
			isFocusable = false
			isFocusableInTouchMode = false
		}
		learningButtonsContainer.addView(btnRemoveLast, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
		learningButtonsContainer.addView(btnRedo, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
		learningButtonsContainer.addView(btnConfirm, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
		learningButtonsContainer.addView(btnCancel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		learningPanel.addView(learningButtonsContainer, matchWidth())
	}

	override fun onResume()
	{
		super.onResume()
		if(::deviceSpinner.isInitialized)
			refreshDevices()
	}

	private fun refreshDevices(preferredDeviceId: Int? = selectedDeviceId, preserveProfileSelection: Boolean = false)
	{
		devices = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
			.filter { PhysicalControllerMappings.isController(it) }
		val selectedIndex = devices.indexOfFirst { it.id == preferredDeviceId }.let { if(it >= 0) it else 0 }
		selectedDeviceId = devices.getOrNull(selectedIndex)?.id
		val selectedDevice = devices.getOrNull(selectedIndex)
		val availableProfiles = PhysicalControllerMappings.profiles(this)
		if(!preserveProfileSelection || availableProfiles.none { it.id == selectedProfileId })
		{
			selectedProfileId = if(selectedDevice != null)
				PhysicalControllerMappings.profileForDevice(this, PhysicalControllerMappings.deviceKey(selectedDevice)).id
			else PhysicalControllerMappings.activeGlobalProfileId(this)
		}
		val labels = devices.map { "${it.name} (${it.vendorId.toString(16)}:${it.productId.toString(16)})" }
		deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
			setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
		}
		if(devices.isNotEmpty())
			deviceSpinner.setSelection(selectedIndex)
		deviceStatus.text = if(devices.isEmpty()) getString(R.string.physical_mapping_no_device) else devices[selectedIndex].name
		renderProfileSelector()
		renderRows()
	}

	private fun renderProfileSelector()
	{
		val profiles = PhysicalControllerMappings.profiles(this)
		val selectedIndex = profiles.indexOfFirst { it.id == selectedProfileId }.coerceAtLeast(0)
		updatingProfileSpinner = true
		profileSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item,
			profiles.map { profile -> if(profile.deviceKey == null) profile.name else "${profile.name} (${getString(R.string.physical_mapping_profile_associated)})" }
		).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
		profileSpinner.setSelection(selectedIndex)
		updatingProfileSpinner = false
	}

	private fun renderRows()
	{
		if(!::rowsContainer.isInitialized)
			return
		rowsContainer.removeAllViews()
		mappingButtons.clear()
		val device = devices.firstOrNull { it.id == selectedDeviceId }
		val profile = PhysicalControllerMappings.loadProfile(this, selectedProfileId, true)
		PhysicalControllerMappings.targets.forEach { target ->
			val row = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = android.view.Gravity.CENTER_VERTICAL
				background = roundedSurface(R.color.ps_surface, R.color.ps_outline_subtle, 14)
				setPadding(dp(14), dp(8), dp(10), dp(8))
			}
			row.addView(TextView(this).apply {
				text = getString(target.title)
				textSize = 15f
				setTextColor(color(R.color.text_primary))
			}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
			val bound = profile[target.id] != null
			val mapButton = createOutlinedButton(PhysicalControllerMappings.bindingLabel(this@PhysicalControllerMappingActivity, profile[target.id])) {
				startLearning(target)
			}.apply {
				isEnabled = device != null
				if(bound)
				{
					strokeColor = ColorStateList.valueOf(color(R.color.primary))
					setTextColor(color(R.color.primary))
				}
			}
			mappingButtons[target.id] = mapButton
			row.addView(mapButton)
			rowsContainer.addView(row, matchWidth(bottomMarginDp = 6))
		}
	}

	private fun startLearning(target: PhysicalMappingTarget)
	{
		learningTarget = target
		capturedCombo.clear()
		learningDiag.text = "key=none"
		learningTitle.text = getString(target.title)

		if(target.kind == PhysicalInputKind.STICK_AXIS)
		{
			learningCombo = false
			learningTypeContainer.visibility = View.GONE
		}
		else
		{
			learningCombo = false
			learningTypeContainer.visibility = View.VISIBLE
		}

		learningPanel.visibility = View.VISIBLE
		updateLearningPanelUI()
	}

	private fun updateLearningPanelUI()
	{
		val target = learningTarget ?: return
		if(learningTypeContainer.visibility == View.VISIBLE)
		{
			learningStatus.text = getString(R.string.physical_mapping_single_or_combo)
			learningButtonsContainer.visibility = View.GONE
			return
		}

		learningButtonsContainer.visibility = View.VISIBLE

		if(target.kind == PhysicalInputKind.STICK_AXIS || !learningCombo)
		{
			btnRemoveLast.visibility = View.GONE
			btnRedo.visibility = View.GONE
			btnConfirm.visibility = View.GONE
			learningStatus.text = getString(R.string.physical_mapping_press_control)
		}
		else
		{
			btnRemoveLast.visibility = View.VISIBLE
			btnRedo.visibility = View.VISIBLE
			btnConfirm.visibility = View.VISIBLE

			val currentLabel = capturedCombo.joinToString(" + ") {
				PhysicalControllerMappings.bindingLabel(this, PhysicalInputBinding(it.keyCode, it.axis))
			}
			if(capturedCombo.isEmpty())
			{
				learningStatus.text = getString(R.string.physical_mapping_press_control)
			}
			else if(capturedCombo.size < 4)
			{
				learningStatus.text = "$currentLabel\n${getString(R.string.physical_mapping_combo_add_next)}"
			}
			else
			{
				learningStatus.text = currentLabel
			}
		}
	}

	private fun cancelLearning()
	{
		learningTarget = null
		learningCombo = false
		capturedCombo.clear()
		learningPanel.visibility = View.GONE
	}

	private fun captureInput(atom: PhysicalInputAtom, device: InputDevice)
	{
		val target = learningTarget ?: return
		if(!learningCombo)
		{
			saveLearnedBinding(target, PhysicalInputBinding(atom.keyCode, atom.axis), device)
			return
		}
		if(atom !in capturedCombo && capturedCombo.size < 4) capturedCombo.add(atom)
		updateLearningPanelUI()
		if(capturedCombo.size >= 4)
		{
			confirmCombo()
		}
	}

	private fun confirmCombo()
	{
		val target = learningTarget ?: return
		if(capturedCombo.size !in 2..4)
		{
			Toast.makeText(this, R.string.physical_mapping_combo_limit, Toast.LENGTH_SHORT).show()
			return
		}
		val device = devices.firstOrNull { it.id == selectedDeviceId } ?: return
		val binding = PhysicalInputBinding(combo = capturedCombo.toList())
		val save = { saveLearnedBinding(target, binding, device) }
		if(PhysicalControllerMappings.hasComboConflict(this, selectedProfileId, target.id, binding))
			AlertDialog.Builder(this).setTitle(R.string.physical_mapping_conflict_title)
				.setMessage(R.string.physical_mapping_conflict_body)
				.setNegativeButton(android.R.string.cancel, null)
				.setPositiveButton(android.R.string.ok) { _, _ -> save() }.show()
		else save()
	}

	private fun saveLearnedBinding(target: PhysicalMappingTarget, binding: PhysicalInputBinding, device: InputDevice)
	{
		PhysicalControllerMappings.saveBinding(this, selectedProfileId, target.id, binding)
		learningTarget = null
		learningCombo = false
		capturedCombo.clear()
		learningPanel.visibility = View.GONE
		selectedDeviceId = device.id
		refreshDevices(device.id, preserveProfileSelection = true)
	}

	private fun restoreSelectedProfile()
	{
		PhysicalControllerMappings.clearProfile(this, selectedProfileId)
		cancelLearning()
		renderRows()
	}

	private fun showProfileActions()
	{
		val actions = arrayOf(
			getString(R.string.physical_mapping_profile_create),
			getString(R.string.physical_mapping_profile_rename),
			getString(R.string.physical_mapping_profile_duplicate),
			getString(R.string.physical_mapping_profile_delete),
			getString(R.string.physical_mapping_profile_associate),
			getString(R.string.physical_mapping_profile_global)
		)
		AlertDialog.Builder(this).setItems(actions) { _, which ->
			when(which)
			{
				0 -> editProfileName(getString(R.string.physical_mapping_profile_create)) { name ->
					selectedProfileId = PhysicalControllerMappings.createProfile(this, name)
					refreshDevices(preserveProfileSelection = true)
				}
				1 -> if(selectedProfileId != "default") editProfileName(getString(R.string.physical_mapping_profile_rename)) { name ->
					PhysicalControllerMappings.renameProfile(this, selectedProfileId, name)
					refreshDevices(preserveProfileSelection = true)
				}
				2 -> editProfileName(getString(R.string.physical_mapping_profile_duplicate)) { name ->
					selectedProfileId = PhysicalControllerMappings.createProfile(this, name, selectedProfileId)
					refreshDevices(preserveProfileSelection = true)
				}
				3 -> if(selectedProfileId != "default") AlertDialog.Builder(this)
					.setMessage(getString(R.string.physical_mapping_profile_delete_confirm))
					.setNegativeButton(android.R.string.cancel, null)
					.setPositiveButton(android.R.string.ok) { _, _ ->
						PhysicalControllerMappings.deleteProfile(this, selectedProfileId)
						selectedProfileId = PhysicalControllerMappings.activeGlobalProfileId(this)
						refreshDevices(preserveProfileSelection = true)
					}.show()
				4 -> devices.firstOrNull { it.id == selectedDeviceId }?.let { device ->
					PhysicalControllerMappings.associateProfile(this, selectedProfileId, PhysicalControllerMappings.deviceKey(device))
					refreshDevices(device.id, preserveProfileSelection = true)
				}
				5 -> {
					PhysicalControllerMappings.associateProfile(this, selectedProfileId, null)
					refreshDevices(preserveProfileSelection = true)
				}
			}
		}.show()
	}

	private fun editProfileName(title: String, onSave: (String) -> Unit)
	{
		val input = EditText(this).apply { setSingleLine(); hint = getString(R.string.physical_mapping_profile_name) }
		AlertDialog.Builder(this).setTitle(title).setView(input)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				val name = input.text.toString().trim()
				if(name.isNotEmpty()) onSave(name)
			}.show()
	}

	override fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		if(learningPanel.visibility == View.VISIBLE)
		{
			learningDiag.text = "key=${event.keyCode} src=0x${Integer.toHexString(event.source)} act=${event.action}"
		}
		Log.d("PhysMap", "key keyCode=${event.keyCode} source=${event.source} action=${event.action}")
		if(learningTarget != null && learningTypeContainer.visibility != View.VISIBLE)
		{
			if(event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
				event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
				event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
			{
				return super.dispatchKeyEvent(event)
			}
			if(event.keyCode == KeyEvent.KEYCODE_BACK && !isControllerSource(event.source))
			{
				if(event.action == KeyEvent.ACTION_UP)
					cancelLearning()
				return true
			}
			if(event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
			{
				handleLearningKeyEvent(event)
			}
			return true
		}
		return super.dispatchKeyEvent(event)
	}

	override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean
	{
		if(learningPanel.visibility == View.VISIBLE)
		{
			val firstAxis = findAnyActiveAxis(event)
			if(firstAxis != null)
			{
				learningDiag.text = "axis=${firstAxis.first} val=${"%.2f".format(firstAxis.second)}"
			}
			else
			{
				learningDiag.text = "motion src=0x${Integer.toHexString(event.source)} act=${event.action}"
			}
		}
		Log.d("PhysMap", "motion keyCode=none source=${event.source} action=${event.action}")
		if(learningTarget != null && learningTypeContainer.visibility != View.VISIBLE)
		{
			handleLearningMotionEvent(event)
			return true
		}
		val device = event.device ?: InputDevice.getDevice(event.deviceId)
		if(device != null && PhysicalControllerMappings.isController(device) &&
			devices.none { it.id == device.id })
			refreshDevices(device.id)
		return super.dispatchGenericMotionEvent(event)
	}

	private fun findAnyActiveAxis(event: MotionEvent): Pair<Int, Float>?
	{
		val device = event.device ?: InputDevice.getDevice(event.deviceId) ?: return null
		return device.motionRanges.asSequence()
			.map { range -> range.axis to event.getAxisValue(range.axis) }
			.filter { (_, valuer) -> kotlin.math.abs(valuer) > 0.1f }
			.firstOrNull()
	}

	private fun handleLearningKeyEvent(event: KeyEvent): Boolean
	{
		val target = learningTarget ?: return false
		if(target.kind == PhysicalInputKind.STICK_AXIS || event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0 ||
			!isControllerSource(event.source)) return false
		val device = event.device ?: InputDevice.getDevice(event.deviceId) ?: return false
		if(!PhysicalControllerMappings.isController(device)) return false
		if(selectedDeviceId == null) refreshDevices(device.id)
		if(device.id != selectedDeviceId) return false
		captureInput(PhysicalInputAtom(keyCode = event.keyCode), device)
		return true
	}

	private fun handleLearningMotionEvent(event: MotionEvent): Boolean
	{
		val target = learningTarget ?: return false
		if(event.action != MotionEvent.ACTION_MOVE || !isControllerSource(event.source)) return false
		val device = event.device ?: InputDevice.getDevice(event.deviceId) ?: return false
		if(!PhysicalControllerMappings.isController(device)) return false
		if(selectedDeviceId == null) refreshDevices(device.id)
		if(device.id != selectedDeviceId || (target.kind == PhysicalInputKind.BUTTON && !learningCombo)) return false
		val axisKind = if(target.kind == PhysicalInputKind.BUTTON) PhysicalInputKind.TRIGGER else target.kind
		val binding = findMovedAxis(device, event, axisKind) ?: return false
		captureInput(PhysicalInputAtom(axis = binding.axis), device)
		return true
	}

	private fun isControllerSource(source: Int): Boolean =
		(source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
		(source and InputDevice.SOURCE_CLASS_JOYSTICK) == InputDevice.SOURCE_CLASS_JOYSTICK ||
		(source and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD

	private fun findMovedAxis(device: InputDevice, event: MotionEvent, kind: PhysicalInputKind): PhysicalInputBinding?
	{
		val allowedAxes = when(kind)
		{
			PhysicalInputKind.TRIGGER -> setOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
				MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS, MotionEvent.AXIS_THROTTLE)
			PhysicalInputKind.STICK_AXIS -> setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z,
				MotionEvent.AXIS_RZ, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY)
			PhysicalInputKind.BUTTON -> emptySet()
			PhysicalInputKind.ACTION -> setOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
				MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS, MotionEvent.AXIS_THROTTLE,
				MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
				MotionEvent.AXIS_RX, MotionEvent.AXIS_RY)
		}
		val moved = device.motionRanges.asSequence()
			.filter { it.axis in allowedAxes }
			.map { range ->
				val value = event.getAxisValue(range.axis)
				val isTriggerAxis = range.axis in setOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS, MotionEvent.AXIS_THROTTLE)
				val amount = if(kind == PhysicalInputKind.TRIGGER || (kind == PhysicalInputKind.ACTION && isTriggerAxis))
					if(range.max > range.min) ((value - range.min) / (range.max - range.min)).coerceIn(0.0f, 1.0f) else 0.0f
				else if(value < 0.0f && range.min < 0.0f) value / -range.min
				else if(value > 0.0f && range.max > 0.0f) value / range.max
				else 0.0f
				range.axis to kotlin.math.abs(amount)
			}
			.filter { (axis, amount) ->
				val range = device.motionRanges.firstOrNull { it.axis == axis }
				val isTriggerAxis = range != null && range.axis in setOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS, MotionEvent.AXIS_THROTTLE)
				val triggerKind = kind == PhysicalInputKind.TRIGGER || (kind == PhysicalInputKind.ACTION && isTriggerAxis)
				val threshold = if(triggerKind && range != null && range.min < 0.0f && range.max > 0.0f) 0.7f
					else if(triggerKind) 0.45f else 0.65f
				amount >= threshold
			}
			.maxByOrNull { it.second }
		return moved?.let { PhysicalInputBinding(axis = it.first) }
	}

	private fun matchWidth(topMarginDp: Int = 0, bottomMarginDp: Int = 0) =
		LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
			topMargin = dp(topMarginDp)
			bottomMargin = dp(bottomMarginDp)
		}
	private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

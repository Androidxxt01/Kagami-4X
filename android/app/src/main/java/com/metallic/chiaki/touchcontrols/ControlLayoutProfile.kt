// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.content.Context
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject

const val CONTROL_LAYOUT_FORMAT = "kagami4x-touch-layout"
const val CONTROL_LAYOUT_VERSION = 2
const val CONTROL_MIN_SCALE = 0.55f
const val CONTROL_MAX_SCALE = 2.20f

data class ControlSpec(
	val id: String,
	val displayName: String,
	val baseWidthDp: Float,
	val baseHeightDp: Float,
	val defaultCx: Float,
	val defaultCy: Float
)

object ControlCatalog
{
	val all: List<ControlSpec> = listOf(
		// Triggers & bumpers (top corners)
		ControlSpec("l2", "L2", 68f, 44f, 0.085f, 0.13f),
		ControlSpec("l1", "L1", 64f, 38f, 0.190f, 0.13f),
		ControlSpec("r2", "R2", 68f, 44f, 0.915f, 0.13f),
		ControlSpec("r1", "R1", 64f, 38f, 0.810f, 0.13f),

		// Top system controls
		ControlSpec("share", "SHARE", 56f, 30f, 0.315f, 0.12f),
		ControlSpec("touchpad", "Touchpad", 148f, 64f, 0.500f, 0.15f),
		ControlSpec("options", "OPT", 56f, 30f, 0.685f, 0.12f),

		// Left side: D-Pad + Left Analog + L3
		ControlSpec("dpad", "D-Pad", 128f, 128f, 0.125f, 0.48f),
		ControlSpec("left_stick", "Analógico L", 124f, 124f, 0.270f, 0.77f),
		ControlSpec("l3", "L3", 44f, 44f, 0.110f, 0.85f),

		// Right side: Face buttons (diamond) + Right Analog + R3
		ControlSpec("triangle", "△ Triângulo", 54f, 54f, 0.875f, 0.34f),
		ControlSpec("square", "□ Quadrado", 54f, 54f, 0.800f, 0.48f),
		ControlSpec("circle", "○ Bola", 54f, 54f, 0.950f, 0.48f),
		ControlSpec("cross", "✕ Xis", 54f, 54f, 0.875f, 0.62f),
		ControlSpec("right_stick", "Analógico R", 124f, 124f, 0.730f, 0.77f),
		ControlSpec("r3", "R3", 44f, 44f, 0.890f, 0.85f),

		// Center bottom PS button
		ControlSpec("ps", "PS", 46f, 46f, 0.500f, 0.88f)
	)

	val byId: Map<String, ControlSpec> = all.associateBy { it.id }

	fun defaultItems(): MutableMap<String, ControlLayoutItem> =
		all.associate { spec ->
			spec.id to ControlLayoutItem(
				cx = spec.defaultCx,
				cy = spec.defaultCy,
				scale = 1.0f,
				opacity = 100,
				visible = true
			)
		}.toMutableMap()

	fun defaultProfile(name: String = "Padrão"): ControlLayoutProfile =
		ControlLayoutProfile(
			name = name,
			opacity = 80,
			snapToGrid = true,
			items = defaultItems()
		)

	/** Preset focused on 2D / rhythm games (larger D-Pad & face buttons, sticks hidden). */
	fun preset2DRhythm(name: String = "2D / Ritmo"): ControlLayoutProfile
	{
		val items = defaultItems()
		items["dpad"] = ControlLayoutItem(0.16f, 0.58f, 1.30f, 100, true)
		items["triangle"] = ControlLayoutItem(0.84f, 0.38f, 1.25f, 100, true)
		items["square"] = ControlLayoutItem(0.75f, 0.56f, 1.25f, 100, true)
		items["circle"] = ControlLayoutItem(0.93f, 0.56f, 1.25f, 100, true)
		items["cross"] = ControlLayoutItem(0.84f, 0.74f, 1.25f, 100, true)
		items["left_stick"]?.visible = false
		items["right_stick"]?.visible = false
		items["l3"]?.visible = false
		items["r3"]?.visible = false
		items["l2"]?.visible = false
		items["r2"]?.visible = false
		items["touchpad"]?.visible = false
		return ControlLayoutProfile(name = name, opacity = 85, snapToGrid = true, items = items)
	}
}

/**
 * Deterministic, resolution-independent touch control placement.
 * (cx, cy) are normalized [0..1] center coordinates inside the safe playable canvas.
 * scale multiplies the control's base dp dimensions uniformly.
 */
data class ControlLayoutItem(
	var cx: Float,
	var cy: Float,
	var scale: Float = 1.0f,
	var opacity: Int = 100,
	var visible: Boolean = true
)
{
	fun sanitize(): ControlLayoutItem
	{
		if(!cx.isFinite()) cx = 0.5f
		if(!cy.isFinite()) cy = 0.5f
		if(!scale.isFinite()) scale = 1.0f
		cx = cx.coerceIn(0.02f, 0.98f)
		cy = cy.coerceIn(0.02f, 0.98f)
		scale = scale.coerceIn(CONTROL_MIN_SCALE, CONTROL_MAX_SCALE)
		opacity = opacity.coerceIn(10, 100)
		return this
	}
}

enum class MacroMode
{
	HOLD,
	TOGGLE,
	TURBO;

	companion object
	{
		fun fromName(raw: String?): MacroMode =
			values().firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: HOLD
	}
}

data class MacroButtonItem(
	val id: String,
	var label: String,
	var buttons: List<String>,
	var mode: MacroMode = MacroMode.HOLD,
	var cx: Float = 0.50f,
	var cy: Float = 0.45f,
	var scale: Float = 1.0f,
	var opacity: Int = 100
)
{
	fun sanitize(): MacroButtonItem
	{
		if(!cx.isFinite()) cx = 0.5f
		if(!cy.isFinite()) cy = 0.45f
		if(!scale.isFinite()) scale = 1.0f
		cx = cx.coerceIn(0.04f, 0.96f)
		cy = cy.coerceIn(0.04f, 0.96f)
		scale = scale.coerceIn(CONTROL_MIN_SCALE, CONTROL_MAX_SCALE)
		opacity = opacity.coerceIn(10, 100)
		label = label.trim().ifBlank { "MACRO" }.take(12)
		return this
	}
}

data class ControlLayoutProfile(
	var name: String,
	var opacity: Int = 80,
	var snapToGrid: Boolean = true,
	val items: MutableMap<String, ControlLayoutItem> = ControlCatalog.defaultItems(),
	val macros: MutableList<MacroButtonItem> = mutableListOf()
)
{
	fun ensureComplete(): ControlLayoutProfile
	{
		opacity = opacity.coerceIn(10, 100)
		for(spec in ControlCatalog.all)
		{
			val existing = items[spec.id]
			if(existing == null)
			{
				items[spec.id] = ControlLayoutItem(spec.defaultCx, spec.defaultCy, 1.0f, 100, true)
			}
			else
			{
				existing.sanitize()
			}
		}
		macros.forEach { it.sanitize() }
		return this
	}

	fun deepCopy(newName: String = name): ControlLayoutProfile =
		ControlLayoutProfile(
			name = newName,
			opacity = opacity,
			snapToGrid = snapToGrid,
			items = items.mapValues { it.value.copy() }.toMutableMap(),
			macros = macros.map { it.copy(buttons = it.buttons.toList()) }.toMutableList()
		)
}

class ControlLayoutStore(context: Context)
{
	private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
	private val keyV2 = "virtual_controls_layout_profiles_v2"
	private val activeKeyV2 = "virtual_controls_active_profile_v2"

	fun profiles(): MutableList<ControlLayoutProfile>
	{
		val raw = preferences.getString(keyV2, null)
		if(raw.isNullOrBlank())
			return mutableListOf(ControlCatalog.defaultProfile())

		return try
		{
			val array = JSONArray(raw)
			val result = mutableListOf<ControlLayoutProfile>()
			for(i in 0 until array.length())
			{
				val obj = array.optJSONObject(i) ?: continue
				parseProfileObject(obj, "Layout ${i + 1}")?.let { result.add(it) }
			}
			if(result.isEmpty())
				mutableListOf(ControlCatalog.defaultProfile())
			else
				result
		}
		catch(_: Exception)
		{
			mutableListOf(ControlCatalog.defaultProfile())
		}
	}

	fun save(profiles: List<ControlLayoutProfile>, activeName: String)
	{
		val array = JSONArray()
		profiles.forEach { profile ->
			array.put(profileToJson(profile))
		}
		preferences.edit()
			.putString(keyV2, array.toString())
			.putString(activeKeyV2, activeName)
			.apply()
	}

	fun activeName(): String = preferences.getString(activeKeyV2, "Padrão") ?: "Padrão"

	companion object
	{
		fun profileToJson(profile: ControlLayoutProfile): JSONObject
		{
			val itemsObj = JSONObject()
			profile.items.forEach { (id, item) ->
				item.sanitize()
				itemsObj.put(
					id,
					JSONObject()
						.put("cx", item.cx.toDouble())
						.put("cy", item.cy.toDouble())
						.put("scale", item.scale.toDouble())
						.put("opacity", item.opacity)
						.put("visible", item.visible)
				)
			}
			val macrosArr = JSONArray()
			profile.macros.forEach { m ->
				m.sanitize()
				val btns = JSONArray()
				m.buttons.forEach { btns.put(it) }
				macrosArr.put(
					JSONObject()
						.put("id", m.id)
						.put("label", m.label)
						.put("buttons", btns)
						.put("mode", m.mode.name)
						.put("cx", m.cx.toDouble())
						.put("cy", m.cy.toDouble())
						.put("scale", m.scale.toDouble())
						.put("opacity", m.opacity)
				)
			}
			return JSONObject()
				.put("format", CONTROL_LAYOUT_FORMAT)
				.put("version", CONTROL_LAYOUT_VERSION)
				.put("name", profile.name)
				.put("opacity", profile.opacity.coerceIn(10, 100))
				.put("snapToGrid", profile.snapToGrid)
				.put("items", itemsObj)
				.put("macros", macrosArr)
		}

		fun exportProfileJson(profile: ControlLayoutProfile): String =
			profileToJson(profile).toString(2)

		fun importProfileJson(jsonText: String): ControlLayoutProfile
		{
			val trimmed = jsonText.trim()
			if(trimmed.isEmpty())
				throw IllegalArgumentException("Empty JSON")

			val obj = if(trimmed.startsWith("["))
			{
				val arr = JSONArray(trimmed)
				if(arr.length() == 0)
					throw IllegalArgumentException("Empty profile array")
				arr.getJSONObject(0)
			}
			else
			{
				JSONObject(trimmed)
			}

			val itemsObj = obj.optJSONObject("items")
				?: throw IllegalArgumentException("Missing 'items' object in layout JSON")
			if(itemsObj.length() == 0)
				throw IllegalArgumentException("No controls found in layout JSON")

			return parseProfileObject(obj, "Importado")
				?: throw IllegalArgumentException("Invalid layout JSON")
		}

		private fun parseProfileObject(entry: JSONObject, fallbackName: String): ControlLayoutProfile?
		{
			val name = entry.optString("name", fallbackName).trim().ifBlank { fallbackName }
			val opacity = entry.optInt("opacity", 80).coerceIn(10, 100)
			val snap = entry.optBoolean("snapToGrid", true)
			val items = ControlCatalog.defaultItems()
			val itemObject = entry.optJSONObject("items")
			if(itemObject != null)
			{
				val keys = itemObject.keys()
				while(keys.hasNext())
				{
					val id = keys.next()
					val spec = ControlCatalog.byId[id] ?: continue
					val itemJson = itemObject.optJSONObject(id) ?: continue
					val cx = if(itemJson.has("cx")) itemJson.optDouble("cx", spec.defaultCx.toDouble()).toFloat()
					else itemJson.optDouble("x", spec.defaultCx.toDouble()).toFloat()
					val cy = if(itemJson.has("cy")) itemJson.optDouble("cy", spec.defaultCy.toDouble()).toFloat()
					else itemJson.optDouble("y", spec.defaultCy.toDouble()).toFloat()
					val scale = itemJson.optDouble("scale", 1.0).toFloat()
					val itemOpacity = itemJson.optInt("opacity", 100)
					val visible = itemJson.optBoolean("visible", true)
					items[id] = ControlLayoutItem(cx, cy, scale, itemOpacity, visible).sanitize()
				}
			}
			val macros = mutableListOf<MacroButtonItem>()
			val macrosArr = entry.optJSONArray("macros")
			if(macrosArr != null)
			{
				for(i in 0 until macrosArr.length())
				{
					val mObj = macrosArr.optJSONObject(i) ?: continue
					val id = mObj.optString("id", "macro_$i").ifBlank { "macro_$i" }
					val label = mObj.optString("label", "MACRO")
					val mode = MacroMode.fromName(mObj.optString("mode", "HOLD"))
					val btnArr = mObj.optJSONArray("buttons")
					val btns = mutableListOf<String>()
					if(btnArr != null)
					{
						for(j in 0 until btnArr.length())
						{
							val b = btnArr.optString(j, "").trim()
							if(b.isNotEmpty()) btns.add(b)
						}
					}
					if(btns.isEmpty()) continue
					macros.add(
						MacroButtonItem(
							id = id,
							label = label,
							buttons = btns,
							mode = mode,
							cx = mObj.optDouble("cx", 0.5).toFloat(),
							cy = mObj.optDouble("cy", 0.45).toFloat(),
							scale = mObj.optDouble("scale", 1.0).toFloat(),
							opacity = mObj.optInt("opacity", 100)
						).sanitize()
					)
				}
			}
			return ControlLayoutProfile(name, opacity, snap, items, macros).ensureComplete()
		}
	}
}

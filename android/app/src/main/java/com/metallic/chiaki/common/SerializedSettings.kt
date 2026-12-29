// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.core.content.FileProvider
import androidx.preference.PreferenceManager
import androidx.room.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.lib.Target
import com.squareup.moshi.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException

@JsonClass(generateAdapter = true)
class SerializedRegisteredHost(
	@Json(name = "target") val target: Target,
	@Json(name = "ap_ssid") val apSsid: String?,
	@Json(name = "ap_bssid") val apBssid: String?,
	@Json(name = "ap_key") val apKey: String?,
	@Json(name = "ap_name") val apName: String?,
	@Json(name = "server_mac") val serverMac: MacAddress,
	@Json(name = "server_nickname") val serverNickname: String?,
	@Json(name = "rp_regist_key") val rpRegistKey: ByteArray,
	@Json(name = "rp_key_type") val rpKeyType: Int,
	@Json(name = "rp_key") val rpKey: ByteArray
){
	constructor(registeredHost: RegisteredHost) : this(
		registeredHost.target,
		registeredHost.apSsid,
		registeredHost.apBssid,
		registeredHost.apKey,
		registeredHost.apName,
		registeredHost.serverMac,
		registeredHost.serverNickname,
		registeredHost.rpRegistKey,
		registeredHost.rpKeyType,
		registeredHost.rpKey
	)
}

@JsonClass(generateAdapter = true)
class SerializedManualHost(
	@Json(name = "host") val host: String,
	@Json(name = "server_mac") val serverMac: MacAddress?
)

@JsonClass(generateAdapter = true)
data class SerializedPreferenceValue(
	@Json(name = "type") val type: String,
	@Json(name = "boolean_value") val booleanValue: Boolean? = null,
	@Json(name = "int_value") val intValue: Int? = null,
	@Json(name = "long_value") val longValue: Long? = null,
	@Json(name = "float_value") val floatValue: Float? = null,
	@Json(name = "string_value") val stringValue: String? = null,
	@Json(name = "string_set_value") val stringSetValue: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class SerializedSettings(
	@Json(name = "registered_hosts") val registeredHosts: List<SerializedRegisteredHost>,
	@Json(name = "manual_hosts") val manualHosts: List<SerializedManualHost>,
	@Json(name = "app_preferences") val appPreferences: Map<String, SerializedPreferenceValue>? = null
)
{
	companion object
	{
		suspend fun fromDatabase(db: AppDatabase, context: Context? = null): SerializedSettings
		{
			val registeredHosts = db.registeredHostDao().getAll().first()
			val manualHosts = db.manualHostDao().getAll().first()
			val prefsMap = context?.let { ctx ->
				val all = PreferenceManager.getDefaultSharedPreferences(ctx).all
				buildMap<String, SerializedPreferenceValue> {
					for((key, value) in all)
					{
						when(value)
						{
							is Boolean -> put(key, SerializedPreferenceValue("boolean", booleanValue = value))
							is Int -> put(key, SerializedPreferenceValue("int", intValue = value))
							is Long -> put(key, SerializedPreferenceValue("long", longValue = value))
							is Float -> put(key, SerializedPreferenceValue("float", floatValue = value))
							is String -> put(key, SerializedPreferenceValue("string", stringValue = value))
							is Set<*> -> put(key, SerializedPreferenceValue("string_set", stringSetValue = value.filterIsInstance<String>()))
						}
					}
				}
			}
			return SerializedSettings(
				registeredHosts.map { SerializedRegisteredHost(it) },
				manualHosts.map { manualHost ->
					SerializedManualHost(
						manualHost.host,
						manualHost.registeredHost?.let { registeredHostId ->
							registeredHosts.firstOrNull { it.id == registeredHostId }
						}?.serverMac
					)
				},
				prefsMap
			)
		}
	}
}

private fun restoreAppPreferences(context: Context, prefsMap: Map<String, SerializedPreferenceValue>?)
{
	if(prefsMap.isNullOrEmpty())
		return
	val editor = PreferenceManager.getDefaultSharedPreferences(context).edit()
	for((key, entry) in prefsMap)
	{
		when(entry.type)
		{
			"boolean" -> entry.booleanValue?.let { editor.putBoolean(key, it) }
			"int" -> entry.intValue?.let { editor.putInt(key, it) }
			"long" -> entry.longValue?.let { editor.putLong(key, it) }
			"float" -> entry.floatValue?.let { editor.putFloat(key, it) }
			"string" -> entry.stringValue?.let { editor.putString(key, it) }
			"string_set" -> entry.stringSetValue?.let { editor.putStringSet(key, it.toSet()) }
		}
	}
	editor.apply()
}

private class ByteArrayJsonAdapter
{
	@ToJson fun toJson(byteArray: ByteArray) = Base64.encodeToString(byteArray, Base64.NO_WRAP)
	@FromJson fun fromJson(string: String) = Base64.decode(string, Base64.DEFAULT)
}

private fun moshi() =
	Moshi.Builder()
	.add(MacAddressJsonAdapter())
	.add(ByteArrayJsonAdapter())
	.build()

private fun Moshi.serializedSettingsAdapter() =
	adapter(SerializedSettings::class.java)
	.serializeNulls()

private const val KEY_FORMAT = "format"
private const val FORMAT = "chiaki-settings"
private const val KEY_VERSION = "version"
private const val VERSION_LEGACY = 2
private const val VERSION = 3
private const val KEY_SETTINGS = "settings"

suspend fun exportAllSettings(db: AppDatabase, context: Context? = null): String = withContext(Dispatchers.IO) {
	val settings = SerializedSettings.fromDatabase(db, context)
	val buffer = Buffer()
	val writer = JsonWriter.of(buffer)
	val adapter = moshi().serializedSettingsAdapter()
	writer.indent = "  "
	writer.
		beginObject()
		.name(KEY_FORMAT).value(FORMAT)
		.name(KEY_VERSION).value(VERSION)
	writer.name(KEY_SETTINGS)
	adapter.toJson(writer, settings)
	writer.endObject()
	buffer.readUtf8()
}

fun exportAndShareAllSettings(activity: Activity, scope: CoroutineScope)
{
	val db = getDatabase(activity)
	val dir = File(activity.cacheDir, "export_settings")
	dir.mkdirs()
	val file = File(dir, "kagami4x-settings.json")
	scope.launch {
		val json = exportAllSettings(db, activity.applicationContext)
		withContext(Dispatchers.IO) {
			file.writeText(json, Charsets.UTF_8)
		}
		val uri = FileProvider.getUriForFile(activity, fileProviderAuthority(activity), file)
		Intent(Intent.ACTION_SEND).also {
			it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			it.type = "application/json"
			it.putExtra(Intent.EXTRA_STREAM, uri)
			it.clipData = ClipData.newRawUri("", uri)
			activity.startActivity(Intent.createChooser(it, activity.getString(R.string.preferences_export_settings_title)))
		}
	}
}

fun importSettingsFromUri(activity: Activity, uri: Uri, scope: CoroutineScope)
{
	fun loadFail(msg: String)
	{
		MaterialAlertDialogBuilder(activity)
			.setMessage(activity.getString(R.string.alert_message_import_failed, msg))
			.setPositiveButton(R.string.action_import_failed_ack) { _, _ -> }
			.create()
			.show()
	}

	scope.launch {
		try
		{
			val settings = withContext(Dispatchers.IO) {
				val inputStream = activity.contentResolver.openInputStream(uri) ?: throw IOException()
				inputStream.use { stream ->
					val buffer = stream.source().buffer()
					val reader = JsonReader.of(buffer)
					val adapter = moshi().serializedSettingsAdapter()

					var format: String? = null
					var version: Int? = null
					var settingsValue: Any? = null

					reader.beginObject()
					while(reader.hasNext())
					{
						when(reader.nextName())
						{
							KEY_FORMAT -> format = reader.nextString()
							KEY_VERSION -> version = reader.nextInt()
							KEY_SETTINGS -> settingsValue = reader.readJsonValue()
							else -> reader.skipValue()
						}
					}
					reader.endObject()

					if(format == null || version == null || settingsValue == null)
						throw IOException("Missing format, version or settings from JSON")
					if(format != FORMAT)
						throw IOException("Value of format is invalid")
					if(version != VERSION_LEGACY && version != VERSION)
						throw IOException("Value of version is invalid")

					adapter.fromJsonValue(settingsValue) ?: throw JsonDataException("Failed to parse Settings JSON")
				}
			}
			Log.i("SerializedSettings", "would import: $settings")

			if(activity.isFinishing || activity.isDestroyed)
				return@launch

			val baseMessage = activity.getString(R.string.alert_message_import,
				settings.registeredHosts.let {
					if(it.isEmpty())
						"-"
					else
						it.joinToString(separator = "") { host -> "\n - ${host.serverNickname ?: "?"} / ${host.serverMac}" }
				},
				settings.manualHosts.let {
					if(it.isEmpty())
						"-"
					else
						it.joinToString(separator = "") { host -> "\n - ${host.host} / ${host.serverMac ?: "unregistered"}" }
				}
			)
			val prefsCount = settings.appPreferences?.size ?: 0
			val fullMessage = if(prefsCount > 0)
				"$baseMessage\n\n${activity.getString(R.string.alert_message_import_prefs, prefsCount)}"
			else
				baseMessage

			MaterialAlertDialogBuilder(activity)
				.setMessage(fullMessage)
				.setTitle(R.string.alert_title_import)
				.setNegativeButton(R.string.action_import_cancel) { _, _ ->  }
				.setPositiveButton(R.string.action_import_import) { _, _ ->
					scope.launch(Dispatchers.IO) {
						getDatabase(activity).importDao().import(settings)
						restoreAppPreferences(activity.applicationContext, settings.appPreferences)
					}
				}
				.create()
				.show()
		}
		catch(e: IOException)
		{
			e.printStackTrace()
			if(!activity.isFinishing && !activity.isDestroyed)
				loadFail(e.message ?: "")
		}
		catch(e: JsonDataException)
		{
			e.printStackTrace()
			if(!activity.isFinishing && !activity.isDestroyed)
				loadFail(e.message ?: "")
		}
	}
}

@Dao
abstract class ImportDao
{
	@Insert
	abstract fun insertRegisteredHosts(hosts: List<RegisteredHost>)

	@Insert
	abstract fun insertManualHosts(hosts: List<ManualHost>)

	class IdWithMac(val id: Long, val mac: MacAddress)

	@Query("SELECT id, server_mac AS mac FROM registered_host WHERE server_mac IN (:macs)")
	abstract fun registeredHostsByMac(macs: List<MacAddress>): List<IdWithMac>

	@Transaction
	fun import(settings: SerializedSettings)
	{
		insertRegisteredHosts(
			settings.registeredHosts.map {
				RegisteredHost(
					target = it.target,
					apSsid = it.apSsid,
					apBssid = it.apBssid,
					apKey = it.apKey,
					apName = it.apName,
					serverMac = it.serverMac,
					serverNickname = it.serverNickname,
					rpRegistKey = it.rpRegistKey,
					rpKeyType = it.rpKeyType,
					rpKey = it.rpKey
				)
		})

		val macs = settings.manualHosts.mapNotNull { it.serverMac }
		val idMacs =
			if(macs.isNotEmpty())
				registeredHostsByMac(macs)
			else
				listOf()

		insertManualHosts(
			settings.manualHosts.map {
				ManualHost(
					host = it.host,
					registeredHost = idMacs.firstOrNull { regHost -> regHost.mac == it.serverMac }?.id
				)
		})
	}
}

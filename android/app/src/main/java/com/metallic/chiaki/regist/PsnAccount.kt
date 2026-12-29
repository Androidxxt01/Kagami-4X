// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
package com.metallic.chiaki.regist

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal object PsnAccount {
    private const val PREFS = "psn_account_secure"
    private const val ACCESS = "access_token"
    private const val REFRESH = "refresh_token"
    private const val ACCOUNT_ID = "account_id"
    private const val CLIENT_ID = "ba495a24-818c-472b-b12d-ff231c1b5745"
    private const val CLIENT_SECRET = "mvaiZkRsAsI1IBkY"
    private const val TOKEN_URL = "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/token"
    private const val SCOPES = "psn:clientapp referenceDataService:countryConfig.read pushNotification:webSocket.desktop.connect sessionManager:remotePlaySession.system.update"

    private fun createEncryptedPrefs(context: Context): SharedPreferences = EncryptedSharedPreferences.create(
        context,
        PREFS,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun preferences(context: Context): SharedPreferences? {
        return try {
            createEncryptedPrefs(context)
        } catch (e: Exception) {
            Log.e("PsnAccount", "EncryptedSharedPreferences corrupted, resetting", e)
            try {
                context.deleteSharedPreferences(PREFS)
                createEncryptedPrefs(context)
            } catch (retryError: Exception) {
                Log.e("PsnAccount", "Failed to recreate EncryptedSharedPreferences", retryError)
                null
            }
        }
    }

    fun accountId(context: Context): String? = preferences(context)?.getString(ACCOUNT_ID, null)
    fun accessToken(context: Context): String? = preferences(context)?.getString(ACCESS, null)
    fun refreshToken(context: Context): String? = preferences(context)?.getString(REFRESH, null)
    fun isLoggedIn(context: Context): Boolean = !refreshToken(context).isNullOrBlank() || !accessToken(context).isNullOrBlank()

    fun save(context: Context, access: String, refresh: String, accountId: String) {
        preferences(context)?.edit()?.putString(ACCESS, access)?.putString(REFRESH, refresh)
            ?.putString(ACCOUNT_ID, accountId)?.apply()
    }

    fun clear(context: Context) {
        preferences(context)?.edit()?.clear()?.apply()
    }

    fun refreshAccessToken(context: Context): String? {
        val refresh = refreshToken(context)
        if (refresh.isNullOrBlank())
            return accessToken(context)

        val form = "grant_type=refresh_token&refresh_token=${URLEncoder.encode(refresh, "UTF-8")}&scope=${URLEncoder.encode(SCOPES, "UTF-8")}"
        val connection = URL(TOKEN_URL).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 20000
            connection.readTimeout = 20000
            connection.setRequestProperty(
                "Authorization",
                "Basic " + Base64.encodeToString("$CLIENT_ID:$CLIENT_SECRET".toByteArray(), Base64.NO_WRAP)
            )
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (connection.responseCode !in 200..299) {
                Log.e("PsnAccount", "Token refresh HTTP ${connection.responseCode}: $body")
                return null
            }
            val json = JSONObject(body)
            val newAccess = json.getString("access_token")
            val newRefresh = json.optString("refresh_token", refresh).ifBlank { refresh }
            val currentAccountId = accountId(context) ?: ""
            save(context, newAccess, newRefresh, currentAccountId)
            newAccess
        } catch (e: Exception) {
            Log.e("PsnAccount", "Token refresh failed", e)
            null
        } finally {
            connection.disconnect()
        }
    }
}

package com.kodrix.zohaib.git

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The signed-in GitHub account, kept encrypted on the device. */
class GitHubAccount(private val context: Context) {
    data class Profile(val login: String, val name: String, val email: String)

    /** What to show while someone signs in. */
    sealed interface SignIn {
        data object Starting : SignIn
        data class EnterCode(val code: String, val address: String) : SignIn
        data class Failed(val reason: String) : SignIn
    }

    private val store: SharedPreferences by lazy {
        fun open() = EncryptedSharedPreferences.create(
            context, STORE,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        try {
            open()
        } catch (e: Exception) {
            // The device's key is gone, so what it locked can't be read any more: sign in again.
            Log.w(TAG, "Starting a new account store: ${e.javaClass.simpleName}")
            context.deleteSharedPreferences(STORE)
            open()
        }
    }

    val user: String? get() = store.getString("user", null)
    val token: String? get() = store.getString("token", null)

    /** Older versions kept the token readable in the app's settings. */
    fun moveFrom(old: SharedPreferences) {
        val token = old.getString("github_token", null) ?: return
        if (this.token == null) save(old.getString("github_user", null).orEmpty(), token)
        old.edit().remove("github_token").remove("github_user").apply()
    }

    private fun save(user: String, token: String) {
        store.edit().putString("user", user).putString("token", token).apply()
    }

    fun signOut() = store.edit().clear().apply()

    /**
     * Signs in with a code typed on github.com, so the app needs no secret of its own.
     * [show] reports each stage. Returns the account, or null when it failed.
     */
    suspend fun signIn(show: (SignIn) -> Unit): Profile? = withContext(Dispatchers.IO) {
        show(SignIn.Starting)
        try {
            val start = post("https://github.com/login/device/code", "client_id" to CLIENT_ID, "scope" to "repo workflow read:user")
            if (!start.has("device_code")) {
                show(SignIn.Failed(
                    if (start.optString("error") == "device_flow_disabled") "GitHub sign-in with a code is not switched on for Kodrix yet. Use a token instead."
                    else start.optString("error_description", "GitHub did not give a code.")
                ))
                return@withContext null
            }
            show(SignIn.EnterCode(start.getString("user_code"), start.getString("verification_uri")))

            var wait = start.optLong("interval", 5)
            val end = System.currentTimeMillis() + start.optLong("expires_in", 900) * 1000
            while (System.currentTimeMillis() < end) {
                delay(wait * 1000)
                val answer = try {
                    post(
                        "https://github.com/login/oauth/access_token",
                        "client_id" to CLIENT_ID,
                        "device_code" to start.getString("device_code"),
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
                    )
                } catch (e: IOException) {
                    continue // the phone may be switching networks while the browser is open
                }
                val token = answer.optString("access_token")
                if (token.isNotEmpty()) return@withContext useToken(token)
                when (answer.optString("error")) {
                    "authorization_pending" -> Unit
                    "slow_down" -> wait += 5
                    "access_denied" -> { show(SignIn.Failed("The sign-in was cancelled on GitHub.")); return@withContext null }
                    "expired_token" -> break
                    else -> { show(SignIn.Failed(answer.optString("error_description", "GitHub refused the sign-in."))); return@withContext null }
                }
            }
            show(SignIn.Failed("The code ran out. Start again for a new one."))
            null
        } catch (e: IOException) {
            show(SignIn.Failed("GitHub could not be reached. Check the connection and try again."))
            null
        }
    }

    /** Checks a personal access token with GitHub and keeps it. Throws with the reason when it's refused. */
    suspend fun useToken(token: String): Profile = withContext(Dispatchers.IO) {
        val connection = URL("https://api.github.com/user").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer ${token.trim()}")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Kodrix-IDE-App")
            if (connection.responseCode == 401) throw IOException("GitHub does not accept this token.")
            if (connection.responseCode != 200) throw IOException("GitHub answered with code ${connection.responseCode}.")
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val login = json.getString("login")
            save(login, token.trim())
            Profile(
                login = login,
                name = json.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: login,
                // GitHub's own private address, so commits count without showing a real one.
                email = "${json.getLong("id")}+$login@users.noreply.github.com"
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun post(address: String, vararg fields: Pair<String, String>): JSONObject {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { out ->
                out.write(fields.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }.toByteArray())
            }
            val stream = if (connection.responseCode < 400) connection.inputStream else connection.errorStream
            return JSONObject(stream?.bufferedReader()?.use { it.readText() }.orEmpty().ifBlank { "{}" })
        } catch (e: org.json.JSONException) {
            throw IOException("GitHub's answer could not be read")
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TAG = "GitHubAccount"
        const val STORE = "github_account"
        /** Public by design. The code sign-in works without the app's secret. */
        const val CLIENT_ID = "Ov23liGDwcWLayi70rk2"
    }
}

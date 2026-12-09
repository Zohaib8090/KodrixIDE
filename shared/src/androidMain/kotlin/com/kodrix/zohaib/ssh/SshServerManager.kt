package com.kodrix.zohaib.ssh

import android.content.Context
import android.util.Base64
import android.util.Log
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver
import org.apache.sshd.common.util.io.PathUtils
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ShellFactory
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.function.Supplier
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Developer-mode SSH server giving remote access to the Kodrix terminal environment.
 *
 * Off by default. Listens on 127.0.0.1 only (reachable from a computer through
 * `adb forward tcp:8022 tcp:8022`) unless Wi-Fi access is switched on. It refuses to
 * start until an authorized public key or a password has been set.
 */
object SshServerManager {
    const val PORT = 8022
    const val MIN_PASSWORD_LENGTH = 8
    private const val TAG = "SshServer"
    private const val ITERATIONS = 120_000

    private var server: SshServer? = null

    /** Serves `kodrix ...` commands; set by the app once its runtime manager exists. */
    @Volatile var cli: KodrixCli? = null

    private fun prefs(context: Context) = context.getSharedPreferences("ssh_server", Context.MODE_PRIVATE)
    private fun sshDir(context: Context) = File(context.filesDir, "ssh").apply { mkdirs() }
    private fun authorizedKeysFile(context: Context) = File(sshDir(context), "authorized_keys")

    val isRunning: Boolean @Synchronized get() = server?.isStarted == true

    fun isEnabled(context: Context) = prefs(context).getBoolean("enabled", false)
    fun setEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean("enabled", enabled).apply()

    fun isLanAccess(context: Context) = prefs(context).getBoolean("lan", false)
    fun setLanAccess(context: Context, lan: Boolean) = prefs(context).edit().putBoolean("lan", lan).apply()

    fun readAuthorizedKeys(context: Context): String =
        authorizedKeysFile(context).takeIf { it.exists() }?.readText().orEmpty()

    fun saveAuthorizedKeys(context: Context, keys: String) {
        authorizedKeysFile(context).writeText(keys.trim() + "\n")
    }

    fun hasPassword(context: Context) = prefs(context).contains("password_hash")

    /** Stores a salted hash of [password]; an empty string removes password login. */
    fun setPassword(context: Context, password: String) {
        if (password.isEmpty()) {
            prefs(context).edit().remove("password_hash").remove("password_salt").apply()
            return
        }
        require(password.length >= MIN_PASSWORD_LENGTH) { "Password needs at least $MIN_PASSWORD_LENGTH characters" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs(context).edit()
            .putString("password_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("password_hash", Base64.encodeToString(hash(password, salt), Base64.NO_WRAP))
            .apply()
    }

    private fun hash(password: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256))
            .encoded

    private fun checkPassword(context: Context, password: String): Boolean {
        val salt = prefs(context).getString("password_salt", null) ?: return false
        val expected = prefs(context).getString("password_hash", null) ?: return false
        return MessageDigest.isEqual(
            hash(password, Base64.decode(salt, Base64.NO_WRAP)),
            Base64.decode(expected, Base64.NO_WRAP)
        )
    }

    private fun hasCredentials(context: Context) =
        hasPassword(context) || readAuthorizedKeys(context).lineSequence()
            .any { it.isNotBlank() && !it.trimStart().startsWith("#") }

    /** Returns null on success, otherwise a message explaining why the server is not running. */
    @Synchronized
    fun start(context: Context): String? {
        val app = context.applicationContext
        stop()
        if (!hasCredentials(app)) return "Add a public key or set a password first."
        return try {
            // Android has no usable user.home and only a stripped-down BouncyCastle.
            System.setProperty("org.apache.sshd.security.provider.BC.enabled", "false")
            val home = sshDir(app).toPath()
            PathUtils.setUserHomeFolderResolver(Supplier { home })

            val sshd = SshServer.setUpDefaultServer()
            sshd.host = if (isLanAccess(app)) "0.0.0.0" else "127.0.0.1"
            sshd.port = PORT
            sshd.keyPairProvider = SimpleGeneratorHostKeyProvider(File(sshDir(app), "host_key").toPath())
                .apply { algorithm = "EC"; keySize = 256 }
            sshd.publickeyAuthenticator = PublickeyAuthenticator { _, key, _ ->
                runCatching {
                    AuthorizedKeyEntry.readAuthorizedKeys(authorizedKeysFile(app).toPath()).any { entry ->
                        val allowed = entry.resolvePublicKey(null, emptyMap(), PublicKeyEntryResolver.IGNORING)
                        allowed != null && KeyUtils.compareKeys(allowed, key)
                    }
                }.getOrDefault(false)
            }
            sshd.passwordAuthenticator =
                if (hasPassword(app)) PasswordAuthenticator { _, password, _ -> checkPassword(app, password) }
                else null
            sshd.commandFactory = CommandFactory { _, command -> SshShellCommand(app, command) }
            sshd.shellFactory = ShellFactory { _ -> SshShellCommand(app, null) }
            sshd.start()
            server = sshd
            null
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to start", e)
            "Could not start: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.stop(true) }.onFailure { Log.w(TAG, "Stop failed", it) }
        server = null
    }

    fun connectHint(context: Context): String {
        if (!isLanAccess(context)) {
            return "adb forward tcp:$PORT tcp:$PORT\nssh -p $PORT kodrix@127.0.0.1"
        }
        val ip = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan") }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address }?.hostAddress
        }.getOrNull() ?: "<phone-ip>"
        return "ssh -p $PORT kodrix@$ip"
    }
}

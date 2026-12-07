// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** The neutral `latest.json` shape consumed by the updater. */
data class UpdateManifest(
    val versionCode: Long,
    val versionName: String?,
    val url: String,
    val sha256: String,
    val sizeBytes: Long?,
    val signerSha256: String?,
)

/** Pure `latest.json` parsing and update verification. */
object UpdateManifestParser {
    const val MAX_MANIFEST_BYTES = 128 * 1024

    fun parse(text: String): UpdateManifest {
        if (text.length > MAX_MANIFEST_BYTES) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update manifest is too large")
        }
        val root = try {
            BridgeJson.asObject(BridgeJson.parse(text))
        } catch (_: IllegalArgumentException) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update manifest is not valid JSON")
        } ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update manifest must be an object")

        // `sure-apk merge-manifest` writes the shared release shape:
        // { version, released, assets: { "android-apk": { ... } } }.
        // Accept that canonical shape first, then fall back to the flat
        // fixture shape used by older tests.
        val androidAsset = BridgeJson.asObject(root["assets"])
            ?.let { BridgeJson.asObject(it["android-apk"]) }
        val source = androidAsset ?: root

        val versionCode = BridgeJson.long(source["versionCode"])
            ?.takeIf { it >= 1 }
            ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "versionCode is required")
        val urlText = BridgeJson.string(source["url"]) ?: BridgeJson.string(source["apkUrl"])
            ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "url is required")
        val url = try {
            HttpPolicy.requireHttpsUrl(urlText)
        } catch (error: BridgeException) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "url must be an https URL", error)
        }
        val shaText = BridgeJson.string(source["sha256"]) ?: BridgeJson.string(source["apkSha256"])
            ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "sha256 is required")
        if (!Hex.isSha256(shaText)) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "sha256 must be 64 hex characters")
        }
        val size = BridgeJson.long(source["sizeBytes"]) ?: BridgeJson.long(source["size"])
        if (size != null && size <= 0) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "sizeBytes must be positive")
        }
        val signer = BridgeJson.string(source["signerSha256"])
        if (signer != null && !Hex.isSha256(signer)) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "signerSha256 must be 64 hex characters")
        }
        return UpdateManifest(
            versionCode = versionCode,
            versionName = BridgeJson.string(source["versionName"]) ?: BridgeJson.string(root["version"]),
            url = url.toString(),
            sha256 = Hex.normalize(shaText),
            sizeBytes = size,
            signerSha256 = signer?.let(Hex::normalize),
        )
    }
}

/** Pure update gate: monotonic version, byte size, digest, and signer set. */
object UpdatePolicy {
    fun requireMonotonic(currentVersionCode: Long, candidateVersionCode: Long) {
        if (candidateVersionCode <= currentVersionCode) {
            throw BridgeException(BridgeErrors.UPDATE_VERSION, "update versionCode is not newer")
        }
    }

    fun requireSize(actualBytes: Long, maxBytes: Long, expectedBytes: Long?) {
        if (actualBytes > maxBytes) {
            throw BridgeException(BridgeErrors.UPDATE_HASH, "download exceeds the byte cap")
        }
        if (expectedBytes != null && actualBytes != expectedBytes) {
            throw BridgeException(BridgeErrors.UPDATE_HASH, "download size does not match the manifest")
        }
    }

    fun requireDigest(actual: String, expected: String) {
        if (!Sha256.equalsHex(actual, expected)) {
            throw BridgeException(BridgeErrors.UPDATE_HASH, "download digest does not match the manifest")
        }
    }

    fun requireSigner(
        installed: Set<String>,
        candidate: Set<String>,
        pinned: String? = null,
    ) {
        val expected = pinned?.let { setOf(Hex.normalize(it)) } ?: installed
        if (expected.isEmpty() || candidate != expected) {
            throw BridgeException(BridgeErrors.UPDATE_SIGNER, "update signer does not match the installed app")
        }
    }

    fun requireSamePackage(expectedPackage: String, candidatePackage: String?) {
        if (candidatePackage != expectedPackage) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update package does not match")
        }
    }
}

/** Immutable bounds for manifest and APK downloads. */
data class ApkUpdaterConfig(
    val manifestMaxBytes: Int = UpdateManifestParser.MAX_MANIFEST_BYTES,
    val apkMaxBytes: Long = 64L * 1024 * 1024,
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 60_000,
    val maxRedirects: Int = 5,
) {
    init {
        require(manifestMaxBytes in 1..(1024 * 1024)) { "manifestMaxBytes is out of range" }
        require(apkMaxBytes in 1..(512L * 1024 * 1024)) { "apkMaxBytes is out of range" }
        require(connectTimeoutMs in 1..120_000) { "connectTimeoutMs is out of range" }
        require(readTimeoutMs in 1..300_000) { "readTimeoutMs is out of range" }
        require(maxRedirects in 0..20) { "maxRedirects is out of range" }
    }
}

/**
 * Generic, user-confirmed APK updater.
 *
 * - `latest.json` must be HTTPS and carry a monotonic `versionCode` and SHA-256.
 * - The downloaded APK is verified against the digest, size, package name, and
 *   the installed app's signing certificate set before `PackageInstaller` is
 *   even considered.
 * - Installation always runs through the system `PackageInstaller` consent UI.
 *   There is no silent install, no root path, and no `REQUEST_INSTALL_PACKAGES`
 *   bypass. If the user has not granted "install unknown apps", the call fails
 *   with `E_ANDROID_INSTALL_PERMISSION`.
 */
class ApkUpdater(
    private val context: Context,
    private val config: ApkUpdaterConfig = ApkUpdaterConfig(),
) {
    private val appContext = context.applicationContext
    private val packageName: String = appContext.packageName
    private val updateDirectory: File
        get() = File(appContext.cacheDir, "updates").apply { mkdirs() }

    @Volatile
    private var preparedFile: File? = null

    @Volatile
    private var preparedManifest: UpdateManifest? = null

    @Volatile
    private var preparedDigest: String? = null

    fun currentVersionCode(): Long {
        val info = appContext.packageManager.getPackageInfo(packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    }

    fun check(manifestUrl: String): Map<String, Any?> {
        val manifest = fetchManifest(manifestUrl)
        val current = currentVersionCode()
        val available = manifest.versionCode > current
        return BridgeJson.obj(
            "updateAvailable" to available,
            "currentVersionCode" to current,
            "versionCode" to manifest.versionCode,
            "versionName" to manifest.versionName,
            "sha256" to manifest.sha256,
            "sizeBytes" to manifest.sizeBytes,
        ).also {
            preparedManifest = manifest.takeIf { available }
            if (!available) {
                preparedFile = null
                preparedDigest = null
            }
        }
    }

    /** Downloads and verifies the APK. No installer dialog is shown here. */
    fun download(manifestUrl: String? = null): Map<String, Any?> {
        val manifest = if (manifestUrl != null) fetchManifest(manifestUrl) else preparedManifest
            ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "check the update manifest first")
        val current = currentVersionCode()
        UpdatePolicy.requireMonotonic(current, manifest.versionCode)
        preparedFile = null
        preparedDigest = null
        val target = File(updateDirectory, "update-${manifest.versionCode}.apk")
        if (target.exists()) target.delete()
        val temporary = File(updateDirectory, "update-${manifest.versionCode}.part")
        if (temporary.exists()) temporary.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            val connection = openHttps(manifest.url)
            try {
                val input = connection.inputStream
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > config.apkMaxBytes) {
                            throw BridgeException(BridgeErrors.UPDATE_HASH, "download exceeds the byte cap")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            } finally {
                connection.disconnect()
            }
        } catch (error: BridgeException) {
            temporary.delete()
            throw error
        } catch (error: IOException) {
            temporary.delete()
            throw BridgeException(BridgeErrors.UPDATE_HASH, "update download failed", error)
        }
        val actual = Hex.encode(digest.digest())
        try {
            UpdatePolicy.requireSize(total, config.apkMaxBytes, manifest.sizeBytes)
            UpdatePolicy.requireDigest(actual, manifest.sha256)
            if (!temporary.renameTo(target)) {
                throw BridgeException(BridgeErrors.UPDATE_HASH, "download could not be committed")
            }
            preparedFile = target
            preparedManifest = manifest
            preparedDigest = manifest.sha256
            return BridgeJson.obj(
                "ready" to true,
                "versionCode" to manifest.versionCode,
                "versionName" to manifest.versionName,
                "sizeBytes" to total,
                "sha256" to actual,
            )
        } catch (error: BridgeException) {
            temporary.delete()
            target.delete()
            throw error
        }
    }

    /**
     * Launches the system installer for the already downloaded and verified
     * APK. The caller must have a user gesture behind this call; the system
     * consent screen is still the final authority.
     */
    fun install(): Map<String, Any?> {
        val file = preparedFile ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "no verified update is ready")
        val manifest = preparedManifest ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "no update manifest is ready")
        val expectedDigest = preparedDigest ?: manifest.sha256
        if (!file.isFile) throw BridgeException(BridgeErrors.MANIFEST_INVALID, "verified update file is missing")
        UpdatePolicy.requireMonotonic(currentVersionCode(), manifest.versionCode)
        val (actualDigest, actualBytes) = file.inputStream().use {
            Sha256.ofStream(it, config.apkMaxBytes)
        }
        UpdatePolicy.requireSize(actualBytes, config.apkMaxBytes, manifest.sizeBytes)
        UpdatePolicy.requireDigest(actualDigest, expectedDigest)
        UpdatePolicy.requireDigest(actualDigest, manifest.sha256)
        verifyArchive(file, manifest)
        if (!canRequestPackageInstalls()) {
            throw BridgeException(
                BridgeErrors.INSTALL_PERMISSION,
                "the user must allow installs from this app before an update can be installed",
            )
        }
        val uri = fileProviderUri(file)
        val installer = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(packageName)
            setSize(file.length())
        }
        var sessionId = -1
        try {
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("sure-update", 0, file.length()).use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                val callback = Intent(appContext, UpdateInstallReceiver::class.java).apply {
                    putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
                    // The verified file is also exposed through the declared
                    // FileProvider for a consumer-owned status/details surface.
                    putExtra(EXTRA_APK_URI, uri.toString())
                }
                // PackageInstaller writes EXTRA_STATUS and EXTRA_INTENT into
                // this PendingIntent. Android 12+ requires it to be mutable;
                // the Intent is explicit (our receiver), so there is no
                // intent-redirection surface.
                val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    android.app.PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }
                val pending = android.app.PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    callback,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
                )
                session.commit(pending.intentSender)
            }
        } catch (error: SecurityException) {
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            throw BridgeException(BridgeErrors.INSTALL_PERMISSION, "installer permission was denied", error)
        } catch (_: IOException) {
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            throw BridgeException(BridgeErrors.INSTALL_PERMISSION, "installer session failed")
        }
        // The system dialog owns the final consent. PackageInstaller reads the
        // session copy; the FileProvider URI is exposed only as an extra.
        return BridgeJson.obj("installerLaunched" to true, "sessionId" to sessionId)
    }

    private fun verifyArchive(file: File, manifest: UpdateManifest) {
        val info = appContext.packageManager.getPackageArchiveInfo(
            file.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES,
        ) ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "downloaded file is not an APK")
        UpdatePolicy.requireSamePackage(packageName, info.packageName)
        val candidateVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        UpdatePolicy.requireMonotonic(currentVersionCode(), candidateVersion)
        val candidateSigners = signerFingerprints(info.signingInfo)
        val installedSigners = signerFingerprints(
            appContext.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo,
        )
        UpdatePolicy.requireSigner(installedSigners, candidateSigners, manifest.signerSha256)
    }

    private fun signerFingerprints(info: android.content.pm.SigningInfo?): Set<String> {
        if (info == null) return emptySet()
        // `apkContentsSigners` is the current signer set the platform uses for
        // update compatibility; it is also rotation-aware on supported devices.
        val signatures = info.apkContentsSigners
        return signatures.orEmpty().map { signature ->
            Hex.encode(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()))
        }.toSet()
    }

    private fun canRequestPackageInstalls(): Boolean = try {
        appContext.packageManager.canRequestPackageInstalls()
    } catch (_: RuntimeException) {
        false
    }

    private fun fileProviderUri(file: File): Uri = try {
        FileProvider.getUriForFile(appContext, "$packageName.sure.updates", file)
    } catch (error: IllegalArgumentException) {
        throw BridgeException(BridgeErrors.MANIFEST_INVALID, "FileProvider is not configured for updates", error)
    }

    private fun fetchManifest(manifestUrl: String): UpdateManifest {
        val url = HttpPolicy.requireHttpsUrl(manifestUrl)
        val text = try {
            val connection = openHttps(url.toString())
            try {
                val input = connection.inputStream
                val (bytes, truncated) = HttpPolicy.readBounded(input, config.manifestMaxBytes)
                if (truncated) {
                    throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update manifest is too large")
                }
                String(bytes, Charsets.UTF_8)
            } finally {
                connection.disconnect()
            }
        } catch (error: BridgeException) {
            throw error
        } catch (_: IOException) {
            throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update manifest could not be fetched")
        }
        return UpdateManifestParser.parse(text)
    }

    private fun openHttps(initial: String): HttpsURLConnection {
        var url = HttpPolicy.requireHttpsUrl(initial)
        var redirects = 0
        while (true) {
            val connection = (url.openConnection() as? HttpsURLConnection)
                ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "https connection is unavailable")
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = config.connectTimeoutMs
            connection.readTimeout = config.readTimeoutMs
            connection.setRequestProperty("Accept", "application/json, application/vnd.android.package-archive")
            connection.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
            val status = try {
                connection.responseCode
            } catch (error: IOException) {
                connection.disconnect()
                throw error
            }
            if (status !in 300..399) {
                if (status !in 200..299) {
                    connection.disconnect()
                    throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update server returned $status")
                }
                return connection
            }
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (location == null || redirects >= config.maxRedirects) {
                throw BridgeException(BridgeErrors.MANIFEST_INVALID, "update redirect is not acceptable")
            }
            redirects += 1
            url = HttpPolicy.resolveRedirect(url, location)
        }
    }

    companion object {
        const val EXTRA_APK_URI = "com.shingwong.sure.android.extra.APK_URI"

        @Volatile
        private var installListener: ((Int) -> Unit)? = null

        /** Observe the system installer's final status for this process. */
        fun setInstallResultListener(listener: ((Int) -> Unit)?) {
            installListener = listener
        }

        internal fun dispatchInstallStatus(status: Int) {
            installListener?.invoke(status)
        }
    }
}

/** Receives the installer callback; never installs on its own. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null) {
            ApkUpdater.dispatchInstallStatus(PackageInstaller.STATUS_FAILURE)
            return
        }
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // The system consent sheet is described by EXTRA_INTENT. Launching it
            // is the only way the user-confirmed update can proceed.
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            val host = context
            val launched = confirm != null && host != null && runCatching {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                host.startActivity(confirm)
            }.isSuccess
            ApkUpdater.dispatchInstallStatus(
                if (launched) status else PackageInstaller.STATUS_FAILURE,
            )
            return
        }
        ApkUpdater.dispatchInstallStatus(status)
    }
}

/** Bridge adapter for `updater` (`check`, `download`, `install`). */
class UpdaterHandler(context: Context) : AsyncPortHandler("updater") {
    private val updater = ApkUpdater(context)

    override fun handle(op: String, params: Map<String, Any?>): Any? {
        return when (op) {
            "check" -> updater.check(
                BridgeJson.string(params["url"])
                    ?: throw BridgeException(BridgeErrors.MANIFEST_INVALID, "url is required"),
            )
            "download" -> updater.download(BridgeJson.string(params["url"]))
            "install" -> updater.install()
            else -> throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported updater operation")
        }
    }
}

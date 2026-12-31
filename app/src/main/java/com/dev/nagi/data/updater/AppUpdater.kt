package com.dev.nagi.data.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.dev.nagi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

enum class UpdateChannel(val label: String) {
    STABLE("Stable"),
    CI("CI"),
}

data class ParsedVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val ciBuild: Int? = null,
) : Comparable<ParsedVersion> {
    override fun compareTo(other: ParsedVersion): Int {
        val cMaj = major.compareTo(other.major)
        if (cMaj != 0) return cMaj
        val cMin = minor.compareTo(other.minor)
        if (cMin != 0) return cMin
        val cPat = patch.compareTo(other.patch)
        if (cPat != 0) return cPat
        return when {
            ciBuild == null && other.ciBuild == null -> 0
            ciBuild == null -> 1
            other.ciBuild == null -> -1
            else -> ciBuild.compareTo(other.ciBuild)
        }
    }
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class GitHubReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val isPrerelease: Boolean,
    val isDraft: Boolean,
    val assets: List<ReleaseAsset>,
)

data class AvailableUpdate(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val isPrerelease: Boolean,
    val apkAsset: ReleaseAsset,
    val shaAsset: ReleaseAsset,
)

object AppUpdater {
    const val REPO_OWNER = "tekocheng"
    const val REPO_NAME = "nagi"
    const val RELEASES_API_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases?per_page=15"
    const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val MAX_REDIRECTS = 5
    private const val MAX_API_BYTES = 1_048_576
    private const val MAX_SHA_BYTES = 4_096
    private const val MAX_APK_BYTES = 50L * 1024L * 1024L
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val UPDATES_SUBDIR = "updates"
    private const val APK_FILE_NAME = "nagi-update.apk"

    private val VERSION_RE = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:-ci\.(\d+)(?:\.[0-9A-Za-z-]+)?)?$""")
    private val SHA256_RE = Regex("""^([0-9a-fA-F]{64})(?:\s|$)""")
    private val ALLOWED_API_HOSTS = setOf("api.github.com")
    private val ALLOWED_DOWNLOAD_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    fun parseVersion(raw: String): ParsedVersion? {
        val m = VERSION_RE.matchEntire(raw.trim()) ?: return null
        val maj = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        val pat = m.groupValues[3].toIntOrNull() ?: return null
        val ci = m.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull()
        return ParsedVersion(maj, min, pat, ci)
    }

    fun isAllowedUrl(url: String, isApi: Boolean, initialHop: Boolean = false): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase() ?: return false
        val rawPath = uri.rawPath.orEmpty()
        val lowerRaw = rawPath.lowercase()
        if ("%2e" in lowerRaw || "%2f" in lowerRaw || "%5c" in lowerRaw || '\\' in rawPath) return false
        if (rawPath.split('/').any { it == ".." }) return false
        val normPath = uri.normalize().rawPath.orEmpty()
        return if (isApi) {
            host in ALLOWED_API_HOSTS && normPath.startsWith("/repos/$REPO_OWNER/$REPO_NAME/")
        } else if (initialHop) {
            host == "github.com" && normPath.startsWith("/$REPO_OWNER/$REPO_NAME/releases/download/")
        } else {
            host in ALLOWED_DOWNLOAD_HOSTS
        }
    }

    fun parseSha256Hex(raw: String): String? {
        val firstLine = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        return SHA256_RE.find(firstLine)?.groupValues?.getOrNull(1)?.lowercase()
    }

    fun selectBestUpdate(
        releases: List<GitHubReleaseInfo>,
        channel: UpdateChannel,
        currentVersionName: String,
    ): AvailableUpdate? {
        val current = parseVersion(currentVersionName) ?: return null
        var best: Pair<ParsedVersion, AvailableUpdate>? = null
        for (rel in releases) {
            if (rel.isDraft) continue
            val parsed = parseVersion(rel.tagName) ?: continue
            val matchesChannel = when (channel) {
                UpdateChannel.STABLE -> !rel.isPrerelease && parsed.ciBuild == null
                UpdateChannel.CI -> true
            }
            if (!matchesChannel) continue
            if (parsed <= current) continue
            val apk = rel.assets.firstOrNull {
                it.name.endsWith(".apk", ignoreCase = true) &&
                    isAllowedUrl(it.downloadUrl, isApi = false, initialHop = true)
            } ?: continue
            val sha = rel.assets.firstOrNull {
                it.name.equals("${apk.name}.sha256", ignoreCase = true) &&
                    isAllowedUrl(it.downloadUrl, isApi = false, initialHop = true)
            } ?: continue
            val candidate = AvailableUpdate(
                tagName = rel.tagName,
                versionName = rel.tagName.removePrefix("v"),
                title = rel.title.ifBlank { rel.tagName },
                notes = rel.notes.trim(),
                isPrerelease = rel.isPrerelease || parsed.ciBuild != null,
                apkAsset = apk,
                shaAsset = sha,
            )
            if (best == null || parsed > best.first) {
                best = parsed to candidate
            }
        }
        return best?.second
    }

    private fun openValidatedConnection(
        startUrl: String,
        isApi: Boolean,
        activeConnRef: AtomicReference<HttpURLConnection?>? = null,
        isCancelled: () -> Boolean = { false },
    ): HttpURLConnection? {
        var curUrl = startUrl
        var initial = true
        repeat(MAX_REDIRECTS + 1) {
            if (isCancelled()) throw CancellationException("Download cancelled.")
            if (!isAllowedUrl(curUrl, isApi = isApi, initialHop = initial)) {
                throw SecurityException("Blocked disallowed update URL: $curUrl")
            }
            val conn = (URI(curUrl).toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Nagi/${BuildConfig.VERSION_NAME}")
                if (isApi) setRequestProperty("Accept", "application/vnd.github+json")
            }
            activeConnRef?.set(conn)
            if (isCancelled()) {
                activeConnRef?.compareAndSet(conn, null)
                conn.disconnect()
                throw CancellationException("Download cancelled.")
            }
            val code = conn.responseCode
            if (code == 404 && isApi) {
                activeConnRef?.compareAndSet(conn, null)
                conn.disconnect()
                return null
            }
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location").orEmpty()
                activeConnRef?.compareAndSet(conn, null)
                conn.disconnect()
                if (loc.isBlank()) throw IllegalStateException("Redirect missing Location header.")
                curUrl = URI(curUrl).resolve(loc).toString()
                initial = false
            } else {
                if (code !in 200..299) {
                    activeConnRef?.compareAndSet(conn, null)
                    conn.disconnect()
                    throw IllegalStateException("GitHub returned HTTP $code.")
                }
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while contacting GitHub.")
    }

    private fun readBoundedText(
        conn: HttpURLConnection,
        maxBytes: Int,
        activeConnRef: AtomicReference<HttpURLConnection?>? = null,
        isCancelled: () -> Boolean = { false },
    ): String = try {
        conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                if (isCancelled()) throw CancellationException("Download cancelled.")
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw IllegalStateException("Response exceeded allowed size.")
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    } finally {
        activeConnRef?.compareAndSet(conn, null)
        conn.disconnect()
    }

    private fun parseReleaseObject(obj: JSONObject): GitHubReleaseInfo {
        val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
        val assets = ArrayList<ReleaseAsset>(assetsArr.length())
        for (j in 0 until assetsArr.length()) {
            val a = assetsArr.optJSONObject(j) ?: continue
            val name = a.optString("name")
            val dl = a.optString("browser_download_url")
            if (name.isNotBlank() && dl.isNotBlank()) {
                assets += ReleaseAsset(name = name, downloadUrl = dl, sizeBytes = a.optLong("size", 0L))
            }
        }
        return GitHubReleaseInfo(
            tagName = obj.optString("tag_name"),
            title = obj.optString("name"),
            notes = obj.optString("body"),
            isPrerelease = obj.optBoolean("prerelease", false),
            isDraft = obj.optBoolean("draft", false),
            assets = assets,
        )
    }

    internal fun parseReleasesJson(rawJson: String, singleObject: Boolean = false): List<GitHubReleaseInfo> {
        if (singleObject) return listOf(parseReleaseObject(JSONObject(rawJson)))
        val arr = JSONArray(rawJson)
        val out = ArrayList<GitHubReleaseInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out += parseReleaseObject(obj)
        }
        return out
    }

    fun disconnectActive(connRef: AtomicReference<HttpURLConnection?>) {
        val conn = connRef.getAndSet(null) ?: return
        Thread { runCatching { conn.disconnect() } }.apply {
            isDaemon = true
            start()
        }
    }

    suspend fun checkForUpdate(channel: UpdateChannel): Result<AvailableUpdate?> = withContext(Dispatchers.IO) {
        try {
            val isStable = channel == UpdateChannel.STABLE
            val url = if (isStable) LATEST_RELEASE_API_URL else RELEASES_API_URL
            val conn = openValidatedConnection(url, isApi = true) ?: return@withContext Result.success(null)
            val body = readBoundedText(conn, MAX_API_BYTES)
            val releases = parseReleasesJson(body, singleObject = isStable)
            Result.success(selectBestUpdate(releases, channel, BuildConfig.VERSION_NAME))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun downloadAndVerifyUpdate(
        context: Context,
        update: AvailableUpdate,
        activeConnRef: AtomicReference<HttpURLConnection?>,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean,
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.filesDir, UPDATES_SUBDIR).apply { mkdirs() }
        val partFile = File.createTempFile("nagi-update-", ".part", updatesDir)
        val finalFile = File(updatesDir, APK_FILE_NAME)
        try {
            if (isCancelled()) throw CancellationException("Download cancelled.")
            val shaConn = openValidatedConnection(update.shaAsset.downloadUrl, isApi = false, activeConnRef, isCancelled)
                ?: return@withContext Result.failure(IllegalStateException("Release checksum asset not found."))
            val expectedSha = parseSha256Hex(readBoundedText(shaConn, MAX_SHA_BYTES, activeConnRef, isCancelled))
                ?: return@withContext Result.failure(IllegalStateException("Release checksum file is invalid."))

            if (isCancelled()) throw CancellationException("Download cancelled.")
            val apkConn = openValidatedConnection(update.apkAsset.downloadUrl, isApi = false, activeConnRef, isCancelled)
                ?: return@withContext Result.failure(IllegalStateException("Release APK asset not found."))
            val declaredLen = apkConn.contentLengthLong.takeIf { it > 0L } ?: update.apkAsset.sizeBytes.takeIf { it > 0L } ?: -1L
            if (declaredLen > MAX_APK_BYTES) {
                activeConnRef.compareAndSet(apkConn, null)
                apkConn.disconnect()
                return@withContext Result.failure(IllegalStateException("Update APK exceeds 50 MiB safety cap."))
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var totalRead = 0L
            var lastPct = -1
            if (declaredLen <= 0L) onProgress(-1)
            try {
                apkConn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (isCancelled()) throw CancellationException("Download cancelled.")
                            val n = input.read(buf)
                            if (n <= 0) break
                            totalRead += n
                            if (totalRead > MAX_APK_BYTES) {
                                throw IllegalStateException("Update APK exceeds 50 MiB safety cap.")
                            }
                            digest.update(buf, 0, n)
                            output.write(buf, 0, n)
                            if (declaredLen > 0L) {
                                val pct = ((totalRead * 100L) / declaredLen).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        if (isCancelled()) throw CancellationException("Download cancelled.")
                        output.fd.sync()
                    }
                }
            } finally {
                activeConnRef.compareAndSet(apkConn, null)
                apkConn.disconnect()
            }
            if (isCancelled()) throw CancellationException("Download cancelled.")
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                return@withContext Result.failure(IllegalStateException("SHA-256 mismatch; download deleted."))
            }
            if (isCancelled()) throw CancellationException("Download cancelled.")
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
            }
            onProgress(100)
            Result.success(finalFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            partFile.delete()
        }
    }

    fun canInstallPackages(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun launchInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
        if (!apkFile.isFile) throw IllegalStateException("Downloaded APK is missing. Download it again.")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

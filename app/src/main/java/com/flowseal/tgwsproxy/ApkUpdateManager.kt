package com.flowseal.tgwsproxy

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object ApkUpdateManager {

    private const val UPDATES_DIR = "updates"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val BUFFER_SIZE_BYTES = 64 * 1024
    private const val PROGRESS_THROTTLE_MS = 250L

    fun getUpdatesDir(context: Context): File = File(context.cacheDir, UPDATES_DIR)

    fun pruneStaleUpdates(context: Context, keepFileName: String? = null) {
        pruneStaleUpdatesInDir(getUpdatesDir(context), keepFileName)
    }

    internal fun pruneStaleUpdatesInDir(updatesDir: File, keepFileName: String? = null) {
        if (!updatesDir.isDirectory) return
        val keepSafe = keepFileName?.takeIf { it.isNotBlank() }?.let { sanitizeFileName(it) }
        val files = updatesDir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val lower = name.lowercase()
            if ((lower.endsWith(".apk") || lower.endsWith(".tmp")) && name != keepSafe) {
                file.delete()
            }
        }
    }

    internal fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        if (base.isEmpty() || base == "." || base == ".." || base.contains("..")) {
            return "update.apk"
        }
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
            return "update.apk"
        }
        return if (cleaned.lowercase().endsWith(".apk")) cleaned else "$cleaned.apk"
    }

    internal fun isCachedApkValid(targetFile: File, expectedSize: Long): Boolean {
        if (!targetFile.isFile) return false
        val len = targetFile.length()
        if (len <= 0L) return false
        return expectedSize <= 0L || len == expectedSize
    }

    @Throws(IOException::class)
    fun downloadApk(
        context: Context,
        apkUrl: String,
        apkName: String,
        expectedSize: Long,
        onProgress: (percent: Int) -> Unit,
    ): File {
        return downloadApkToDir(getUpdatesDir(context), apkUrl, apkName, expectedSize, onProgress)
    }

    @Throws(IOException::class)
    internal fun downloadApkToDir(
        updatesDir: File,
        apkUrl: String,
        apkName: String,
        expectedSize: Long,
        onProgress: (percent: Int) -> Unit,
    ): File {
        if (!apkUrl.startsWith("https://")) {
            throw IOException("APK download URL must use HTTPS")
        }
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw IOException("Failed to create updates directory")
        }

        val safeName = sanitizeFileName(apkName)
        val targetFile = File(updatesDir, safeName)
        if (targetFile.canonicalFile.parentFile != updatesDir.canonicalFile) {
            throw IOException("Invalid APK file path")
        }

        if (isCachedApkValid(targetFile, expectedSize)) {
            onProgress(100)
            return targetFile
        }

        pruneStaleUpdatesInDir(updatesDir)

        val tmpFile = File(updatesDir, "$safeName.tmp")
        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsWithRedirects(apkUrl)
            val contentLength = conn.contentLengthLong
            val totalSize = if (expectedSize > 0L) expectedSize else contentLength

            var bytesWritten = 0L
            var lastReportTime = 0L
            var lastPercent = if (totalSize > 0L) 0 else -1
            onProgress(lastPercent)

            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        bytesWritten += read

                        val now = System.currentTimeMillis()
                        val percent = if (totalSize > 0L) {
                            (bytesWritten * 100L / totalSize).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        val percentChanged = percent >= 0 && percent > lastPercent
                        if (percentChanged || now - lastReportTime >= PROGRESS_THROTTLE_MS) {
                            lastReportTime = now
                            if (percent >= 0) {
                                lastPercent = percent
                            }
                            onProgress(percent)
                        }
                    }
                    output.fd.sync()
                }
            }

            if (bytesWritten <= 0L) {
                throw IOException("Downloaded APK is empty")
            }
            if (expectedSize > 0L && bytesWritten != expectedSize) {
                throw IOException("APK size mismatch: expected $expectedSize, got $bytesWritten")
            }
            if (contentLength > 0L && bytesWritten != contentLength) {
                throw IOException("Incomplete APK download: expected $contentLength, got $bytesWritten")
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tmpFile.renameTo(targetFile)) {
                if (!targetFile.exists() || !targetFile.delete() || !tmpFile.renameTo(targetFile)) {
                    throw IOException("Failed to finalize downloaded APK")
                }
            }
            onProgress(100)
            return targetFile
        } finally {
            conn?.disconnect()
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }

    @Throws(IOException::class)
    private fun openHttpsWithRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!currentUrl.startsWith("https://")) {
                throw IOException("Insecure redirect URL")
            }
            val conn = (URL(currentUrl).openConnection() as? HttpURLConnection)
                ?: throw IOException("Unsupported URL connection")
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", "tg-ws-proxy-android-updater")
            conn.connect()

            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect without Location header (HTTP $code)")
                }
                if (hop == MAX_REDIRECTS) {
                    throw IOException("Too many redirects")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IOException("HTTP $code")
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

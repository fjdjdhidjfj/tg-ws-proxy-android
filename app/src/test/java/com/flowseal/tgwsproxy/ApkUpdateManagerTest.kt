package com.flowseal.tgwsproxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ApkUpdateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeFileName_stripsTraversalAndNormalizes() {
        assertEquals("app-arm64.apk", ApkUpdateManager.sanitizeFileName("../../app-arm64.apk"))
        assertEquals("app-x86_64.apk", ApkUpdateManager.sanitizeFileName("C:\\temp\\app-x86_64.apk"))
        assertEquals("update.apk", ApkUpdateManager.sanitizeFileName(""))
        assertEquals("update.apk", ApkUpdateManager.sanitizeFileName(".."))
        assertEquals("update.apk", ApkUpdateManager.sanitizeFileName("bad..name.apk"))
        assertEquals("my_app.apk", ApkUpdateManager.sanitizeFileName("my app"))
    }

    @Test
    fun pruneStaleUpdatesInDir_removesOldApkAndTmpExceptKept() {
        val dir = tempFolder.newFolder("updates")
        val oldApk = File(dir, "old.apk").apply { writeText("old") }
        val tmpFile = File(dir, "part.apk.tmp").apply { writeText("tmp") }
        val keepApk = File(dir, "keep.apk").apply { writeText("keep") }
        val otherFile = File(dir, "notes.txt").apply { writeText("note") }

        ApkUpdateManager.pruneStaleUpdatesInDir(dir, keepFileName = "keep.apk")

        assertFalse(oldApk.exists())
        assertFalse(tmpFile.exists())
        assertTrue(keepApk.exists())
        assertTrue(otherFile.exists())

        ApkUpdateManager.pruneStaleUpdatesInDir(dir, keepFileName = null)
        assertFalse(keepApk.exists())
        assertTrue(otherFile.exists())
    }

    @Test
    fun isCachedApkValid_checksExistenceNonZeroAndExpectedSize() {
        val dir = tempFolder.newFolder("updates")
        val missing = File(dir, "missing.apk")
        assertFalse(ApkUpdateManager.isCachedApkValid(missing, 0L))

        val empty = File(dir, "empty.apk").apply { writeBytes(ByteArray(0)) }
        assertFalse(ApkUpdateManager.isCachedApkValid(empty, 0L))
        assertFalse(ApkUpdateManager.isCachedApkValid(empty, 10L))

        val valid = File(dir, "valid.apk").apply { writeBytes(ByteArray(128)) }
        assertTrue(ApkUpdateManager.isCachedApkValid(valid, 0L))
        assertTrue(ApkUpdateManager.isCachedApkValid(valid, 128L))
        assertFalse(ApkUpdateManager.isCachedApkValid(valid, 256L))
    }

    @Test
    fun downloadApkToDir_returnsCachedFileWhenSizeMatches() {
        val dir = tempFolder.newFolder("updates")
        val cached = File(dir, "tg-ws-proxy-arm64-v8a.apk").apply { writeBytes(ByteArray(64)) }
        var reportedPercent = -1

        val result = ApkUpdateManager.downloadApkToDir(
            updatesDir = dir,
            apkUrl = "https://github.com/example/rel/tg-ws-proxy-arm64-v8a.apk",
            apkName = "tg-ws-proxy-arm64-v8a.apk",
            expectedSize = 64L,
            onProgress = { reportedPercent = it },
        )

        assertEquals(cached.canonicalPath, result.canonicalPath)
        assertEquals(100, reportedPercent)
    }

    @Test(expected = IOException::class)
    fun downloadApkToDir_rejectsNonHttpsUrl() {
        val dir = tempFolder.newFolder("updates")
        ApkUpdateManager.downloadApkToDir(
            updatesDir = dir,
            apkUrl = "http://example.com/app.apk",
            apkName = "app.apk",
            expectedSize = 0L,
            onProgress = {},
        )
    }
}

package dev.dubr1k.gigaam.updates

import dev.dubr1k.gigaam.R
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseTest {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val data = "example APK".toByteArray()

    private fun catalog(abis: List<String>, file: String? = null): ByteArray {
        val assets = JSONArray()
        for (abi in abis) {
            assets.put(JSONObject().apply {
                put("product", "android")
                put("system", "android")
                put("variant", "online")
                put("version", "3.8.1")
                put("build", 3080100)
                put("arch", abi)
                put("file", file ?: "GigaAM-3.8.1-$abi.apk")
                put("size", data.size)
                put("sha256", MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) })
            })
        }
        val payload = JSONObject().apply {
            put("schema", 1)
            put("tag", "v3.4.0")
            put("notes", "Новая версия")
            put("issued", 10000)
            put("expires", 20000)
            put("assets", assets)
        }.toString().toByteArray()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(payload)
            sign()
        }
        return JSONObject().apply {
            put("signature", Base64.getEncoder().encodeToString(signature))
            put("payload", Base64.getEncoder().encodeToString(payload))
        }.toString().toByteArray()
    }

    private fun read(raw: ByteArray, installed: Long = 3080000, now: Long = 11000) =
        ReleaseCatalog.select(raw, pair.public, installed, listOf("arm64-v8a", "armeabi-v7a"), now)

    @Test fun picksBestAbiAndComparesAndroidBuildInsteadOfDesktopTag() {
        val raw = catalog(listOf("universal", "x86_64", "armeabi-v7a", "arm64-v8a"))
        val next = requireNotNull(read(raw))
        assertEquals("3.8.1", next.version)
        assertEquals("https://github.com/dubr1k/GigaAMGUI/releases/download/v3.4.0/GigaAM-3.8.1-arm64-v8a.apk", next.url)
        assertNull(read(raw, installed = 3080100))
        assertNull(read(raw, installed = 3090000))
        assertTrue(read(catalog(listOf("x86", "universal")))!!.url.endsWith("-universal.apk"))
    }

    @Test fun rejectsUnsignedExpiredAndIncompatiblePackages() {
        val raw = catalog(listOf("arm64-v8a"))
        val tampered = JSONObject(String(raw)).put("payload", "YWJjZA==").toString().toByteArray()
        assertTrue(runCatching { read(tampered) }.isFailure)
        assertTrue(runCatching { read(raw, now = 21000) }.isFailure)
        assertTrue(runCatching { read(catalog(listOf("x86"))) }.isFailure)
        assertTrue(runCatching { read(catalog(listOf("universal"), "../../bad.apk")) }.isFailure)
        assertTrue(runCatching { ReleaseCatalog.allowed("https://github.com.not-github.org/x") }.isFailure)
        assertTrue(runCatching { ReleaseCatalog.allowed("http://github.com/x") }.isFailure)
    }

    @Test fun badDownloadNeverBecomesInstallable() {
        val next = requireNotNull(read(catalog(listOf("arm64-v8a"))))
        val root = java.nio.file.Files.createTempDirectory("update").toFile()
        try {
            val file = File(root, "update.apk")
            for (bad in listOf(data + 1, data.copyOf(3), ByteArray(data.size))) {
                assertTrue(runCatching { next.save(ByteArrayInputStream(bad), file) {} }.isFailure)
                assertFalse(file.exists())
            }
            next.save(ByteArrayInputStream(data), file) {}
            assertArrayEquals(data, file.readBytes())
            assertTrue(next.matches(file))
            file.writeBytes(ByteArray(data.size))
            assertFalse(next.matches(file))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun installationRequiresMatchingIdSigningKeyAndBuild() {
        val current = PackageIdentity("dev.dubr1k.gigaam", 3080000, setOf("a"))
        val candidate = current.copy(build = 3080100)
        current.verify(candidate, 3080100)
        fun rejected(next: PackageIdentity, expected: Long = 3080100) =
            assertThrows(UpdateFailure::class.java) { current.verify(next, expected) }.reason
        assertEquals(R.string.updates_wrong_signer, rejected(candidate.copy(signers = setOf("b"))))
        assertEquals(R.string.updates_wrong_package, rejected(candidate.copy(id = "dev.other")))
        assertEquals(R.string.updates_wrong_build, rejected(candidate, 3080200))
        assertEquals(R.string.updates_wrong_build, rejected(current, 3080000))
        assertEquals(R.string.updates_invalid, rejected(candidate.copy(signers = emptySet())))
    }

    @Test fun cancellationRemovesPartialDownload() {
        val next = requireNotNull(read(catalog(listOf("arm64-v8a"))))
        val root = java.nio.file.Files.createTempDirectory("cancel").toFile()
        try {
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                next.save(ByteArrayInputStream(data), File(root, "update.apk")) {
                    throw kotlinx.coroutines.CancellationException()
                }
            }
            assertTrue(root.listFiles()!!.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}

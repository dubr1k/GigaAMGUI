package dev.dubr1k.gigaam.updates

import dev.dubr1k.gigaam.R
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

internal class UpdateFailure(val reason: Int) : Exception()

internal data class PackageIdentity(val id: String, val build: Long, val signers: Set<String>) {
    fun verify(candidate: PackageIdentity, expected: Long) {
        if (candidate.id != id) throw UpdateFailure(R.string.updates_wrong_package)
        if (candidate.build != expected || expected <= build) throw UpdateFailure(R.string.updates_wrong_build)
        if (signers.isEmpty() || candidate.signers.isEmpty()) throw UpdateFailure(R.string.updates_invalid)
        if (candidate.signers != signers) throw UpdateFailure(R.string.updates_wrong_signer)
    }
}

internal data class ApkRelease(
    val version: String,
    val build: Long,
    val url: String,
    val size: Long,
    val sha256: String,
    val notes: String,
    val expires: Long,
) {
    fun matches(file: File): Boolean = file.isFile && file.length() == size &&
        file.inputStream().use { transfer(it, null) {} }

    /** Проверяем именно те байты, которые передали в сессию установщика. */
    fun transfer(input: InputStream, output: OutputStream?, progress: (Long) -> Unit): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(128 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(block)
            if (count < 0) break
            total += count
            if (total > size) return false
            digest.update(block, 0, count)
            output?.write(block, 0, count)
            progress(total)
        }
        return total == size && digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    fun save(input: InputStream, target: File, progress: (Long) -> Unit) {
        val temp = File.createTempFile("download-", ".part", target.parentFile)
        try {
            temp.outputStream().use { out ->
                require(transfer(input, out, progress))
                out.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }
}

internal object ReleaseCatalog {
    private const val BASE = "https://github.com/dubr1k/GigaAMGUI/releases"
    const val LATEST = "$BASE/latest/download/gigaam-updates.json"
    const val MAX_SIZE = 512 * 1024

    fun allowed(url: String): URI {
        val uri = URI(url)
        require(uri.scheme == "https" && uri.rawAuthority in setOf(
            "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com",
            "github-releases.githubusercontent.com",
        ))
        return uri
    }

    fun key(pem: String): PublicKey {
        val data = pem.lineSequence().filterNot { it.startsWith("-----") }.joinToString("")
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(data)))
    }

    /** Проверяем исходные байты, до разбора и до выбора платформы. */
    fun select(raw: ByteArray, key: PublicKey, installed: Long, abis: List<String>, now: Long): ApkRelease? {
        require(raw.size <= MAX_SIZE)
        val envelope = JSONObject(String(raw, Charsets.UTF_8))
        val payload = Base64.getDecoder().decode(envelope.getString("payload"))
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(key)
        verifier.update(payload)
        require(verifier.verify(Base64.getDecoder().decode(envelope.getString("signature"))))
        val doc = JSONObject(String(payload, Charsets.UTF_8))
        val issued = doc.getLong("issued")
        val expires = doc.getLong("expires")
        require(doc.getInt("schema") == 1 && issued > 0 && issued <= now + 3600 && now < expires)
        require(expires - issued in 1..366L * 86400)
        val tag = doc.getString("tag")
        require(tag.matches(Regex("""v[0-9]+\.[0-9]+\.[0-9]+(-[0-9])?""")))
        val packages = doc.getJSONArray("assets")
        val available = mutableMapOf<String, JSONObject>()
        for (i in 0 until packages.length()) {
            val item = packages.getJSONObject(i)
            if (item.getString("product") != "android") continue
            require(item.getString("system") == "android" && item.getString("variant") == "online")
            require(available.put(item.getString("arch"), item) == null)
        }
        val abi = (abis + "universal").firstOrNull { it in available }
            ?: throw UpdateFailure(R.string.updates_incompatible)
        val apk = available.getValue(abi)
        val name = apk.getString("file")
        val version = apk.getString("version")
        val build = apk.getLong("build")
        val sha = apk.getString("sha256")
        val size = apk.getLong("size")
        require(version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+""")))
        require(name == "GigaAM-$version-$abi.apk" && sha.matches(Regex("[0-9a-f]{64}")))
        require(size in 1..Int.MAX_VALUE.toLong() && build > 0)
        if (build <= installed) return null
        return ApkRelease(version, build, "$BASE/download/$tag/$name", size, sha, doc.getString("notes"), expires)
    }
}

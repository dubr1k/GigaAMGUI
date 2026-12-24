package dev.dubr1k.gigaam.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import dev.dubr1k.gigaam.BuildConfig
import dev.dubr1k.gigaam.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

private fun PackageInfo.identity() = PackageIdentity(
    packageName, longVersionCode,
    signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet(),
)

internal class ApkClient(private val context: Context) {
    private val cache = File(context.cacheDir, "updates")

    private fun <T> read(url: String, process: (InputStream) -> T): T {
        var address = url
        repeat(6) {
            val current = ReleaseCatalog.allowed(address)
            val conn = current.toURL().openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 12_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "GigaAM-Updates/1")
                conn.setRequestProperty("Accept-Encoding", "identity")
                when (conn.responseCode) {
                    301, 302, 303, 307, 308 -> address = current.resolve(conn.getHeaderField("Location")).toString()
                    200 -> return conn.inputStream.use(process)
                    404 -> throw FileNotFoundException()
                    else -> throw IOException()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException()
    }

    fun latest(): ApkRelease? {
        val raw = read(ReleaseCatalog.LATEST) { input ->
            val out = ByteArrayOutputStream()
            val block = ByteArray(8192)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                require(out.size() + n <= ReleaseCatalog.MAX_SIZE)
                out.write(block, 0, n)
            }
            out.toByteArray()
        }
        val pem = context.assets.open("release.pem").bufferedReader().use { it.readText() }
        return ReleaseCatalog.select(raw, ReleaseCatalog.key(pem), BuildConfig.VERSION_CODE.toLong(),
            Build.SUPPORTED_ABIS.toList(), System.currentTimeMillis() / 1000)
    }

    fun target(release: ApkRelease) = File(cache, "${release.build}-${release.sha256}.apk")

    fun cleanInstalled(build: Long) {
        val name = Regex("""([0-9]+)-[0-9a-f]{64}\.apk""")
        for (file in cache.listFiles().orEmpty()) {
            val version = name.matchEntire(file.name)?.groupValues?.get(1)?.toLongOrNull()
            val partial = file.name.startsWith("download-") && file.extension == "part"
            if (partial || (version != null && version <= build)) file.delete()
        }
    }

    @Suppress("DEPRECATION")
    fun download(release: ApkRelease, progress: (Long) -> Unit) {
        require(System.currentTimeMillis() / 1000 < release.expires)
        cache.mkdirs()
        val apk = target(release)
        if (!release.matches(apk)) {
            apk.delete()
            if (cache.usableSpace < release.size) throw UpdateFailure(R.string.updates_storage)
            read(release.url) { release.save(it, apk, progress) }
        }
        progress(release.size)
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = manager.getPackageInfo(context.packageName, flags)
        val candidate = requireNotNull(manager.getPackageArchiveInfo(apk.absolutePath, flags))
        installed.identity().verify(candidate.identity(), release.build)
        if (candidate.versionName != release.version) throw UpdateFailure(R.string.updates_wrong_build)
        if (requireNotNull(candidate.applicationInfo).minSdkVersion > Build.VERSION.SDK_INT) {
            throw UpdateFailure(R.string.updates_incompatible)
        }
        cleanInstalled(release.build - 1)
    }
}

package dev.dubr1k.gigaam.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import dev.dubr1k.gigaam.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

internal fun installIntent(context: Context, file: File): Intent {
    require(file.parentFile == File(context.cacheDir, "updates") && file.extension == "apk")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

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

    private fun target(release: ApkRelease) = File(cache, "${release.build}-${release.sha256}.apk")

    fun cleanInstalled(build: Long) {
        val name = Regex("""([0-9]+)-[0-9a-f]{64}\.apk""")
        for (file in cache.listFiles().orEmpty()) {
            val version = name.matchEntire(file.name)?.groupValues?.get(1)?.toLongOrNull()
            val partial = file.name.startsWith("download-") && file.extension == "part"
            if (partial || (version != null && version <= build)) file.delete()
        }
    }

    fun download(release: ApkRelease, progress: (Long) -> Unit) {
        cache.mkdirs()
        val file = target(release)
        if (!release.matches(file)) {
            if (cache.usableSpace < release.size) throw IOException()
            read(release.url) { release.save(it, file, progress) }
        }
        verify(release)
        cleanInstalled(release.build - 1)
    }

    @Suppress("DEPRECATION")
    fun verify(release: ApkRelease): File {
        val apk = target(release)
        require(release.matches(apk))
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = manager.getPackageInfo(context.packageName, flags)
        val candidate = requireNotNull(manager.getPackageArchiveInfo(apk.absolutePath, flags))
        require(installed.identity().accepts(candidate.identity(), release.build))
        require(candidate.versionName == release.version)
        return apk
    }
}

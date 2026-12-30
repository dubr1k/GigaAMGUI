package dev.dubr1k.gigaam.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.dubr1k.gigaam.R
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

internal data class Prompt(val id: String, val title: String, val body: String, val merge: Boolean)
internal data class Version(val id: String, val time: Long, val draft: Draft, val complete: Boolean, val count: Int)

private fun digest(value: String) = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

private object Vault {
    private const val ALIAS = "gigaam.ai.v1"

    @Synchronized private fun key(): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    fun seal(url: String, secret: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(url.toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(secret.toByteArray()))
    }

    fun open(url: String, sealed: String): String {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(url.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }
}

private fun File.atomicWrite(text: String) {
    val file = AtomicFile(this)
    val stream = file.startWrite()
    try {
        stream.write(text.toByteArray())
        file.finishWrite(stream)
    } catch (e: Exception) {
        file.failWrite(stream)
        throw e
    }
}

internal class AiStore(private val context: Context, noteId: String? = null) {
    private val prefs = context.getSharedPreferences("ai-v1", Context.MODE_PRIVATE)
    private val dir = File(context.noBackupFilesDir, "ai-v1")
    private val history = if (noteId == null) dir else File(dir, "note-${UUID.fromString(noteId)}")
    fun removeNoteHistory() {
        check(history != dir)
        if (history.exists()) check(history.deleteRecursively())
    }

    fun resumeSource(id: String, current: String): String {
        val original = if (history == dir) current else File(folder(id), "input").readText()
        val meta = JSONObject(File(folder(id), "meta").readText())
        check(meta.getString("source") == digest(original))
        return original
    }

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()
    var timeoutSeconds: Int
        get() = prefs.getInt("timeoutSeconds", 180)
        set(value) {
            require(value in 1..Int.MAX_VALUE / 1000)
            prefs.edit().putInt("timeoutSeconds", value).apply()
        }

    var active: String
        get() = prefs.getString("url", ROUTER) ?: ROUTER
        set(value) = prefs.edit().putString("url", endpoint(value)).apply()

    private fun slot(url: String) = "key:${digest(endpoint(url))}"
    fun hasKey(url: String) = prefs.contains(slot(url))
    fun forget(url: String) = prefs.edit().remove(slot(url)).apply()
    fun connect(url: String, secret: String = ""): AiNetwork {
        require(enabled && endpoint(url) == url)
        val token = secret.ifEmpty { Vault.open(url, requireNotNull(prefs.getString(slot(url), null))) }
        val client = AiNetwork(url, token, timeoutSeconds)
        if (secret.isNotEmpty()) check(prefs.edit().putString(slot(url), Vault.seal(url, token)).commit())
        return client
    }

    fun selected(url: String) = prefs.getString("model:$url", null)?.let { JSONObject(it).model() }
    fun select(url: String, value: AiModel) = prefs.edit().putString("model:$url", value.json().toString()).apply()
    fun favorites(url: String) = prefs.getStringSet("favorites:$url", null)?.toSet().orEmpty()
    fun star(url: String, ids: Set<String>) = prefs.edit().putStringSet("favorites:$url", ids).apply()
    private fun cache(url: String) = File(dir, "catalog-${digest(url)}")
    fun cached(url: String) = runCatching { parseCatalog(cache(url).readText()) }.getOrDefault(emptyList())
    fun cacheTime(url: String) = cache(url).lastModified()
    fun cache(url: String, models: List<AiModel>) {
        cache(url).atomicWrite(JSONObject().put("data", JSONArray(models.map { it.json() })).toString())
        val old = selected(url)?.id
        models.find { it.id == old }?.let { select(url, it) }
    }

    fun defaults(): List<Prompt> {
        val titles = context.resources.getStringArray(R.array.ai_titles)
        return context.resources.getStringArray(R.array.ai_bodies).mapIndexed { i, body ->
            Prompt(i.toString(), titles[i], body, i in 2..6 || i == 8)
        }
    }
    var primary: String
        get() = prefs.getString("primary", "0") ?: "0"
        set(value) = prefs.edit().putString("primary", value).apply()
    var prompts: List<Prompt>
        get() {
            val data = JSONArray(prefs.getString("prompts", "[]"))
            val builtins = defaults().associateBy { it.id }
            return (0 until data.length()).map { i ->
                val entry = data.getJSONObject(i)
                val id = entry.getString("id")
                if (!entry.has("body")) builtins.getValue(id)
                else Prompt(id, entry.getString("title"), entry.getString("body"), entry.getBoolean("merge"))
            }.ifEmpty { defaults() }
        }
        set(value) {
            require(value.isNotEmpty())
            val builtins = defaults()
            val data = JSONArray(value.map { p ->
                JSONObject().put("id", p.id).apply {
                    if (p !in builtins) put("title", p.title).put("body", p.body).put("merge", p.merge)
                }
            })
            if (value.none { it.id == primary }) primary = value.first().id
            prefs.edit().putString("prompts", data.toString()).apply()
        }

    private fun folder(id: String) = File(history, id.also { require(UUID.fromString(it).toString() == it) })
    fun begin(text: String, draft: Draft): String {
        val id = UUID.randomUUID().toString()
        val meta = JSONObject().put("source", digest(text)).put("time", System.currentTimeMillis())
            .put("url", draft.url).put("model", draft.model.json()).put("title", draft.title)
            .put("instruction", draft.instruction).put("merge", draft.merge)
        if (history != dir) File(folder(id), "input").atomicWrite(text)
        File(folder(id), "meta").atomicWrite(meta.toString())
        return id
    }
    private fun parts(id: String) = folder(id).listFiles().orEmpty().filter { it.name.toIntOrNull() != null }
        .sortedBy { it.name.toInt() }.also { files -> files.forEachIndexed { i, f -> check(f.name == "$i") } }
    fun readParts(id: String) = parts(id).map { it.readText() }
    fun append(id: String, value: String, index: Int = parts(id).size) {
        val file = File(folder(id), "$index")
        check(!file.exists())
        file.atomicWrite(value)
    }
    fun finish(id: String, value: String) = File(folder(id), "result").atomicWrite(value)
    fun result(id: String) = File(folder(id), "result").readText()
    fun delete(id: String) = check(folder(id).deleteRecursively())
    fun entries(text: String): List<Version> {
        val source = digest(text)
        return history.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("note-") }.mapNotNull { item ->
            runCatching {
                val meta = JSONObject(File(item, "meta").readText())
                if (history == dir && meta.getString("source") != source) return@mapNotNull null
                val draft = Draft(meta.getString("url"), meta.getJSONObject("model").model(),
                    meta.getString("title"), meta.getString("instruction"), meta.getBoolean("merge"))
                Version(item.name, meta.getLong("time"), draft, File(item, "result").isFile, parts(item.name).size)
            }.getOrNull()
        }.sortedByDescending { it.time }
    }
}
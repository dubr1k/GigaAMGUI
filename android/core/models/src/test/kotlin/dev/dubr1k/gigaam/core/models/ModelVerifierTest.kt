package dev.dubr1k.gigaam.core.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Проверка весов: файл годится только при совпадении размера и SHA-256.
 * SHA-256 здесь от строки «hello» — значение посчитано независимо.
 */
class ModelVerifierTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val helloHash = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
    private val hello = ModelFile("hello.bin", "https://example.invalid/hello.bin", 5, helloHash)
    private val other = ModelFile("other.bin", "https://example.invalid/other.bin", 3, "abc")

    private fun verifier(): ModelVerifier = ModelVerifier(temp.root)

    @Test
    fun validFilePassesBothChecks() {
        File(temp.root, hello.name).writeText("hello")

        val state = verifier().state(hello)

        assertTrue(state.present)
        assertTrue("размер и хеш совпадают", state.valid)
        assertEquals(5L, state.downloadedBytes)
    }

    @Test
    fun fileWithWrongContentIsRejected() {
        File(temp.root, hello.name).writeText("hellp")

        val state = verifier().state(hello)

        assertTrue(state.present)
        assertFalse("тот же размер, но другой хеш — файл испорчен", state.valid)
    }

    @Test
    fun truncatedFileIsReportedAsPartial() {
        File(temp.root, hello.name).writeText("hel")

        val state = verifier().state(hello)

        assertFalse(state.valid)
        assertEquals("докачка начнётся с 3 байт", 3L, state.downloadedBytes)
    }

    @Test
    fun missingFileIsNotPresent() {
        val state = verifier().state(hello)

        assertFalse(state.present)
        assertFalse(state.valid)
        assertEquals(0L, state.downloadedBytes)
    }

    @Test
    fun downloadPlanListsOnlyBrokenFiles() {
        File(temp.root, hello.name).writeText("hello")

        val plan = verifier().toDownload(listOf(hello, other))

        assertEquals(listOf(other), plan)
    }

    @Test
    fun readyFlagCoversRequiredFiles() {
        val verifier = verifier()
        assertFalse(verifier.isReady())

        File(temp.root, hello.name).writeText("hello")
        assertTrue(verifier.isReady(listOf(hello)))

        File(temp.root, other.name).writeText("abc")
        assertFalse("неверный хеш не делает набор готовым", verifier.isReady(listOf(hello, other)))
    }

    @Test
    fun removingWeightsAlsoRemovesPartialDownloadsButNeverFollowsLinksOrDeletesNeighbours() {
        val root = temp.newFolder("models")
        val verifier = ModelVerifier(root)
        val neighbour = File(temp.root, "keep.wav").apply { writeText("audio") }
        java.nio.file.Files.createSymbolicLink(File(root, hello.name).toPath(), neighbour.toPath())
        verifier.partFile(hello.name).writeText("incomplete")
        verifier.archivePartFile(hello.name).writeText("incomplete")
        val otherModel = File(root, other.name).apply { writeText("abc") }
        assertTrue(verifier.delete(hello.name))
        assertFalse(verifier.hasAnyFile(hello.name))
        assertFalse(verifier.delete("../keep.wav"))
        assertEquals("audio", neighbour.readText())
        assertEquals("abc", otherModel.readText())
    }

    @Test
    fun createsDirectoryOnlyWhenAsked() {
        val nested = ModelVerifier(File(temp.root, "models/nested"))
        assertFalse(nested.ensureDirectory().exists().not())
        assertTrue(File(temp.root, "models/nested").isDirectory)
    }

    @Test
    fun hashOfRealFileMatchesKnownValue() {
        val file = File(temp.root, "hello.txt").apply { writeText("hello") }
        assertEquals(helloHash, verifier().sha256(file))
    }
}

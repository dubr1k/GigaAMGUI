package dev.dubr1k.gigaam.core.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Реестр моделей: ключи, состав файлов и откат на значение по умолчанию. */
class ModelCatalogTest {

    @Test
    fun exposesSevenModelsWithUniqueKeys() {
        assertEquals(7, ModelCatalog.models.size)
        assertEquals(
            ModelCatalog.models.size,
            ModelCatalog.models.map { it.key }.distinct().size,
        )
        assertEquals(
            listOf(
                "v3_ctc",
                "v3_e2e_rnnt",
                "multilingual_ctc",
                "v4_ctc",
                "v4_rnnt",
                "multilingual_v2_rnnt",
                "tinyasr",
            ),
            ModelCatalog.models.map { it.key },
        )
    }

    @Test
    fun rnntModelsCarryEitherAFusedAdvanceOrSplitWeights() {
        ModelCatalog.models.forEach { spec ->
            when (spec.kind) {
                AsrModelKind.CTC -> {
                    assertEquals("${spec.key}: у CTC нет шага advance", null, spec.advance)
                    assertEquals("${spec.key}: у CTC нет предиктора", null, spec.decoder)
                    assertEquals("${spec.key}: у CTC нет joint", null, spec.joint)
                    assertEquals(2, spec.files.size)
                }

                AsrModelKind.RNNT -> if (spec.splitRnnt) {
                    assertEquals("${spec.key}: раздельному RNN-T не нужен advance", null, spec.advance)
                    assertTrue("${spec.key}: нужен предиктор", spec.decoder != null)
                    assertTrue("${spec.key}: нужен joint", spec.joint != null)
                    assertEquals(4, spec.files.size)
                } else {
                    assertTrue("${spec.key}: у RNN-T должен быть advance", spec.advance != null)
                    assertEquals("${spec.key}: у слитого RNN-T нет отдельных весов", null, spec.decoder)
                    assertEquals(3, spec.files.size)
                }

                AsrModelKind.TINY_ASR -> {
                    assertEquals("${spec.key}: словарь внутри модели", null, spec.vocabulary)
                    assertTrue("${spec.key}: нужен свой VAD", spec.extra != null)
                    assertEquals(2, spec.files.size)
                }
            }
        }
    }

    @Test
    fun v3E2eRnntIsASplitRnntSharingNothingWithV3Ctc() {
        val spec = ModelCatalog.v3E2eRnnt
        assertEquals("v3_e2e_rnnt", spec.key)
        assertEquals(AsrModelKind.RNNT, spec.kind)
        assertTrue(spec.splitRnnt)
        assertEquals(
            listOf(
                "v3_e2e_rnnt_encoder.int8.onnx",
                "v3_e2e_rnnt_decoder.int8.onnx",
                "v3_e2e_rnnt_joint.int8.onnx",
                "v3_e2e_rnnt_vocab.txt",
            ),
            spec.files.map { it.name },
        )
        assertEquals(
            "в списке два разных v3, их не должны путать",
            emptySet<String>(),
            ModelCatalog.v3Ctc.files.map { it.name }.toSet() intersect
                spec.files.map { it.name }.toSet(),
        )
        assertNotEquals(ModelCatalog.v3Ctc.title, spec.title)
    }

    @Test
    fun everyModelFileIsInTheDownloadList() {
        val downloadable = ModelCatalog.all.toSet()
        ModelCatalog.models.forEach { spec ->
            spec.files.forEach { file ->
                assertTrue("${file.name}: файл должен попасть в общий список", file in downloadable)
            }
        }
    }

    @Test
    fun multilingualV2NeedsLanguageVectorOthersDoNot() {
        assertEquals(32, ModelCatalog.multilingualV2Rnnt.languageSlots)
        assertEquals(0, ModelCatalog.v3Ctc.languageSlots)
        assertEquals(0, ModelCatalog.v4Rnnt.languageSlots)
        assertEquals(0, ModelCatalog.v3E2eRnnt.languageSlots)
    }

    @Test
    fun sizesArePinnedAndPlausible() {
        ModelCatalog.models.forEach { spec ->
            spec.files.forEach { file ->
                assertTrue("${file.name}: размер должен быть больше нуля", file.sizeBytes > 0)
                assertTrue("${file.name}: sha256 должен быть из 64 символов", file.sha256.length == 64)
                    assertTrue("${file.name}: адрес должен быть https", file.url.startsWith("https://"))
            }
            // TinyASR — 40 МБ, остальные — сотни; порог общий для всех.
            assertTrue("${spec.key}: модель подозрительно маленькая", spec.megabytes >= 30)
        }
    }

    @Test
    fun unknownKeyFallsBackToDefault() {
        assertEquals(ModelCatalog.default, ModelCatalog.byKey("нет-такой"))
        assertEquals(ModelCatalog.default, ModelCatalog.byKey(null))
        assertEquals(ModelCatalog.v4Ctc, ModelCatalog.byKey("v4_ctc"))
        assertEquals(ModelCatalog.v4Rnnt, ModelCatalog.byKey("v4_rnnt"))
        assertEquals(ModelCatalog.v3E2eRnnt, ModelCatalog.byKey("v3_e2e_rnnt"))
    }

    @Test
    fun fileNamesDoNotCollideBetweenModels() {
        val names = ModelCatalog.models.flatMap { it.files }.map { it.name }
        assertEquals("имена файлов должны быть уникальны", names.size, names.distinct().size)
    }
}

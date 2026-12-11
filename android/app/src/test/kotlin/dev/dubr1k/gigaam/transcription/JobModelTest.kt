package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.models.ModelCatalog
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Подпись задачи в журнале: две модели одного семейства не должны выглядеть
 * одинаково — иначе нельзя понять, чем распознан файл.
 */
class JobModelTest {

    @Test
    fun v3CtcAndV3RnntReadDifferentlyInTheJournal() {
        val ctc = JobModel(ModelCatalog.v3Ctc).label
        val rnnt = JobModel(ModelCatalog.v3E2eRnnt).label

        assertNotEquals(ctc, rnnt)
        assertTrue("CTC-подпись потеряла вид декодирования: $ctc", ctc.contains("CTC"))
        assertTrue("RNN-T-подпись потеряла вид декодирования: $rnnt", rnnt.contains("RNN-T"))
    }
}

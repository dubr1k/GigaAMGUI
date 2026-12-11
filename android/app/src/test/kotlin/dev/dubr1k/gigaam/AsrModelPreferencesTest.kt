package dev.dubr1k.gigaam

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.models.AsrModelKind
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage
import dev.dubr1k.gigaam.models.AsrModelPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Выбор языка TinyASR переживает перезапуск и не сбрасывает выбранную модель. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AsrModelPreferencesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun languageDefaultsToAuto() {
        assertEquals(TinyAsrLanguage.AUTO, AsrModelPreferences(context).tinyLanguage)
    }

    @Test
    fun languageIsStored() {
        val preferences = AsrModelPreferences(context)
        preferences.tinyLanguage = TinyAsrLanguage.UKRAINIAN

        assertEquals(TinyAsrLanguage.UKRAINIAN, AsrModelPreferences(context).tinyLanguage)
    }

    @Test
    fun unknownStoredValueFallsBackToAuto() {
        context.getSharedPreferences("asr_model", Context.MODE_PRIVATE)
            .edit()
            .putString("tiny_language", "нет-такого")
            .commit()

        assertEquals(TinyAsrLanguage.AUTO, AsrModelPreferences(context).tinyLanguage)
    }

    @Test
    fun languageAndModelAreIndependent() {
        val preferences = AsrModelPreferences(context)
        preferences.key = "tinyasr"
        preferences.tinyLanguage = TinyAsrLanguage.ENGLISH

        preferences.key = "v3_ctc"

        assertEquals("модель сменилась", "v3_ctc", preferences.key)
        assertEquals("язык остался", TinyAsrLanguage.ENGLISH, preferences.tinyLanguage)
    }

    @Test
    fun v3RnntSelectionIsStoredAndResolvesToItsOwnWeights() {
        val preferences = AsrModelPreferences(context)
        assertEquals("по умолчанию остаётся v3 CTC", ModelCatalog.v3Ctc, preferences.spec())

        preferences.key = ModelCatalog.v3E2eRnnt.key

        val reopened = AsrModelPreferences(context)
        assertEquals("v3_e2e_rnnt", reopened.key)
        assertEquals(ModelCatalog.v3E2eRnnt, reopened.spec())
        assertEquals(
            "CTC-модель не должна подменять RNN-T",
            AsrModelKind.RNNT,
            reopened.spec().kind,
        )
    }
}

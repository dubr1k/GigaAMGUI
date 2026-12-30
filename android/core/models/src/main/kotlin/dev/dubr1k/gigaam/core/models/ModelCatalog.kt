package dev.dubr1k.gigaam.core.models

/**
 * Что и откуда скачивать. Адреса — публичные файлы Hugging Face без токена:
 * в приложении не должно быть учётных данных.
 *
 * Все модели — INT8-экспорты с закреплёнными размером и SHA-256. Это не
 * перестраховка: «та же модель другой ревизии» меняет текст распознавания, а
 * недокачанный файл с правильным именем — самая частая причина молчаливого
 * мусора на выходе.
 */
object ModelCatalog {

    private const val V3_REPO = "https://huggingface.co/istupakov/gigaam-v3-onnx/resolve/main"
    private const val MULTILINGUAL_REPO =
        "https://huggingface.co/istupakov/gigaam-multilingual-ctc-onnx/resolve/main"
    private const val V4_CTC_REPO =
        "https://huggingface.co/guest363/gigaam-v4-e2e-ctc-int8-onnx/resolve/cba7ac76a55dc9aaa3a6982e16d71552d266e8cc"
    private const val V4_REPO = "https://huggingface.co/guest363/gigaam-v4-e2e-rnnt-int8-onnx/resolve/main"
    private const val MULTILINGUAL_V2_REPO =
        "https://huggingface.co/DonYin/gigaam-multilingual-v2-onnx/resolve/main"
    private const val VAD_REPO = "https://huggingface.co/istupakov/silero-vad-onnx/resolve/main"
    private const val SEGMENTATION_REPO =
        "https://huggingface.co/onnx-community/pyannote-segmentation-3.0/resolve/main"
    private const val EMBEDDING_REPO =
        "https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34/resolve/main"

    private val v3Model = ModelFile(
        name = "v3_e2e_ctc.int8.onnx",
        url = "$V3_REPO/v3_e2e_ctc.int8.onnx",
        sizeBytes = 224_893_347L,
        sha256 = "2e3fcb7a7b66030336fd10c2fcfb033bd1dc7e1bf238fe5cfd83b1d0cfc9d28e",
    )

    private val v3Vocabulary = ModelFile(
        name = "v3_e2e_ctc_vocab.txt",
        url = "$V3_REPO/v3_e2e_ctc_vocab.txt",
        sizeBytes = 2_007L,
        sha256 = "142de7570b3de5b3035ce111a89c228e80e6085273731d944093ddf24fa539cd",
    )

    /*
     * v3 e2e RNN-T ревизии 322c3b29: тот же корпус, что у v3 CTC, но
     * декодирование жадным RNN-T. Веса раздельные — энкодер, предиктор и
     * joint лежат тремя файлами, поэтому к обычным «модель + словарь»
     * добавляются ещё два.
     */
    private val v3RnntEncoder = ModelFile(
        name = "v3_e2e_rnnt_encoder.int8.onnx",
        url = "$V3_REPO/v3_e2e_rnnt_encoder.int8.onnx",
        sizeBytes = 224_570_477L,
        sha256 = "4e0e076a6076cd110277e529b8ac8f32cd5297f7fbebad5341ae8ddb7d00817b",
    )

    private val v3RnntDecoder = ModelFile(
        name = "v3_e2e_rnnt_decoder.int8.onnx",
        url = "$V3_REPO/v3_e2e_rnnt_decoder.int8.onnx",
        sizeBytes = 1_159_170L,
        sha256 = "89014e134865615b91e037157e46e389b1271e6072460efc010ea08e61e23146",
    )

    private val v3RnntJoint = ModelFile(
        name = "v3_e2e_rnnt_joint.int8.onnx",
        url = "$V3_REPO/v3_e2e_rnnt_joint.int8.onnx",
        sizeBytes = 687_791L,
        sha256 = "ade116563dbf66e503b0994efab6b5861412743e52bf31c39fc3fffa3783d5d1",
    )

    private val v3RnntVocabulary = ModelFile(
        name = "v3_e2e_rnnt_vocab.txt",
        url = "$V3_REPO/v3_e2e_rnnt_vocab.txt",
        sizeBytes = 13_354L,
        sha256 = "39abae20e692998290c574e606f11a9edef2902a1995463fcff63d1490cf22b7",
    )

    private val multilingualModel = ModelFile(
        name = "multilingual_ctc.int8.onnx",
        url = "$MULTILINGUAL_REPO/multilingual_ctc.int8.onnx",
        sizeBytes = 224_762_204L,
        sha256 = "e08e27ae5669b39f0c378fae101bbbb9a80505f74f9b66719c309bf5b894a480",
    )

    private val multilingualVocabulary = ModelFile(
        name = "multilingual_vocab.txt",
        url = "$MULTILINGUAL_REPO/multilingual_vocab.txt",
        sizeBytes = 393L,
        sha256 = "4d130287892e1099fedfb3f93c4b4cf8a263151158801680b28977d1be4133f4",
    )

    private val v4Encoder = ModelFile(
        name = "rnnt_encoder.onnx",
        url = "$V4_REPO/rnnt_encoder.onnx",
        sizeBytes = 240_507_216L,
        sha256 = "6c975ed5909e6ccb97263f163ee7f67386e2b6ff26f27682e131391a904ac5fe",
    )

    private val v4Advance = ModelFile(
        name = "rnnt_advance.onnx",
        url = "$V4_REPO/rnnt_advance.onnx",
        sizeBytes = 6_371_247L,
        sha256 = "f2662f86c17474ee5d382ee5e039fa88a119aff1ffdd49612494d64eae8950ec",
    )

    private val v4Vocabulary = ModelFile(
        name = "gigaam_vocab.txt",
        url = "$V4_REPO/gigaam_vocab.txt",
        sizeBytes = 10_995L,
        sha256 = "755106f2cb7fda211a5414717b31b7984e2965d3d14e610eef3c104cafc892ac",
    )

    private val multilingualV2Encoder = ModelFile(
        name = "multilingual_v2_rnnt_encoder.int8.onnx",
        url = "$MULTILINGUAL_V2_REPO/multilingual_v2_rnnt_encoder.int8.onnx",
        sizeBytes = 780_700_803L,
        sha256 = "0929f08fb05cf7c18ea11a30318770377fe1de3879d07722c16c662b85a15082",
    )

    private val multilingualV2Advance = ModelFile(
        name = "multilingual_v2_rnnt_advance.onnx",
        url = "$MULTILINGUAL_V2_REPO/multilingual_v2_rnnt_advance.onnx",
        sizeBytes = 23_010_854L,
        sha256 = "32eac2abd4c5fbcc3cded3a4f62280ff719b11f2e4353bef69fe4a7151e90d30",
    )

    private val multilingualV2Vocabulary = ModelFile(
        name = "multilingual_v2_rnnt_e2e_vocab.txt",
        url = "$MULTILINGUAL_V2_REPO/multilingual_v2_rnnt_e2e_vocab.txt",
        sizeBytes = 40_401L,
        sha256 = "0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1",
    )

    val vadModel = ModelFile(
        name = "silero_vad_16k_op15.onnx",
        url = "$VAD_REPO/silero_vad_16k_op15.onnx",
        sizeBytes = 1_250_932L,
        sha256 = "59892301a48e373121ff29ef512598b4e5ff7ebba1a461e05d490fb3c21b354b",
    )

    /** Сегментация pyannote powerset: кто говорит в каждом кадре, с перекрытием. */
    val diarizationSegmentation = ModelFile(
        name = "segmentation.onnx",
        url = "$SEGMENTATION_REPO/onnx/model.onnx",
        sizeBytes = 5_986_908L,
        sha256 = "057ee564753071c0b09b5b611648b50ac188d50846bff5f01e9f7bbf1591ea25",
    )

    /** Эмбеддинги WeSpeaker resnet34: по ним голоса и разделяются на спикеров. */
    val diarizationEmbedding = ModelFile(
        name = "embedding.onnx",
        url = "$EMBEDDING_REPO/voxceleb_resnet34.onnx",
        sizeBytes = 26_534_127L,
        sha256 = "9fea6516d7ad6bf0a76c7689f5a49b65d330fad6dde96c91bb4435ffbfe056a1",
    )

    /** Файлы диаризации: общие для всех распознающих моделей. */
    val diarizationFiles: List<ModelFile> = listOf(diarizationSegmentation, diarizationEmbedding)

    /** GigaAM v3 CTC: базовый вариант, русский язык, самый предсказуемый на слабых телефонах. */
    val v3Ctc = AsrModelSpec(
        key = "v3_ctc",
        title = "GigaAM v3",
        note = "Русский",
        kind = AsrModelKind.CTC,
        primary = v3Model,
        vocabulary = v3Vocabulary,
    )

    /**
     * v3 e2e RNN-T: русский, тот же энкодер v3, но вместо CTC-свёртки — жадное
     * RNN-T-декодирование. Веса раздельные: энкодер, предиктор и joint лежат
     * тремя файлами, поэтому модель на пару мегабайт тяжелее CTC.
     */
    val v3E2eRnnt = AsrModelSpec(
        key = "v3_e2e_rnnt",
        title = "GigaAM v3 RNN-T",
        note = "Русский",
        kind = AsrModelKind.RNNT,
        primary = v3RnntEncoder,
        decoder = v3RnntDecoder,
        joint = v3RnntJoint,
        vocabulary = v3RnntVocabulary,
    )

    /** Multilingual CTC: 21 язык, но без пунктуации и регистра — текст «как слышно». */
    val multilingualCtc = AsrModelSpec(
        key = "multilingual_ctc",
        title = "GigaAM Multilingual",
        note = "21 язык, без пунктуации",
        kind = AsrModelKind.CTC,
        primary = multilingualModel,
        vocabulary = multilingualVocabulary,
    )

    /** E2E CTC с посимвольным словарём, 146 классов и шагом 40 мс. */
    val v4Ctc = AsrModelSpec(
        key = "v4_ctc",
        title = "GigaAM v4 CTC",
        note = "Русский и английский",
        kind = AsrModelKind.CTC,
        primary = ModelFile(
            name = "gigaam_ctc_q.onnx",
            url = "$V4_CTC_REPO/gigaam_ctc_q.onnx",
            sizeBytes = 241_822_980L,
            sha256 = "0123bcccbe25b4e6775b9350d87e8fb77812fd07ea80cbbaee0f4dbe243d3750",
        ),
        vocabulary = ModelFile(
            name = "gigaam_ctc_vocab.txt",
            url = "$V4_CTC_REPO/gigaam_ctc_vocab.txt",
            sizeBytes = 841L,
            sha256 = "4d2eff5a043cc91a9b42a58640acffd9081465067c300250dd261828b0cb6e86",
        ),
    )

    /** v4: новое поколение, лучше на дальней речи и шуме, английский и русский. */
    val v4Rnnt = AsrModelSpec(
        key = "v4_rnnt",
        title = "GigaAM v4 RNN-T",
        note = "Русский и английский",
        kind = AsrModelKind.RNNT,
        primary = v4Encoder,
        advance = v4Advance,
        vocabulary = v4Vocabulary,
    )

    /**
     * Multilingual v2: 21 язык с пунктуацией и регистром, лучшее качество и
     * самый большой вес — требует телефона с запасом памяти.
     */
    val multilingualV2Rnnt = AsrModelSpec(
        key = "multilingual_v2_rnnt",
        title = "GigaAM Multilingual v2",
        note = "21 язык с пунктуацией",
        kind = AsrModelKind.RNNT,
        primary = multilingualV2Encoder,
        advance = multilingualV2Advance,
        vocabulary = multilingualV2Vocabulary,
        languageSlots = 32,
    )

    /** Порядок в списке выбора: от лёгкой к самой качественной. */
    private const val TINY_ASR_REPO =
        "https://raw.githubusercontent.com/dkaraush/tinyasr/8ca4715e57fce38e7e48a3fc2558776dd29b1d53/models"

    /** Веса TinyASR: INT4-файл .tzf, публикуется сжатым. */
    val tinyAsrWeights = ModelFile(
        name = "en-ru-uk.tzf",
        url = "$TINY_ASR_REPO/en-ru-uk.tzf.gz",
        sizeBytes = 38_257_705L,
        sha256 = "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69",
        gzipped = true,
    )

    /** VAD для TinyASR: свой, отдельный от Silero для остальных моделей. */
    val tinyAsrVad = ModelFile(
        name = "tinyasr_vad.onnx",
        url = "$TINY_ASR_REPO/silero_vad.onnx.gz",
        sizeBytes = 2_204_103L,
        sha256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
        gzipped = true,
    )

    /**
     * TinyASR: компактная модель en/ru/uk на собственном Rust-рантайме.
     *
     * Движок API 10 и встроенный TinyLID распространяются под Apache-2.0.
     * Работает по звуку, а не по признакам, поэтому идёт мимо общего
     * пайплайна.
     */
    val tinyAsr = AsrModelSpec(
        key = "tinyasr",
        title = "TinyASR",
        note = "75 языков · INT4",
        kind = AsrModelKind.TINY_ASR,
        primary = tinyAsrWeights,
        extra = tinyAsrVad,
    )

    val models: List<AsrModelSpec> =
        listOf(v3Ctc, v3E2eRnnt, multilingualCtc, v4Ctc, v4Rnnt, multilingualV2Rnnt, tinyAsr)

    val default: AsrModelSpec = v3Ctc

    fun byKey(key: String?): AsrModelSpec = models.firstOrNull { it.key == key } ?: default

    /** Обязательные файлы модели по умолчанию — для совместимости со старым кодом. */
    val required: List<ModelFile> get() = default.files

    val all: List<ModelFile> get() = models.flatMap { it.files }.distinctBy { it.name }

    /** Сколько байт нужно скачать для перечисленных файлов. */
    fun totalSize(files: List<ModelFile>): Long = files.sumOf { it.sizeBytes }
}

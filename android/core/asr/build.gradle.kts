import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // KGP уже на classpath: AGP 9 подключает его сам, отдельная версия здесь конфликтует.
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:features"))
    implementation(project(":core:media"))

    // Только API ONNX Runtime: на устройстве придёт onnxruntime-android из :app,
    // в тестах — обычный onnxruntime с нативной частью под Linux.
    compileOnly(libs.onnxruntime)

    testImplementation(libs.onnxruntime)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
    // Пути к весам передаются снаружи: моделей в репозитории нет.
    systemProperty("gigaam.vadModel", providers.environmentVariable("GIGAAM_VAD_MODEL").orNull ?: "")
    systemProperty("gigaam.v4CtcDir", providers.environmentVariable("GIGAAM_V4_CTC_DIR").orNull ?: "")
    systemProperty("gigaam.ctcModel", providers.environmentVariable("GIGAAM_CTC_MODEL").orNull ?: "")
    systemProperty("gigaam.ctcVocab", providers.environmentVariable("GIGAAM_CTC_VOCAB").orNull ?: "")
    systemProperty("gigaam.mlModel", providers.environmentVariable("GIGAAM_ML_MODEL").orNull ?: "")
    systemProperty("gigaam.mlVocab", providers.environmentVariable("GIGAAM_ML_VOCAB").orNull ?: "")
    systemProperty("gigaam.v4Encoder", providers.environmentVariable("GIGAAM_V4_ENCODER").orNull ?: "")
    systemProperty("gigaam.v4Advance", providers.environmentVariable("GIGAAM_V4_ADVANCE").orNull ?: "")
    systemProperty("gigaam.v4Vocab", providers.environmentVariable("GIGAAM_V4_VOCAB").orNull ?: "")
    systemProperty("gigaam.mlv2Encoder", providers.environmentVariable("GIGAAM_MLV2_ENCODER").orNull ?: "")
    systemProperty("gigaam.mlv2Advance", providers.environmentVariable("GIGAAM_MLV2_ADVANCE").orNull ?: "")
    systemProperty("gigaam.mlv2Vocab", providers.environmentVariable("GIGAAM_MLV2_VOCAB").orNull ?: "")
    systemProperty("gigaam.v3RnntEncoder", providers.environmentVariable("GIGAAM_V3_RNNT_ENCODER").orNull ?: "")
    systemProperty("gigaam.v3RnntDecoder", providers.environmentVariable("GIGAAM_V3_RNNT_DECODER").orNull ?: "")
    systemProperty("gigaam.v3RnntJoint", providers.environmentVariable("GIGAAM_V3_RNNT_JOINT").orNull ?: "")
    systemProperty("gigaam.v3RnntVocab", providers.environmentVariable("GIGAAM_V3_RNNT_VOCAB").orNull ?: "")
    systemProperty("gigaam.v3RnntExample", providers.environmentVariable("GIGAAM_V3_RNNT_EXAMPLE").orNull ?: "")
}

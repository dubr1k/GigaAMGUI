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
    // Путь к модели VAD передаётся снаружи: весов в репозитории нет.
    systemProperty("gigaam.vadModel", providers.environmentVariable("GIGAAM_VAD_MODEL").orNull ?: "")
}

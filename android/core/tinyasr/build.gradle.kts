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
    implementation(project(":core:asr"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(project(":core:media"))
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
    // Путь к собранной JNI-библиотеке и к весам: в репозитории их нет.
    systemProperty("gigaam.tinyasrLibrary", providers.environmentVariable("GIGAAM_TINYASR_LIB").orNull ?: "")
    systemProperty("gigaam.tinyasrWeights", providers.environmentVariable("GIGAAM_TINYASR_WEIGHTS").orNull ?: "")
    systemProperty("gigaam.tinyasrVad", providers.environmentVariable("GIGAAM_TINYASR_VAD").orNull ?: "")
}
